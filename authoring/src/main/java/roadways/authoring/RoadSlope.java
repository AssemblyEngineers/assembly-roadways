package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Water spreads in all directions tied for the shortest route to a downward opening. Count the
/// first adjacent cell as distance zero and search at most four more horizontal steps.
final class RoadSlope {
  private static final int LIMIT = 4;
  private static final int NO_DROP = LIMIT + 1;

  private record Direction(String face, int dx, int dz) {
    Position next(Position from) {
      return new Position(from.x() + dx, from.y(), from.z() + dz);
    }
  }

  private static final List<Direction> SIDES =
      List.of(
          new Direction("north", 0, -1),
          new Direction("east", 1, 0),
          new Direction("south", 0, 1),
          new Direction("west", -1, 0));

  private record Step(Position at, int distance) {}

  private final Function<Position, BlockState> finished;
  private final BiPredicate<Position, BlockState> canFormSource;

  private RoadSlope(
      Function<Position, BlockState> finished, BiPredicate<Position, BlockState> canFormSource) {
    this.finished = finished;
    this.canFormSource = canFormSource;
  }

  /// An unknown cell might shorten the lane route. Only a known alternative strictly shorter than
  /// that best possible route can establish that the water stays out of the lane.
  static boolean diverted(
      Position from,
      BlockState water,
      Position lane,
      Function<Position, BlockState> finished,
      BiPredicate<Position, BlockState> canFormSource) {
    var slope = new RoadSlope(finished, canFormSource);
    int shortest = slope.distance(from, lane, true);
    if (shortest == 0) {
      return false;
    }
    for (var direction : SIDES) {
      var first = direction.next(from);
      if (first.equals(lane) || !RoadWater.openFace(water, direction.face())) {
        continue;
      }
      var state = finished.apply(first);
      if (slope.open(first, state, true) && slope.distance(from, first, false) < shortest) {
        return true;
      }
    }
    return false;
  }

  private int distance(Position from, Position first, boolean possible) {
    var visited = new HashSet<Position>();
    var queue = new ArrayDeque<Step>();
    visited.add(from);
    visited.add(first);
    queue.add(new Step(first, 0));
    while (!queue.isEmpty()) {
      var step = queue.remove();
      if (drop(step.at(), possible)) {
        return step.distance();
      }
      if (step.distance() == LIMIT) {
        continue;
      }
      for (var direction : SIDES) {
        var next = direction.next(step.at());
        if (!visited.add(next)) {
          continue;
        }
        var state = finished.apply(next);
        if (open(next, state, false) || possible && state == null) {
          queue.add(new Step(next, step.distance() + 1));
        }
      }
    }
    return NO_DROP;
  }

  /// A source cell cannot be another outlet. An ordinary stream can enter existing flowing water or
  /// wash away a loose block. Only an actual source can enter a dry waterloggable first cell.
  private boolean open(Position at, BlockState state, boolean first) {
    if (state == null || "0".equals(RoadCheck.waterLevel(state))) {
      return false;
    }
    return RoadCheck.waterLevel(state) != null
        || RoadMaterials.washesAway(state)
        || first && RoadWater.canReceive(state) && canFormSource.test(at, state);
  }

  private boolean drop(Position at, boolean possible) {
    if (possible && finished.apply(at) == null) {
      return true;
    }
    var below = finished.apply(new Position(at.x(), at.y() - 1, at.z()));
    if (below == null) {
      return possible;
    }
    return RoadWater.openFromAbove(below)
        && (RoadCheck.waterLevel(below) != null || RoadMaterials.washesAway(below));
  }
}
