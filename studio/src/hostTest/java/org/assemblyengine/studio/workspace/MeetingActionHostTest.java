package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the installed road tool and the host's real question, review and design history.
@Timeout(120)
class MeetingActionHostTest {
  @TempDir Path temporary;
  private static final Path ROADS = Path.of("roads/roads.ae");

  @Test
  void anUnsavedEditAfterSavingRetiresTheMeetingAndBlocksCheckpoints() throws Exception {
    try (var window = draw(-61, false)) {
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(ROADS).editor;
        var area = (JTextComponent) editor.component().getViewport().getView();
        area.setText(area.getText().replace("-61", "-60"));
      });
      window.await(
          () ->
              window.view.editorPanel().hasUnsavedDesignFiles()
                  && find(
                          window.view,
                          AbstractButton.class,
                          b -> "Add junction".equals(b.getText()))
                      == null,
          "retired meeting after editing the selected road");
      assertTrue(
          edt(() -> window.view.unavailableReason("checkpoint.save"))
              .contains("Save the open files first"));
      assertFalse(edt(() -> window.view.proposals().isOpen()));
    }
  }

  @Test
  void addsSignalsFromTheFinishedJoinWithThePointer() throws Exception {
    try (var window = writtenCrossing(-61)) {
      pickMeeting(window);
      SwingUtilities.invokeAndWait(() -> {
        assertRoads(window);
        assertEquals("7", field(window, "Meeting point X"));
        assertEquals("-61", field(window, "Meeting point Y"));
        assertEquals("7", field(window, "Meeting point Z"));
        assertFalse(Buttons.acts(window.question.primaryButton()));
        var signals =
            find(window.question, AbstractButton.class, b -> "std_signals".equals(b.getText()));
        RoadWindow.key(signals, "pressed SPACE");
        RoadWindow.key(signals, "released SPACE");
        assertTrue(signals.isSelected());
      });
      reviewAndUndo(window, Path.of("roads/junction_1.ae"), "type = std_signals", -61);
    }
  }

  @Test
  void addsAnInterchangeFromTheFinishedPassWithTheKeyboard() throws Exception {
    try (var window = writtenCrossing(-53)) {
      open(window, "Add interchange", true);
      SwingUtilities.invokeAndWait(() -> {
        assertRoads(window);
        assertEquals("7, -61, 7", field(window, "Crossing x, y, z"));
        var gallery =
            find(
                window.question,
                JList.class,
                list -> "Interchange type".equals(list.getAccessibleContext().getAccessibleName()));
        var ramps =
            find(
                window.question,
                JComboBox.class,
                menu -> "Ramp type".equals(menu.getAccessibleContext().getAccessibleName()));
        assertEquals(-1, gallery.getSelectedIndex());
        assertEquals(-1, ramps.getSelectedIndex());
        RoadWindow.key(gallery, "pressed HOME");
        assertFalse(Buttons.acts(window.question.primaryButton()));
        ramps.setSelectedItem("std_ramp");
      });
      reviewAndUndo(window, ROADS, "type = std_diamond", -61);
    }
  }

  /// Open an existing design without a Finish event or a pending save.
  private RoadWindow writtenCrossing(int height) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve(ROADS),
        "road road_1 { line = [[2, -61, 7], [13, -61, 7]] width = 7 type = std_lane }\n");
    Files.writeString(
        site.resolve("roads/west.ae"),
        "road west { line = [[7, %d, 1], [7, %d, 13]] width = 3 type = std_lane }\n"
            .formatted(height, height));
    if (height == -61) {
      Files.writeString(
          site.resolve("roads/east.ae"),
          "road east { line = [[12, -53, 1], [12, -53, 13]] width = 3 type = std_lane }\n");
    }
    var window = new RoadWindow(temporary, Theme.DARK, true);
    try {
      window.await(() -> window.model.lsp().designCurrent(), "current design", 20);
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.road_1"));
      window.choose("Inspector", "view.inspector");
      window.await(
          () ->
              window.view.unavailableReason(action("solve")) == null
                  && LayerChecks.snapshots(window).containsKey("roadways/road-contact-actions"),
          "selected existing road",
          20);
      return window;
    } catch (Exception | Error failure) {
      window.close();
      throw failure;
    }
  }

  /// Draw the same two points as the standard host test across a separate, written peer.
  private RoadWindow draw(int height, boolean keyboard) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve("roads/west.ae"),
        "road west { line = [[7, %d, 1], [7, %d, 13]] width = 3 type = std_lane }\n"
            .formatted(height, height));
    var window = new RoadWindow(temporary, Theme.DARK, true);
    try {
      RoadHostTest.drawLine(window, keyboard);
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area ->
                          area.getText().equals("Save open files before reviewing the meeting."))
                  != null,
          "save guidance on the unsaved drawing");
      assertTrue(
          edt(() -> window.view.unavailableReason("checkpoint.save"))
              .contains("Save the open files first"));
      window.choose("Save all", "file.save-all");
      window.await(
          () ->
              !window.view.editorPanel().hasUnsavedDesignFiles()
                  && window.view.unavailableReason("checkpoint.save") == null
                  && window.view.unavailableReason(action("solve")) == null
                  && window.model.lsp().designCurrent(),
          "saved drawing",
          20);
      return window;
    } catch (Exception | Error failure) {
      window.close();
      throw failure;
    }
  }

  /// The first click is on a painted meeting. The keyboard chooses the type and the second click
  /// opens the proposed edit for review.
  private static void pickMeeting(RoadWindow window) throws Exception {
    window.choose("Top", "scene.mode-plan");
    var pane = window.view.view3dPane();
    var slice = pane.sliceView();
    SwingUtilities.invokeAndWait(() -> slice.setLayerY(-61));
    window.await(
        () ->
            window.view.unavailableReason(action("solve")) == null
                && window.view.unavailableReason(action("junction")) == null
                && find(
                        window.view,
                        AbstractButton.class,
                        button -> "Add junction".equals(button.getText()) && button.isEnabled())
                    != null,
        "ready to review this meeting",
        20);
    window.await(
        () -> {
          RoadWindow.layout(window.view);
          RoadProfileScreenshotTest.paint(slice);
          if (!LayerChecks.snapshots(window).containsKey("roadways/road-contact-actions")
              || pane.overlayPickUnavailableReason() != null) return false;
          var pixel = slice.placementPixel(12, -61, 12);
          int x = (int) pixel[0];
          int y = (int) pixel[1];
          assertTrue(slice.drawingBounds().contains(x, y), "The meeting must fit in Top");
          slice.dispatchEvent(new MouseEvent(slice, MouseEvent.MOUSE_MOVED, 1, 0, x, y, 0, false));
          String tooltip = slice.getToolTipText();
          if (tooltip == null || !tooltip.contains("Add junction for road_1 and west"))
            return false;
          RoadWindow.clickAt(slice, x, y);
          return true;
        },
        "the painted meeting label and its pointer target",
        20);
    question(window);
  }

  private static void open(RoadWindow window, String title, boolean keyboard) throws Exception {
    window.await(
        () ->
            window.view.unavailableReason(action("solve")) == null
                && find(
                        window.view,
                        AbstractButton.class,
                        b -> title.equals(b.getText()) && b.isEnabled())
                    != null,
        title,
        20);
    SwingUtilities.invokeAndWait(() -> {
      RoadWindow.layout(window.view);
      var button = find(window.view, AbstractButton.class, b -> title.equals(b.getText()));
      if (keyboard) {
        RoadWindow.key(button, "pressed SPACE");
        RoadWindow.key(button, "released SPACE");
      } else {
        RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
      }
    });
    question(window);
  }

  private static void question(RoadWindow window) throws Exception {
    window.await(() -> window.question != null && !window.question.dismissed(), "meeting question");
    SwingUtilities.invokeAndWait(() -> {
      window.question.setSize(window.question.getPreferredSize());
      RoadWindow.layout(window.question);
      RoadWindow.layout(window.question);
    });
  }

  private static void assertRoads(RoadWindow window) {
    var references = find(window.question, ReferenceList.class, list -> true);
    var list = find(references, JList.class, items -> true);
    assertEquals(2, list.getModel().getSize());
    assertEquals("road_1", ((ReferenceList.Reference) list.getModel().getElementAt(0)).name());
    assertEquals("west", ((ReferenceList.Reference) list.getModel().getElementAt(1)).name());
  }

  private static String field(RoadWindow window, String label) {
    return find(
            window.question,
            JTextField.class,
            field -> label.equals(field.getAccessibleContext().getAccessibleName()))
        .getText();
  }

  /// Check the review boundary and the actual document, then undo only the meeting.
  private static void reviewAndUndo(RoadWindow window, Path file, String type, int height)
      throws Exception {
    String before = edt(() -> design(window, ROADS));
    window.await(
        () -> Buttons.acts(window.question.primaryButton()),
        "review ready: " + edt(() -> window.question.primaryButton().getToolTipText()),
        10);
    SwingUtilities.invokeAndWait(() -> {
      var button = window.question.primaryButton();
      RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
    });
    window.await(() -> window.question.dismissed(), "closed meeting question");
    window.await(
        () -> window.view.unavailableReason("proposal.accept") == null, "meeting review", 10);
    assertTrue(edt(() -> window.view.proposals().isOpen()));
    String proposed = edt(() -> design(window, file));
    assertTrue(proposed.contains("roads = [road_1, west]"), proposed);
    assertTrue(proposed.contains("at = [7, " + height + ", 7]"), proposed);
    assertTrue(proposed.contains(type), proposed);
    if (file.equals(ROADS)) assertTrue(proposed.contains("ramp = std_ramp"));
    window.choose("Accept changes", "proposal.accept");
    window.await(
        () ->
            !window.view.proposals().isOpen()
                && !window.view.editorPanel().isBusy()
                && design(window, file).contains(type),
        "accepted meeting",
        30);
    String accepted = edt(() -> design(window, file));
    assertEquals(proposed, accepted);
    if (!file.equals(ROADS)) pickRemainingCrossing(window);
    edt(window.view::undoDesignEdit).get();
    window.await(
        () -> design(window, ROADS).equals(before) && !design(window, file).contains(type),
        "undo of only the meeting",
        20);
  }

  /// Reopen the road after accepting signals. Only its other crossing can offer a new edit.
  private static void pickRemainingCrossing(RoadWindow window) throws Exception {
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.road_1"));
    window.await(
        () -> {
          var layer = LayerChecks.snapshots(window).get("roadways/road-contact-actions");
          return layer != null
              && layer.primitives().size() == 1
              && window.view.unavailableReason(action("solve")) == null;
        },
        "the remaining crossing",
        20);
    open(window, "Add interchange", true);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("12, -61, 7", field(window, "Crossing x, y, z"));
      var references = find(window.question, ReferenceList.class, list -> true);
      var list = find(references, JList.class, items -> true);
      assertEquals("east", ((ReferenceList.Reference) list.getModel().getElementAt(1)).name());
      window.question.dismiss();
    });
  }

  private static String design(RoadWindow window, Path file) throws Exception {
    var buffer = window.view.editorPanel().openDesignText(file);
    if (buffer.isPresent()) return buffer.orElseThrow();
    var path = window.site.resolve(file);
    return Files.exists(path) ? Files.readString(path) : "";
  }
}
