package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutlineFit.Interval;

/// Check the actual travel surface, including walks on a walk-only arm. A median may split
/// carriageways, but no travel component may be stranded and every pair of arms must connect.
final class JunctionOutlineConnection {
  private final Name junction;
  private final JunctionLimit limit;
  private final JunctionOutlineMeeting meeting;
  private final Map<RoadDeck, Interval> intervals;
  private final JunctionOutline outline;
  private final Map<Position, Set<Arm>> mouths = new HashMap<>();
  private final Set<Position> travel = new LinkedHashSet<>();

  JunctionOutlineConnection(
      Name junction,
      JunctionOutlineMeeting meeting,
      Map<RoadDeck, Interval> intervals,
      JunctionOutline outline,
      JunctionLimit limit) {
    this.limit = limit;
    this.junction = junction;
    this.meeting = meeting;
    this.intervals = intervals;
    this.outline = outline;
  }

  /// An oblique mouth can span several stations. Use every outside travel column sharing a side
  /// with the outline, rather than presuming a straight band at edge plus one.
  void check() {
    var uses = new HashMap<RoadDeck, RoadDeck.Use>();
    for (var approach : meeting.approaches()) {
      var road = approach.road();
      uses.put(road.deck(), road.travel());
    }
    for (var column : outline.columns()) {
      limit.poll();
      if (uses.get(column.road()) == column.strip().use()) {
        travel.add(column.at());
      }
    }

    for (var arm : outline.arms()) {
      mouth(arm, Objects.requireNonNull(uses.get(arm.road())));
    }
    if (travel.isEmpty()) {
      throw JunctionOutline.stop(junction, outline.center(), "The junction has no travel surface.");
    }
    var connections = new HashMap<Arm, Set<Arm>>();
    while (!travel.isEmpty()) {
      var first = travel.iterator().next();
      var connected = reach(first);
      if (connected.isEmpty()) {
        throw failure(
            first,
            "The travel surface at "
                + RoadDeck.Refusal.coordinates(first)
                + " cannot reach any arm.");
      }
      for (var arm : connected) {
        connections.computeIfAbsent(arm, _ -> new HashSet<>()).addAll(connected);
      }
    }
    for (var arm : outline.arms()) {
      var connected = connections.getOrDefault(arm, Set.of());
      for (var other : outline.arms()) {
        if (!connected.contains(other)) {
          throw failure(
              arm.exit(),
              "Road "
                  + arm.road().name().text()
                  + " at station "
                  + arm.station(arm.extent() + 1)
                  + " cannot reach road "
                  + other.road().name().text()
                  + " at station "
                  + other.station(other.extent() + 1)
                  + " through the junction.");
        }
      }
    }
  }

  /// Follow every original travel connection crossing the edge. Another road's winning travel strip
  /// may replace it, but a curb cannot cut the mouth off from the meeting.
  private void mouth(Arm arm, RoadDeck.Use use) {
    Interval interval = Objects.requireNonNull(intervals.get(arm.road()));
    var original = new HashSet<Position>();
    for (var column : arm.road().columns()) {
      limit.poll();
      if (column.strip().use() == use && interval.contains(column.station())) {
        original.add(column.at());
      }
    }
    for (var column : arm.road().columns()) {
      limit.poll();
      int station = column.station();
      if (column.strip().use() != use
          || interval.contains(station)
          || (station - arm.edge()) * arm.direction() <= 0) {
        continue;
      }
      Position at = column.at();
      var plan = new Position(at.x(), outline.center().y(), at.z());
      boolean expected = false;
      boolean open = false;
      for (var side : JunctionOutline.sides(plan)) {
        expected |= original.contains(side);
        if (travel.contains(side)) {
          mouths.computeIfAbsent(side, _ -> new HashSet<>()).add(arm);
          open = true;
        }
      }
      if (expected && !open) {
        throw failure(
            at,
            "The travel surface on road "
                + arm.road().name().text()
                + " is cut off at "
                + RoadDeck.Refusal.coordinates(at)
                + ".");
      }
    }
  }

  private RoadDeck.Refusal failure(Position at, String reason) {
    if (outline.style().ring() != null) {
      throw new JunctionRingLayout.NoFit(reason);
    }
    return JunctionOutline.stop(junction, at, reason);
  }

  private Set<Arm> reach(Position first) {
    var queue = new ArrayDeque<Position>();
    var result = new HashSet<Arm>();
    queue.add(first);
    while (!queue.isEmpty()) {
      limit.poll();
      var at = queue.removeFirst();
      if (travel.remove(at)) {
        result.addAll(mouths.getOrDefault(at, Set.of()));
        queue.addAll(JunctionOutline.sides(at));
      }
    }
    return result;
  }
}
