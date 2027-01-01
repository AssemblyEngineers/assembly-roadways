package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Show the accepted report and exact route points in the installed Studio Inspector.
@Timeout(180)
class RouteInspectorScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheAcceptedRoute(Theme theme) throws Exception {
    try (var window =
        RoadWindow.withDesign(
            temporary, theme, false, "roads/ridge.ae", RouteInspectorHostTest.ROUTE)) {
      GuardedRouteHostTest.accept(window);
      var directory = Path.of(System.getProperty("roadways.screenshots"));
      Files.createDirectories(directory);
      var file = directory.resolve("route-inspector-" + theme.id() + ".png");
      ImageIO.write(window.picture(), "png", file.toFile());
    }
  }
}
