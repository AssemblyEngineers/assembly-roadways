package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Use;

/// Follow winning driving surfaces, including the parent lanes that replace ramp columns at a
/// meeting. Keep the two visits to the parents separate from the ramp's own walk.
final class InterchangeDrive {
  private static final int APPROACH = 12;

  private InterchangeDrive() {}

  static void check(List<RoadDeck> decks, Element pattern) {
    check(decks, pattern, true);
  }

  static void check(List<RoadDeck> decks, Element pattern, boolean right) {
    var drive = new HashMap<Position, Long>();
    for (var road : decks) {
      for (var cell : road.ownedColumns()) {
        if (cell.strip().use() == Use.DRIVE) {
          drive.put(cell.at(), cell.top());
        }
      }
    }
    for (var move : InterchangeGeometryTest.resolved(decks.subList(0, 2), pattern, right)) {
      var ramp = decks.get(2 + move.index());
      var from = decks.get(move.from());
      var to = decks.get(1 - move.from());
      var path = new HashMap<Position, Integer>();
      var start =
          approach(
              path, from, ramp.corners().getFirst(), move.depart(), true, right, -APPROACH - 1);
      var end =
          approach(
              path,
              to,
              ramp.corners().getLast(),
              move.arrive(),
              false,
              right,
              ramp.stations().size() + APPROACH);
      for (var cell : ramp.columns()) {
        if (cell.strip().use() == Use.DRIVE) {
          path.put(cell.at(), cell.station());
        }
      }
      path.keySet().retainAll(drive.keySet());
      follow(path, drive, start, end, ramp.name());
    }
  }

  /// Start and finish beyond the mouth, on its own side of the parent. A backward movement reverses
  /// the order of that road's stations.
  private static Position approach(
      Map<Position, Integer> path,
      RoadDeck road,
      Position mouth,
      int direction,
      boolean start,
      boolean right,
      int offset) {
    int travel = direction == InterchangeFixture.FORWARD ? 1 : -1;
    var lane = road.columns().stream().filter(c -> c.at().equals(mouth)).findFirst().orElseThrow();
    int station = lane.station() + (start ? -APPROACH : APPROACH) * travel;
    Position end = null;
    long closest = Long.MAX_VALUE;
    for (Column cell : road.columns()) {
      if (cell.strip().use() != Use.DRIVE || cell.offset() * travel * (right ? 1 : -1) <= 0) {
        continue;
      }
      int distance = (cell.station() - lane.station()) * travel;
      if (Math.abs(distance) <= APPROACH) {
        path.put(cell.at(), offset + distance);
      }
      // A diagonal offset walk can skip a center station. Take the closest lane column
      // within the last two stations of the approach.
      long difference = Math.abs(cell.station() - station);
      if (Math.abs(distance) <= APPROACH && difference < 3 && difference < closest) {
        closest = difference;
        end = cell.at();
      }
    }
    if (end == null) {
      throw new AssertionError("Missing approach on " + road.name() + " at " + mouth);
    }
    return end;
  }

  /// A diagonal pair alone cannot carry the route. A face neighbor must be at most one block higher
  /// or lower, with no reversal along the ramp.
  private static void follow(
      Map<Position, Integer> path,
      Map<Position, Long> drive,
      Position start,
      Position end,
      Name name) {
    var visited = new HashSet<Position>();
    var pending = new ArrayDeque<Position>();
    assertTrue(path.containsKey(start), name + " at " + start);
    visited.add(start);
    pending.add(start);
    while (!pending.isEmpty()) {
      var at = pending.remove();
      if (at.equals(end)) {
        return;
      }
      for (var side : JunctionOutline.sides(at)) {
        for (int step = -1; step <= 1; step++) {
          var next = new Position(side.x(), at.y() + step, side.z());
          if (path.containsKey(next)
              && path.get(next) >= path.get(at)
              && Math.abs(drive.get(next) - drive.get(at)) <= 1
              && visited.add(next)) {
            pending.add(next);
          }
        }
      }
    }
    var last = visited.stream().max(java.util.Comparator.comparingInt(path::get)).orElseThrow();
    throw new AssertionError(name + " stalls at " + last + " before " + end);
  }
}
