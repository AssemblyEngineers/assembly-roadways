package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import roadways.studio.RoadDetail.Station;

/// Measures the accepted walk when the Engine says it matches the written road. A step is not a
/// run. Use the corner heights and station numbers, before any rounding of the deck.
record RoadMeasurements(String curve, String grade) {
  private record Corner(long x, long y, long z) {
    long distance(Station station) {
      long dx = station.x() - x;
      long dz = station.z() - z;
      return dx * dx + dz * dz;
    }

    boolean turns(Corner before, Corner after) {
      return (x - before.x) * (after.z - z) != (z - before.z) * (after.x - x);
    }
  }

  static Optional<RoadMeasurements> of(Map<String, Design.Value> fields, RoadDetail detail) {
    try {
      var corners = new ArrayList<Corner>();
      for (var point : fields.get("line").items()) {
        var axes = point.items();
        if (axes.size() != 3) return Optional.empty();
        corners.add(new Corner(axis(axes.get(0)), axis(axes.get(1)), axis(axes.get(2))));
      }
      var radii = fields.get("radius");
      var values = radii == null ? List.<Design.Value>of() : radii.items();
      if (corners.size() < 2 || (radii != null && values.size() != corners.size() - 2)) {
        return Optional.empty();
      }
      return Optional.of(measure(corners, values, detail.stations()));
    } catch (IllegalArgumentException | NullPointerException | IndexOutOfBoundsException invalid) {
      return Optional.empty();
    }
  }

  private static long axis(Design.Value value) {
    long block = Long.parseLong(value.scalar());
    if (block < -33_554_432 || block > 33_554_432) throw new IllegalArgumentException();
    return block;
  }

  /// A sharp corner must be on the walk. A rounded corner uses the nearest station on its approach.
  /// Stop at the first departure from the corner and take the earlier tie.
  private static RoadMeasurements measure(
      List<Corner> corners, List<Design.Value> radii, List<Station> stations) {
    if (corners.getFirst().distance(stations.getFirst()) != 0
        || corners.getLast().distance(stations.getLast()) != 0)
      throw new IllegalArgumentException();
    int previous = 0;
    long tightest = Long.MAX_VALUE;
    long rise = 0;
    int run = 1;
    for (int index = 1; index < corners.size(); index++) {
      var corner = corners.get(index);
      var before = corners.get(index - 1);
      int at = stations.size() - 1;
      if (index < corners.size() - 1) {
        long radius = radii.isEmpty() ? 0 : Long.parseLong(radii.get(index - 1).scalar());
        boolean turn = corner.turns(before, corners.get(index + 1));
        if (turn) tightest = Math.min(tightest, radius);
        at = locate(stations, previous, corner, turn && radius > 0);
      }
      long nextRise = Math.abs(corner.y - before.y);
      int nextRun = at - previous;
      if (nextRun <= 0) throw new IllegalArgumentException();
      if (nextRise * run > rise * nextRun) {
        rise = nextRise;
        run = nextRun;
      }
      previous = at;
    }
    return new RoadMeasurements(
        tightest == Long.MAX_VALUE ? "none" : tightest + " blocks", rise + "/" + run);
  }

  /// Use only observations on the saved walk. A nonmonotone approach can be ambiguous, so the
  /// solver's own summary takes precedence whenever the module has it.
  private static int locate(List<Station> stations, int previous, Corner corner, boolean rounded) {
    long nearest = Long.MAX_VALUE;
    int at = previous;
    for (int index = previous + 1; index < stations.size(); index++) {
      long distance = corner.distance(stations.get(index));
      if (distance == 0) return index;
      if (rounded && distance > nearest) break;
      if (distance < nearest) {
        at = index;
        nearest = distance;
      }
    }
    if (!rounded || at == previous || at == stations.size() - 1)
      throw new IllegalArgumentException();
    return at;
  }
}
