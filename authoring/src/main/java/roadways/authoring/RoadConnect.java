package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadSurface.Mark;

/// Bridge short gaps between solid samples, including a single repaired outer notch.
final class RoadConnect {
  private final Map<Position, Column> columns;
  private final Map<Position, Mark> painted;
  private final Map<Position, Mark> connectors = new LinkedHashMap<>();
  private final Set<Position> reserved;
  private final Map<Position, Mark> repairs;

  private RoadConnect(
      Map<Position, Column> columns,
      Map<Position, Mark> painted,
      Set<Position> reserved,
      Map<Position, Mark> repairs) {
    this.columns = columns;
    this.painted = painted;
    this.reserved = reserved;
    this.repairs = repairs;
  }

  /// Route every line against the original samples. A connector can serve several lines.
  static void join(
      Map<Position, Column> columns,
      Map<Position, RoadPaint.Sample> samples,
      Map<Mark, List<Position>> lines,
      Map<Position, Mark> painted,
      Set<Position> reserved,
      Map<Position, Mark> repairs) {
    var connect = new RoadConnect(columns, painted, reserved, repairs);
    var travel =
        Comparator.comparingInt((Position at) -> Objects.requireNonNull(columns.get(at)).station())
            .thenComparingInt(at -> Objects.requireNonNull(samples.get(at)).distance())
            .thenComparing(Comparator.naturalOrder());
    var outer = new HashSet<>(repairs.values());
    lines.forEach((mark, line) -> {
      line.sort(travel);
      var anchors = outer.contains(mark) ? new HashSet<>(line) : Set.<Position>of();
      for (int i = 1; i < line.size(); i++) {
        connect.gap(mark, line.get(i - 1), line.get(i), anchors);
      }
    });
    painted.putAll(connect.connectors);
  }

  private static long span(Position a, Position b) {
    return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
  }

  /// Limit the search to two intermediate cells. A longer jump is a separate stretch.
  private void gap(Mark mark, Position from, Position to, Set<Position> anchors) {
    long length = span(from, to);
    long first = Objects.requireNonNull(columns.get(from)).offset();
    long last = Objects.requireNonNull(columns.get(to)).offset();
    if (length < 2 || length > 3 || Math.abs(first - last) > 1) {
      return;
    }

    var intermediate = new ArrayList<Position>();
    if (first != last && route(mark, from, to, first, last, intermediate)) {
      for (var at : intermediate) {
        connectors.merge(at, mark, (a, b) -> a.index() > b.index() ? a : b);
      }
    } else if (length == 2 && !anchors.isEmpty()) {
      repair(mark, from, to, anchors);
    }
  }

  /// Require the exact midpoint of a two-step gap. Another adjacent sample would turn the repair
  /// into a spur or thicken a bend.
  private void repair(Mark mark, Position from, Position to, Set<Position> anchors) {
    long dx = to.x() - from.x();
    long dz = to.z() - from.z();
    if (dx % 2 != 0 || dz % 2 != 0) {
      return;
    }
    var at = new Position(from.x() + dx / 2, 0, from.z() + dz / 2);
    if (!mark.equals(repairs.get(at))) {
      return;
    }
    for (int x = -1; x <= 1; x++) {
      for (int z = -1; z <= 1; z++) {
        var neighbor = new Position(at.x() + x, 0, at.z() + z);
        if (anchors.contains(neighbor) && !neighbor.equals(from) && !neighbor.equals(to)) {
          return;
        }
      }
    }
    connectors.put(at, mark);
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
            .thenComparingInt(at -> Objects.requireNonNull(columns.get(at)).station())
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
