package roadways.studio;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;
import roadways.studio.RoutePlan.Point;

/// The written constraints and the last accepted main line. A stale plan can still show which new
/// points coincide with exact corners, but only a current plan can carry a current report.
record RouteSelection(
    String name,
    String file,
    String text,
    Design.@Nullable Value reference,
    RoadTypes.@Nullable Source type,
    String source,
    @Nullable SolveState state,
    @Nullable RoutePlan plan,
    @Nullable String fingerprint,
    @Nullable String preference,
    List<Point> points,
    int exclusions,
    List<String> roads)
    implements TypeTarget {
  @Override
  public String kind() {
    return "route";
  }

  /// Read the written constraints and the solution together off the EDT.
  static RouteSelection read(
      SiteFiles files,
      String file,
      String text,
      Design.Block block,
      RoadTypes types,
      @Nullable SolveState state)
      throws Exception {
    var name = block.name();
    @Nullable RoutePlan plan = null;
    @Nullable String fingerprint = null;
    if (state == SolveState.CURRENT || state == SolveState.STALE) {
      try {
        var bytes = files.readBytes("data/solved/" + name + ".solved", RoadDetail.MAX_FILE);
        plan = RoutePlan.fromFile(bytes, name);
        fingerprint = RoadSelection.fingerprint(bytes);
        if (plan.revision() == 1) state = SolveState.STALE;
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception unreadable) {
        state = SolveState.INVALID;
      }
    }

    try {
      var fields = block.fields();
      var reference = fields.get("type");
      var type = types.source(Design.scalar(fields, "type", ""));
      var points = points(fields.get("through"));
      var preference = preference(fields);
      var roads =
          List.of(Design.scalar(fields, "start_road", ""), Design.scalar(fields, "end_road", ""));
      int exclusions = fields.containsKey("avoid") ? fields.get("avoid").items().size() : 0;
      if (state == SolveState.CURRENT && plan != null && !matches(plan, fields, points))
        state = SolveState.STALE;
      return new RouteSelection(
          name,
          file,
          text,
          reference,
          type,
          block.source(),
          state,
          plan,
          fingerprint,
          preference,
          points,
          exclusions,
          roads);
    } catch (IllegalArgumentException | IndexOutOfBoundsException malformed) {
      if (state == SolveState.CURRENT) state = SolveState.STALE;
      return new RouteSelection(
          name,
          file,
          text,
          null,
          null,
          block.source(),
          state,
          plan,
          fingerprint,
          null,
          List.of(),
          0,
          List.of());
    }
  }

  private static String preference(Map<String, Design.Value> fields) {
    return switch (Design.scalar(fields, "choice", "")) {
      case "" -> "No preference set";
      case "follow_ground" -> "Follow the ground";
      case "favor_shorter" -> "Favor a shorter road";
      default -> throw new IllegalArgumentException();
    };
  }

  private static List<Point> points(Design.@Nullable Value through) {
    if (through == null) throw new IllegalArgumentException();
    var items = through.items();
    if (items.size() < 2 || items.size() > 64) throw new IllegalArgumentException();
    return items.stream().map(RouteSelection::point).toList();
  }

  private static Point point(Design.Value value) {
    var axes = value.items();
    if (axes.size() != 3) throw new IllegalArgumentException();
    return new Point(
        Integer.parseInt(axes.get(0).scalar()),
        Integer.parseInt(axes.get(1).scalar()),
        Integer.parseInt(axes.get(2).scalar()));
  }

  /// A fresh selection can arrive before Studio has checked an edit in the effective buffer.
  private static boolean matches(
      RoutePlan plan, Map<String, Design.Value> fields, List<Point> points) {
    var corners = plan.corners();
    if (!plan.type().equals(Design.scalar(fields, "type", ""))
        || plan.width() != Integer.parseInt(Design.scalar(fields, "width", ""))
        || !corners.getFirst().equals(points.getFirst())
        || !corners.getLast().equals(points.getLast())) return false;
    var trace = plan.trace();
    if (trace != null && !trace.points().equals(points)) return false;
    int next = 1;
    for (int i = 1; i < corners.size() - 1 && next < points.size() - 1; i++) {
      if (plan.radii().get(i - 1) == 0 && corners.get(i).equals(points.get(next))) next++;
    }
    return next == points.size() - 1;
  }

  /// A rounded control corner alone does not hold a route at that position.
  int pointAt(int corner) {
    var plan = Objects.requireNonNull(this.plan);
    if (corner > 0 && corner < plan.corners().size() - 1 && plan.radii().get(corner - 1) != 0)
      return 0;
    return points.indexOf(plan.corners().get(corner)) + 1;
  }
}
