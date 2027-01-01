package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.DefaultKeyboardFocusManager;
import java.awt.KeyboardFocusManager;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.lsp.LanguageServer.Box;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Compare a solved diagonal with a new rounded route through a required right-angle point.
@Timeout(240)
class RouteReviewScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsEachSideOnTheMapAndProfile(Theme theme) throws Exception {
    try (var window = RouteReviewHostTest.diagonal(temporary, theme)) {
      RouteReviewHostTest.offerChange(window);
      var proposed = RouteReviewHostTest.top(window);
      assertTrue(ink(proposed, "cad-selection") > 50, "The selected through shape");
      assertTrue(ink(proposed, "cad-role-4") > 50, "The measured proposal");
      save(window, theme, "proposed");
      checkLabels(window, proposed, true);
      RouteReviewHostTest.compare(window, false, false);
      var before = RouteReviewHostTest.top(window);
      assertTrue(ink(before, "cad-role-2") > 50, "The saved line");
      save(window, theme, "before");
      checkLabels(window, before, false);
      var slice = window.view.view3dPane().sliceView();
      double normal = RoadWindow.edt(slice::zoom);
      SwingUtilities.invokeAndWait(
          () -> slice.zoomAt(1.08, slice.getWidth() / 2, slice.getHeight() / 2));
      assertTrue(RoadWindow.edt(slice::zoom) > normal);
      save(window, theme, "before-zoom");
      checkLabels(window, RouteReviewHostTest.top(window), false);
      RouteReviewHostTest.compare(window, true, true);
      save(window, theme, "proposed-zoom");
      assertTrue(RoadWindow.edt(slice::zoom) > normal);
      checkLabels(window, RouteReviewHostTest.top(window), true);
      SwingUtilities.invokeAndWait(slice::fit);
      RouteReviewHostTest.compare(window, false, false);
      RouteReviewHostTest.profile(window);
      assertTrue(ink(window.picture(), "cad-role-2") > 50, "The saved profile");
      save(window, theme, "before-profile");
      RouteReviewHostTest.compare(window, true, true);
      assertTrue(ink(window.picture(), "cad-role-4") > 50, "The proposed profile");
      save(window, theme, "proposed-profile");
      window.choose("Reject changes", "proposal.reject");
      RouteReviewHostTest.closed(window);
      RouteReviewHostTest.waitForWalk(window, "Stale route");
      var stale = RouteReviewHostTest.top(window);
      assertTrue(ink(stale, "cad-role-2") > 50);
      checkLabels(window, stale, false);
      LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-stale-" + theme.id());
      savedViews(window, theme);
    }
  }

  /// Move the live first grip onto the former anchor of the saved first point. Both drawings must
  /// still show the old point, its full caption and the new handle.
  @Test
  void keepsTheSavedLabelClearOfAMovedGrip() throws Exception {
    try (var window = RouteReviewHostTest.diagonal(temporary, Theme.DARK)) {
      RouteReviewHostTest.offerChange(window);
      window.choose("Reject changes", "proposal.reject");
      RouteReviewHostTest.closed(window);
      RouteReviewHostTest.waitForWalk(window, "Stale route");
      var file = Path.of("roads/ridge.ae");
      SwingUtilities.invokeAndWait(() -> {
        var editor = window.view.editorPanel().tabOfFile(file).editor;
        var text = (JTextComponent) editor.component().getViewport().getView();
        text.setText(
            text.getText()
                .replace("[12, 65, 12]", "[23, 65, 17]")
                .replace("[96, 65, 12]", "[96, 65, 17]"));
      });
      window.choose("Inspector", "view.inspector");
      window.await(
          () -> RouteInspectorHostTest.contains(window, "Points on the previous line · 3"),
          "the changed first point");
      var pane = window.view.view3dPane();
      window.await(() -> pane.previewGripUnavailable() == null, "editable route grips");
      SwingUtilities.invokeAndWait(() -> nudgeFirstGrip(window));
      window.await(
          () ->
              window.view.editorPanel().openDesignText(file).orElseThrow().contains("[24, 65, 17]"),
          "the first grip moved one cell by keyboard");
      // The editor changes before the inspector and saved layer are rebuilt.
      window.await(
          () ->
              RouteInspectorHostTest.contains(window, "Points on the previous line · 3")
                  && pane.previewGripUnavailable() == null,
          "the refreshed route after the keyboard edit",
          30);
      RouteReviewHostTest.waitForWalk(window, "Stale route");
      SwingUtilities.invokeAndWait(
          () -> pane.sliceView().fitBounds(new Box(8, 65, 8, 100, 65, 100)));
      save(window, Theme.DARK, "moved-stale");
      checkMovedGrip(window);
      RouteReviewHostTest.offer(window);
      RouteReviewHostTest.compare(window, false, false);
      checkMovedGrip(window);
      save(window, Theme.DARK, "moved-before");
      window.choose("Reject changes", "proposal.reject");
      RouteReviewHostTest.closed(window);
    }
  }

  /// A headless canvas cannot acquire focus from a native window. Give it keyboard focus for the
  /// arrow binding, as Studio's own grip tests do, then restore the previous manager.
  private static void nudgeFirstGrip(RoadWindow window) {
    var pane = window.view.view3dPane();
    var prior = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    var focus =
        new DefaultKeyboardFocusManager() {
          void giveFocus() {
            setGlobalFocusOwner(pane.sliceView());
          }

          void releaseFocus() {
            setGlobalFocusOwner(null);
          }
        };
    KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
    try {
      pane.focusFirstGrip();
      focus.giveFocus();
      RoadWindow.key(pane.sliceView(), "RIGHT");
    } finally {
      focus.releaseFocus();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(prior);
    }
  }

  private static void checkMovedGrip(RoadWindow window) throws Exception {
    var image = RouteReviewHostTest.top(window);
    var slice = window.view.view3dPane().sliceView();
    checkText(image, RoadWindow.edt(() -> slice.shapePixel(48.5, 65.5, 17.5)), "Saved point 1");
    checkText(image, RoadWindow.edt(() -> slice.shapePixel(84.5, 65.5, 91.5)), "Saved point 2");
    checkGrip(image, RoadWindow.edt(() -> slice.placementPixel(24, 65, 17)));
  }

  /// Check the actual chip text, including the number. A grip over a letter, or a chip behind the
  /// toolbar, leaves different pixels even when the selected line and the label dot survive.
  private static void checkLabels(RoadWindow window, BufferedImage image, boolean proposed)
      throws Exception {
    var slice = window.view.view3dPane().sliceView();
    var first = RoadWindow.edt(() -> slice.shapePixel(24.5, 65.5, 17.5));
    var corner = RoadWindow.edt(() -> slice.shapePixel(84.5, 65.5, 17.5));
    var last = RoadWindow.edt(() -> slice.shapePixel(84.5, 65.5, 91.5));
    checkText(image, first, proposed ? "Point 1" : "Saved point 1");
    if (proposed) checkText(image, corner, "Point 2");
    checkText(image, last, proposed ? "Point 3" : "Saved point 2");
    for (var point : new int[][] {{12, 12}, {96, 12}, {96, 96}}) {
      var grip = RoadWindow.edt(() -> slice.placementPixel(point[0], 65, point[1]));
      checkGrip(image, grip);
    }
  }

  /// A resting grip has an opaque canvas-colored center and an antialiased magenta outline.
  private static void checkGrip(BufferedImage image, double[] grip) {
    int x = (int) Math.round(grip[0]);
    int y = (int) Math.round(grip[1]);
    assertEquals(16, ink(image.getSubimage(x - 2, y - 2, 4, 4), "surface-canvas"));
    int outline = 0;
    for (int dx = -5; dx <= 5; dx++) {
      for (int dy = -5; dy <= 5; dy++) {
        var color = new java.awt.Color(image.getRGB(x + dx, y + dy));
        if (color.getRed() > color.getGreen() + 30 && color.getBlue() > color.getGreen() + 30)
          outline++;
      }
    }
    assertTrue(outline > 10, "The grip outline at " + x + ", " + y);
  }

  private static void checkText(BufferedImage image, double[] anchor, String text) {
    var font = StudioTheme.font("ui-caption");
    var metrics = new javax.swing.JLabel().getFontMetrics(font);
    int width = metrics.stringWidth(text);
    int height = metrics.getHeight();
    int left = (int) Math.round(anchor[0] - width / 2.0) + StudioTheme.px("space-6");
    int top = (int) Math.round(anchor[1] - height / 2.0);
    var expected = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
    var graphics = expected.createGraphics();
    graphics.setRenderingHint(
        RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
    graphics.setColor(StudioTheme.color("surface-raised"));
    graphics.fillRect(0, 0, width, height);
    graphics.setFont(font);
    graphics.setColor(StudioTheme.color("text-primary"));
    graphics.drawString(text, 0, metrics.getAscent());
    graphics.dispose();
    assertArrayEquals(
        expected.getRGB(0, 0, width, height, null, 0, width),
        image.getRGB(left, top, width, height, null, 0, width),
        text);
  }

  /// The diagonal crosses the Side slice at z 50. In 3D the saved walk is a vector over the scene.
  /// Hide its layer to distinguish it from the selected design's own outline.
  private static void savedViews(RoadWindow window, Theme theme) throws Exception {
    var pane = window.view.view3dPane();
    window.choose("Side", "scene.mode-elevation");
    SwingUtilities.invokeAndWait(() -> {
      pane.sliceView().setSectionZ(50);
      pane.sliceView().fitBounds(new Box(45, 60, 49, 55, 70, 51));
    });
    assertTrue(ink(RoadWindow.picture(pane.sliceView()), "cad-role-2") > 0, "Side crossing");
    LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-side-" + theme.id());
    window.choose("3D", "scene.mode-3d");
    LayerChecks.save(window, Set.of("roadways/saved-plan"), "route-3d-" + theme.id());
    int shown = ink(RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(pane)), "cad-role-2");
    SwingUtilities.invokeAndWait(() -> pane.restoreHiddenOverlays(Set.of("roadways/saved-plan")));
    int hidden = ink(RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(pane)), "cad-role-2");
    assertTrue(shown > hidden, "3D measured walk");
  }

  private static void save(RoadWindow window, Theme theme, String side) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    var file = directory.resolve("route-review-" + side + "-" + theme.id() + ".png");
    ImageIO.write(window.picture(), "png", file.toFile());
  }
}
