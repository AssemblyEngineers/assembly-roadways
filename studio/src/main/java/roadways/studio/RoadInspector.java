package roadways.studio;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.geom.Path2D;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.View;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// A compact cross section, the effective limits, measurements and the reasons for each stretch.
@SuppressWarnings("serial")
final class RoadInspector extends JPanel {
  private static final int PAGE = 6;
  private final StudioContext context;
  private final Tokens tokens;
  private final RoadSolves solves;
  private final Consumer<RoadSelection> detach;
  private @Nullable RoadSelection road;
  private @Nullable JunctionSelection junction;
  private @Nullable InterchangeSelection interchange;
  private @Nullable RoadTypes types;
  private @Nullable TypeEditor editor;
  private int page;
  private @Nullable String notice;
  private @Nullable String finished;

  RoadInspector(StudioContext context, RoadSolves solves, Consumer<RoadSelection> detach) {
    this.detach = detach;
    this.context = context;
    this.tokens = context.tokens();
    this.solves = solves;
    setLayout(null);
    setOpaque(false);
    setVisible(false);
  }

  void showRoad(@Nullable RoadSelection selected, RoadTypes types) {
    junction = null;
    interchange = null;
    if (road == null || selected == null || !road.name().equals(selected.name())) {
      page = 0;
      notice = null;
    }
    if (editor != null && !editor.rebase(selected, types)) editor = null;
    road = selected;
    refresh();
  }

  void showJunction(JunctionSelection selected, RoadTypes types) {
    if (junction == null || !junction.name().equals(selected.name())) page = 0;
    this.types = types;
    junction = selected;
    interchange = null;
    road = null;
    editor = null;
    refresh();
  }

  void showInterchange(InterchangeSelection selected) {
    interchange = selected;
    road = null;
    junction = null;
    editor = null;
    refresh();
  }

  void loadingTypes() {
    if (editor != null) editor.updateTypes(null);
  }

  boolean availableForEditing() {
    return mounted(this, GraphicsEnvironment.isHeadless());
  }

  /// A closed desktop dock can retain an entirely visible subtree outside any showing window. The
  /// off-screen host has no window, so use the visibility of its mounted ancestors there.
  static boolean mounted(Component section, boolean offscreen) {
    if (!offscreen && !section.isShowing()) return false;
    if (section.getParent() == null) return false;
    for (Component part = section; part != null; part = part.getParent()) {
      if (!part.isVisible()) return false;
    }
    return true;
  }

