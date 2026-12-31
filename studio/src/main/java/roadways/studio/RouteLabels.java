package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// Studio centers the chip on its anchor and paints editable grips over it. Keep the leader at the
/// surveyed point and put the text inside the route's extent when there is room.
final class RouteLabels {
  static final String POINT = "cad-snap";
  private final List<Workspace.Point> points;
  private final List<Workspace.Point> anchors = new ArrayList<>();
  private final double middleX;
  private final double middleZ;

  /// A stale plan follows the saved points, but the handles still follow the edited design.
  RouteLabels(RouteTrace trace, List<RoutePlan.Point> through) {
    var held = trace.points().stream().map(RouteReview::center).toList();
    var xs = held.stream().mapToDouble(Workspace.Point::x).summaryStatistics();
    var zs = held.stream().mapToDouble(Workspace.Point::z).summaryStatistics();
    middleX = (xs.getMin() + xs.getMax()) / 2;
    middleZ = (zs.getMin() + zs.getMax()) / 2;
    points = new ArrayList<>(held);
    for (var point : through) points.add(RouteReview.center(point));
  }

  void add(List<Viewport.Primitive> parts, RoutePlan.Point point, String name) {
    var at = RouteReview.center(point);
    var anchor = anchor(at);
    anchors.add(anchor);
    parts.add(new Viewport.Line(at, anchor, POINT, "stroke-hairline"));
    parts.add(new Viewport.Label(anchor, name, POINT, "ui-caption"));
  }

  /// At four pixels per block a saved chip needs about 26 blocks across and six high. Try the
  /// inward corner first, then the other sides. For close points, stack another row.
  private Workspace.Point anchor(Workspace.Point at) {
    double dx = at.x() <= middleX ? 12 : -12;
    double dz = at.z() <= middleZ ? 5 : -5;
    for (int row = 0; row < points.size(); row++) {
      // Try farther inward before crossing to the outside of the route.
      for (double z : new double[] {dz, -dz}) {
        for (double x : new double[] {dx, 2 * dx, 3 * dx, -dx}) {
          var candidate = new Workspace.Point(at.x() + x, at.y(), at.z() + z);
          if (clear(candidate)) return candidate;
        }
      }
      dz += Math.copySign(7, dz);
    }
    return new Workspace.Point(at.x() + dx, at.y(), at.z() + dz);
  }

  private boolean clear(Workspace.Point at) {
    for (var point : points) {
      if (Math.abs(at.x() - point.x()) < 15 && Math.abs(at.z() - point.z()) < 5) return false;
    }
    for (var anchor : anchors) {
      if (Math.abs(at.x() - anchor.x()) < 27 && Math.abs(at.z() - anchor.z()) < 7) return false;
    }
    return true;
  }
}
