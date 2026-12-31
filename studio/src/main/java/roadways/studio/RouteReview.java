package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.ToIntFunction;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;
import roadways.studio.RouteTrace.Station;

/// One route proposal. The old walk is captured when the search starts. Studio prepares the
/// proposed walk off the EDT, then chooses which side the viewport and profile should show.
final class RouteReview implements ProfileSource, Registration {
  private static final String GROUND = "cad-role-3";
  private static final String WATER = "cad-role-5";
  private static final String POINT = "cad-snap";

  private record Side(Viewport.Overlay overlay, List<Line> lines, List<Marker> markers) {}

  private final StudioContext context;
  private final String owner;
  private final List<RoutePlan.Point> points;
  private final @Nullable RoutePlan previous;
  private @Nullable Registration registration;
  private Runnable changed = () -> {};
  private @Nullable Side shown;
  private boolean closed;

  RouteReview(StudioContext context, RouteSelection route) {
    this.context = context;
    owner = route.name();
    points = route.points();
    previous = route.plan();
  }

  /// Studio invokes this during review preparation. No site reads, Swing access or registration
  /// changes are allowed here. The worker's summary remains the source of the figures.
  Jobs.Preview prepare(Jobs.ProposedData data, String summary) throws Exception {
    var plan = RoutePlan.fromFile(data.read(RoadDetail.MAX_FILE), owner);
    var trace = plan.trace();
    if (trace == null || !trace.points().equals(points)) {
      throw new IllegalArgumentException("The proposed walk does not match the required points.");
    }
    var proposed = side(trace, false);
    var prior = previous == null ? null : previous.trace();
    var before =
        prior == null
            ? new Side(new Viewport.Overlay(List.of()), List.of(), List.of())
            : side(prior, true);
    String text = summary;
    if (previous != null && previous.trace() == null) {
      text += " The earlier plan has no measured walk to draw.";
    }
    return new Jobs.Preview(
        before.overlay(),
        proposed.overlay(),
        text,
        side -> show(side == Jobs.PreviewSide.BEFORE ? before : proposed));
  }

  /// Every segment follows one measured station step. Mark the actual held points, including both
  /// endpoints. A previous side uses its own indices even if the builder edited through.
  private static Side side(RouteTrace trace, boolean before) {
    String label = before ? "Before" : "Proposed";
    // Studio draws the selected through shape in cad-selection, including the sharp chords.
    String color = before ? "cad-role-2" : "cad-role-4";
    var strokes = new ArrayList<Viewport.Primitive>();
    drawWalk(trace, color, strokes);
    var deck = new ArrayList<Point>();
    for (var station : trace.walk()) {
      deck.add(new Point(deck.size(), station.at().y()));
    }

    var markers = new ArrayList<Marker>();
    for (int index : trace.held()) {
      var at = trace.walk().get(index).at();
      String name = (before ? "Saved point " : "Point ") + (markers.size() + 1);
      strokes.add(new Viewport.Label(center(at), name, POINT, "ui-caption"));
      var cell = new Jobs.Cell(at.x(), at.y(), at.z());
      markers.add(
          new Marker(
              "point-" + index,
              index,
              at.y(),
              at.y(),
              name,
              MarkerState.NORMAL,
              Optional.of(new Jobs.Box(cell, cell))));
    }
    var legend =
        List.of(
            new Viewport.LegendEntry(label + " line", color),
            new Viewport.LegendEntry(before ? "Saved points" : "Required points", POINT));
    var overlay =
        new Viewport.Overlay(strokes, legend, label + " · " + (deck.size() - 1) + " blocks");
    var lines = new ArrayList<Line>();
    lines.add(new Line(label + " deck", deck, color));
    surface(lines, trace.walk(), "Original ground", GROUND, Station::ground);
    surface(lines, trace.walk(), "Water", WATER, Station::water);
    return new Side(overlay, List.copyOf(lines), List.copyOf(markers));
  }

  /// Draw the saved steps for the selected plan and its guarded comparison.
  static void drawWalk(RouteTrace trace, String color, List<Viewport.Primitive> strokes) {
    Workspace.@Nullable Point previous = null;
    for (var station : trace.walk()) {
      var center = center(station.at());
      if (previous != null) {
        strokes.add(new Viewport.Line(previous, center, color, "stroke-selection"));
      }
      previous = center;
    }
  }

  static Workspace.Point center(RoutePlan.Point at) {
    return new Workspace.Point(at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
  }

  /// Each measured ground or water cell spans one station. Plot its recorded block height and leave
  /// an actual gap wherever the survey recorded no bearing or water.
  private static void surface(
      List<Line> lines,
      List<Station> stations,
      String label,
      String color,
      ToIntFunction<Station> height) {
    var run = new ArrayList<Point>();
    for (int i = 0; i < stations.size(); i++) {
      int y = height.applyAsInt(stations.get(i));
      if (y == RouteTrace.NONE) {
        if (!run.isEmpty()) lines.add(new Line(label, run, color));
        run.clear();
        continue;
      }
      run.add(new Point(Math.max(0, i - 0.5), y));
      run.add(new Point(Math.min(stations.size() - 1, i + 0.5), y));
    }
    if (!run.isEmpty()) lines.add(new Line(label, run, color));
  }

  /// Register only when Studio actually shows the comparison. A rejected, discarded or accepted
  /// result has no live profile, even if a late callback still holds this source.
  private void show(Side side) {
    if (closed) return;
    shown = side;
    if (registration == null) registration = context.profile("route-section", this);
    changed.run();
    context.refreshActionAvailability();
  }

  boolean available() {
    return shown != null && !shown.lines().isEmpty();
  }

  @Override
  public List<Line> lines() {
    return shown == null ? List.of() : shown.lines();
  }

  @Override
  public List<Marker> markers() {
    return shown == null ? List.of() : shown.markers();
  }

  @Override
  public Registration listen(Runnable listener) {
    changed = listener;
    return () -> changed = () -> {};
  }

  @Override
  public void close() {
    closed = true;
    shown = null;
    if (registration != null) registration.close();
    registration = null;
    changed = () -> {};
  }
}
