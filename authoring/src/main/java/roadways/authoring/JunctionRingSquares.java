package roadways.authoring;

import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.space.Position;

/// Check a rounded exterior against closed unit squares. Only the closest x in each row can
/// contribute, and a row too far away in z cannot improve the result.
final class JunctionRingSquares {
  private final NavigableMap<Long, NavigableSet<Long>> rows = new TreeMap<>();
  private final JunctionLimit limit;

  JunctionRingSquares(Set<Position> cells, JunctionLimit limit) {
    this.limit = limit;
    for (var at : cells) {
      limit.poll();
      rows.computeIfAbsent(at.z(), _ -> new TreeSet<>()).add(at.x());
    }
  }

  /// Return one above the bound if no square is close enough. The bound comes from the declared
  /// walk width and the checked footprint, never from the size of the assembly.
  long distance(Position at, long bound) {
    long best = bound + 1;
    long radius = 1 + (long) Math.sqrt(bound) / 2;
    for (long dz = 0; dz <= radius && gap(dz) < best; dz++) {
      limit.poll();
      best = Math.min(best, row(at.x(), at.z() + dz, dz));
      if (dz != 0) {
        best = Math.min(best, row(at.x(), at.z() - dz, dz));
      }
    }
    return best;
  }

  private long row(long x, long z, long dz) {
    var row = rows.get(z);
    if (row == null) {
      return Long.MAX_VALUE;
    }
    var left = row.floor(x);
    var right = row.ceiling(x);
    long dx = left == null ? right - x : x - left;
    if (right != null) {
      dx = Math.min(dx, right - x);
    }
    return gap(dx) + gap(dz);
  }

  private static long gap(long displacement) {
    long halfBlocks = Math.max(0, 2 * displacement - 1);
    return halfBlocks * halfBlocks;
  }
}
