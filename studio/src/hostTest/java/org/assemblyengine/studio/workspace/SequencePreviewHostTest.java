package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.MouseEvent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.ToolClient.OverlayColumn;
import org.assemblyengine.studio.serve.ToolClient.OverlayLine;
import org.assemblyengine.studio.serve.ToolClient.OverlayStyle;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.tools.DrawingPrompt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Drive the installed Road tool through the offscreen workspace and inspect the drawing prompt.
@Timeout(120)
class SequencePreviewHostTest {
  @TempDir Path temporary;
  private static final Path ROADS = Path.of("roads/roads.ae");
  private static final String WEST =
      "road west { line = [[12, -61, 8], [12, -55, 56]] width = 13 type = std_street }\n";
  private static final String EAST =
      "road east { line = [[52, -60, 8], [52, -54, 56]] width = 13 type = std_street }\n";
  private static final Point WEST_END = new Point(12, -58, 32);
  private static final Point EAST_END = new Point(52, -57, 32);

  @ParameterizedTest
  @EnumSource(Theme.class)
  void joinsTwoClimbingStreetsWithoutTypingAndUndoesTheWholeLane(Theme theme) throws Exception {
    try (var window = open(WEST + EAST, false, theme)) {
      point(window, 12, false);
      onePoint(window);
      assertTrue(edt(() -> window.view.toolsForTest().session().drawing().isEmpty()));
      point(window, 12, true);
      onePoint(window);
      assertTrue(edt(() -> window.view.unavailableReason("tools.commit") != null));
      point(window, 52, false);
      joined(window);
      assertEquals(1, edt(() -> window.view.toolsForTest().session().drawing().size()));
      point(window, 52, true);
      joined(window);
      finish(window, false, "[12, -58, 32], [52, -57, 32]");
      save(window);
      solve(window, false);
      RoadHostTest.undoDrawing(window);
      assertEquals(WEST + EAST, Files.readString(window.site.resolve("roads/streets.ae")));
    }
  }

  @Test
  void keepsAnEqualHeightChoiceWhenAnotherVertexChanges() throws Exception {
    try (var window = open(WEST + EAST, true)) {
      enter(window, "12, -61, 32");
      onePoint(window);
      enter(window, "1 Y -61");
      words(window, "Typed height -61.", "west", "Roads clash.");
      enter(window, "1 Y -58");
      words(window, "Typed height -58.", "west", "Roads join.");
      enter(window, "52, -61, 32");
      joined(window);
      enter(window, "2 Y -55");
      line(window, WEST_END, new Point(52, -55, 32), "Typed height -55.", "east", "Roads clash.");
      finish(window, true, "[12, -58, 32], [52, -55, 32]");
      RoadHostTest.undoDrawing(window);
    }
  }

  @Test
  void reportsTheGapAtAnInteriorCrossingBeforeFinish() throws Exception {
    try (var window = open(WEST, true)) {
      enter(window, "2, -60, 32");
      enter(window, "42, -60, 32");
      words(
          window, "Height -60. west at (18, 32), heights -60 and -58, gap 2 blocks. Roads clash.");
      var clash = new OverlayColumn(18, 32, -60, -58, OverlayStyle.WARNING);
      assertTrue(edt(() -> window.view.toolsForTest().session().sequenceMarks().contains(clash)));
      enter(window, "1 Y -48");
      enter(window, "2 Y -48");
      // The raised sidewalk takes one block from the gap above the street's base.
      words(
          window,
          "Typed height -48. west at (18, 32), heights -48 and -58, gap 9 blocks. Roads pass over.");
      var pass = new OverlayColumn(18, 32, -57, -48, OverlayStyle.GUIDE);
      assertTrue(edt(() -> window.view.toolsForTest().session().sequenceMarks().contains(pass)));
      assertEquals("# Roads\n", edt(() -> design(window)));
    }
  }

  @Test
  void keepsOpeningHeightsWhenThePeerMovesAndTheSolveReportsTheClash() throws Exception {
    try (var window = open(WEST + EAST, false)) {
      var file = window.site.resolve("roads/streets.ae");
      var raised = WEST.replace("-61", "-57").replace("-55", "-51") + EAST;
      Files.writeString(file, raised);
      point(window, 12, true);
      onePoint(window);
      point(window, 52, true);
      joined(window);
      finish(window, false, "[12, -58, 32], [52, -57, 32]");
      save(window);
      solve(window, true);
      assertEquals(raised, Files.readString(file));
    }
  }

