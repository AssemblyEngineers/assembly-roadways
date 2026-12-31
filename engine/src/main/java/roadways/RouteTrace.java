package roadways;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// Check the route-only AERP 2 walk. Keep the held positions for comparison with the current
/// design. Terrain samples are review evidence and never guide lowering.
final class RouteTrace {
  private RouteTrace() {}

  static List<Position> read(RoadWire wire, RoadPlan.Line line) throws LoweringRefusal {
    int count = wire.count(20, 8192);
    if (count < 2) throw wire.invalid("route station count");
    var walk = new ArrayList<Position>();
    @Nullable Position prior = null;
    for (int i = 0; i < count; i++) {
      var at = wire.position();
      checkHeight(wire);
      int water = checkHeight(wire);
      if (water != -2147483648 && at.y() < water + 2L) {
        throw wire.invalid("route water height");
      }
      if (prior != null
          && (StrictMath.abs(at.x() - prior.x()) + StrictMath.abs(at.z() - prior.z()) != 1
              || StrictMath.abs(at.y() - prior.y()) > 1)) {
        throw wire.invalid("route station step");
      }
      walk.add(at);
      prior = at;
    }
    var corners = line.corners();
    if (!walk.get(0).equals(corners.get(0))
        || !walk.get(count - 1).equals(corners.get(corners.size() - 1))) {
      throw wire.invalid("route endpoints");
    }
    return held(wire, walk, corners, line.radii());
  }

  private static int checkHeight(RoadWire wire) throws LoweringRefusal {
    int height = wire.word();
    if (height != -2147483648 && (height < Solved.MIN_HEIGHT || height > Solved.MAX_HEIGHT)) {
      throw wire.invalid("route ground height");
    }
    return height;
  }

  /// Every held station is an exact corner. A rounded corner is only a control position.
  private static List<Position> held(
      RoadWire wire, List<Position> walk, List<Position> corners, List<Long> radii)
      throws LoweringRefusal {
    int count = wire.count(4, 64);
    if (count < 2) throw wire.invalid("route point count");
    var points = new ArrayList<Position>();
    int prior = -1;
    int corner = 0;
    int last = walk.size() - 1;
    for (int i = 0; i < count; i++) {
      int index = wire.word();
      if (index <= prior
          || index > last
          || i == 0 && index != 0
          || i == count - 1 && index != last) {
        throw wire.invalid("route point station");
      }
      Position at = walk.get(index);
      while (corner < corners.size() && !corners.get(corner).equals(at)) corner++;
      if (corner >= corners.size()
          || corner > 0 && corner < corners.size() - 1 && radii.get(corner - 1) != 0L) {
        throw wire.invalid("route point corner");
      }
      points.add(at);
      prior = index;
      corner++;
    }
    return points;
  }
}
