package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionStyle.Mark;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Paint transverse patterns on the resolved station bands, after rounding and before steps. Only
/// the original band carries a walked offset for a mark.
final class JunctionMarks {
  /// A failed band can be retried away from this station. Keep it distinct from other fit failures
  /// so a trial never launches a second search.
  static final class Unreadable extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient RoadDeck road;
    final transient Mark mark;
    final transient Position at;

    Unreadable(RoadDeck road, Mark mark, Position at) {
      this.road = road;
      this.mark = mark;
      this.at = at;
    }

    String reason() {
      return "Mark "
          + mark.name().text()
          + " on road "
          + road.name().text()
          + " cannot form whole, parallel bars at "
          + RoadDeck.Refusal.coordinates(at)
          + ".";
    }
  }

  private final Set<Boundary> boundaries = new LinkedHashSet<>();
  private final JunctionStyle style;
  private final JunctionOutlineMeeting meeting;
  private final JunctionLimit limit;
  private final boolean recommending;
  private final Map<RoadDeck, Map<Integer, List<Column>>> bands = new HashMap<>();

  JunctionMarks(
      JunctionStyle style,
      JunctionOutlineMeeting meeting,
      JunctionLimit limit,
      boolean recommending) {
    this.style = style;
    this.meeting = meeting;
    this.limit = limit;
    this.recommending = recommending;
  }

  /// On one road a shared mark counts once from the written left, even for left-hand traffic.
  boolean paint(List<Arm> arms, Map<Position, Column> surface) {
    if (style.marks().isEmpty()) {
      return true;
    }
    for (var column : surface.values()) {
      limit.poll();
      if (column.original().isPresent()) {
        bands
            .computeIfAbsent(column.road(), _ -> new HashMap<>())
            .computeIfAbsent(column.station(), _ -> new ArrayList<>())
            .add(column);
      }
    }
    for (var mark : style.marks()) {
      limit.poll();
      if (!mark.entering() && meeting.approaches().size() == 1) {
        var approach = meeting.approaches().getFirst();
        int first = JunctionExtensions.start(approach.anchor(), mark);
        apply(surface, approach.road().deck(), mark, first, 1, false);
        if (!access(surface, approach.road().deck(), mark, first, 1)) {
          throw JunctionOutline.stop(
              limit.name(),
              approach.road().deck().stations().get(first),
              "Mark "
                  + mark.name().text()
                  + " cannot reach both walks. Change its depth or position.");
        }
      } else {
        for (var arm : arms) {
          if (!mark.entering() || drive(arm.road())) {
            boolean fromRight = (arm.direction() < 0) == (style.driveOn() == 0);
            apply(surface, arm.road(), mark, arm.station(mark.back()), arm.direction(), fromRight);
            if (!access(surface, arm.road(), mark, arm.station(mark.back()), arm.direction())) {
              return false;
            }
          }
        }
      }
    }
    for (var boundary : boundaries) {
      step(surface, boundary);
    }
    return true;
  }

  /// A diagonal station may have a curb but no walk on one side. Follow actual opened faces over
  /// the whole band, counting every walk that the road supplies on those stations.
  private boolean access(
      Map<Position, Column> surface, RoadDeck road, Mark mark, int first, int direction) {
    if (mark.entering() || !drive(road)) {
      return true;
    }
    var walks = new LinkedHashSet<Name>();
    var open = new LinkedHashMap<Position, Column>();
    var queue = new ArrayDeque<Position>();
    for (int i = 0; i < mark.deep(); i++) {
      int station = first + i * direction;
      for (var strip : road.stripsAt(station)) {
        limit.poll();
        if (strip.use() == Use.WALK && strip.width() > 0) {
          walks.add(strip.name());
        }
      }
      for (var source : band(road, station)) {
        limit.poll();
        var column = Objects.requireNonNull(surface.get(source.at()));
        if (column.strip().use() == Use.DRIVE) {
          queue.add(column.at());
        } else if (column.opened()) {
          open.put(column.at(), column);
        }
      }
    }
    while (!walks.isEmpty() && !queue.isEmpty()) {
      limit.poll();
      for (var side : JunctionOutline.sides(queue.removeFirst())) {
        var column = open.remove(side);
        if (column != null) {
          walks.remove(column.strip().name());
          queue.add(side);
        }
      }
    }
    return walks.isEmpty();
  }

  /// A raised crossing contributes a step only if the inside of its band still rises after the last
  /// mark. A later flat crossing can replace the entire earlier band.
  private record Boundary(RoadDeck road, Use travel, int inside, int outside) {}

  static boolean drive(RoadDeck road) {
    return road.strips().stream().anyMatch(strip -> strip.use() == Use.DRIVE);
  }

  /// A raised band needs a low step on each side, including the core edge at setback one.
  private void apply(
      Map<Position, Column> surface,
      RoadDeck road,
      Mark mark,
      int first,
      int direction,
      boolean fromRight) {
    Use travel = drive(road) ? Use.DRIVE : Use.WALK;
    boolean selected = false;
    var shape = new JunctionMarkShape(mark, limit);
    for (int i = 0; i < mark.deep(); i++) {
      limit.poll();
      int station = first + i * direction;
      if (mark.needsStep()) {
        boundaries.add(new Boundary(road, travel, station, station - direction));
        boundaries.add(new Boundary(road, travel, station, station + direction));
      }
      var section = new Section(road.stripsAt(station), travel, fromRight);
      shape.include(section);
      for (var source : band(road, station)) {
        limit.poll();
        var column = Objects.requireNonNull(surface.get(source.at()));
        long index = section.selected(column.strip(), column.offset(), mark);
        selected |= index >= 0;
        if (index >= 0 && mark.paints(index)) {
          shape.add(column.at(), index);
        }
        var result = section.paint(column, mark, index);
        surface.put(result.at(), result);
      }
    }
    if (travel == Use.DRIVE && !selected) {
      var at = road.stations().get(first);
      if (recommending) {
        throw new JunctionRingLayout.NoFit(
            "Mark "
                + mark.name().text()
                + " has no selected lanes on road "
                + road.name().text()
                + " at "
                + RoadDeck.Refusal.coordinates(at)
                + ".");
      }
      throw JunctionOutline.stop(
          limit.name(),
          at,
          "Mark "
              + mark.name().text()
              + " has no selected lanes on road "
              + road.name().text()
              + " at ("
              + at.x()
              + ", "
              + at.y()
              + ", "
              + at.z()
              + "). Change the setback (back) to reach the lanes.");
    }
    if (!shape.readable()) {
      var failure = new Unreadable(road, mark, road.stations().get(first));
      if (recommending) {
        throw new JunctionRingLayout.NoFit(failure.reason());
      }
      throw failure;
    }
  }

  private List<Column> band(RoadDeck road, int station) {
    return bands.getOrDefault(road, Map.of()).getOrDefault(station, List.of());
  }

  private void step(Map<Position, Column> surface, Boundary boundary) {
    var road = boundary.road();
    var travel = boundary.travel();
    boolean raised = false;
    for (var source : band(road, boundary.inside())) {
      limit.poll();
      if (source.strip().use() == travel
          && SurfaceHeight.needsStep(
              new Rational(0, 1), Objects.requireNonNull(surface.get(source.at())).height())) {
        raised = true;
        break;
      }
    }
    if (!raised) {
      return;
    }
    for (var source : band(road, boundary.outside())) {
      limit.poll();
      var column = Objects.requireNonNull(surface.get(source.at()));
      if (column.strip().use() == travel && column.rise() == 0) {
        var at = column.at();
        surface.put(at, column.withStep(new Position(at.x(), at.y() + 1, at.z())));
      }
    }
  }

  /// Count just travel offsets. A median does not move the stripe phase or the dividing line.
  record Section(List<Strip> strips, Use travel, boolean fromRight, long width) {
    Section(List<Strip> strips, Use travel, boolean fromRight) {
      this(
          strips,
          travel,
          fromRight,
          strips.stream().filter(strip -> strip.use() == travel).mapToLong(Strip::width).sum());
    }

    /// Count selected offsets before the pattern or later marks can hide their paint.
    long selectedWidth(Mark mark) {
      return mark.entering() && width > 1 ? width / 2 : width;
    }

    long selected(Strip strip, long offset, Mark mark) {
      if (strip.use() != travel) {
        return -1;
      }
      long index = index(offset);
      return index >= selectedWidth(mark) ? -1 : index;
    }

    Column paint(Column column, Mark mark, long index) {
      if (column.strip().use() != travel) {
        return travel == Use.DRIVE && !mark.entering() && insideCrossing(column.offset())
            ? column.marked(mark.actual(), Optional.empty())
            : column;
      }
      if (index < 0) {
        return column;
      }
      var paint = mark.paints(index) ? Optional.of(mark.paint()) : column.paint();
      if (mark.entering()) {
        return column.marked(column.height(), paint);
      }
      return column.marked(mark.actual(), paint);
    }

    /// Stop opening the exterior at the last walk on each side. A verge beyond it keeps its rise.
    private boolean insideCrossing(long offset) {
      long first = Long.MAX_VALUE;
      long last = Long.MIN_VALUE;
      for (var strip : strips) {
        if (strip.use() != Use.EDGE) {
          first = Math.min(first, strip.offset());
          last = Math.max(last, strip.offset() + strip.width() - 1);
        }
      }
      return offset >= first && offset <= last;
    }

    private long index(long offset) {
      long before = 0;
      for (var strip : strips) {
        if (strip.use() == travel) {
          if (offset < strip.offset() + strip.width()) {
            long index = before + offset - strip.offset();
            return fromRight ? width - index - 1 : index;
          }
          before += strip.width();
        }
      }
      throw new IllegalArgumentException("Missing travel offset " + offset + ".");
    }
  }
}