  /// Open the same tool with the pointer or with the keyboard palette.
  private RoadWindow open(String streets, boolean keyboard) throws Exception {
    return open(streets, keyboard, Theme.DARK);
  }

  private RoadWindow open(String streets, boolean keyboard, Theme theme) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, Path.of(System.getProperty("roadways.drawing")));
    Files.writeString(site.resolve("roads/streets.ae"), streets);
    var window = new RoadWindow(temporary, theme, true);
    try {
      window.choose("Top", "scene.mode-plan");
      window.await(() -> window.view.unavailableReason(action("road")) == null, "road ready", 20);
      if (keyboard) window.choose("road", action("road"));
      else window.press("road");
      window.await(
          () ->
              window.view.toolsForTest().session().previewsSequence()
                  && !window.view.toolsForTest().session().busy(),
          "live sequence tool",
          20);
      return window;
    } catch (Exception | Error failure) {
      window.close();
      throw failure;
    }
  }

  /// The slice is deliberately at ground level, below both roads.
  private static void point(RoadWindow window, int x, boolean click) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      RoadWindow.layout(window.view);
      RoadWindow.layout(window.view);
      var slice = window.view.view3dPane().sliceView();
      slice.setLayerY(-61);
      var pixel = slice.placementPixel(x, -61, 32);
      int px = (int) pixel[0];
      int py = (int) pixel[1];
      assertTrue(slice.drawingBounds().contains(px, py));
      var target = SwingUtilities.convertPoint(slice, px, py, window.view);
      assertEquals(slice, SwingUtilities.getDeepestComponentAt(window.view, target.x, target.y));
      if (click) RoadWindow.clickAt(slice, px, py);
      else
        slice.dispatchEvent(new MouseEvent(slice, MouseEvent.MOUSE_MOVED, 1, 0, px, py, 0, false));
    });
  }

  private static void enter(RoadWindow window, String command) throws Exception {
    window.choose("Enter drawing coordinates", "tools.draw");
    SwingUtilities.invokeAndWait(() -> {
      var field =
          find(
              window.view,
              JTextField.class,
              input -> input.getClass().getSimpleName().equals("ToolDrawingEditor"));
      assertNotNull(field);
      field.setText(command);
      field.postActionEvent();
    });
  }

  /// Inspect the visible prompt, including its layout, and the marks supplied to Top.
  private static void words(RoadWindow window, String... expected) throws Exception {
    window.await(
        () -> {
          var prompt = find(window.view, DrawingPrompt.class, p -> true);
          if (prompt == null) return false;
          var area =
              find(
                  prompt,
                  JTextArea.class,
                  text -> List.of(expected).stream().allMatch(text.getText()::contains));
          if (area == null || area.getText().contains("Previous preview")) return false;
          RoadWindow.layout(window.view);
          RoadWindow.layout(window.view);
          assertTrue(area.getWidth() > 0);
          var finish = find(prompt, AbstractButton.class, b -> "drawingFinish".equals(b.getName()));
          assertNotNull(finish);
          assertTrue(finish.getWidth() > 0 && finish.getHeight() > 0, finish.getText());
          assertTrue(
              prompt
                  .getBounds()
                  .contains(
                      SwingUtilities.convertRectangle(
                          finish.getParent(), finish.getBounds(), prompt.getParent())),
              finish.getText());
          assertTrue(area.getHeight() >= area.getPreferredSize().height, area.getText());
          var bounds =
              SwingUtilities.convertRectangle(area.getParent(), area.getBounds(), window.view);
          assertTrue(window.view.getBounds().contains(bounds), bounds.toString());
          System.out.println(area.getText());
          var marks = window.view.toolsForTest().session().sequenceMarks();
          assertTrue(marks.size() <= 1025, "Too many preview marks");
          System.out.println(marks.stream().limit(3).toList() + " (" + marks.size() + " marks)");
          return true;
        },
        "prompt with " + List.of(expected),
        20);
  }

  private static void onePoint(RoadWindow window) throws Exception {
    words(
        window,
        "Took road height -58. west at (12, 32), heights -58 and -58, gap 0 blocks. Roads join.");
    var marks = edt(() -> window.view.toolsForTest().session().sequenceMarks());
    assertTrue(
        marks.stream()
            .anyMatch(mark ->
                mark instanceof OverlayColumn column
                    && column.x() == 12
                    && column.z() == 32
                    && column.fromY() <= -58
                    && column.toY() >= -58),
        marks.toString());
  }

  private static void joined(RoadWindow window) throws Exception {
    line(
        window,
        WEST_END,
        EAST_END,
        "Took road height -57. east at (52, 32), heights -57 and -57, gap 0 blocks. Roads join.");
    var marks = edt(() -> window.view.toolsForTest().session().sequenceMarks());
    assertTrue(marks.contains(new OverlayColumn(12, 32, -58, -58, OverlayStyle.GUIDE)));
    assertTrue(marks.contains(new OverlayColumn(52, 32, -57, -57, OverlayStyle.GUIDE)));
  }

  private static void line(RoadWindow window, Point first, Point last, String... expected)
      throws Exception {
    words(window, expected);
    var marks = edt(() -> window.view.toolsForTest().session().sequenceMarks());
    assertTrue(
        marks.stream()
            .anyMatch(mark ->
                mark instanceof OverlayLine line && line.points().equals(List.of(first, last))),
        marks.toString());
  }

  private static String design(RoadWindow window) {
    return window.view.editorPanel().openDesignText(ROADS).orElseThrow();
  }

  private static void finish(RoadWindow window, boolean keyboard, String coordinates)
      throws Exception {
    if (keyboard)
      SwingUtilities.invokeAndWait(
          () -> RoadWindow.key(window.view.view3dPane().sliceView(), "ENTER"));
    else window.click(window.button("drawingFinish"));
    window.await(() -> window.view.toolsForTest().session().tool() == null, "finished drawing", 20);
    var text = edt(() -> design(window));
    assertTrue(text.contains(coordinates), text);
    assertTrue(text.contains("type = std_lane"), text);
    assertFalse(text.contains("west"), text);
    System.out.println(text);
  }

  private static void save(RoadWindow window) throws Exception {
    window.choose("Save all", "file.save-all");
    window.await(
        () ->
            !window.view.editorPanel().hasUnsavedDesignFiles()
                && window.model.lsp().designCurrent(),
        "saved lane",
        20);
  }

  /// Run the installed solver on the saved site with its exact registry and capture.
  private static void solve(RoadWindow window, boolean stopped) throws Exception {
    var log = window.site.getParent().resolve("solve.jsonl");
    var process =
        new ProcessBuilder(
                System.getProperty("roadways.ae"),
                "--json",
                "solve",
                "roads.road_1",
                "--component",
                "roadways",
                "--solver",
                "road",
                "--registry",
                capture(window, "registry"),
                "--snapshot",
                capture(window, "snapshots"))
            .directory(window.site.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();
    if (!process.waitFor(30, TimeUnit.SECONDS)) {
      process.destroyForcibly();
      throw new AssertionError("Solve timed out");
    }
    var result = Files.readString(log, StandardCharsets.UTF_8);
    System.out.println(result.substring(result.lastIndexOf("report")));
    assertEquals(stopped ? 1 : 0, process.exitValue(), result);
    if (stopped) {
      assertTrue(result.contains("outcome\":\"stopped"), result);
      assertTrue(result.contains("Roads road_1 and west are 4 blocks apart"), result);
      assertTrue(result.contains("to join."), result);
    } else {
      assertTrue(result.contains("outcome\":\"done"), result);
      assertTrue(result.contains("solveGuard"), result);
    }
  }

  private static String capture(RoadWindow window, String folder) throws Exception {
    try (var files = Files.list(window.site.resolve(".ae-world").resolve(folder))) {
      var names =
          files
              .map(file -> file.getFileName().toString())
              .filter(name -> name.endsWith(".json"))
              .toList();
      assertEquals(1, names.size(), names.toString());
      return names.getFirst().replace(".json", "");
    }
  }
}
