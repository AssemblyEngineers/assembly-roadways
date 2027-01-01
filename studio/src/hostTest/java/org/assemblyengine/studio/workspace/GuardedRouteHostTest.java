package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.ROUTE;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.contains;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.preview;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.select;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import javax.swing.AbstractButton;
import javax.swing.JTree;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercise the complete first offer on a host that supports guarded solve review.
@Timeout(180)
class GuardedRouteHostTest {
  @TempDir Path temporary;

  @Test
  void acceptsTheGuardedRouteAndShowsItsReport() throws Exception {
    try (var window =
        RoadWindow.withDesign(temporary, Theme.DARK, false, "roads/ridge.ae", ROUTE)) {
      accept(window);
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void acceptsADrawnRouteThenAddsARequiredPoint(boolean keyboard) throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      RoutePlacementHostTest.draw(window, keyboard);
      var plan = window.site.resolve("roads/data/solved/route_1.solved");
      acceptDrawn(window, keyboard);
      var first = Files.readAllBytes(plan);

      if (keyboard) window.choose("Route", action("route"));
      else window.press("route");
      window.await(
          () ->
              window.view.toolsForTest().session().tool() != null
                  && !window.view.toolsForTest().session().busy(),
          "redrawing the selected route");
      for (int x : new int[] {2, 7, 13}) {
        RoutePlacementHostTest.place(window, keyboard, x, -61, 7);
      }
      window.await(
          () -> window.view.toolsForTest().session().drawing().size() == 3, "three points");
      if (keyboard) window.choose("Finish drawing", "tools.commit");
      else window.click(window.button("drawingFinish"));
      window.await(
          () ->
              contains(window, "Previous line")
                  && contains(window, "Points on the previous line · 1, 3"),
          "the earlier plan");
      assertArrayEquals(first, Files.readAllBytes(plan));

      acceptDrawn(window, keyboard);
      window.await(() -> contains(window, "Point 2 · (7, -61, 7)"), "the new required point");
      assertFalse(Arrays.equals(first, Files.readAllBytes(plan)));
      var design = Files.readString(window.site.resolve("roads/roads.ae"));
      assertEquals(1, design.split("road route_1_road", -1).length - 1);
      assertTrue(design.contains("type = std_path"));
      assertTrue(design.contains("avoid ="));
    }
  }

