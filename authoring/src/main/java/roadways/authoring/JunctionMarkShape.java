package roadways.authoring;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionMarks.Section;
import roadways.authoring.JunctionStyle.Mark;

/// Read the paint actually won by one mark. A walked station can supply several cells at the same
/// offset, or none. Count a bar by its painted footprint, not by the number of stations.
final class JunctionMarkShape {
  private final Mark mark;
  private final JunctionLimit limit;
  private final Set<Position> paint = new LinkedHashSet<>();
  private final TreeMap<Long, Bar> bars = new TreeMap<>();

  private static final class Bar {
    private final Set<Position> cells = new LinkedHashSet<>();
    private long width;
  }

  JunctionMarkShape(Mark mark, JunctionLimit limit) {
    this.mark = mark;
    this.limit = limit;
  }

  /// Split at every nontravel strip. The phase still counts travel offsets across all spans.
  void include(Section section) {
    var strips = section.fromRight() ? section.strips().reversed() : section.strips();
    long first = 0;
    long end = 0;
    for (var strip : strips) {
      limit.poll();
      if (strip.use() == section.travel()) {
        end = Math.min(section.selectedWidth(mark), end + strip.width());
      } else if (strip.width() > 0) {
        span(first, end);
        first = end;
      }
    }
    span(first, end);
  }

  /// A repeat can straddle a median. Its two pieces belong to different travel spans.
  private void span(long first, long end) {
    if (first == end) {
      return;
    }
    long period = mark.on() + mark.off();
    long start = mark.off() == 0 ? first : first - first % period;
    while (start < end) {
      limit.poll();
      long left = Math.max(start, first);
      long right = mark.off() == 0 ? end : Math.min(end, start + mark.on());
      if (left < right) {
        var bar = bars.computeIfAbsent(left, _ -> new Bar());
        bar.width = Math.max(bar.width, right - left);
      }
      start = mark.off() == 0 ? end : start + period;
    }
  }

  void add(Position at, long index) {
    paint.add(at);
    Objects.requireNonNull(bars.floorEntry(index)).getValue().cells.add(at);
  }

  /// Count the final partial bar as well as each full repeat.
  boolean readable() {
    if (bars.isEmpty()) {
      return false;
    }
    for (var bar : bars.values()) {
      limit.poll();
      if (bar.cells.isEmpty() || !whole(bar.cells)) {
        return false;
      }
    }
    return mark.off() == 0 || parallel(true) || parallel(false);
  }

  /// A diagonal line can advance by a corner. A painted face across a designed gap merges bars.
  private boolean whole(Set<Position> bar) {
    var remaining = new LinkedHashSet<>(bar);
    var queue = new ArrayDeque<Position>();
    queue.add(bar.iterator().next());
    while (!queue.isEmpty()) {
      limit.poll();
      var at = queue.removeFirst();
      remaining.remove(at);
      for (int x = -1; x <= 1; x++) {
        for (int z = -1; z <= 1; z++) {
          var beside = JunctionOutline.move(at, x, z);
          if (remaining.remove(beside)) {
            queue.add(beside);
          } else if (Math.abs(x) + Math.abs(z) == 1
              && paint.contains(beside)
              && !bar.contains(beside)) {
            return false;
          }
        }
      }
    }
    return remaining.isEmpty();
  }

  /// Project each bar along one common axis. Each row must contain the full painted width. The
  /// displacement between ends of parallel bars can differ by one cell when rounded.
  private boolean parallel(boolean alongX) {
    long lower = Long.MIN_VALUE;
    long upper = Long.MAX_VALUE;
    long rise = Long.MIN_VALUE;
    long fall = Long.MAX_VALUE;
    for (var bar : bars.values()) {
      limit.poll();
      var rows = new TreeMap<Long, Long>();
      var ends = new TreeMap<Long, Long>();
      for (var at : bar.cells) {
        limit.poll();
        long along = alongX ? at.x() : at.z();
        long across = alongX ? at.z() : at.x();
        rows.merge(along, across, Math::min);
        ends.merge(along, across, Math::max);
      }
      if (rows.size() != mark.deep() || bar.cells.size() != rows.size() * bar.width) {
        return false;
      }
      for (var row : rows.entrySet()) {
        limit.poll();
        if (Objects.requireNonNull(ends.get(row.getKey())) - row.getValue() + 1 != bar.width) {
          return false;
        }
      }
      lower = Math.max(lower, rows.firstKey());
      upper = Math.min(upper, rows.lastKey());
      long shift = rows.lastEntry().getValue() - rows.firstEntry().getValue();
      rise = Math.max(rise, shift);
      fall = Math.min(fall, shift);
    }
    return upper >= lower && rise - fall <= 1;
  }
}
