package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.contains;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.preview;
import static org.assemblyengine.studio.workspace.RouteInspectorHostTest.select;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The installed host switches the map and the profile of the same guarded result together.
@Timeout(240)
class RouteReviewHostTest {
  @TempDir Path temporary;

  @Test
  void comparesTheAcceptedWalkWithARoundedProposalAndRejectsIt() throws Exception {
    try (var window = diagonal(temporary, Theme.DARK)) {
      var plan = window.site.resolve("roads/data/solved/ridge.solved");
      offerChange(window);
      var accepted = Files.readAllBytes(plan);
      var proposed = top(window);
      assertTrue(ink(proposed, "cad-role-4") > 50);
      profile(window);
      compare(window, false, true);
      compare(window, true, false);
      window.choose("Top", "scene.mode-plan");
      compare(window, false, false);
      var before = top(window);
      assertTrue(ink(before, "cad-role-2") > 50);
      window.choose("Reject changes", "proposal.reject");
      closed(window);
      assertArrayEquals(accepted, Files.readAllBytes(plan));
      waitForWalk(window, "Stale route");
      LayerChecks.toggle(window, "roadways/saved-plan");
      assertEquals(0, ink(top(window), "cad-role-2"));
      SwingUtilities.invokeAndWait(() -> window.view.view3dPane().restoreHiddenOverlays(Set.of()));
      waitForWalk(window, "Stale route");
    }
  }

  /// Studio can restore the slice after registering the saved plan. Check the caption and the
  /// painted walk together on the EDT so a comparison line cannot satisfy the saved layer check.
  static void waitForWalk(RoadWindow window, String caption) throws Exception {
    top(window);
    var slice = window.view.view3dPane().sliceView();
    window.await(
        () ->
            LayerChecks.hasPlan(window, caption)
                && ink(RoadProfileScreenshotTest.paint(slice), "cad-role-2") > 50,
        caption + " painted in Top");
  }

  static RoadWindow diagonal(Path temporary, Theme theme) throws Exception {
    return RoadWindow.withDesign(
        temporary,
        theme,
        true,
        "roads/ridge.ae",
        """
        route ridge {
          through = [[12, 65, 12], [96, 65, 96]]
          type = std_lane
          width = 7
        }
        """);
  }

  static void offerChange(RoadWindow window) throws Exception {
    var file = Path.of("roads/ridge.ae");
    select(window);
    offer(window);
    expect(window, "Proposed deck, Original ground, 2 markers");
    window.choose("Accept changes", "proposal.accept");
    closed(window);
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.ridge"));
    window.choose("Inspector", "view.inspector");
    window.await(() -> contains(window, "Saved line"), "saved diagonal", 30);
    window.await(() -> LayerChecks.hasPlan(window, "Saved route"), "saved route layer");

    SwingUtilities.invokeAndWait(() -> {
      var editor = window.view.editorPanel().tabOfFile(file).editor;
      var text = (JTextComponent) editor.component().getViewport().getView();
      text.setText(text.getText().replace("[96, 65, 96]", "[96, 65, 12], [96, 65, 96]"));
    });
    window.await(
        () ->
            contains(window, "Previous line")
                && contains(window, "Points on the previous line · 1, 3"),
        "the changed points");
    offer(window);
    expect(window, "Proposed deck, Original ground, 3 markers");
    window.await(() -> !LayerChecks.hasPlan(window, ""), "comparison owns the drawing");
    var summary =
        RoadWindow.edt(() ->
            RoadWindow.find(
                    window.view,
                    JTextArea.class,
                    label -> "solvePreviewSummary".equals(label.getName()))
                .getText());
    assertTrue(summary.contains("196 blocks long"));
    assertTrue(summary.contains("tightest turn has radius 12 blocks"));
    assertTrue(summary.contains("steepest grade is 0.00%"));
  }

  static void offer(RoadWindow window) throws Exception {
    window.choose("Solve", action("solve"));
    window.await(() -> preview(window) != null, "route preview");
    SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
    window.await(
        () ->
            window.view.unavailableReason("proposal.accept") == null
                && window.view.unavailableReason(action("route-profile")) == null,
        "guarded route review with the proposed walk",
        60);
  }

  static void closed(RoadWindow window) throws Exception {
    window.await(
        () ->
            !window.view.proposals().isOpen()
                && window
                        .view
                        .view3dPane()
                        .profilePanel()
                        .getAccessibleContext()
                        .getAccessibleDescription()
                    == null
                && window.view.unavailableReason(action("route-profile")) != null,
        "the end of review and its profile",
        30);
  }

  static void compare(RoadWindow window, boolean proposed, boolean keyboard) throws Exception {
    String side = proposed ? "solvePreviewProposed" : "solvePreviewBefore";
    if (keyboard) window.choose("Switch between Before and Proposed", "proposal.togglePreview");
    else window.click(window.button(side));
    expect(
        window,
        proposed
            ? "Proposed deck, Original ground, 3 markers"
            : "Before deck, Original ground, 2 markers");
  }

  private static void expect(RoadWindow window, String description) throws Exception {
    window.await(
        () ->
            description.equals(
                window
                    .view
                    .view3dPane()
                    .profilePanel()
                    .getAccessibleContext()
                    .getAccessibleDescription()),
        description);
  }

  static void profile(RoadWindow window) throws Exception {
    window.choose("Route profile", action("route-profile"));
    window.await(
        () ->
            window.view.view3dPane().mode() == ViewMode.PROFILE
                && window.view.view3dPane().profileMarkerUnavailableReason() == null,
        "the profile chart");
  }

  static BufferedImage top(RoadWindow window) throws Exception {
    if (RoadWindow.edt(() -> window.view.view3dPane().mode()) != ViewMode.PLAN) {
      window.choose("Top", "scene.mode-plan");
    }
    SwingUtilities.invokeAndWait(() -> window.view.view3dPane().sliceView().setLayerY(65));
    window.picture();
    return RoadWindow.picture(window.view.view3dPane().sliceView());
  }

  static int ink(BufferedImage image, String token) {
    int color = StudioTheme.color(token).getRGB();
    int pixels = 0;
    for (int x = 0; x < image.getWidth(); x++)
      for (int y = 0; y < image.getHeight(); y++) if (image.getRGB(x, y) == color) pixels++;
    return pixels;
  }
}
