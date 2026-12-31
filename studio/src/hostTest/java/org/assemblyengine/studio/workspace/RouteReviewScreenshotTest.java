package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Compare a solved diagonal with a new rounded route through a required right-angle point.
@Timeout(240)
class RouteReviewScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsEachSideOnTheMapAndProfile(Theme theme) throws Exception {
    try (var window = RoadWindow.grid(temporary, theme)) {
      RouteReviewHostTest.offerChange(window);
      var proposed = RouteReviewHostTest.top(window);
      assertTrue(ink(proposed, "cad-selection") > 50, "The selected through shape");
      assertTrue(ink(proposed, "cad-role-4") > 50, "The measured proposal");
      save(window, theme, "proposed");
      RouteReviewHostTest.compare(window, false, false);
      assertTrue(ink(RouteReviewHostTest.top(window), "cad-role-2") > 50, "The saved line");
      save(window, theme, "before");
      RouteReviewHostTest.profile(window);
      assertTrue(ink(window.picture(), "cad-role-2") > 50, "The saved profile");
      save(window, theme, "before-profile");
      RouteReviewHostTest.compare(window, true, true);
      assertTrue(ink(window.picture(), "cad-role-4") > 50, "The proposed profile");
      save(window, theme, "proposed-profile");
      window.choose("Reject changes", "proposal.reject");
      RouteReviewHostTest.closed(window);
      RouteReviewHostTest.waitForWalk(window, "Stale route");
      assertTrue(ink(RouteReviewHostTest.top(window), "cad-role-2") > 50);
      LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-stale-" + theme.id());
      savedViews(window, theme);
    }
  }

  /// The diagonal crosses the Side slice at z 50. In 3D the saved walk is a vector over the scene.
  /// Hide its layer to distinguish it from the selected design's own outline.
  private static void savedViews(RoadWindow window, Theme theme) throws Exception {
    var pane = window.view.view3dPane();
    window.choose("Side", "scene.mode-elevation");
    SwingUtilities.invokeAndWait(() -> {
      pane.sliceView().setSectionZ(50);
      pane.sliceView().fitBounds(new Box(45, 60, 49, 55, 70, 51));
    });
    assertTrue(ink(RoadWindow.picture(pane.sliceView()), "cad-role-2") > 0, "Side crossing");
    LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-side-" + theme.id());
    window.choose("3D", "scene.mode-3d");
    LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-3d-" + theme.id());
    int shown = ink(RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(pane)), "cad-role-2");
    SwingUtilities.invokeAndWait(() -> pane.restoreHiddenOverlays(Set.of("roadways/saved-plan")));
    int hidden = ink(RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(pane)), "cad-role-2");
    assertTrue(shown > hidden, "3D measured walk");
  }

  private static void save(RoadWindow window, Theme theme, String side) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    var file = directory.resolve("route-review-" + side + "-" + theme.id() + ".png");
    ImageIO.write(window.picture(), "png", file.toFile());
  }
}
