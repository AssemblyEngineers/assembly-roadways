package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Exercise the installed module's chart and the hit targets Studio paints over the design.
@Timeout(180)
class RoadProfileScreenshotTest {
  @TempDir Path temporary;

  @Test
  void picksBothCornersBesideTheFirstHangOnATwoCellRoad() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      RoadHostTest.draw(window, true);
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
        var text = (javax.swing.text.JTextComponent) editor.component().getViewport().getView();
        text.setText(
            """
            settings roadways { max_fill = 1 }
            road road_1 {
              line = [[7, -59, 7], [8, -60, 7]]
              width = 5
              type = std_lane
              max_grade = 1
              structures = none
            }
            """);
      });
      window.choose("Save all", "file.save-all");
      window.await(() -> !window.view.editorPanel().hasUnsavedDesignFiles(), "the two-cell road");
      RoadHostTest.solve(window, true);
      window.await(
          () -> window.view.unavailableReason(action("road-profile")) == null,
          "the saved road profile");
      window.choose("Side", "scene.mode-elevation");
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> slice.setSectionZ(7));
      window.picture();
      waitForLayer(window, slice);
      assertTrue(ink(RoadWindow.picture(slice), "cad-role-5") > 10, "the bridge need");
      click(window, 3, -59, 7, 7.5);
      SwingUtilities.invokeAndWait(() -> {
        var pixel = slice.placementPixel(12, -60, 7);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      window.await(
          () -> pane.camera().x() == 8.5 && pane.camera().z() == 7.5, "the second saved corner");
      save(window, Theme.DARK, "two-cells");
    }
  }

  @Test
  void keepsThePinnedPanelAndDistinctMarksOnANorthSouthRoad() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      RoadHostTest.draw(window, true);
      var editor = edt(() -> window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor);
      var text =
          edt(() -> (javax.swing.text.JTextComponent) editor.component().getViewport().getView());
      SwingUtilities.invokeAndWait(() ->
          text.setText(
              """
              settings roadways { max_fill = 1 }
              road road_1 {
                line = [[7, -61, 7], [7, -61, 9], [7, -59, 11]]
                width = 5
                type = std_lane
                max_grade = 1
                structures = none
              }
              """));
      window.choose("Save all", "file.save-all");
      window.await(
          () -> !window.view.editorPanel().hasUnsavedDesignFiles(), "the north/south road");
      RoadHostTest.solve(window, true);
      window.await(
          () -> window.view.unavailableReason(action("road-profile")) == null,
          "the saved road profile");
      window.choose("Top", "scene.mode-plan");
      window.choose("Profile panel", "view.profile-panel");
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> slice.setLayerY(-61));
      window.picture();
      waitForLayer(window, slice);
      click(window, 3, -61, 7, 7.5);
      click(window, 11, -61, 9, 9.5);
      save(window, Theme.DARK, "north");

      SwingUtilities.invokeAndWait(() -> slice.setLayerY(-59));
      window.picture();
      window.await(() -> pane.overlayPickUnavailableReason() == null, "the hanging end");
      assertTrue(ink(RoadWindow.picture(slice), "cad-role-5") > 10, "bridge at the last station");
      click(window, 3, -59, 11, 11.5);
      save(window, Theme.DARK, "hanging");

      var panel = pane.profilePanel();
      var parent = edt(panel::getParent);
      SwingUtilities.invokeAndWait(() -> {
        var current = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
        var buffer = (javax.swing.text.JTextComponent) current.component().getViewport().getView();
        int at = buffer.getText().indexOf("width = 5") + "width = ".length();
        buffer.select(at, at + 1);
        buffer.replaceSelection("7");
      });
      window.choose("Save all", "file.save-all");
      window.await(() -> !window.view.editorPanel().hasUnsavedDesignFiles(), "saved edit");
      window.await(
          () ->
              RoadWindow.find(
                      window.view,
                      javax.swing.JTextArea.class,
                      area -> area.getText().contains("Last solve, before your changes"))
                  != null,
          "the stale saved road");
      save(window, Theme.DARK, "stale");
      window.picture();
      assertTrue(
          edt(() ->
              panel.getParent() == parent
                  && RoadWindow.find(window.view, JComponent.class, component -> component == panel)
                      == panel),
          "the pinned profile panel");
      assertTrue(ink(RoadWindow.picture(panel), "cad-role-5") > 10, "the saved bridge need");
    }
  }

  private static void click(RoadWindow window, int x, int y, int z, double targetZ)
      throws Exception {
    var pane = window.view.view3dPane();
    var slice = pane.sliceView();
    SwingUtilities.invokeAndWait(() -> {
      var pixel = slice.placementPixel(x, y, z);
      RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
    });
    window.await(
        () -> pane.camera().x() == 7.5 && pane.camera().z() == targetZ, "corner at " + targetZ);
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void picksTheAcceptedCornerAndAProfileDistance(Theme theme) throws Exception {
    try (var window = new RoadWindow(temporary, theme)) {
      RoadHostTest.draw(window, true);
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
        var text = (javax.swing.text.JTextComponent) editor.component().getViewport().getView();
        text.setText(text.getText().replace("[13, -61, 7]", "[13, -59, 7]"));
      });
      window.choose("Save all", "file.save-all");
      window.await(() -> !window.view.editorPanel().hasUnsavedDesignFiles(), "the climbing road");
      RoadHostTest.solve(window, true);
      window.await(
          () -> window.view.unavailableReason(action("road-profile")) == null,
          "the saved road profile");
      window.choose("Road profile", action("road-profile"));
      var pane = window.view.view3dPane();
      window.await(
          () -> pane.mode() == ViewMode.PROFILE && pane.profileMarkerUnavailableReason() == null,
          "the chart and its saved corners");
      window.picture();
      var chart =
          edt(() ->
              RoadWindow.find(pane, JComponent.class, c -> "profileChart".equals(c.getName())));
      var profile = RoadWindow.picture(chart);
      assertTrue(ink(profile, "cad-role-2") > 50, "deck");
      assertTrue(ink(profile, "cad-role-3") > 50, "original ground");
      SwingUtilities.invokeAndWait(
          () -> RoadWindow.clickAt(chart, chart.getWidth() * 3 / 4, chart.getHeight() / 2));
      window.await(
          () -> pane.camera().x() > 8 && pane.camera().x() < 13.5 && pane.camera().z() == 7.5,
          "a station in the middle of the saved road");
      save(window, theme, "profile");

      window.choose("Top", "scene.mode-plan");
      window.choose("Profile panel", "view.profile-panel");
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> slice.setLayerY(-61));
      window.picture();
      // The final engine observation can replace a layer after the first offscreen paint.
      // Repaint the slice until Studio has installed the latest layer's hit targets.
      waitForLayer(window, slice);
      assertTrue(edt(slice::hasOutlineInSlice), "native road outline");
      pickFirstCorner(window);
      save(window, theme, "top");

      window.choose("Side", "scene.mode-elevation");
      SwingUtilities.invokeAndWait(() -> slice.setSectionZ(7));
      window.picture();
      waitForLayer(window, slice);
      window.choose("3D", "scene.mode-3d");
      window.picture();
      waitForLayer(window, pane);
      window.choose("Top", "scene.mode-plan");
      SwingUtilities.invokeAndWait(() -> slice.setLayerY(-59));
      window.picture();
      waitForLayer(window, slice);
      SwingUtilities.invokeAndWait(() -> {
        assertTrue(pane.overlayPickUnavailableReason() == null, "the second corner");
        pane.restoreHiddenOverlays(Set.of("roadways/road-center"));
        assertTrue(pane.overlayPickUnavailableReason() != null, "hidden corner marks");
        var pixel = slice.placementPixel(17, -59, 7);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
        assertTrue(pane.camera().x() != 13.5, "a hidden corner must not move the camera");
      });
      window.picture();
      assertTrue(edt(() -> pane.overlayPickUnavailableReason() != null), "hidden after repaint");
    }
  }

  /// A new engine observation can retire a pick before Studio paints its selection. Exercise the
  /// latest layer until both the camera and the chart have answered the same click.
  private static void pickFirstCorner(RoadWindow window) throws Exception {
    var pane = window.view.view3dPane();
    var slice = pane.sliceView();
    window.await(
        () -> {
          if (pane.camera().x() == 2.5
              && pane.camera().z() == 7.5
              && ink(paint(pane.profilePanel()), "cad-selection") > 20) return true;
          paint(slice);
          if (pane.overlayPickUnavailableReason() == null) {
            var pixel = slice.placementPixel(-2, -61, 7);
            RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
          }
          return false;
        },
        "the saved corner beside the native handle and its profile mark");
  }

  static BufferedImage paint(JComponent view) {
    var pixels = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
    var graphics = pixels.createGraphics();
    try {
      view.paint(graphics);
    } finally {
      graphics.dispose();
    }
    return pixels;
  }

  private static void waitForLayer(RoadWindow window, JComponent view) throws Exception {
    window.await(
        () -> {
          var pixels = paint(view);
          return window.view.view3dPane().overlayPickUnavailableReason() == null
              && ink(pixels, "cad-role-2") > 50;
        },
        "center line and pickable saved corners");
  }

  private static void save(RoadWindow window, Theme theme, String view) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(
        window.picture(),
        "png",
        directory.resolve("road-" + view + "-" + theme.id() + ".png").toFile());
  }
}
