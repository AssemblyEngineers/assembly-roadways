package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ProfileLabels;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Open the actual city as a new workspace, with the three installed modules and their saved files.
@Timeout(180)
class CityCoverageScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void seesTheBridgeTunnelAndWaterOnTheSavedArtery(Theme theme) throws Exception {
    RoadWindow.copy(Path.of(System.getProperty("roadways.city")), temporary.resolve("site"), false);
    try (var window = new RoadWindow(temporary, theme, true)) {
      Path file = Path.of("river.ae");
      SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
      window.await(
          () -> window.view.editorPanel().openDesignText(file).isPresent(), "river design");
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("artery"));
      window.await(
          () -> window.view.unavailableReason(action("road-profile")) == null,
          "the saved artery",
          30);
      window.choose("Road profile", action("road-profile"));
      var pane = window.view.view3dPane();
      window.await(
          () -> pane.mode() == ViewMode.PROFILE && pane.profileMarkerUnavailableReason() == null,
          "the saved profile");
      var profile = window.picture();
      assertTrue(ink(profile, "cad-role-5") > 20, "bridge");
      assertTrue(ink(profile, "cad-role-6") > 20, "tunnel");
      assertTrue(ink(profile, "cad-dimension") > 10, "water");
      SwingUtilities.invokeAndWait(() -> ProfileLabels.check(pane));
      save(window, theme, "profile");

      window.choose("Side", "scene.mode-elevation");
      window.choose("Profile panel", "view.profile-panel");
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> {
        slice.setSectionZ(40);
        slice.fitBounds(new Box(10, 50, 38, 189, 80, 42));
      });
      window.picture();
      window.await(() -> pane.overlayPickUnavailableReason() == null, "the saved layers");
      var elevation = RoadWindow.picture(slice);
      assertTrue(ink(elevation, "cad-dimension") > 10, "the water clearance");
      save(window, theme, "side");
      SwingUtilities.invokeAndWait(() -> ProfileLabels.check(pane.profilePanel()));

      SwingUtilities.invokeAndWait(() -> pane.restoreHiddenOverlays(Set.of("roadways/road-water")));
      window.picture();
      assertTrue(
          ink(RoadWindow.picture(slice), "cad-dimension") < ink(elevation, "cad-dimension"),
          "water has its own switch");
      SwingUtilities.invokeAndWait(() -> pane.restoreHiddenOverlays(Set.of()));
      window.choose("Top", "scene.mode-plan");
      SwingUtilities.invokeAndWait(() -> {
        slice.setLayerY(65);
        slice.fitBounds(new Box(10, 50, 38, 189, 80, 42));
      });
      save(window, theme, "top");
      window.choose("3D", "scene.mode-3d");
      save(window, theme, "3d");
    }
  }

  private static void save(RoadWindow window, Theme theme, String view) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(
        window.picture(),
        "png",
        directory.resolve("city-" + view + "-" + theme.id() + ".png").toFile());
  }
}
