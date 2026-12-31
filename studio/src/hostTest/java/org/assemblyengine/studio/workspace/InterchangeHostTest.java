package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.RoadReferences;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Use the installed toolbar and palette with Studio's road search, picture list and guarded
/// review.
@Timeout(120)
class InterchangeHostTest {
  @TempDir Path temporary;

  @Test
  void choosesRoadsAndPatternByPointer() throws Exception {
    exercise(false);
  }

  @Test
  void choosesRoadsAndPatternByKeyboard() throws Exception {
    exercise(true);
  }

  private void exercise(boolean keyboard) throws Exception {
    try (var window = open(temporary, Theme.DARK)) {
      ask(window, keyboard);
      confirm(window, keyboard);
    }
  }

  static RoadWindow open(Path temporary, Theme theme) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve("roads.ae"),
        """
        road first_road { line = [[0, -53, 7], [15, -53, 7]] width = 7 type = std_lane }
        road second_road { line = [[7, -61, 0], [7, -61, 15]] width = 7 type = std_lane }
        """);
    return new RoadWindow(temporary, theme, true);
  }

  static void ask(RoadWindow window, boolean keyboard) throws Exception {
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
      for (var name : List.of("first_road", "second_road")) {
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
      ramps.setSelectedItem("std_ramp");
    });
    window.await(() -> Buttons.acts(window.question.primaryButton()), "interchange review ready");
  }

  static void confirm(RoadWindow window, boolean keyboard) throws Exception {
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
    var text = Files.readString(window.site.resolve("roads.ae"));
    assertTrue(text.contains("at = [7, -61, 7]"));
    assertTrue(text.contains("type = std_diamond"));
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("interchange_1"));
    window.choose("Inspector", "view.inspector");
    window.await(
        () -> InterchangeReviewHostTest.contains(window, "No ramp proposed yet"),
        "the proposed turns");
  }
}
