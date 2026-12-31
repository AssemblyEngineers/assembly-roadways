package roadways.studio;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import roadways.studio.RoutePlan.Point;

/// The accepted or proposed AERP 2 walk. Each horizontal station advances one block along the road.
/// A missing height is a gap in the original observations.
record RouteTrace(List<Station> walk, List<Integer> held) {
  static final int NONE = Integer.MIN_VALUE;

  record Station(Point at, int ground, int water) {}

  static RouteTrace read(ByteBuffer data, List<Point> corners, List<Integer> radii) {
    int count = data.getInt();
    require(count >= 2 && count <= 8192 && count <= data.remaining() / 20);
    var walk = new ArrayList<Station>(count);
    for (int i = 0; i < count; i++) {
      var at = RoutePlan.position(data);
      int ground = height(data);
      int water = height(data);
      require(water == NONE || at.y() >= water + 2);
      if (!walk.isEmpty()) {
        var prior = walk.getLast().at();
        require(Math.abs(at.x() - prior.x()) + Math.abs(at.z() - prior.z()) == 1);
        require(Math.abs(at.y() - prior.y()) <= 1);
      }
      walk.add(new Station(at, ground, water));
    }
    require(walk.getFirst().at().equals(corners.getFirst()));
    require(walk.getLast().at().equals(corners.getLast()));
    return new RouteTrace(List.copyOf(walk), held(data, walk, corners, radii));
  }

  private static int height(ByteBuffer data) {
    int height = data.getInt();
    require(height == NONE || height >= -2048 && height <= 2047);
    return height;
  }

  /// A rounded control corner cannot establish a held point. In a stale plan use the old indices,
  /// rather than attributing new design points to an earlier search.
  private static List<Integer> held(
      ByteBuffer data, List<Station> walk, List<Point> corners, List<Integer> radii) {
    int count = data.getInt();
    require(count >= 2 && count <= 64);
    var held = new ArrayList<Integer>(count);
    int previous = -1;
    int corner = 0;
    for (int i = 0; i < count; i++) {
      int index = data.getInt();
      require(index > previous && index < walk.size());
      var at = walk.get(index).at();
      while (corner < corners.size() && !corners.get(corner).equals(at)) corner++;
      require(corner < corners.size());
      require(corner == 0 || corner == corners.size() - 1 || radii.get(corner - 1) == 0);
      held.add(index);
      previous = index;
      corner++;
    }
    require(held.getFirst() == 0 && held.getLast() == walk.size() - 1);
    return List.copyOf(held);
  }

  List<Point> points() {
    return held.stream().map(index -> walk.get(index).at()).toList();
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("The route trace is damaged.");
  }
}
