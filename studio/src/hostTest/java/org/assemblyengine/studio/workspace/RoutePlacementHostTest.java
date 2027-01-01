package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.contains;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.preview;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Real drawings, member edits and solves on an isolated synthetic site.
@Timeout(180)
class RoutePlacementHostTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void placesARouteAndAvoidanceBox(boolean keyboard) throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, keyboard);
    }
  }

  static void draw(RoadWindow window, boolean keyboard) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
      var text = (JTextComponent) editor.component().getViewport().getView();
      text.setText("");
    });
    window.await(() -> design(window).isEmpty(), "empty design file");
    RoadHostTest.drawPath(window, keyboard, "route", "std_path");
    window.await(
        () ->
            design(window).contains("route route_1")
                && design(window).contains("through = [[2, -61, 7], [13, -61, 7]]"),
        "the drawn route");
    if (keyboard) window.choose("Avoid box", action("avoid-box"));
    else window.press("avoid-box");
    window.await(() -> window.view.toolsForTest().session().hostDraft() != null, "avoidance box");
    place(window, keyboard, 4, -61, 11);
    place(window, keyboard, 6, -58, 12);
    window.await(
        () -> window.view.toolsForTest().session().drawing().size() == 2, "two box corners");
    var corners = RoadWindow.edt(() -> List.copyOf(window.view.toolsForTest().session().drawing()));
    if (keyboard) window.choose("Finish drawing", "tools.commit");
    else window.click(window.button("drawingFinish"));
    window.await(
        () ->
            design(window).contains("avoid =")
                && design(window).contains("min = [4, " + corners.getFirst().y() + ", 11]")
                && design(window).contains("max = [6, " + corners.getLast().y() + ", 12]"),
        "the written box");
    window.await(() -> contains(window, "Avoid 1 box"), "the new constraint");
  }

  @Test
  void choosesOnlyARoadTypeFromTheSharedTypeAction() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      window.choose("Save all", "file.save-all");
      window.await(() -> window.view.unavailableReason("checkpoint.save") == null, "saved route");
      window.choose("Type", action("type"));
      var choices =
          RoadWindow.edt(() ->
              find(
                  window.view,
                  JComboBox.class,
                  combo ->
                      "Choose road type".equals(combo.getAccessibleContext().getAccessibleName())));
      SwingUtilities.invokeAndWait(() -> {
        for (int i = 0; i < choices.getItemCount(); i++) {
          assertFalse("std_diamond".equals(choices.getItemAt(i)));
          assertFalse("route_1".equals(choices.getItemAt(i)));
        }
        choices.setSelectedItem("std_lane");
      });
      var use =
          RoadWindow.edt(
              () -> find(window.view, AbstractButton.class, b -> "Use type".equals(b.getText())));
      window.click(use);
      window.choose("Accept changes", "proposal.accept");
      window.await(
          () -> !window.view.proposals().isOpen() && design(window).contains("type = std_lane"),
          "the reassigned route type");
      assertTrue(RoadWindow.edt(() -> design(window).contains("avoid =")));
    }
  }

  @Test
  void cancelsTheDrawingBeforeCreatingARoute() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      window.choose("Route", action("route"));
      window.await(
          () ->
              window.view.toolsForTest().session().tool() != null
                  && !window.view.toolsForTest().session().busy(),
          "Route tool");
      place(window, true, 2, -61, 7);
      window.choose("Cancel drawing", "tools.cancel");
      window.await(() -> window.view.toolsForTest().session().tool() == null, "the closed drawing");
      assertFalse(RoadWindow.edt(() -> design(window).contains("route ")));
      assertFalse(Files.exists(window.site.resolve("roads/data/solved/route_1.solved")));
    }
  }

  @Test
  void cancelsTheOwnedSearchWithoutWritingAPlanOrFollower() throws Exception {
    try (var window =
        RoadWindow.withDesign(
            temporary,
            Theme.DARK,
            true,
            "roads/ridge.ae",
            """
            route ridge {
              through = [[12, 65, 12], [116, 65, 108]]
              width = 7
              type = std_lane
            }
            """)) {
      RouteInspectorHostTest.select(window);
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "route preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.await(
          () ->
              cancel(window) != null
                  && contains(window, "Solving ridge:")
                  && contains(window, "complete."),
          "the running search",
          30);
      window.click(RoadWindow.edt(() -> cancel(window)));
      window.await(
          () -> window.view.unavailableReason(action("solve")) == null && cancel(window) == null,
          "the canceled search",
          30);
      assertFalse(Files.exists(window.site.resolve("roads/data/solved/ridge.solved")));
      assertFalse(Files.exists(window.site.resolve("roads/data/solved/ridge_road.detail")));
      assertFalse(Files.exists(window.site.resolve("roads/data/stores/roadways/ground.aer")));
      assertFalse(Files.readString(window.site.resolve("roads/ridge.ae")).contains("ridge_road"));
      assertFalse(RoadWindow.edt(() -> window.view.proposals().isOpen()));
      assertTrue(
          RoadWindow.edt(() -> window.view.unavailableReason(action("route-profile")) != null));
      assertFalse(RoadWindow.edt(() -> contains(window, "Search stopped")));
    }
  }

  private static AbstractButton cancel(RoadWindow window) {
    return find(
        window.view.elementInspector(),
        AbstractButton.class,
        b -> "Cancel search".equals(b.getText()));
  }

  static String design(RoadWindow window) {
    return window.view.editorPanel().openDesignText(Path.of("roads/roads.ae")).orElseThrow();
  }

  static void place(RoadWindow window, boolean keyboard, int x, int y, int z) throws Exception {
    if (keyboard) {
      window.choose("Enter drawing coordinates", "tools.draw");
      SwingUtilities.invokeAndWait(() -> {
        var field =
            find(
                window.view,
                JTextField.class,
                f -> f.getClass().getSimpleName().equals("ToolDrawingEditor"));
        field.setText(x + ", " + y + ", " + z);
        field.postActionEvent();
      });
    } else {
      SwingUtilities.invokeAndWait(() -> {
        RoadWindow.layout(window.view);
        var slice = window.view.view3dPane().sliceView();
        slice.setLayerY(-61);
        var pixel = slice.placementPixel(x, -61, z);
        assertTrue(slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]));
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
    }
  }
}
