package roadways.authoring;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadPlan;
import roadways.authoring.InterchangeGeometry.Turn;
import roadways.authoring.RoadDeck.Use;

/// A junction's first leg alone cannot distinguish a near-side turn from one across traffic. Check
/// both saved mouths, including the lane on the second road, before reusing the identity.
final class SavedTurns {
  private SavedTurns() {}

  static void check(
      List<RoadPlan.Line> saved,
      List<TurnMove> rows,
      List<TurnMove> moves,
      InterchangeRoads roads,
      List<Turn> turns) {
    for (var row : rows) {
      if (!row.near()) {
        continue;
      }
      for (var line : saved) {
        if (row.name().equals(line.name())) {
          check(row, line, roads, moves.get(row.index()), turns.get(row.index()));
        }
      }
    }
  }

  private static void check(
      TurnMove row, RoadPlan.Line line, InterchangeRoads roads, TurnMove move, Turn turn) {
    var old = line.corners();
    var current = turn.corners();
    var approaches = roads.approaches(move);
    var from = approaches.getFirst();
    var to = approaches.getLast();
    var start = lead(old.getFirst(), old.get(1));
    var end = lead(old.get(old.size() - 2), old.getLast());
    if (row.junction() && row.from() == 1) {
      start = start.right(-roads.drive());
    }
    if (row.junction() && row.from() == 0) {
      end = end.right(roads.drive());
    }
    if (start.dot(from.heading()) <= 0 || end.dot(to.heading()) <= 0) {
      throw changed(row);
    }

    // A translated crossing can move all its mouths away from the original roads.
    var shift = TurnPoint.of(current.getFirst()).minus(TurnPoint.of(old.getFirst()));
    if (shift.equals(TurnPoint.of(current.getLast()).minus(TurnPoint.of(old.getLast())))) {
      return;
    }
    checkLane(row, roads, from, old.getFirst());
    checkLane(row, roads, to, old.getLast());
  }

  private static TurnPoint lead(Position start, Position end) {
    return TurnPoint.of(end).minus(TurnPoint.of(start));
  }

  private static void checkLane(
      TurnMove row, InterchangeRoads roads, TurnApproach approach, Position mouth) {
    var lane = roads.footprint(approach.index()).get(InterchangeRoads.plan(mouth));
    if (lane == null
        || lane.strip().use() != Use.DRIVE
        || lane.offset() * approach.trafficSide() <= 0) {
      throw changed(row);
    }
  }

  private static InterchangeGeometry.Stop changed(TurnMove row) {
    return row.stop(
        "cannot confirm the saved connection for arrive = near. Keep the directed row or use a new turn name.");
  }
}
