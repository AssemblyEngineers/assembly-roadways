package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ProfileLabels;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Drive the installed module against the city's actual saved owners and a first failed solve.
@Timeout(180)
class RoadMeetingScreenshotTest {
  @TempDir Path temporary;

  private RoadWindow city(Theme theme, String roads) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.copy(Path.of(System.getProperty("roadways.city")), site, false);
    Files.writeString(site.resolve("roads/roads.ae"), roads);
    return new RoadWindow(temporary, theme, true);
  }

  private static void select(RoadWindow window, String name, String file) throws Exception {
    Path path = Path.of("roads", file);
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(path));
    window.await(() -> window.view.editorPanel().openDesignText(path).isPresent(), file);
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads." + name));
    window.choose("Inspector", "view.inspector");
    window.await(() -> window.view.unavailableReason(action("solve")) == null, name, 30);
  }

  private static void profile(RoadWindow window, String text) throws Exception {
    window.await(
        () -> window.view.unavailableReason(action("road-profile")) == null, "road profile", 30);
    window.choose("Road profile", action("road-profile"));
    var pane = window.view.view3dPane();
    window.await(
        () -> pane.mode() == ViewMode.PROFILE && pane.profileMarkerUnavailableReason() == null,
        "profile markers");
    window.picture();
    var labels = edt(() -> ProfileLabels.marks(pane));
    assertTrue(labels.stream().anyMatch(label -> label.contains(text)), text + " in " + labels);
  }

  private static void top(RoadWindow window, Box box, int height) throws Exception {
    window.choose("Top", "scene.mode-plan");
    window.choose("Profile panel", "view.profile-panel");
    var pane = window.view.view3dPane();
    var slice = pane.sliceView();
    SwingUtilities.invokeAndWait(() -> {
      slice.setLayerY(height);
      slice.fitBounds(box);
    });
    window.picture();
    window.await(
        () -> {
          RoadProfileScreenshotTest.paint(slice);
          return pane.overlayPickUnavailableReason() == null;
        },
        "meeting pick");
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsTheSavedOwnersAndKeepsThemAfterAnEdit(Theme theme) throws Exception {
    try (var window = city(theme, "# Roads\n")) {
      select(window, "market", "streets.ae");
      profile(window, "cross · Saved owner cross");
      top(window, new Box(73, 62, 76, 135, 70, 116), 65);
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      var shown = RoadWindow.picture(slice);
      assertTrue(ink(shown, "cad-role-4") > 50, "shared columns");
      save(window, theme, "market");
      SwingUtilities.invokeAndWait(() -> {
        // The first owner chip leads away from the shared patch, clear of the editable wire.
        var pixel = slice.placementPixel(103, 65, 80);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      window.await(
          () ->
              pane.camera().x() >= 98.5
                  && pane.camera().x() <= 110.5
                  && pane.camera().z() >= 90.5
                  && pane.camera().z() <= 102.5,
          "shared column");
      SwingUtilities.invokeAndWait(
          () -> pane.restoreHiddenOverlays(Set.of("roadways/road-meetings")));
      window.picture();
      assertTrue(ink(RoadWindow.picture(slice), "cad-role-4") < ink(shown, "cad-role-4"));
      SwingUtilities.invokeAndWait(() -> pane.restoreHiddenOverlays(Set.of()));

      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/streets.ae")).editor;
        var buffer = (JTextComponent) editor.component().getViewport().getView();
        int at = buffer.getText().indexOf("width = 13") + "width = ".length();
        buffer.select(at, at + 2);
        buffer.replaceSelection("15");
      });
      window.choose("Save all", "file.save-all");
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("Last solve, before your changes"))
                  != null,
          "stale market");
      window.await(
          () -> window.view.unavailableReason(action("road-profile")) == null, "saved walk");
      window.picture();
      assertTrue(
          edt(() -> ProfileLabels.marks(pane.profilePanel())).stream()
              .anyMatch(label -> label.contains("Stale · cross · Saved owner cross")));
      save(window, theme, "stale");
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void drawsTheFirstWrongHeightStopWithoutInventingAStation(Theme theme) throws Exception {
    String roads =
        """
        road west { line = [[16, 65, 80], [64, 65, 80]] width = 7 type = std_lane }
        road east { line = [[40, 68, 56], [40, 68, 104]] width = 7 type = std_lane }
        """;
    try (var window = city(theme, roads)) {
      select(window, "west", "roads.ae");
      window.choose("Solve", action("solve"));
      window.await(
          () -> find(window.view, SolvePreviewCard.class, card -> true) != null, "preview");
      SwingUtilities.invokeAndWait(
          () -> RoadWindow.key(find(window.view, SolvePreviewCard.class, card -> true), "ENTER"));
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area ->
                          area.getText().contains("Raise west or lower east by 2 blocks to join"))
                  != null,
          "wrong height stop",
          30);
      assertFalse(Files.exists(window.site.resolve("roads/data/solved/west.detail")));
      profile(window, "Raise west or lower east by 2 blocks to join · No saved station");
      assertTrue(ink(window.picture(), "cad-conflict") > 10, "conflict in profile");
      save(window, theme, "conflict-profile");
      top(window, new Box(15, 60, 64, 65, 76, 96), 65);
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      assertTrue(ink(RoadWindow.picture(slice), "cad-conflict") > 10, "conflict in view");
      save(window, theme, "conflict");
      SwingUtilities.invokeAndWait(() -> {
        var pixel = slice.placementPixel(37, 65, 77);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      window.await(() -> pane.camera().x() == 37.5 && pane.camera().z() == 77.5, "stop cell");
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
        var buffer = (JTextComponent) editor.component().getViewport().getView();
        int at = buffer.getText().indexOf("68");
        buffer.select(at, at + 2);
        buffer.replaceSelection("70");
      });
      window.choose("Save all", "file.save-all");
      window.await(() -> !window.view.editorPanel().hasUnsavedDesignFiles(), "edited height");
      window.await(
          () ->
              window.view.unavailableReason(action("road-profile")) != null
                  && window.view.unavailableReason(action("solve")) == null,
          "earlier stop retired");
    }
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void measuresTheActualRaisedWalkBelowANewOverpass(Theme theme) throws Exception {
    String roads =
        """
        road road_1 { line = [[82, 71, 76], [82, 71, 116]] width = 7 type = std_lane }
        """;
    try (var window = city(theme, roads)) {
      select(window, "road_1", "roads.ae");
      RoadHostTest.solve(window, true);
      profile(window, "market below · 4 clear, 4 asked");
      save(window, theme, "crossing-profile");
      window.choose("Side", "scene.mode-elevation");
      var pane = window.view.view3dPane();
      var slice = pane.sliceView();
      SwingUtilities.invokeAndWait(() -> {
        slice.setSectionZ(90);
        slice.fitBounds(new Box(68, 60, 88, 110, 78, 92));
      });
      window.picture();
      window.await(
          () -> {
            RoadProfileScreenshotTest.paint(slice);
            return pane.overlayPickUnavailableReason() == null;
          },
          "clearance pick");
      assertTrue(ink(RoadWindow.picture(slice), "cad-dimension") > 10, "measured clearance");
      save(window, theme, "crossing-side");
      top(window, new Box(72, 65, 74, 94, 74, 117), 71);
      assertTrue(ink(RoadWindow.picture(slice), "cad-dimension") > 10, "upper clearance");
      save(window, theme, "crossing-top");
      SwingUtilities.invokeAndWait(() -> {
        var pixel = slice.placementPixel(84, 71, 80);
        RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
      });
      window.await(
          () -> pane.camera().x() == 79.5 && pane.camera().z() == 90.5, "upper clearance pick");
      window.choose("3D", "scene.mode-3d");
      save(window, theme, "crossing-3d");
    }
  }

  private static void save(RoadWindow window, Theme theme, String view) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(
        window.picture(),
        "png",
        directory.resolve("meetings-" + view + "-" + theme.id() + ".png").toFile());
  }
}
