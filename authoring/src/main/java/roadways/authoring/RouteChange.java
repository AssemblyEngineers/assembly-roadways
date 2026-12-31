package roadways.authoring;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadPlan;

/// Compare the fit between retained anchors, including spans with a moved or added waypoint.
final class RouteChange {
  private RouteChange() {}

  static String describe(List<Position> points, RoadPlan.Line previous, RoadPlan.Line current) {
    var before = previous.corners();
    var after = current.corners();
    var oldRadii = previous.radii();
    var newRadii = current.radii();
    int firstChanged = -1;
    int lastChanged = -1;
    int anchor = -1;
    int start = -1;
    int from = -1;
    for (int i = 0; i < points.size(); i++) {
      int end = before.indexOf(points.get(i));
      if (end <= start) {
        continue;
      }
      int to = after.indexOf(points.get(i));
      if (anchor >= 0
          && (!before.subList(start, end + 1).equals(after.subList(from, to + 1))
              || !oldRadii.subList(start, end - 1).equals(newRadii.subList(from, to - 1)))) {
        if (firstChanged < 0) {
          firstChanged = anchor;
        }
        lastChanged = i;
      }
      anchor = i;
      start = end;
      from = to;
    }
    if (firstChanged < 0) {
      return "";
    }
    return (lastChanged == firstChanged + 1
            ? " The leg between points "
            : " The stretch between points ")
        + (firstChanged + 1)
        + " and "
        + (lastChanged + 1)
        + " changed because the search fits and prices the whole line together.";
  }
}
