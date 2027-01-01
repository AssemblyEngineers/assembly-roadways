package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.Buttons;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The real Studio review and batch solve, one isolated site for each input route.
@Timeout(240)
class GridHostTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void drawsReviewsAcceptsAndSolvesTheGrid(boolean keyboard) throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, keyboard);
      flow.ask();
      flow.review();
      flow.compare(false);
      assertEquals(0, ink(top(window)), "The assembly before the survey must be clear.");
      flow.compare(true);
      var image = top(window);
      flow.decide(true);
      assertEquals(0, ink(top(window)), "The accepted overlay must be gone.");
      checkStreets(window, image);
      flow.solve();
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void undoesTheAcceptedGridInItsAssembly(boolean keyboard) throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, keyboard);
      var before = source(window.site);
      flow.ask();
      flow.review();
      var image = top(window);
      flow.decide(true);
      var streets = window.site.resolve("roads/streets.ae");
      window.await(
          () ->
              Files.exists(streets)
                  && window.view.unavailableReason("proposal.undo-accept") == null,
          "the accepted grid",
          60);
      checkStreets(window, image);
      assertFalse(Files.exists(window.site.resolve("streets.ae")));
      SwingUtilities.invokeAndWait(() -> window.view.run("proposal.undo-accept"));
      window.await(
          () -> !window.view.proposals().changingFiles() && Files.notExists(streets),
          "the grid undo",
          60);
      assertEquals(before, source(window.site));
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void rejectsWithoutChangingTheDesign(boolean keyboard) throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, keyboard);
      var before = source(window.site);
      flow.ask();
      SwingUtilities.invokeAndWait(() -> prefix(window).setText("trial"));
      flow.review();
      assertEquals(before, source(window.site));
      var proposed = top(window);
      flow.decide(false);
      assertEquals(before, source(window.site));
      var after = top(window);
      assertTrue(ink(proposed) > 0, "The proposed bands must be painted.");
      assertEquals(0, ink(after), "The rejected bands must be gone.");
      flow.ask();
      assertEquals("trial", edt(() -> prefix(window).getText()));
    }
  }

  private static JTextField prefix(RoadWindow window) {
    return RoadWindow.find(
        window.question,
        JTextField.class,
        field -> "Name prefix".equals(field.getAccessibleContext().getAccessibleName()));
  }

  @Test
  void showsThePlaceOfAStoppedSurvey() throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, false);
      var before = source(window.site);
      flow.stop(11);
      assertEquals(before, source(window.site));
    }
  }

  @Test
  void refusesAnUnsafePathInTheActualQuestion() throws Exception {
    try (var window = RoadWindow.grid(temporary, Theme.DARK)) {
      var flow = new GridFlow(window, true);
      flow.ask();
      SwingUtilities.invokeAndWait(() -> {
        var field =
            RoadWindow.find(
                window.question,
                JTextField.class,
                f -> "Design file".equals(f.getAccessibleContext().getAccessibleName()));
        field.setText("../streets.ae");
        assertTrue(Buttons.isBlocked(window.question.primaryButton()));
        RoadKeys.enter(field);
        assertFalse(window.question.dismissed());
        field.setText("streets.ae");
        assertTrue(Buttons.acts(window.question.primaryButton()));
      });
    }
  }

  /// Compare exact bytes of every design file. Studio's private caches can change independently.
  private static Map<String, String> source(Path site) throws Exception {
    var result = new TreeMap<String, String>();
    for (var folder : java.util.List.of(site, site.resolve("roads"))) {
      try (var paths = Files.newDirectoryStream(folder, "*.ae")) {
        for (var file : paths) {
          if (!Files.isRegularFile(file)) continue;
          result.put(
              site.relativize(file).toString(), HexFormat.of().formatHex(Files.readAllBytes(file)));
        }
      }
    }
    return result;
  }

  private static BufferedImage top(RoadWindow window) throws Exception {
    window.picture();
    return RoadWindow.picture(window.view.view3dPane().sliceView());
  }

  private static int ink(BufferedImage image) {
    int color = StudioTheme.color("cad-selection").getRGB();
    int pixels = 0;
    for (int x = 0; x < image.getWidth(); x++)
      for (int y = 0; y < image.getHeight(); y++) if (image.getRGB(x, y) == color) pixels++;
    return pixels;
  }

  /// Compare the widths and centers actually shown in Top with each accepted road, away from
  /// crossings. The two tests check both directions and both surface choices.
  private static void checkStreets(RoadWindow window, BufferedImage image) throws Exception {
    var source = Files.readString(window.site.resolve("roads/streets.ae"));
    var pattern =
        Pattern.compile(
            "road township_([xz])_([1-6]) \\{\\s+line = \\[\\[(\\d+), 65, (\\d+)\\], "
                + "\\[(\\d+), 65, (\\d+)\\]\\]\\s+type = (\\w+)\\s+width = (\\d+)\\s+}");
    var roads = pattern.matcher(source);
    int count = 0;
    while (roads.find()) {
      boolean alongX = roads.group(1).equals("x");
      int n = Integer.parseInt(roads.group(2));
      int center = Integer.parseInt(roads.group(alongX ? 4 : 3));
      int width = Integer.parseInt(roads.group(8));
      boolean main = n % 3 == 0;
      assertEquals(main ? 13 : 7, width);
      assertEquals(main ? "std_street" : "std_lane", roads.group(7));
      assertEquals(14 + 20 * (n - 1), center);
      assertEquals(center, Integer.parseInt(roads.group(alongX ? 6 : 5)));
      assertEquals(11, Integer.parseInt(roads.group(alongX ? 3 : 4)));
      assertEquals(123, Integer.parseInt(roads.group(alongX ? 5 : 6)));
      int color = StudioTheme.color(main ? "cad-snap" : "cad-selection").getRGB();
      for (int offset : new int[] {-width / 2, width / 2}) {
        int cell = center + offset;
        var point =
            edt(() ->
                window
                    .view
                    .view3dPane()
                    .sliceView()
                    .placementPixel(alongX ? 24 : cell, 65, alongX ? cell : 24));
        assertEquals(color, image.getRGB((int) point[0], (int) point[1]), roads.group());
      }
      count++;
    }
    assertEquals(12, count, source);
    assertFalse(source.contains("junction"));
  }
}
