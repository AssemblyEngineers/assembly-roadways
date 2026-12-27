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

/// Capture the actual question, the installed Inspector and the removal instructions.
@Timeout(360)
class JunctionScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheMeetingAndTheRemovalQuestion(Theme theme) throws Exception {
    try (var window = RoadWindow.junction(temporary, theme)) {
      var flow = new JunctionFlow(window, false);
      flow.ask();
      save(RoadWindow.picture(window.question), theme, "junction-picks");
      flow.signals();
      save(window.picture(), theme, "junction-signals");
      flow.roundabout();
      save(window.picture(), theme, "junction-roundabout");
      flow.askRemoval();
      save(RoadWindow.picture(window.question), theme, "junction-removal");
    }
  }

  private static void save(BufferedImage image, Theme theme, String subject) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(image, "png", directory.resolve(subject + "-" + theme.id() + ".png").toFile());
  }
}
