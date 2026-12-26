package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.AbstractButton;
import javax.swing.JTextField;
import javax.swing.JToggleButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Draw against the synthetic ground, choose the surface, then pass through preview and review.
@Timeout(180)
class RoadHostTest {
  @TempDir Path temporary;

  @Test
  void drawsWithThePointer() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, false);
      solve(window, false);
    }
  }

  @Test
  void drawsWithTheKeyboard() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      solve(window, true);
    }
  }

  static void draw(RoadWindow window, boolean keyboard) throws Exception {
    if (keyboard) window.choose("Road", action("road"));
    else window.press("road");
    window.await(() -> window.view.toolsForTest().session().tool() != null, "Road tool");
    for (int x : new int[] {2, 13}) {
      if (keyboard) {
        window.choose("Enter drawing coordinates", "tools.draw");
        SwingUtilities.invokeAndWait(() -> {
          var field =
              find(
                  window.view,
                  JTextField.class,
                  f -> f.getClass().getSimpleName().equals("ToolDrawingEditor"));
          field.setText(x + ", -61, 7");
          RoadWindow.key(field, "ENTER");
        });
      } else {
        SwingUtilities.invokeAndWait(() -> {
          RoadWindow.layout(window.view);
          var slice = window.view.view3dPane().sliceView();
          var pixel = slice.placementPixel(x, -61, 7);
          RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
        });
      }
    }
    if (keyboard) window.choose("Finish drawing", "tools.commit");
    else window.click(window.button("drawingFinish"));
    window.await(() -> window.view.toolsForTest().session().tool() == null, "finished drawing");
    window.await(() -> window.view.unavailableReason(action("solve")) == null, "selected road");
    window.await(() -> picker(window) != null, "type pictures");
    var tile =
        edt(() ->
            find(
                picker(window),
                JToggleButton.class,
                button -> button.getAccessibleContext().getAccessibleName().contains("std_path")));
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadWindow.key(tile, "ENTER"));
    else window.click(tile);
    window.await(
        () ->
            window
                .view
                .editorPanel()
                .openDesignText(Path.of("roads.ae"))
                .orElse("")
                .contains("type = std_path"),
        "type assignment");
  }

  private static PicturePicker picker(RoadWindow window) {
    return find(
        window.view.elementInspector(),
        PicturePicker.class,
        picker ->
            picker.choices().stream()
                .anyMatch(c -> c.name().equals("std_path") && c.picture().isPresent()));
  }

  static void solve(RoadWindow window, boolean keyboard) throws Exception {
    if (keyboard) window.choose("Solve", action("solve"));
    else window.press("solve");
    window.await(() -> preview(window) != null, "solve preview");
    var detail = window.site.resolve("data/solved/road_1.detail");
    assertFalse(Files.exists(detail));
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
    else
      window.click(
          edt(() -> find(preview(window), AbstractButton.class, b -> "Solve".equals(b.getText()))));
    window.await(() -> window.view.unavailableReason("proposal.accept") == null, "review");
    assertFalse(Files.exists(detail));
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button("reviewSolveAccept"));
    window.await(() -> Files.exists(detail), "accepted detail");
    assertTrue(Files.exists(window.site.resolve("data/solved/road_1.formation")));
    assertTrue(Files.exists(window.site.resolve("data/solved/road_1.solved")));
  }

  private static SolvePreviewCard preview(RoadWindow window) {
    return find(window.view, SolvePreviewCard.class, card -> true);
  }
}