  private static void acceptDrawn(RoadWindow window, boolean keyboard) throws Exception {
    if (keyboard) window.choose("Solve", action("solve"));
    else window.press("solve");
    window.await(() -> preview(window) != null, "route preview");
    var start = window.button("solvePreviewStart");
    var card = RoadWindow.edt(() -> preview(window));
    String pressed = "not pressed";
    try {
      window.await(() -> Buttons.acts(start), "a ready solve preview", 30);
      pressed =
          RoadWindow.edt(() -> {
            var state = previewState(card, start);
            if (keyboard) RoadWindow.key(card, "ENTER");
            else {
              RoadWindow.layout(window.view);
              RoadWindow.clickAt(start, start.getWidth() / 2, start.getHeight() / 2);
            }
            return state;
          });
      window.await(
          () ->
              window.view.unavailableReason("proposal.accept") == null
                  || contains(window, "Search stopped"),
          "route review",
          30);
    } catch (AssertionError failure) {
      var timeout = RoadWindow.edt(() -> previewState(card, start));
      throw new AssertionError("At press: " + pressed + "; at timeout: " + timeout, failure);
    }
    assertFalse(RoadWindow.edt(() -> contains(window, "Search stopped")));
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button("reviewSolveAccept"));
    window.await(() -> !window.view.proposals().isOpen(), "closed review", 30);
    navigateToRoute(window, keyboard);
    if (keyboard) window.choose("Inspector", "view.inspector");
    else window.clickControl("view.inspector");
    window.await(
        () -> contains(window, "Saved line") && contains(window, "Its steepest grade is 0.00%"),
        "the saved route",
        30);
  }

  private static String previewState(SolvePreviewCard card, AbstractButton start) {
    var reason =
        RoadWindow.find(card, JTextComponent.class, c -> "solvePreviewReason".equals(c.getName()));
    var text = reason == null ? "" : reason.getText();
    return "acts=" + Buttons.acts(start) + ", reason=\"" + text + "\"";
  }

  /// Return from the solve review through the actual World tree. The host can leave the newly
  /// proposed follower selected instead of the route after Accept.
  private static void navigateToRoute(RoadWindow window, boolean keyboard) throws Exception {
    if (keyboard) window.choose("World", "view.site");
    else window.clickControl("view.site");
    var tree =
        RoadWindow.edt(() -> RoadWindow.find(window.view, JTree.class, t -> t.getRowCount() > 0));
    window.await(() -> routeRow(tree) >= 0, "route in the World tree", 30);
    SwingUtilities.invokeAndWait(() -> {
      RoadWindow.layout(window.view);
      int row = routeRow(tree);
      if (keyboard) {
        int start = tree.getLeadSelectionRow();
        String key = start < row ? "DOWN" : "UP";
        for (int i = 0; i < Math.abs(row - start); i++) RoadWindow.key(tree, key);
        RoadWindow.key(tree, "ENTER");
      } else {
        var bounds = tree.getRowBounds(row);
        RoadWindow.clickAt(tree, bounds.x + 6, bounds.y + bounds.height / 2);
      }
    });
    window.await(() -> window.view.unavailableReason(action("solve")) == null, "route selection");
  }

  private static int routeRow(JTree tree) {
    for (int i = 0; i < tree.getRowCount(); i++) {
      if (tree.getPathForRow(i).getLastPathComponent().toString().equals("roads.route_1")) return i;
    }
    return -1;
  }

  @Test
  void keepsThePreviousLineWhenTheBuilderRejectsANewPoint() throws Exception {
    try (var window =
        RoadWindow.withDesign(temporary, Theme.DARK, false, "roads/ridge.ae", ROUTE)) {
      accept(window);
      var plan = window.site.resolve("roads/data/solved/ridge.solved");
      var original = Files.readAllBytes(plan);
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/ridge.ae")).editor;
        var text = (JTextComponent) editor.component().getViewport().getView();
        text.setText(text.getText().replace("[12, -61, 3]", "[7, -61, 3], [12, -61, 3]"));
      });
      window.await(
          () ->
              contains(window, "Previous line")
                  && contains(window, "Points on the previous line · 1, 3"),
          "the retained points");
      offer(window);
      window.choose("Reject changes", "proposal.reject");
      window.await(() -> !window.view.proposals().isOpen(), "closed review");
      select(window);
      window.await(
          () -> contains(window, "Previous line") && contains(window, "Point 3 · (12, -61, 3)"),
          "the previous line after rejection");
      assertFalse(RoadWindow.edt(() -> contains(window, "Its steepest grade")));
      assertArrayEquals(original, Files.readAllBytes(plan));
    }
  }

  static void accept(RoadWindow window) throws Exception {
    select(window);
    offer(window);
    assertFalse(Files.exists(window.site.resolve("roads/data/solved/ridge.solved")));
    window.choose("Accept changes", "proposal.accept");
    window.await(
        () -> Files.exists(window.site.resolve("roads/data/solved/ridge.solved")),
        "the saved route",
        30);
    window.await(() -> !window.view.proposals().isOpen(), "closed review");
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.ridge"));
    window.choose("Inspector", "view.inspector");
    window.await(
        () -> contains(window, "Saved line") && contains(window, "Its steepest grade is 0.00%"),
        "the accepted report",
        10);
    window.await(() -> contains(window, "Point 2 · (12, -61, 3)"), "the saved endpoint");
  }

  private static void offer(RoadWindow window) throws Exception {
    window.choose("Solve", action("solve"));
    window.await(() -> preview(window) != null, "route preview");
    SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
    window.await(
        () -> window.view.unavailableReason("proposal.accept") == null, "guarded review", 30);
  }
}
