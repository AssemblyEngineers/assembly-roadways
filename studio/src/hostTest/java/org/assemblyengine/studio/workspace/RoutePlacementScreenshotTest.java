package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.shapes.ElementShapes.ShapeId;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Show the toolbar, route points, type picker and avoidance box on the installed workspace.
@Timeout(180)
class RoutePlacementScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheDrawnRoute(Theme theme) throws Exception {
    try (var window = new RoadWindow(temporary, theme)) {
      RoutePlacementHostTest.draw(window, false);
      var box = new ShapeId("avoid", 0, "box");
      window.await(
          () ->
              window.view.hasPlanInputs()
                  && window.view.shapesForTest().contains(box)
                  && window.view.shapesForTest().contains(new ShapeId("through", -1, null)),
          "the checked route and avoidance box",
          30);
      SwingUtilities.invokeAndWait(() -> window.view.shapesForTest().selectInCanvas(box));
      window.await(
          () ->
              window
                  .view
                  .shapesForTest()
                  .currentShape()
                  .map(shape -> shape.id().equals(box))
                  .orElse(false),
          "the displayed avoidance box");
      var directory = Path.of(System.getProperty("roadways.screenshots"));
      Files.createDirectories(directory);
      var file = directory.resolve("route-placement-" + theme.id() + ".png");
      var image = window.picture();
      assertNotNull(RoadWindow.edt(() -> window.view.view3dPane().selectionCaptionForTest()));
      ImageIO.write(image, "png", file.toFile());
    }
  }
}
