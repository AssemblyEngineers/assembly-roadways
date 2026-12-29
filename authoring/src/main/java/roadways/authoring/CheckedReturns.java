package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.SteppedHeights;

/// Recover separate passes from the peer's written offsets. A band has already merged all visits to
/// a column, so it cannot show whether two arms visited it at different heights.
final class CheckedReturns {
  private final Path path;
  private final List<Position> walk;
  private final int[] stations;
  private final long[] heights;
  private final List<Integer> turns;
  private final List<Set<Position>> runs = new ArrayList<>();

  private CheckedReturns(
      Path path, List<Integer> turns, List<Position> walk, int[] stations, long[] heights) {
    this.path = path;
    this.turns = turns;
    this.walk = walk;
    this.stations = stations;
    this.heights = heights;
    for (int i = 0; i <= turns.size(); i++) {
      runs.add(new LinkedHashSet<>());
    }
  }

  /// The caller has checked the width times station budget and repeated centerline stations. A
  /// return off the centerline needs two turns and a reversal along at least one axis.
  static boolean agree(
      Path path,
      long width,
      List<Integer> turns,
      List<Position> walk,
      int[] stations,
      long[] heights) {
    if (width == 1 || turns.size() < 2 || monotone(path.corners())) {
      return true;
    }
    var passes = new CheckedReturns(path, turns, walk, stations, heights);
    for (long offset = -width / 2; offset <= width / 2; offset++) {
      passes.trace(offset);
    }
    return passes.agree();
  }

  /// A line that never reverses either coordinate has no second pass to check.
  private static boolean monotone(List<Position> corners) {
    var first = corners.getFirst();
    var last = corners.getLast();
    int dx = Long.compare(last.x(), first.x());
    int dz = Long.compare(last.z(), first.z());
    for (int i = 1; i < corners.size(); i++) {
      var a = corners.get(i - 1);
      var b = corners.get(i);
      int x = Long.compare(b.x(), a.x());
      int z = Long.compare(b.z(), a.z());
      if (x != 0 && x != dx || z != 0 && z != dz) {
        return false;
      }
    }
    return true;
  }

  /// Partition one actual offset in travel order. A turn cell starts the outgoing run. Keep both
  /// terminals even when the entire inside walk collapses to one cell.
  private void trace(long offset) {
    var cells = path.cells(offset);
    runs.getFirst().add(cells.getFirst().at());
    int start = 0;
    for (int run = 0; run < turns.size(); run++) {
      int corner = turns.get(run);
      int limit = sharedEnd(cells, offset, corner + 1, start);
      int cut = nearestTurn(cells, start, limit, walk.get(stations[corner]));
      for (int i = start; i < cut; i++) {
        runs.get(run).add(cells.get(i).at());
      }
      if (run > 0 && start == cut && betweenArms(cells.get(cut).at(), turns.get(run - 1), corner)) {
        runs.get(run - 1).add(cells.get(cut).at());
        runs.get(run + 1).add(cells.get(cut).at());
      }
      start = cut;
    }
    for (int i = start; i < cells.size(); i++) {
      runs.getLast().add(cells.get(i).at());
    }
  }

  /// Cap the search where the offset diverges from a walk ending at the next written corner. A
  /// prefix can be unwalkable on its own. In that case the full offset is still authoritative.
  private int sharedEnd(List<Path.Cell> cells, long offset, int next, int start) {
    if (next == path.corners().size() - 1) {
      return cells.size() - 1;
    }
    var radii = new ArrayList<>(path.radii().subList(0, next));
    radii.add(0L);
    try {
      var prefix = new Path(path.corners().subList(0, next + 1), radii, Path.Laying.WALKED);
      var partial = prefix.cells(offset);
      int limit = Math.min(cells.size(), partial.size());
      int end = start;
      while (end + 1 < limit && cells.get(end + 1).at().equals(partial.get(end + 1).at())) {
        end++;
      }
      return end;
    } catch (IllegalArgumentException folded) {
      return cells.size() - 1;
    }
  }

  /// Split at the first closest cell on this part of the offset, even if a later pass comes closer.
  private static int nearestTurn(List<Path.Cell> cells, int start, int end, Position target) {
    int nearest = start;
    long best = Long.MAX_VALUE;
    for (int i = start; i <= end; i++) {
      var at = cells.get(i).at();
      long dx = at.x() - target.x();
      long dz = at.z() - target.z();
      long distance = dx * dx + dz * dz;
      if (distance < best) {
        best = distance;
        nearest = i;
      }
    }
    return nearest;
  }

  /// A collapsed run can join opposing parallel arms on their common bisector. A single ordinary
  /// inside corner does not make the two arms cover the same column.
  private boolean betweenArms(Position at, int first, int second) {
    var corners = path.corners();
    var a = corners.get(first);
    var b = corners.get(second);
    var before = corners.get(first - 1);
    var after = corners.get(second + 1);
    long dx = a.x() - before.x();
    long dz = a.z() - before.z();
    long ex = after.x() - b.x();
    long ez = after.z() - b.z();
    return dx * ez == dz * ex
        && dx * ex + dz * ez < 0
        && dx * (2 * at.z() - a.z() - b.z()) == dz * (2 * at.x() - a.x() - b.x());
  }

  /// Index the first and last run at each column. Only visits with a non-neighbor need a height
  /// comparison. All such visits must agree because the first and last agree with each other.
  private boolean agree() {
    var spans = new HashMap<Position, Span>();
    for (int run = 0; run < runs.size(); run++) {
      for (var at : runs.get(run)) {
        var span = spans.get(at);
        if (span == null) {
          spans.put(at, new Span(run));
        } else {
          span.last = run;
        }
      }
    }
    int start = 0;
    for (int run = 0; run < runs.size(); run++) {
      int end = run == turns.size() ? walk.size() - 1 : stations[turns.get(run)];
      if (!agreeOnRun(spans, run, start, end)) {
        return false;
      }
      start = end;
    }
    return true;
  }

  /// The first and last runs visiting a column and the agreed height of their separate passes.
  private static final class Span {
    final int first;
    int last;
    @Nullable Long height;

    Span(int run) {
      first = run;
      last = run;
    }
  }

  /// Measure only shared columns, using each run's own stations and the earlier station on ties.
  private boolean agreeOnRun(Map<Position, Span> spans, int run, int start, int end) {
    var shared = new ArrayList<Position>();
    for (var at : runs.get(run)) {
      var span = Objects.requireNonNull(spans.get(at));
      if (run - span.first > 1 || span.last - run > 1) {
        shared.add(at);
      }
    }
    if (shared.isEmpty()) {
      return true;
    }
    int[] nearest = SteppedHeights.stationsOf(walk.subList(start, end + 1), shared);
    for (int i = 0; i < shared.size(); i++) {
      var span = Objects.requireNonNull(spans.get(shared.get(i)));
      long height = heights[start + nearest[i]];
      if (span.height != null && span.height != height) {
        return false;
      }
      span.height = height;
    }
    return true;
  }
}
