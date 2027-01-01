package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.view3d.ViewMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The installed host shows only the selected side. Check the first offer, then change the type to
/// a smaller pattern and reject the new solve without changing the accepted plan.
@Timeout(240)
class InterchangeReviewHostTest {
  @TempDir Path temporary;

  @Test
  void showsAllFourRampsOnOnlyTheSelectedSideOfTheGuardedReview() throws Exception {
    var site = temporary.resolve("site");
    prepare(site, false);
    var file = site.resolve("roads/data/solved/valley.solved");
    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      select(window);
      offer(window);
      var proposed = top(window);
      assertFourTurns(proposed, "cad-role-4");
      window.click(window.button("solvePreviewBefore"));
      var before = top(window);
      assertEquals(0, ink(before, "cad-role-4"));
      assertFourTurns(before, "cad-role-2");
      assertEquals(0, ink(proposed, "cad-role-2"));
      window.choose("Switch between Before and Proposed", "proposal.togglePreview");
      assertTrue(ink(top(window), "cad-role-4") > 50);
      window.choose("Accept changes", "proposal.accept");
      window.await(
          () -> !window.view.proposals().isOpen() && Files.exists(file), "accepted plan", 30);
      select(window);
      window.await(
          () -> contains(window, "Tightest curve 4 blocks · Level"),
          "written turns before any ramp solve");
      window.await(() -> LayerChecks.hasPlan(window, "Saved interchange"), "saved ramps");
      assertFourTurns(top(window), "cad-role-2");
      LayerChecks.save(window, Set.of("roadways/saved-plan"), "interchange-saved-dark");
      LayerChecks.toggle(window, "roadways/saved-plan");
      assertEquals(0, ink(top(window), "cad-role-2"));
      LayerChecks.toggle(window, "roadways/saved-plan");
    }
    byte[] accepted = Files.readAllBytes(file);
    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      select(window);
      window.await(
          () -> contains(window, "Tightest curve 4 blocks · Level"), "reopened measurements");
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(Path.of("roads/valley.ae")).editor;
        var text = (JTextComponent) editor.component().getViewport().getView();
        text.setText(text.getText().replace("std_diamond", "std_half_diamond"));
      });
      window.await(
          () -> contains(window, "Previous plan") && window.model.lsp().designCurrent(),
          "changed type");
      window.await(() -> LayerChecks.hasPlan(window, "Stale interchange"), "stale ramps");
      offer(window);
      window.await(() -> !LayerChecks.hasPlan(window, ""), "comparison owns the drawing");
      var proposed = top(window);
      assertTrue(ink(proposed, "cad-role-4", 80) > 50);
      window.click(window.button("solvePreviewBefore"));
      var previous = top(window);
      assertFourTurns(previous, "cad-role-2");
      assertEquals(0, ink(previous, "cad-role-4"));
      window.choose("Reject changes", "proposal.reject");
      window.await(() -> !window.view.proposals().isOpen(), "closed review", 30);
      assertArrayEquals(accepted, Files.readAllBytes(file));
    }
  }

  /// The written turn in each quadrant must reach the actual slice. A high count in one quadrant
  /// alone could hide missing ramps in the other three.
  static void assertFourTurns(BufferedImage image, String token) {
    var ink = StudioTheme.color(token);
    int[] quadrants = new int[4];
    int midX = image.getWidth() / 2;
    int midY = image.getHeight() / 2;
    for (int x = 0; x < image.getWidth(); x++) {
      for (int y = 0; y < image.getHeight(); y++) {
        if (matches(image.getRGB(x, y), ink, 80)) {
          int which = (x < midX ? 0 : 1) + (y < midY ? 0 : 2);
          quadrants[which]++;
        }
      }
    }
    for (int size : quadrants) assertTrue(size > 50);
  }

  static BufferedImage top(RoadWindow window) throws Exception {
    window.picture();
    return RoadWindow.picture(window.view.view3dPane().sliceView());
  }

  private static int ink(BufferedImage image, String token) {
    return ink(image, token, 1);
  }

  private static int ink(BufferedImage image, String token, int tolerance) {
    var color = StudioTheme.color(token);
    int count = 0;
    for (int x = 0; x < image.getWidth(); x++) {
      for (int y = 0; y < image.getHeight(); y++) {
        if (matches(image.getRGB(x, y), color, tolerance)) count++;
      }
    }
    return count;
  }

  /// Accepted roads draw under the selected side on a repeat solve. Their lines can cover part of
  /// the preview, leaving anti-aliased pixels instead of the exact unblended token.
  private static boolean matches(int pixel, java.awt.Color token, int tolerance) {
    int red = (pixel >> 16 & 255) - token.getRed();
    int green = (pixel >> 8 & 255) - token.getGreen();
    int blue = (pixel & 255) - token.getBlue();
    return red * red + green * green + blue * blue < tolerance * tolerance;
  }

  static boolean contains(RoadWindow window, String text) {
    return RoadWindow.find(window.view, JTextArea.class, area -> area.getText().contains(text))
        != null;
  }

  static SolvePreviewCard preview(RoadWindow window) {
    return RoadWindow.find(window.view, SolvePreviewCard.class, card -> true);
  }

  static void prepare(Path site, boolean freeway) throws Exception {
    RoadWindow.install(site, false);
    var process =
        new ProcessBuilder(
                "python3",
                "-E",
                "-B",
                System.getProperty("roadways.interchangeScript"),
                System.getProperty("roadways.ae"),
                site.toString(),
                freeway ? "workflow" : "review")
            .redirectErrorStream(true)
            .start();
    String log = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertEquals(0, process.waitFor(), log);
  }

  private static void select(RoadWindow window) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      window.view.view3dPane().setMode(ViewMode.PLAN);
      RoadWindow.layout(window.view);
      window.view.view3dPane().sliceView().setLayerY(65);
    });
    var path = Path.of("roads/valley.ae");
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(path));
    window.await(
        () -> window.view.editorPanel().openDesignText(path).isPresent(), "interchange design");
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.valley"));
    window.choose("Inspector", "view.inspector");
    window.await(
        () -> window.view.unavailableReason(action("solve")) == null, "selected interchange");
  }

  private static void offer(RoadWindow window) throws Exception {
    window.choose("Solve", action("solve"));
    window.await(() -> preview(window) != null, "interchange preview");
    SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
    window.await(
        () ->
            window.view.unavailableReason("proposal.accept") == null
                    && window.view.unavailableReason("proposal.togglePreview") == null
                    && RoadWindow.find(
                            window.view,
                            AbstractButton.class,
                            b -> "solvePreviewProposed".equals(b.getName()) && b.isSelected())
                        != null
                || contains(window, "Turn ")
                || contains(window, "Refused"),
        "guarded interchange review",
        60);
    assertTrue(RoadWindow.edt(() -> window.view.unavailableReason("proposal.accept") == null));
  }
}
