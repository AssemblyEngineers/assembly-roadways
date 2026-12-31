package roadways.authoring;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadPlan;

/// Explain a changed leg with the same anchors. The old plan is evidence for the review only.
final class RouteChange {
  private RouteChange() {}

  static String describe(List<Position> points, RoadPlan.Line previous, RoadPlan.Line current) {
    var before = previous.corners();
    var after = current.corners();
    var oldRadii = previous.radii();
    var newRadii = current.radii();
    for (int i = 1; i < points.size(); i++) {
      int start = before.indexOf(points.get(i - 1));
      int end = before.indexOf(points.get(i));
      if (start < 0 || end <= start) {
        continue;
      }
      int from = after.indexOf(points.get(i - 1));
      int to = after.indexOf(points.get(i));
      if (!before.subList(start, end + 1).equals(after.subList(from, to + 1))
          || !oldRadii.subList(start, end - 1).equals(newRadii.subList(from, to - 1))) {
        return " The leg between points "
            + i
            + " and "
            + (i + 1)
            + " changed because the search fits and prices the whole line together.";
      }
    }
    return "";
  }
}
