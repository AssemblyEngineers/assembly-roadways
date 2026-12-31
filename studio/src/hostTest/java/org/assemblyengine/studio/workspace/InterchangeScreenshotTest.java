package org.assemblyengine.studio.workspace;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Capture the installed pattern gallery and the matching Inspector before the first solve.
@Timeout(180)
class InterchangeScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheGalleryAndInspector(Theme theme) throws Exception {
    try (var window = InterchangeHostTest.open(temporary, theme)) {
      InterchangeHostTest.ask(window, false, false);
      save(RoadWindow.picture(window.question), theme, "patterns");
      InterchangeHostTest.confirm(window, false, false);
      save(window.picture(), theme, "inspector");
    }
  }

  private static void save(BufferedImage image, Theme theme, String subject) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(
        image,
        "png",
        directory.resolve("interchange-" + subject + "-" + theme.id() + ".png").toFile());
  }
}
