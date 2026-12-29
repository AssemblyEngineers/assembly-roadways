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
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve("west.ae"),
        "road west { line = [[7, -63, 1], [7, -63, 13]] width = 3 type = std_lane }\n");
    try (var window = new RoadWindow(temporary, theme, true)) {
      RoadHostTest.drawLine(window, true);
      window.await(
          () ->
              RoadWindow.find(
                      window.view,
                      JTextArea.class,
                      area ->
                          area.getText()
                              .equals(
                                  "Written Y -61.\nwest at Y -63. Gap 2 blocks. Decks clash. Need 4 clear blocks."))
                  != null,
          "the finished road");
      save(window, theme, "finished");
      RoadWindow.edt(window.view::undoDesignEdit).get();
      window.await(
          () ->
              window
                      .view
                      .editorPanel()
                      .openDesignText(Path.of("roads.ae"))
                      .orElse("")
                      .equals("# Roads\n")
                  && RoadWindow.find(
                          window.view,
                          JTextArea.class,
                          area -> area.getText().contains("Written Y"))
                      == null,
          "undo of the drawing and removal of the feedback");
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
