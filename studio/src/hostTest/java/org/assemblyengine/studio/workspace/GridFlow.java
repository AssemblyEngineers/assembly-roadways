package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.KeyEvent;
import java.nio.file.Files;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.serve.Point;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.view3d.ViewMode;
import org.assemblyengine.studio.workspace.run.JobReport;

/// Drive the installed module in a private off-screen workspace. Start with a Top view of the empty
/// site, as a builder can with a saved view. Only the host's own controls perform the work.
final class GridFlow {
  private final RoadWindow window;
  private final boolean keyboard;

  GridFlow(RoadWindow window, boolean keyboard) throws Exception {
    this.window = window;
    this.keyboard = keyboard;
    SwingUtilities.invokeAndWait(() -> {
      window.view.view3dPane().setMode(ViewMode.PLAN);
      RoadWindow.layout(window.view);
      window.view.view3dPane().sliceView().setLayerY(65);
    });
  }

  void ask() throws Exception {
    if (keyboard) window.choose("Street grid", action("street-grid"));
    else window.press("street-grid");
    window.await(
        () ->
            window.question != null
                && !window.question.dismissed()
                && Buttons.acts(window.question.primaryButton()),
        "the street grid question");
    SwingUtilities.invokeAndWait(() -> {
      window.question.setSize(window.question.getPreferredSize());
      RoadWindow.layout(window.question);
      RoadWindow.layout(window.question);
    });
  }

  /// The dialog's own key handler commits the focused field before it answers the question.
  void confirm() throws Exception {
    if (keyboard) {
      SwingUtilities.invokeAndWait(() -> {
        var field = find(window.question, JTextField.class, f -> true);
        assertEquals("Spacing along X", field.getAccessibleContext().getAccessibleName());
        assertTrue(
            window.question.answerField(
                new KeyEvent(field, KeyEvent.KEY_PRESSED, 1, 0, KeyEvent.VK_ENTER, '\n')));
      });
    } else {
      SwingUtilities.invokeAndWait(() -> {
        var button = window.question.primaryButton();
        assertEquals("Draw box", button.getText());
        RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
      });
    }
    window.await(
        () -> window.view.toolsForTest().session().hostDraft() != null,
        "the drawing of the survey box",
        30);
  }

  private void draw(int first, int span) throws Exception {
    if (keyboard) {
      window.choose("Enter drawing coordinates", "tools.draw");
      SwingUtilities.invokeAndWait(() -> {
        var input =
            find(
                window.view,
                JTextField.class,
                f ->
                    "Drawing point X, Y, Z in blocks"
                        .equals(f.getAccessibleContext().getAccessibleName()));
        input.setText(first + ", 50, " + first);
        // Swing's notify action looks up the focused text component. The off-screen view
        // has no focus owner, so invoke the field's own Enter notification as Studio does.
        assertEquals(
            JTextField.notifyAction, input.getInputMap().get(KeyStroke.getKeyStroke("ENTER")));
        input.postActionEvent();
      });
      window.await(
          () -> window.view.toolsForTest().session().drawing().size() == 1, "the first corner");
      measure(span);
      measure(span);
      measure(31);
    } else {
      clickCorner(first);
      clickCorner(first + span - 1);
      window.await(
          () -> window.view.toolsForTest().session().drawing().size() == 2, "both corners");
      window.click(window.button("drawingFinish"));
    }
    window.await(() -> preview() != null, "the survey command preview", 30);
    var size = span + " × " + (keyboard ? 31 : 13) + " × " + span + " blocks";
    assertTrue(
        edt(() ->
            find(
                    preview(),
                    JLabel.class,
                    c -> size.equals(c.getAccessibleContext().getAccessibleName()))
                != null),
        size);
    startPreview();
  }

