package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Exercise the installed module on flat synthetic ground, including a fresh session.
@Timeout(180)
class RouteInspectorHostTest {
  @TempDir Path temporary;

  static final String ROUTE =
      """
      route ridge {
        through = [[3, -61, 3], [12, -61, 3]]
        type = std_lane
        width = 7
      }
      """;

  @Test
  void readsTheAcceptedLineFromAnOfflineGuardedSolve() throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(site.resolve("ridge.ae"), ROUTE);
    var process =
        new ProcessBuilder(
                "python3",
                "-E",
                "-B",
                System.getProperty("roadways.routeScript"),
                System.getProperty("roadways.ae"),
                site.toString())
            .redirectErrorStream(true)
            .start();
    String log =
        new String(
            process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
    assertEquals(0, process.waitFor(), log);

    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      select(window);
      window.await(
          () -> contains(window, "Saved line") && contains(window, "Point 1 · (3, -61, 3)"),
          "the reopened main line");
      window.await(() -> contains(window, "Point 2 · (12, -61, 3)"), "the saved endpoint");
      window.await(
          () -> contains(window, "Solve again to see the estimates"), "the missing report prompt");
    }
  }

  @Test
  void showsTheStoppedSearchWithoutSavingAPlan() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      Files.writeString(
          window.site.resolve("ridge.ae"), ROUTE.replace("[12, -61, 3]", "[23, -61, 3]"));
      select(window);
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "route preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.await(
          () -> contains(window, "Search stopped") && contains(window, "outside the site"),
          "the stopped route",
          30);
      assertFalse(Files.exists(window.site.resolve("data/solved/ridge.solved")));
    }
  }

  static void select(RoadWindow window) throws Exception {
    Path file = Path.of("ridge.ae");
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
    window.await(() -> window.view.editorPanel().openDesignText(file).isPresent(), "route design");
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("ridge"));
    window.choose("Inspector", "view.inspector");
    window.await(() -> window.view.unavailableReason(action("solve")) == null, "selected route");
  }

  static boolean contains(RoadWindow window, String text) {
    return find(
            window.view.elementInspector(), JTextArea.class, area -> area.getText().contains(text))
        != null;
  }

  static SolvePreviewCard preview(RoadWindow window) {
    return find(window.view, SolvePreviewCard.class, card -> true);
  }
}
