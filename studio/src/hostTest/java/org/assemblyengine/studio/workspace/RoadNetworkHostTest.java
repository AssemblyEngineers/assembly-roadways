package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Compare offscreen Top paints of the same solved artery in the city and a larger design. The
/// other 196 roads have saved details. This measures Swing painting, excluding layout, GPU
/// presentation and background solves. Print timings rather than failing a build on a
/// machine-specific budget.
@Timeout(180)
class RoadNetworkHostTest {
  @TempDir Path temporary;

  @Test
  void paintsTheSavedOverlayWithTwoHundredRoads() throws Exception {
    measure(4);
    measure(200);
  }

  private void measure(int roads) throws Exception {
    var folder = temporary.resolve("roads-" + roads);
    var site = folder.resolve("site");
    String fixture = roads == 200 ? "roadways.network" : "roadways.city";
    RoadWindow.copy(Path.of(System.getProperty(fixture)), site, false);
    try (var files = Files.list(site.resolve("roads/data/solved"))) {
      assertTrue(files.filter(path -> path.toString().endsWith(".detail")).count() == roads);
    }
    try (var window = new RoadWindow(folder, Theme.DARK, true)) {
      var language = window.model.lsp();
      window.await(
          () ->
              language.designCurrent()
                  && language.elements().stream()
                          .filter(element -> element.kind().equals("road"))
                          .count()
                      == roads,
          roads + " roads",
          60);
      long start =
          RoadWindow.edt(() -> {
            window.view.selectElementForTest("roads.artery");
            return System.nanoTime();
          });
      window.await(
          () ->
              window.view.unavailableReason(action("road-profile")) == null
                  && LayerChecks.snapshots(window).containsKey("roadways/road-water"),
          "saved artery",
          30);
      System.out.printf(
          "First selection, %d roads, %.2f ms including polling%n",
          roads, (System.nanoTime() - start) / 1e6);
      window.choose("Top", "scene.mode-plan");
      var pane = window.view.view3dPane();
      SwingUtilities.invokeAndWait(() -> {
        pane.sliceView().setLayerY(65);
        pane.sliceView().fitBounds(new Box(0, 50, 0, 191, 80, 127));
      });
      window.picture();
      window.await(
          () -> {
            RoadProfileScreenshotTest.paint(pane);
            return pane.overlayPickUnavailableReason() == null;
          },
          "painted road");
      var image = new BufferedImage(pane.getWidth(), pane.getHeight(), BufferedImage.TYPE_INT_RGB);
      long[] samples = new long[25];
      for (int frame = -6; frame < samples.length; frame++) {
        long elapsed =
            RoadWindow.edt(() -> {
              var graphics = image.createGraphics();
              try {
                long paintStart = System.nanoTime();
                pane.paint(graphics);
                return System.nanoTime() - paintStart;
              } finally {
                graphics.dispose();
              }
            });
        if (frame >= 0) samples[frame] = elapsed;
      }
      var directory = Path.of(System.getProperty("roadways.screenshots"));
      Files.createDirectories(directory);
      ImageIO.write(image, "png", directory.resolve("network-" + roads + ".png").toFile());
      report(roads, image, samples);
      int visible = RouteReviewHostTest.ink(image, "cad-role-2");
      SwingUtilities.invokeAndWait(
          () -> pane.restoreHiddenOverlays(Set.of("roadways/road-center")));
      var hidden = RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(pane));
      assertTrue(visible > RouteReviewHostTest.ink(hidden, "cad-role-2"), "painted center line");
    }
  }

  /// Report the requested fit and the actual pane size. The expanded design can extend beyond the
  /// requested city bounds when Studio frames the assembly.
  private static void report(int roads, BufferedImage image, long[] samples) {
    Arrays.sort(samples);
    System.out.printf(
        "Top Y65, fit x 0..191 z 0..127, %d roads, %d x %d, 25 paints in ms, median %.2f, p95 %.2f, max %.2f%n",
        roads,
        image.getWidth(),
        image.getHeight(),
        samples[12] / 1e6,
        samples[23] / 1e6,
        samples[24] / 1e6);
  }
}
