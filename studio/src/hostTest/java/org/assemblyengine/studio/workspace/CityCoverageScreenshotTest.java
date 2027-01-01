package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ProfileLabels;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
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
      var layers = otherModules(window);
      Path file = Path.of("roads/river.ae");
      SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
      window.await(
          () -> window.view.editorPanel().openDesignText(file).isPresent(), "river design");
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.artery"));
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
      combined(window, theme, layers);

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
      window.picture();
      assertTrue(ink(RoadWindow.picture(slice), "cad-dimension") > 10, "water on deck");
      save(window, theme, "top");
      window.choose("3D", "scene.mode-3d");
      save(window, theme, "3d");
    }
  }

  @Test
  void picksAndHidesTheShortWaterClearanceAtDeckHeight() throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.copy(Path.of(System.getProperty("roadways.city")), site, false);
    var design = site.resolve("roads/river.ae");
    Files.writeString(
        design, Files.readString(design).replace("clear_over_water = 0", "clear_over_water = 5"));
    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      var file = Path.of("roads/river.ae");
      SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
      window.await(
          () -> window.view.editorPanel().openDesignText(file).isPresent(), "river design");
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.artery"));
      window.await(
          () -> LayerChecks.snapshots(window).containsKey("roadways/road-water"), "water", 30);
      window.choose("Top", "scene.mode-plan");
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> {
        slice.setLayerY(65);
        slice.fitBounds(new Box(30, 60, 30, 74, 70, 54));
      });
      window.picture();
      window.await(
          () -> {
            RoadProfileScreenshotTest.paint(slice);
            return pane.overlayPickUnavailableReason() == null;
          },
          "water pick");
      int shown = ink(RoadWindow.picture(slice), "cad-conflict");
      assertTrue(shown > 10, "short clearance at Y65");
      save(window, Theme.DARK, "short-water-top");
      LayerChecks.toggle(window, "roadways/road-water");
      window.picture();
      assertTrue(ink(RoadWindow.picture(slice), "cad-conflict") < shown, "water switch");
      LayerChecks.toggle(window, "roadways/road-water");
      window.picture();
      SwingUtilities.invokeAndWait(() -> {
        var pixel = slice.placementPixel(51, 65, 43);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      window.await(() -> pane.camera().x() == 51.5 && pane.camera().z() == 40.5, "water station");
    }
  }

  /// Each module follows a single selection. Capture the real, immutable city drawings before
  /// selecting the artery, then replay them together to exercise Studio's shared key.
  private static Map<String, Viewport.Overlay> otherModules(RoadWindow window) throws Exception {
    var result = new LinkedHashMap<String, Viewport.Overlay>();
    for (var entry :
        List.of(Map.entry("works", "earthworks/"), Map.entry("span", "urban_infrastructure/"))) {
      Path file = Path.of(entry.getKey().equals("works") ? "ground.ae" : "river.ae");
      SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
      window.await(
          () -> window.view.editorPanel().openDesignText(file).isPresent(), file.toString());
      SwingUtilities.invokeAndWait(
          () -> window.view.selectElementForTest("roads." + entry.getKey()));
      String required =
          entry.getKey().equals("works") ? "earthworks/cut-fill" : "urban_infrastructure/supports";
      window.await(() -> LayerChecks.snapshots(window).containsKey(required), required, 30);
      RoadWindow.edt(() -> {
        LayerChecks.snapshots(window)
            .forEach((id, snapshot) -> {
              if (id.startsWith(entry.getValue())) result.put(id, snapshot);
            });
        return null;
      });
    }
    return result;
  }

  /// Keep the Roadways registrations live. Check each visible checkbox against the host's switch
  /// state and restore it before releasing the two replayed modules.
  private static void combined(RoadWindow window, Theme theme, Map<String, Viewport.Overlay> layers)
      throws Exception {
    var pane = window.view.view3dPane();
    var registrations =
        RoadWindow.edt(() ->
            layers.entrySet().stream()
                .map(entry -> {
                  var id = entry.getKey().split("/");
                  return pane.moduleOverlay(id[0], 0, id[1], entry::getValue, Runnable::run);
                })
                .toList());
    try {
      window.await(
          () -> LayerChecks.snapshots(window).keySet().containsAll(layers.keySet()),
          "combined layers");
      var ids = RoadWindow.edt(() -> LayerChecks.snapshots(window).keySet());
      LayerChecks.save(window, ids, "city-key-" + theme.id());
      for (var id : ids) {
        LayerChecks.toggle(window, id);
        LayerChecks.toggle(window, id);
      }
      assertTrue(RoadWindow.edt(() -> pane.hiddenOverlays().isEmpty()));
    } finally {
      SwingUtilities.invokeAndWait(
          () -> registrations.forEach(registration -> registration.close()));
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
