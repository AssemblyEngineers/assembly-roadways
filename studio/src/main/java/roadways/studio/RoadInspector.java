package roadways.studio;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Path2D;
import java.util.List;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;

/// A compact cross section, the effective limits, measurements and the reasons for each stretch.
@SuppressWarnings("serial")
final class RoadInspector extends JPanel {
  private static final int PAGE = 6;
  private final StudioContext context;
  private final Tokens tokens;
  private final RoadSolves solves;
  private RoadSelection road;
  private TypeEditor editor;
  private int page;
  private String notice;

  RoadInspector(StudioContext context, RoadSolves solves) {
    this.context = context;
    this.tokens = context.tokens();
    this.solves = solves;
    setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
    setOpaque(false);
    setVisible(false);
  }

  void showRoad(RoadSelection selected) {
    if (road == null || selected == null || !road.name().equals(selected.name())) {
      page = 0;
      notice = null;
    }
    if (editor != null
        && (selected == null
            || !selected.text().equals(road.text())
            || selected.type() == null
            || !selected.type().text().equals(road.type().text()))) {
      editor = null;
    }
    road = selected;
    refresh();
  }

  void openType() {
    if (editor == null) editor = new TypeEditor(context, road, this::closeType);
    refresh();
    editor.focus();
  }

  private void closeType() {
    editor = null;
    refresh();
  }

  void notice(String text) {
    notice = text;
    refresh();
  }

  void refresh() {
    removeAll();
    setVisible(road != null);
    if (road != null) {
      surface();
      if (editor != null) addRow(editor);
      outcome();
      if (notice != null) line(notice, "warning-text");
    }
    revalidate();
    repaint();
  }

  private void surface() {
    String name = Design.scalar(road.fields(), "type", "Choose a road type");
    String width = Design.scalar(road.fields(), "width", "?");
    line(name + " · " + width + " blocks wide", "text-primary");
    road.section()
        .ifPresentOrElse(
            this::picture, () -> line("Check the road type and strip widths.", "warning-text"));
    if (road.type() != null) {
      line(
          "Minimum radius "
              + road.limit("min_radius", "0")
              + " blocks · Maximum grade "
              + road.limit("max_grade", "1/6"),
          "text-secondary");
    }
  }

  private void picture(CrossSection section) {
    var diagram = new Diagram(section.picture(), tokens);
    String label =
        String.join(
            " · ",
            section.strips().stream().map(strip -> strip.use() + " " + strip.width()).toList());
    diagram.getAccessibleContext().setAccessibleName("Left to right, " + label);
    addRow(diagram);
    line(label, "text-secondary");
  }

  private void outcome() {
    var stops = solves.stops(road.name());
    for (var stop : stops) {
      line(stop.reason(), "warning-text");
      button("Show stop", () -> frame(stop.box()));
    }
    String failure = solves.failure(road.name());
    if (failure != null) line(failure, "warning-text");
    if (road.state() == SolveState.INVALID) {
      line(
          "The saved road is damaged. Restore its matching solution and ground record.",
          "warning-text");
    } else if (road.saved() != null) {
      saved(road.saved());
    } else if (stops.isEmpty()) {
      line(solves.standing(road).label(), "text-secondary");
    }
  }

  private void saved(RoadSelection.Saved saved) {
    if (road.state() == SolveState.STALE) {
      line("Last solve, before your changes", "warning-text");
    }
    if (saved.stretches().isEmpty()) {
      line("The last solve removed this road.", "text-secondary");
      return;
    }
    String summary = solves.summary(road);
    if (summary != null) {
      line(summary, "text-primary");
    } else {
      line("Length " + saved.length() + " blocks", "text-primary");
      saved
          .measurements()
          .ifPresent(measured ->
              line(
                  "Tightest curve " + measured.curve() + " · Steepest climb " + measured.grade(),
                  "text-primary"));
    }
    stretches(saved.stretches());
  }

  /// Keep large reports navigable without constructing thousands of Swing components.
  private void stretches(List<RoadSelection.Stretch> stretches) {
    page = Math.min(page, (stretches.size() - 1) / PAGE);
    int start = page * PAGE;
    int end = Math.min(start + PAGE, stretches.size());
    for (var stretch : stretches.subList(start, end)) {
      line(stretch.description(), "text-secondary");
    }
    if (start > 0) button("Previous stretches", () -> changePage(-1));
    if (end < stretches.size()) button("Next stretches", () -> changePage(1));
  }

  private void changePage(int delta) {
    page += delta;
    refresh();
  }

  /// Frame the solver's reported box, including a single cell, in the Studio camera.
  private void frame(Jobs.Box box) {
    var low = box.min();
    var high = box.max();
    var target =
        new Workspace.Point(
            (low.x() + high.x() + 1) / 2.0,
            (low.y() + high.y() + 1) / 2.0,
            (low.z() + high.z() + 1) / 2.0);
    double size =
        Math.max(8, Math.max(high.x() - low.x(), Math.max(high.y() - low.y(), high.z() - low.z())));
    var eye = new Workspace.Point(target.x() + size, target.y() + size, target.z() + size);
    context.camera().requestMove(new Workspace.CameraPlace(eye, target));
  }

  private void button(String title, Runnable action) {
    var button = new JButton(title);
    button.setFont(tokens.type("ui-body"));
    button.addActionListener(_ -> action.run());
    addRow(button);
  }

  private void line(String text, String color) {
    var area = new JTextArea(text);
    area.setFont(tokens.type("ui-body"));
    area.setForeground(tokens.color(color));
    area.setOpaque(false);
    area.setEditable(false);
    area.setFocusable(false);
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    area.setSize(
        Math.max(1, getWidth() > 0 ? getWidth() : tokens.size("dock-properties-min-width")),
        Short.MAX_VALUE);
    addRow(area);
  }

  private void addRow(JComponent row) {
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    add(row);
  }

  /// A theme-aware rendering of the same artwork Studio uses in the type picker.
  private static final class Diagram extends JPanel {
    private final Picture picture;
    private final Tokens tokens;

    Diagram(Picture picture, Tokens tokens) {
      this.picture = picture;
      this.tokens = tokens;
      setOpaque(false);
      int height = tokens.size("control-height") * 2;
      setPreferredSize(new Dimension(tokens.size("dock-properties-min-width"), height));
      setMaximumSize(new Dimension(Integer.MAX_VALUE, height));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      var canvas = (Graphics2D) graphics.create();
      try {
        for (var stroke : picture.strokes()) {
          var path = new Path2D.Double();
          for (var point : stroke.points()) {
            double x = point.x() * getWidth() / picture.width();
            double y = getHeight() - point.y() * getHeight() / picture.height();
            if (path.getCurrentPoint() == null) path.moveTo(x, y);
            else path.lineTo(x, y);
          }
          canvas.setColor(tokens.color(stroke.colorToken()));
          if (stroke.filled()) canvas.fill(path);
          else canvas.draw(path);
        }
      } finally {
        canvas.dispose();
      }
    }
  }
}
