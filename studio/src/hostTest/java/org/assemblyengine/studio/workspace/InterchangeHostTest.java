package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.RoadReferences;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Use the installed toolbar and palette with Studio's road search, picture list and guarded
/// review.
@Timeout(600)
class InterchangeHostTest {
  @TempDir Path temporary;
  private static final String OWNER = "interchange_1";
  private static final String RAMP = OWNER + "_first_left";
  private static final Path DESIGN = Path.of("roads/roads.ae");
  private RoadWindow window;
  private boolean keyboard;

  @Test
  void choosesRoadsAndPatternByPointer() throws Exception {
    exercise(false);
  }

  @Test
  void choosesRoadsAndPatternByKeyboard() throws Exception {
    exercise(true);
  }

  private void exercise(boolean keyboard) throws Exception {
    this.keyboard = keyboard;
    InterchangeReviewHostTest.prepare(temporary.resolve("site"), true);
    try (var opened = new RoadWindow(temporary, Theme.DARK, true)) {
      window = opened;
      SwingUtilities.invokeAndWait(() -> {
        window.view.view3dPane().setMode(ViewMode.PLAN);
        RoadWindow.layout(window.view);
        window.view.view3dPane().sliceView().setLayerY(65);
      });
      ask(window, keyboard, true);
      confirm(window, keyboard, true);
      solve(false);
      assertEquals(4, design().split("road interchange_1_", -1).length - 1);
      detach();
      reshape();
      moveFreeway();
      settle();
    }
  }

