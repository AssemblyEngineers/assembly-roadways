package roadways.authoring;

import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.Position;

/// An index of unit squares for nearest-arm and exterior-band distances. Only the nearest one or
/// two squares in a row can win. Stop once a row's vertical distance alone exceeds the current
/// answer, retaining equal candidates for the station tie.
final class JunctionCornerField {
  private final NavigableMap<Long, NavigableMap<Long, Integer>> rows = new TreeMap<>();
  private final Runnable poll;

  JunctionCornerField() {
    this(() -> {});
  }

  JunctionCornerField(Runnable poll) {
    this.poll = poll;
  }

  void add(Position at, int station) {
    rows.computeIfAbsent(at.z(), _ -> new TreeMap<>()).put(at.x(), station);
  }

  record Nearest(long distance, int station) {
    Nearest consider(Position at, long z, Map.Entry<Long, Integer> square) {
      if (square == null) {
        return this;
      }
      long dx = gap(at.x(), square.getKey());
      long dz = gap(at.z(), z);
      long d = dx * dx + dz * dz;
      if (d < distance || d == distance && square.getValue() < station) {
        return new Nearest(d, square.getValue());
      }
      return this;
    }
  }

  /// Distance in half blocks to the nearest point on a closed unit interval.
  static long gap(long a, long b) {
    return Math.max(0, 2 * Math.abs(a - b) - 1);
  }

  Nearest nearest(Position at) {
    var north = rows.floorEntry(at.z());
    var south = rows.higherEntry(at.z());
    var nearest = new Nearest(Long.MAX_VALUE, Integer.MAX_VALUE);
    while (north != null || south != null) {
      poll.run();
      boolean above =
          south == null || north != null && at.z() - north.getKey() <= south.getKey() - at.z();
      var row = above ? north : south;
      long dz = gap(at.z(), row.getKey());
      if (dz * dz > nearest.distance()) {
        break;
      }
      var cells = row.getValue();
      nearest = nearest.consider(at, row.getKey(), cells.floorEntry(at.x()));
      nearest = nearest.consider(at, row.getKey(), cells.higherEntry(at.x()));
      if (above) {
        north = rows.lowerEntry(row.getKey());
      } else {
        south = rows.higherEntry(row.getKey());
      }
    }
    return nearest;
  }
}