  void openType(RoadTypes types) {
    if (editor == null)
      editor = new TypeEditor(context, Objects.requireNonNull(road), types, this::closeType);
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

  void finished(@Nullable String text) {
    finished = text;
    refresh();
  }

  void refresh() {
    removeAll();
    setVisible(road != null || junction != null || interchange != null || finished != null);
    if (finished != null) line(finished, "text-primary");
    if (junction != null) showMeeting(junction, Objects.requireNonNull(types));
    if (interchange != null) showTurns(interchange);
    if (road != null) {
      surface(road);
      if (road.detach() != null) {
        line("Ramp · " + road.detach().owner() + " · " + road.detach().turn(), "text-primary");
        line(RampDetach.CONSEQUENCE, "text-secondary");
        var selected = road;
        button("Detach ramp", () -> detach.accept(selected));
      }
      if (editor != null) {
        editor.refreshTheme();
        addRow(editor);
      }
      outcome(road);
      if (notice != null) line(notice, "warning-text");
    }
    revalidate();
    repaint();
  }

  private void showTurns(InterchangeSelection selected) {
    reports(selected.name());
    if (selected.state() == SolveState.INVALID) {
      line(
          "The saved interchange is damaged or unreadable. Solve again or restore the plan.",
          "warning-text");
    } else if (selected.state() == SolveState.STALE) {
      line("Previous plan · Solve again to update it", "warning-text");
    } else if (selected.plan() == null) {
      line("Solve to fit the turns and propose ramps.", "text-secondary");
    }
    if (selected.plan() != null) {
      line(
          "If a ramp moves, run Solve stale again. Its new line can change meetings on nearby roads.",
          "text-secondary");
    }
    for (var turn : selected.turns()) {
      line(turn.name() + (turn.active() ? "" : " · Former turn"), "text-primary");
      if (turn.ramps().isEmpty()) {
        String status =
            selected.firstReference() || selected.plan() != null
                ? "No ramp proposed yet"
                : "Ramp history unavailable";
        line(status, "text-secondary");
      }
      for (var ramp : turn.ramps()) {
        line(ramp.name() + " · " + ramp.status(), "text-secondary");
        if (ramp.grade() != null) line("Saved ramp climb " + ramp.grade(), "text-secondary");
      }
      var fitted = turn.line();
      if (fitted != null) line(fitted.curve() + " · " + fitted.rise(), "text-secondary");
    }
  }

  private void showMeeting(JunctionSelection junction, RoadTypes types) {
    line("Junction · " + junction.type(), "text-primary");
    types.picture(junction.type()).ifPresent(art -> addRow(new Diagram(art, tokens)));
    var at = junction.at();
    if (at == null) line("Check the meeting point. Set at to [X, Y, Z].", "warning-text");
    else line("Meeting point " + at.x() + ", " + at.y() + ", " + at.z(), "text-secondary");
    if (junction.removed()) {
      line(RoadEdits.instructions(junction), "warning-text");
    } else if (at != null || !junction.arms().isEmpty()) {
      line(junction.preview() ? "Arms · Design preview" : "Arms", "text-primary");
      var arms = junction.arms();
      if (arms.isEmpty()) line("Check the meeting point and roads.", "warning-text");
      else showArms(arms);
    }
    for (var finding : context.findings().current(junction.name())) {
      if (!finding.pendingSolve()) line(finding.message(), "warning-text");
    }
    boolean reported = reports(junction.name());
    if (junction.state() == SolveState.INVALID) {
      line("The saved junction is damaged or unreadable. Solve again.", "warning-text");
    } else if (!reported) {
      var standing = solves.standing(junction);
      String status =
          standing == SolveStanding.STOPPED
              ? "Solve stopped. Run Solve again to see the reason."
              : standing.label();
      line(status, "text-secondary");
    }
  }

  /// Keep the section short for meetings with many arms.
  private void showArms(List<String> arms) {
    page = Math.min(page, (arms.size() - 1) / PAGE);
    int first = page * PAGE;
    int last = Math.min(arms.size(), first + PAGE);
    for (String arm : arms.subList(first, last)) line(arm, "text-secondary");
    if (first > 0) button("Previous arms", () -> changePage(-1));
    if (last < arms.size()) button("Next arms", () -> changePage(1));
  }

  private void surface(RoadSelection road) {
    var surface = road.surface();
    line(surface.name() + " · " + surface.width() + " blocks wide", "text-primary");
    surface.section().ifPresent(this::picture);
    if (surface.warning() != null) line(surface.warning(), "warning-text");
    if (surface.limits() != null) line(surface.limits(), "text-secondary");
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

  private boolean reports(String name) {
    var stops = solves.stops(name);
    for (var stop : stops) {
      line(stop.reason(), "warning-text");
      button("Show stop", () -> frame(stop.box()));
    }
    String failure = solves.failure(name);
    if (failure != null) line(failure, "warning-text");
    return !stops.isEmpty() || failure != null;
  }

  private void outcome(RoadSelection road) {
    boolean reported = reports(road.name());
    if (road.state() == SolveState.INVALID) {
      line(
          "The saved road is damaged or unreadable. Solve again or restore its matching solution and ground record.",
          "warning-text");
    } else if (road.saved() != null) {
      saved(road, road.saved());
    } else if (!reported) {
      line(solves.standing(road).label(), "text-secondary");
    }
  }

  private void saved(RoadSelection road, RoadSelection.Saved saved) {
    if (road.state() == SolveState.STALE) {
      line("Last solve, before your changes", "warning-text");
    }
    if (saved.stretches().isEmpty()) {
      line("The last solve removed this road.", "text-secondary");
      return;
    }
    // A batch solve can replace a road while another road is selected. Take every fact
    // from the same accepted detail, regardless of which command produced it.
    String summary = solves.summary(road);
    if (summary != null) {
      line(summary, "text-primary");
      stretches(saved.stretches());
      return;
    }
    line("Length " + saved.length() + " blocks", "text-primary");
    if (road.state() == SolveState.CURRENT && saved.measurements().isEmpty()) {
      line("Solve again to see the tightest curve and steepest climb.", "text-secondary");
    }
    saved
        .measurements()
        .ifPresent(measured ->
            line(
                "Tightest curve " + measured.curve() + " · Steepest climb " + measured.grade(),
                "text-primary"));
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
    addRow(area);
  }

  private void addRow(JComponent row) {
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    add(row);
  }

  /// The Inspector measures this section before it lays out the scrolling form. Wrap every sentence
  /// at the available width and keep the diagram and editor at their natural heights.
  @Override
  public Dimension getPreferredSize() {
    int width = availableWidth();
    return new Dimension(width, heightAt(width, false));
  }

  @Override
  public Dimension getMinimumSize() {
    return new Dimension(0, getPreferredSize().height);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private int availableWidth() {
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
    if (viewport != null && viewport.getWidth() > 0) {
      int width = viewport.getWidth();
      for (var parent = getParent(); parent != viewport; parent = parent.getParent()) {
        var insets = parent.getInsets();
        width -= insets.left + insets.right;
      }
      return Math.max(1, width);
    }
    return getWidth() > 0 ? getWidth() : tokens.size("dock-properties-min-width");
  }

  @Override
  public void doLayout() {
    heightAt(Math.max(1, getWidth()), true);
  }

  private int heightAt(int width, boolean layout) {
    int y = 0;
    for (var row : getComponents()) {
      if (y > 0) y += tokens.size("space-4");
      int height = row.getPreferredSize().height;
      if (row instanceof JTextArea area) {
        var root = area.getUI().getRootView(area);
        var insets = area.getInsets();
        root.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
        height = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom;
      }
      if (layout) row.setBounds(0, y, width, height);
      y += height;
    }
    return y;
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
      int width =
          picture.width() == picture.height() ? Math.min(getWidth(), getHeight()) : getWidth();
      var canvas = graphics.create((getWidth() - width) / 2, 0, width, getHeight());
      try {
        draw(canvas, picture, tokens, width, getHeight());
      } finally {
        canvas.dispose();
      }
    }
  }

  /// Draw the artwork supplied to Studio at the size of the current Inspector or type tile.
  static void draw(Graphics graphics, Picture picture, Tokens tokens, int width, int height) {
    var canvas = (Graphics2D) graphics.create();
    try {
      for (var stroke : picture.strokes()) {
        var path = new Path2D.Double();
        for (var point : stroke.points()) {
          double x = point.x() * width / picture.width();
          double y = height - point.y() * height / picture.height();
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
