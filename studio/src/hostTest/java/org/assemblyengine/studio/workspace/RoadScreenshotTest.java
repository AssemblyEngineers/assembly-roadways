package org.assemblyengine.studio.workspace;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import javax.swing.JTextArea;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Capture actual Studio components with the installed road module in each theme.
@Timeout(180)
class RoadScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheWrittenRoadBeforeAnyOtherEdit(Theme theme) throws Exception {
    try (var window = RoadHostTest.crossing(temporary, theme)) {
      RoadHostTest.drawLine(window, true);
      RoadHostTest.checkFeedback(window);
      save(window, theme, "finished");
      RoadHostTest.undoDrawing(window);
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheToolbarAndInspector(Theme theme) throws Exception {
    try (var window = new RoadWindow(temporary, theme)) {
      RoadHostTest.draw(window, true, "std_street");
      RoadHostTest.solve(window, true);
      window.choose("Inspector", "view.inspector");
      window.await(
          () ->
              RoadWindow.find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("Stands on ground"))
                  != null,
          "the saved stretches");
      save(window, theme, "inspector");
      window.choose("Type", RoadWindow.action("type"));
      window.await(
          () ->
              RoadWindow.find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("Locked library"))
                  != null,
          "the selected type");
      save(window, theme, "type");
    }
  }

  private static void save(RoadWindow window, Theme theme, String subject) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    var file = directory.resolve(subject + "-" + theme.id() + ".png");
    ImageIO.write(window.picture(), "png", file.toFile());
  }
}
