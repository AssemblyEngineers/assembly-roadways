package org.assemblyengine.studio.workspace;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JLabel;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Paint the actual question and the host's Review and stop surfaces off screen.
@Timeout(180)
class GridScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheQuestionAndTheProposedStreets(Theme theme) throws Exception {
    try (var window = RoadWindow.grid(temporary, theme)) {
      var flow = new GridFlow(window, false);
      flow.ask();
      save(RoadWindow.picture(window.question), theme, "grid-settings");
      flow.review();
      window.picture();
      save(window.picture(), theme, "grid-proposed");
      flow.decide(false);
    }
  }

  @Test
  void showsTheSurveyStop() throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, false);
      // An empty assembly has no design slice to show outside the drawing tool. Keep the finished
      // grid in view and survey a separate, empty eight-block square beyond its first streets.
      flow.ask();
      flow.review();
      flow.decide(true);
      flow.solve();
      var box = flow.stop(0);
      window.picture();
      save(window.picture(), Theme.DARK, "grid-stop");
      window.choose("Top", "scene.mode-plan");
      window.await(
          () ->
              window.view.view3dPane().mode() == ViewMode.PLAN
                  && window.view.view3dPane().surveyStopForTest() != null
                  && RoadWindow.find(
                          window.view,
                          JLabel.class,
                          label -> "previewOpeningText".equals(label.getName()))
                      == null,
          "the survey stop in Top");
      flow.assertStopOutline(ViewMode.PLAN, box);
      window.picture();
      save(window.picture(), Theme.DARK, "grid-stop-top");
    }
  }

  private static void save(BufferedImage image, Theme theme, String subject) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    var file = directory.resolve(subject + "-" + theme.id() + ".png");
    ImageIO.write(image, "png", file.toFile());
  }
}