  static RoadWindow open(Path temporary, Theme theme) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve("roads/roads.ae"),
        """
        road first_road { line = [[0, -53, 7], [15, -53, 7]] width = 7 type = std_lane }
        road second_road { line = [[7, -61, 0], [7, -61, 15]] width = 7 type = std_lane }
        """);
    return new RoadWindow(temporary, theme, true);
  }

  static void ask(RoadWindow window, boolean keyboard, boolean freeway) throws Exception {
    window.await(() -> window.model.lsp().designCurrent(), "checked main roads");
    if (keyboard) window.choose("Interchange", action("interchange"));
    else window.press("interchange");
    window.await(
        () -> window.question != null && !window.question.dismissed(), "interchange question");
    SwingUtilities.invokeAndWait(() -> {
      var dialog = window.question;
      dialog.setSize(dialog.getPreferredSize());
      RoadWindow.layout(dialog);
      var roads = find(dialog, ReferenceList.class, list -> true);
      for (var name : freeway ? List.of("west", "north") : List.of("first_road", "second_road")) {
        RoadReferences.choose(roads, name, keyboard);
      }
      dialog.setSize(dialog.getPreferredSize());
      RoadWindow.layout(dialog);
      RoadWindow.layout(dialog);
      var patterns =
          find(
              dialog,
              JList.class,
              list -> "Interchange type".equals(list.getAccessibleContext().getAccessibleName()));
      assertEquals(7, patterns.getModel().getSize());
      if (keyboard) RoadWindow.key(patterns, "pressed HOME");
      else {
        var row = patterns.getCellBounds(0, 0);
        RoadWindow.clickAt(patterns, row.x + 5, row.y + 5);
      }
      assertEquals(0, patterns.getSelectedIndex());
      var ramps =
          find(
              dialog,
              JComboBox.class,
              menu -> "Ramp type".equals(menu.getAccessibleContext().getAccessibleName()));
      ramps.setSelectedItem(freeway ? "std_lane" : "std_ramp");
    });
    window.await(() -> Buttons.acts(window.question.primaryButton()), "interchange review ready");
  }

  static void confirm(RoadWindow window, boolean keyboard, boolean freeway) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      RoadWindow.layout(window.question);
      var button = window.question.primaryButton();
      assertTrue(Buttons.acts(button), button.getToolTipText());
      if (keyboard) {
        RoadWindow.key(button, "pressed SPACE");
        RoadWindow.key(button, "released SPACE");
      } else RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
    });
    window.await(
        () -> window.view.unavailableReason("proposal.accept") == null, "the interchange review");
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button("reviewAccept"));
    window.await(
        () -> !window.view.proposals().isOpen() && !window.view.editorPanel().isBusy(),
        "accepted interchange");
    var text = Files.readString(window.site.resolve("roads/roads.ae"));
    assertTrue(text.contains(freeway ? "at = [160, 65, 160]" : "at = [7, -61, 7]"));
    assertTrue(text.contains("type = std_diamond"));
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.interchange_1"));
    window.choose("Inspector", "view.inspector");
    window.await(
        () -> InterchangeReviewHostTest.contains(window, "No ramp proposed yet"),
        "the proposed turns");
  }

  private String design() throws Exception {
    return Files.readString(window.site.resolve(DESIGN));
  }

  private String currentDesign() {
    return window.view.editorPanel().openDesignText(DESIGN).orElse("");
  }

  private static String road(String text, String name) {
    int start = text.indexOf("road " + name + " {");
    assertTrue(start >= 0, name);
    return text.substring(start, text.indexOf('}', start) + 1);
  }

  private void select(String name) throws Exception {
    window.await(
        () -> currentDesign().contains(" " + name + " {") && window.model.lsp().designCurrent(),
        name + " in the checked design",
        30);
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads." + name));
    window.await(
        () ->
            ("roads." + name).equals(window.view.selectedElementForTest())
                && window.view.unavailableReason(action("solve")) == null,
        name + " loaded");
    if (RoadWindow.edt(
        () ->
            find(
                    window.view,
                    javax.swing.JPanel.class,
                    panel -> panel == window.view.elementInspector())
                == null)) {
      window.choose("Inspector", "view.inspector");
    }
  }

  private void solve(boolean stale) throws Exception {
    String id = stale ? "solve-stale" : "solve";
    if (keyboard) window.choose(stale ? "Solve stale" : "Solve", action(id));
    else window.press(id);
    window.await(() -> InterchangeReviewHostTest.preview(window) != null, "solve preview", 30);
    if (keyboard)
      SwingUtilities.invokeAndWait(() -> RoadKeys.enter(InterchangeReviewHostTest.preview(window)));
    else window.click(window.button("solvePreviewStart"));
    window.await(
        () ->
            window.view.unavailableReason("proposal.accept") == null
                || window.view.statusBar().message().contains("Nothing is out of date."),
        "the solve results",
        180);
    if (RoadWindow.edt(() -> window.view.statusBar().message().contains("Nothing is out of date.")))
      return;
    if (!stale) {
      window.await(
          () -> window.view.unavailableReason("proposal.togglePreview") == null,
          "ramp comparison",
          60);
      InterchangeReviewHostTest.assertFourTurns(
          InterchangeReviewHostTest.top(window), "cad-role-4");
      if (keyboard) window.choose("Switch between Before and Proposed", "proposal.togglePreview");
      else window.click(window.button("solvePreviewBefore"));
      InterchangeReviewHostTest.assertFourTurns(
          InterchangeReviewHostTest.top(window), "cad-role-2");
    }
    accept("reviewSolveAccept");
  }

  private void accept(String button) throws Exception {
    window.await(
        () -> window.view.unavailableReason("proposal.accept") == null, "guarded review", 90);
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button(button));
    window.await(
        () -> !window.view.proposals().isOpen() && !window.view.editorPanel().isBusy(),
        "accepted review",
        90);
  }

  private void detach() throws Exception {
    select(RAMP);
    window.await(
        () -> window.view.unavailableReason(action("detach-ramp")) == null, "attached ramp");
    String before = design();
    if (keyboard) window.choose("Detach ramp", action("detach-ramp"));
    else {
      window.await(
          () ->
              find(
                      window.view.elementInspector(),
                      AbstractButton.class,
                      b -> "Detach ramp".equals(b.getText()))
                  != null,
          "the Inspector detach button");
      window.click(
          RoadWindow.edt(() ->
              find(
                  window.view.elementInspector(),
                  AbstractButton.class,
                  b -> "Detach ramp".equals(b.getText()))));
    }
    window.await(() -> window.question != null && !window.question.dismissed(), "detach question");
    SwingUtilities.invokeAndWait(() -> {
      var dialog = window.question;
      dialog.setSize(dialog.getPreferredSize());
      RoadWindow.layout(dialog);
      var button = dialog.primaryButton();
      if (keyboard) {
        RoadWindow.key(button, "pressed SPACE");
        RoadWindow.key(button, "released SPACE");
      } else RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
    });
    accept("reviewAccept");
    assertEquals(before.replaceFirst("  follows = " + OWNER + "\n", ""), design());
    assertEquals(3, design().split("follows = " + OWNER, -1).length - 1);
  }

  private void reshape() throws Exception {
    select(RAMP);
    draw(
        List.of(
            new int[] {168, 308},
            new int[] {192, 308},
            new int[] {216, 308},
            new int[] {257, 182},
            new int[] {284, 165},
            new int[] {308, 165}));
    window.await(() -> currentDesign().contains("[257, 65, 182]"), "reshaped ramp");
    assertEquals(
        road(design(), RAMP).replace("[260, 65, 182]", "[257, 65, 182]"),
        road(RoadWindow.edt(this::currentDesign), RAMP));
  }

  private void moveFreeway() throws Exception {
    select("west");
    draw(List.of(new int[] {8, 162}, new int[] {311, 162}));
    window.await(() -> currentDesign().contains("[311, 65, 162]"), "moved freeway");
    select(OWNER);
    SwingUtilities.invokeAndWait(() -> {
      var editor = window.view.editorPanel().tabOfFile(DESIGN).editor;
      var area = (JTextComponent) editor.component().getViewport().getView();
      int pos = area.getText().indexOf("at = [160, 65, 160]");
      assertTrue(pos > 0);
      area.setCaretPosition(pos + "at = [160, 65, 160".length());
      RoadWindow.key(area, "BACK_SPACE");
      area.getActionMap()
          .get(javax.swing.text.DefaultEditorKit.defaultKeyTypedAction)
          .actionPerformed(
              new java.awt.event.ActionEvent(
                  area, java.awt.event.ActionEvent.ACTION_PERFORMED, "2"));
    });
    window.await(() -> currentDesign().contains("at = [160, 65, 162]"), "updated crossing");
    window.choose("Save all", "file.save-all");
    window.await(() -> !window.view.editorPanel().hasUnsavedDesignFiles(), "saved roads");
    window.choose("Close tab", "file.close-tab");
    window.await(() -> window.view.editorPanel().tabOfFile(DESIGN) == null, "closed design");
  }

  private void draw(List<int[]> corners) throws Exception {
    if (keyboard) window.choose("Road", action("road"));
    else window.press("road");
    window.await(
        () ->
            window.view.toolsForTest().session().tool() != null
                && !window.view.toolsForTest().session().busy(),
        "road tool");
    int count = 0;
    for (var corner : corners) {
      if (keyboard) {
        window.choose("Enter drawing coordinates", "tools.draw");
        SwingUtilities.invokeAndWait(() -> {
          var field =
              find(
                  window.view,
                  JTextField.class,
                  f -> f.getClass().getSimpleName().equals("ToolDrawingEditor"));
          field.setText(corner[0] + ", 65, " + corner[1]);
          field.postActionEvent();
        });
      } else
        SwingUtilities.invokeAndWait(() -> {
          RoadWindow.layout(window.view);
          var slice = window.view.view3dPane().sliceView();
          var pixel = slice.placementPixel(corner[0], 65, corner[1]);
          assertTrue(slice.drawingBounds().contains(pixel[0], pixel[1]));
          RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
        });
      int expected = ++count;
      window.await(
          () -> window.view.toolsForTest().session().drawing().size() == expected,
          "corner " + expected);
    }
    if (keyboard) window.choose("Finish drawing", "tools.commit");
    else window.click(window.button("drawingFinish"));
    window.await(() -> window.view.toolsForTest().session().tool() == null, "redrawn road");
  }

  private void settle() throws Exception {
    String detached = road(design(), RAMP);
    assertTrue(detached.contains("[257, 65, 182]"));
    assertTrue(detached.contains("radius = [0, 4, 4, 4]"));
    assertTrue(road(design(), "west").contains("[8, 65, 162], [311, 65, 162]"));
    var followers =
        List.of(OWNER + "_first_right", OWNER + "_second_left", OWNER + "_second_right");
    String before = design();
    assertTrue(road(before, followers.get(0)).contains("[12, 65, 165]"));
    assertTrue(road(before, followers.get(1)).contains("[12, 65, 155]"));
    assertTrue(road(before, followers.get(2)).contains("[308, 65, 155]"));
    for (int pass = 1; pass <= 6; pass++) {
      solve(true);
      if (RoadWindow.edt(
          () -> window.view.statusBar().message().contains("Nothing is out of date."))) break;
      assertEquals(detached, road(design(), RAMP));
      assertEquals(4, design().split("road interchange_1_", -1).length - 1);
      for (var follower : followers)
        assertTrue(road(design(), follower).contains("follows = " + OWNER));
    }
    assertTrue(
        RoadWindow.edt(
            () -> window.view.statusBar().message().contains("Nothing is out of date.")));
    String after = design();
    assertTrue(road(after, followers.get(0)).contains("[12, 65, 167]"));
    assertTrue(road(after, followers.get(1)).contains("[12, 65, 157]"));
    assertTrue(road(after, followers.get(2)).contains("[308, 65, 157]"));
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(DESIGN));
    select(OWNER);
    window.await(
        () -> InterchangeReviewHostTest.contains(window, RAMP + " · Detached"), "detached ramp");
  }
}
