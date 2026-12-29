package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/// Measures the accepted walk when the Engine says it matches the written road. A step is not a
/// run. Use the corner heights and station numbers, before any rounding of the deck.
record RoadMeasurements(String curve, String grade) {
  private record Corner(long x, long y, long z) {
    boolean turns(Corner before, Corner after) {
      return (x - before.x) * (after.z - z) != (z - before.z) * (after.x - x);
    }
  }

  static Optional<RoadMeasurements> of(Map<String, Design.Value> fields, RoadDetail detail) {
    try {
      var corners = new ArrayList<Corner>();
      for (var point : Objects.requireNonNull(fields.get("line")).items()) {
        var axes = point.items();
        if (axes.size() != 3) return Optional.empty();
        corners.add(new Corner(axis(axes.get(0)), axis(axes.get(1)), axis(axes.get(2))));
      }
      var radii = fields.get("radius");
      var values = radii == null ? List.<Design.Value>of() : radii.items();
      if (corners.size() < 2 || (radii != null && values.size() != corners.size() - 2)) {
        return Optional.empty();
      }
      var indices = detail.cornerStations();
      if (indices.isEmpty() && corners.size() == 2 && detail.stations().size() >= 2) {
        indices = List.of(0, detail.stations().size() - 1);
      }
      if (indices.size() != corners.size()) return Optional.empty();
      return Optional.of(measure(corners, values, indices));
    } catch (IllegalArgumentException | NullPointerException | IndexOutOfBoundsException invalid) {
      return Optional.empty();
    }
  }

  private static long axis(Design.Value value) {
    long block = Long.parseLong(value.scalar());
    if (block < -33_554_432 || block > 33_554_432) throw new IllegalArgumentException();
    return block;
  }

  /// Use the solver's station assignment directly. The finished walk can approach the same corner
  /// more than once, so nearby stations cannot establish a run's length.
  private static RoadMeasurements measure(
      List<Corner> corners, List<Design.Value> radii, List<Integer> indices) {
    long tightest = Long.MAX_VALUE;
    long rise = 0;
    int run = 1;
    for (int index = 1; index < corners.size(); index++) {
      var corner = corners.get(index);
      var before = corners.get(index - 1);
      if (index < corners.size() - 1) {
        long radius = radii.isEmpty() ? 0 : Long.parseLong(radii.get(index - 1).scalar());
        boolean turn = corner.turns(before, corners.get(index + 1));
        if (turn) tightest = Math.min(tightest, radius);
      }
      long nextRise = Math.abs(corner.y - before.y);
      int nextRun = indices.get(index) - indices.get(index - 1);
      if (nextRun <= 0) throw new IllegalArgumentException();
      if (nextRise * run > rise * nextRun) {
        rise = nextRise;
        run = nextRun;
      }
    }
    return new RoadMeasurements(
        tightest == Long.MAX_VALUE ? "none" : tightest + " blocks", rise + "/" + run);
  }
}
