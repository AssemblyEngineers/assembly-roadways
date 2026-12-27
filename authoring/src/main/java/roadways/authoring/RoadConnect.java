package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadSurface.Mark;

/// Bridge only short gaps where a solid stripe moves between adjacent offsets.
final class RoadConnect {
  private final Map<Position, Column> columns;
  private final Map<Position, Mark> painted;
  private final Set<Position> reserved;

  private RoadConnect(
      Map<Position, Column> columns, Map<Position, Mark> painted, Set<Position> reserved) {
    this.columns = columns;
    this.painted = painted;
    this.reserved = reserved;
  }

  /// Use the actual stripe samples in travel order. Never treat a connector as a new anchor.
  static void join(
      Map<Position, Column> columns,
      Map<Position, RoadPaint.Sample> samples,
      Map<Position, Mark> painted,
      Set<Position> reserved) {
    var lines = new LinkedHashMap<Mark, List<Position>>();
    painted.forEach((at, mark) -> {
      if (mark.off() == 0) {
        lines.computeIfAbsent(mark, _ -> new ArrayList<>()).add(at);
      }
    });

    var connect = new RoadConnect(columns, painted, reserved);
    var travel =
        Comparator.comparingInt((Position at) -> columns.get(at).station())
            .thenComparingInt(at -> samples.get(at).distance())
            .thenComparing(Comparator.naturalOrder());
    lines.forEach((mark, line) -> {
      line.sort(travel);
      for (int i = 1; i < line.size(); i++) {
        connect.gap(mark, line.get(i - 1), line.get(i));
      }
    });
  }

  private static long span(Position a, Position b) {
    return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
  }

  /// Limit the search to two intermediate cells. A longer jump is a separate stretch.
  private void gap(Mark mark, Position from, Position to) {
    long length = span(from, to);
    long first = columns.get(from).offset();
    long last = columns.get(to).offset();
    if (length < 2 || length > 3 || Math.abs(first - last) != 1) {
      return;
    }

    var intermediate = new ArrayList<Position>();
    if (route(mark, from, to, first, last, intermediate)) {
      for (var at : intermediate) {
        painted.put(at, mark);
      }
    }
  }

  /// Advance one step inside the rectangle, preferring the exact fraction. Backtrack only if the
  /// best first step cannot reach the other end at the minimum length.
  private boolean route(
      Mark mark, Position from, Position to, long first, long last, List<Position> path) {
    long remaining = span(from, to);
    if (remaining == 1) {
      return true;
    }

    var choices = new ArrayList<Position>();
    for (int x = 0; x <= 1; x++) {
      for (int z = 0; z <= 1; z++) {
        var at =
            new Position(
                from.x() + x * Long.compare(to.x(), from.x()),
                0,
                from.z() + z * Long.compare(to.z(), from.z()));
        if (span(at, to) == remaining - 1 && free(mark, at, first, last)) {
          choices.add(at);
        }
      }
    }
    choices.sort(
        Comparator.comparing((Position at) -> !reserved.contains(at))
            .thenComparingInt(at -> columns.get(at).station())
            .thenComparing(Comparator.naturalOrder()));
    for (var candidate : choices) {
      path.add(candidate);
      if (route(mark, candidate, to, first, last, path)) {
        return true;
      }
      path.removeLast();
    }
    return false;
  }

  /// Do not borrow a different line's column, even during one of its gaps.
  private boolean free(Mark mark, Position at, long first, long last) {
    var column = columns.get(at);
    return column != null
        && column.strip().name().equals(mark.strip())
        && (column.offset() == first || column.offset() == last)
        && !painted.containsKey(at)
        && (!reserved.contains(at) || mark.offset(column.strip()) == column.offset());
  }
}