  private void measure(int blocks) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var canvas = window.view.view3dPane().sliceView();
      for (char digit : Integer.toString(blocks).toCharArray())
        RoadWindow.key(canvas, "typed " + digit);
      RoadKeys.enter(canvas);
    });
  }

  private void clickCorner(int cell) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      RoadWindow.layout(window.view);
      RoadWindow.layout(window.view);
      var slice = window.view.view3dPane().sliceView();
      // Without elements, Top's fit returns to the origin. Use the same pan as a scroll
      // when the next corner is outside the visible canvas.
      var pixel = slice.placementPixel(cell, 65, cell);
      var bounds = slice.drawingBounds();
      if (!bounds.contains(pixel[0], pixel[1])) {
        slice.panBy(bounds.getCenterX() - pixel[0], bounds.getCenterY() - pixel[1]);
        pixel = slice.placementPixel(cell, 65, cell);
      }
      int x = (int) pixel[0];
      int y = (int) pixel[1];
      assertTrue(
          slice.drawingBounds().contains(x, y),
          "Corner " + cell + " at " + x + ", " + y + " must be in " + slice.drawingBounds());
      var point = SwingUtilities.convertPoint(slice, x, y, window.view);
      assertEquals(slice, SwingUtilities.getDeepestComponentAt(window.view, point.x, point.y));
      var hit = slice.placementCell(x, y);
      assertEquals(cell, hit.x());
      assertEquals(cell, hit.z());
      assertEquals(65, hit.y());
      RoadWindow.clickAt(slice, x, y);
    });
  }

  private SolvePreviewCard preview() {
    return find(window.view, SolvePreviewCard.class, card -> true);
  }

  private void startPreview() throws Exception {
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadKeys.enter(preview()));
    else window.click(window.button("solvePreviewStart"));
  }

  void review() throws Exception {
    confirm();
    draw(11, 113);
    window.await(
        () ->
            window.view.unavailableReason("proposal.accept") == null
                && find(
                        window.view,
                        AbstractButton.class,
                        b -> "solvePreviewProposed".equals(b.getName()) && b.isSelected())
                    != null,
        "the proposed streets in Review",
        60);
    var proposed = window.button("solvePreviewProposed");
    assertEquals("Proposed: this survey", edt(proposed::getText));
    assertTrue(Files.notExists(window.site.resolve("roads/streets.ae")));
  }

  void decide(boolean accept) throws Exception {
    if (keyboard) {
      if (accept) window.choose("Accept changes", "proposal.accept");
      else window.choose("Reject changes", "proposal.reject");
    } else {
      window.click(window.button(accept ? "reviewSolveAccept" : "reviewSolveReject"));
    }
    window.await(
        () ->
            !window.view.proposals().isOpen()
                && window.view.unavailableReason(action("street-grid")) == null,
        "the decision",
        60);
    assertTrue(edt(() -> window.view.view3dPane().proposedBoxesForTest() == null));
  }

  void compare(boolean proposed) throws Exception {
    String side = proposed ? "solvePreviewProposed" : "solvePreviewBefore";
    if (keyboard) window.choose("Switch between Before and Proposed", "proposal.togglePreview");
    else window.click(window.button(side));
    window.await(
        () ->
            find(
                    window.view,
                    AbstractButton.class,
                    button -> side.equals(button.getName()) && button.isSelected())
                != null,
        "the selected preview side");
  }

  void solve() throws Exception {
    if (keyboard) window.choose("Solve stale", action("solve-stale"));
    else window.press("solve-stale");
    window.await(() -> preview() != null, "the batch preview", 30);
    startPreview();
    window.await(
        () -> window.view.unavailableReason("proposal.accept") == null, "the batch review", 90);
    decide(true);
    for (var axis : List.of("x", "z")) {
      for (int number = 1; number <= 6; number++) {
        for (var member : List.of("detail", "formation", "solved")) {
          var file =
              window.site.resolve(
                  "roads/data/solved/township_" + axis + "_" + number + "." + member);
          assertTrue(Files.isRegularFile(file), file.toString());
        }
      }
    }
    var process =
        new ProcessBuilder(
                "python3",
                "-E",
                "-B",
                System.getProperty("roadways.gridScript"),
                "verify",
                window.site.toString())
            .redirectErrorStream(true)
            .start();
    assertEquals(
        0,
        process.waitFor(),
        new String(
            process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
  }

  Span stop(int first) throws Exception {
    ask();
    confirm();
    var previous = edt(() -> window.view.runLog().selected());
    draw(first, 8);

    window.await(
        () -> {
          var run = window.view.runLog().selected();
          return run != null && run != previous;
        },
        "the Street Grid survey report",
        60);
    var run = edt(() -> window.view.runLog().selected());
    assertNotNull(run);
    var stops = edt(run::stops);
    assertEquals(1, stops.size(), () -> run.title() + " " + run.lines());
    var stop = stops.getFirst();
    assertTrue(stop.reason().contains("spacing_z"), stop.reason());

    // Studio uses the displayed place name on both the survey notice and the Run pane.
    var reason = JobReport.placeName(stop);
    window.await(() -> stopButton(reason) != null, "Show for " + reason);
    var button = edt(() -> stopButton(reason));
    assertNotNull(button, "The survey stop disappeared before Show.");
    int bottom = keyboard ? 50 : 61;
    int top = keyboard ? 80 : 73;
    assertEquals(
        new Span(new Point(first, bottom, first), new Point(first + 7, top, first + 7)),
        stop.box());

    window.click(button);
    window.await(() -> window.view.view3dPane().surveyStopForTest() != null, "the stop in view");
    assertStopOutline(ViewMode.SCENE, stop.box());
    return stop.box();
  }

  private AbstractButton stopButton(String reason) {
    return find(
        window.view,
        AbstractButton.class,
        button ->
            "stopShow".equals(button.getName())
                && button.isEnabled()
                && reason.equals(button.getAccessibleContext().getAccessibleDescription()));
  }

  /// The outline encloses the last cell of the inclusive survey box in both views.
  void assertStopOutline(ViewMode mode, Span box) throws Exception {
    var pane = window.view.view3dPane();
    assertEquals(mode, edt(pane::mode));
    var overlay = edt(pane::surveyStopForTest);
    assertNotNull(overlay);
    assertEquals(1, overlay.primitives().size());
    var outline = assertInstanceOf(Viewport.Outline.class, overlay.primitives().getFirst());
    var min = box.min();
    var max = box.max();
    assertEquals(new Workspace.Point(min.x(), min.y(), min.z()), outline.minimum());
    assertEquals(new Workspace.Point(max.x() + 1, max.y() + 1, max.z() + 1), outline.maximum());
  }
}
