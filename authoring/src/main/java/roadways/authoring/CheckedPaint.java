package roadways.authoring;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;

/// Reconstruct longitudinal paint from the written sections and the public path, independently of
/// the surface writer. A column can accept a marking only at a sampled point on its offset.
final class CheckedPaint {
  private static final long SCALE = 1_000_000_000_000L;
  private static final long ROOT =
      BigInteger.valueOf(SCALE).pow(2).shiftLeft(1).sqrt().longValueExact();

  private final Map<Position, List<CheckedStrips.Mark>> candidates = new HashMap<>();
  private final Map<Long, Set<Position>> offsets = new LinkedHashMap<>();

  /// Remember all candidate roles, including the earlier ones a later dash may expose.
  void offer(Path.BandCell cell, CheckedStrips.Section section) {
    var marks = section.marks().get(cell.across());
    if (marks != null) {
      candidates.put(cell.at(), marks);
      offsets.computeIfAbsent(cell.across(), _ -> new HashSet<>());
    }
  }

  /// The original band gives the phase. Only columns retained after closing notches can carry it.
  void apply(Path path, List<Path.BandCell> full, Map<Position, RoadLanes.Strip> kept) {
    if (offsets.isEmpty()) {
      return;
    }
    for (var cell : full) {
      var cells = offsets.get(cell.across());
      if (cells != null) {
        cells.add(cell.at());
      }
    }
    for (var entry : offsets.entrySet()) {
      long offset = entry.getKey();
      var corners = offset == 0 ? corners(path) : Set.<Position>of();
      var trace = new Trace(entry.getValue(), corners, kept);
      path.visit(offset, trace::visit);
      trace.finish();
    }
  }

  /// A collinear grade point is still part of the same straight stripe.
  private static Set<Position> corners(Path path) {
    var result = new HashSet<Position>();
    for (int i = 1; i < path.corners().size() - 1; i++) {
      Position before = path.corners().get(i - 1);
      Position at = path.corners().get(i);
      Position after = path.corners().get(i + 1);
      long dx = at.x() - before.x();
      long dz = at.z() - before.z();
      if (path.radii().get(i) == 0 && dx * (after.z() - at.z()) != dz * (after.x() - at.x())) {
        result.add(at);
      }
    }
    return result;
  }

  /// Delay each elbow by one cell. The next arrival either completes the diagonal or leaves the
  /// pending cell on the stripe. Count the two kinds of steps separately until sampling paint.
  private final class Trace {
    private final Set<Position> band;
    private final Set<Position> corners;
    private final Map<Position, RoadLanes.Strip> kept;
    private final Set<Position> visited = new HashSet<>();
    private Position previous;
    private Position pending;
    private int faces;
    private int diagonals;

    Trace(Set<Position> band, Set<Position> corners, Map<Position, RoadLanes.Strip> kept) {
      this.band = band;
      this.corners = corners;
      this.kept = kept;
    }

    boolean visit(Path.Cell cell) {
      Position at = cell.at();
      if (previous == null) {
        if (band.contains(at)) {
          sample(at);
        }
      } else if (pending == null) {
        pending = at;
      } else if (band.contains(at)
          && !corners.contains(pending)
          && previous.x() != at.x()
          && previous.z() != at.z()) {
        diagonals++;
        sample(at);
        pending = null;
      } else {
        faces++;
        sample(pending);
        pending = at;
      }
      return true;
    }

    void finish() {
      if (pending != null) {
        faces++;
        sample(pending);
      }
    }

    private void sample(Position at) {
      previous = at;
      var marks = candidates.get(at);
      var strip = kept.get(at);
      if (marks == null || strip == null || !visited.add(at)) {
        return;
      }
      int phase = faces + (int) (diagonals * ROOT / SCALE);
      for (var mark : marks) {
        if (mark.active(phase)) {
          kept.put(at, strip.marked(mark.paint()));
        }
      }
    }
  }
}
