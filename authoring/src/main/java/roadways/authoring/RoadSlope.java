package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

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

  private final Function<Position, @Nullable BlockState> finished;
  private final BiPredicate<Position, BlockState> mayFormSource;

  private RoadSlope(
      Function<Position, @Nullable BlockState> finished,
      BiPredicate<Position, BlockState> mayFormSource) {
    this.finished = finished;
    this.mayFormSource = mayFormSource;
  }

  /// An unknown cell might shorten the lane route. Only a known alternative strictly shorter than
  /// that best possible route can establish that the water stays out of the lane.
  static boolean diverted(
      Position from,
      BlockState water,
      Position lane,
      Function<Position, @Nullable BlockState> finished,
      BiPredicate<Position, BlockState> mayFormSource) {
    var slope = new RoadSlope(finished, mayFormSource);
    int shortest = slope.distance(from, lane, true);
    if (shortest == 0) {
      return false;
    }
    for (var direction : SIDES) {
      var first = direction.next(from);
      if (first.equals(lane)) {
        continue;
      }
      var state = finished.apply(first);
      if (open(water, state, direction.face()) && slope.distance(from, first, false) < shortest) {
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
      var current = finished.apply(step.at());
      if (current == null) {
        if (possible) {
          return step.distance();
        }
        continue;
      }
      // Only a competing route needs proof. An unstable stream can become a source and close
      // this route, but it can still shorten the lane route before that happens.
      if (!possible
          && RoadCheck.waterLevel(current) != null
          && mayFormSource.test(step.at(), current)) {
        continue;
      }
      if (drop(step.at(), current, possible)) {
        return step.distance();
      }
      if (step.distance() == LIMIT) {
        continue;
      }
      for (var direction : SIDES) {
        var next = direction.next(step.at());
        if (visited.contains(next) || !RoadWater.openFace(current, direction.face())) {
          continue;
        }
        var state = finished.apply(next);
        if (open(current, state, direction.face()) || possible && state == null) {
          visited.add(next);
          queue.add(new Step(next, step.distance() + 1));
        }
      }
    }
    return NO_DROP;
  }

  /// A dry waterloggable cell might become a source only if a supplier actually reaches it. Never
  /// use that possible conversion as proof that a competing outlet will take the stream.
  private static boolean open(BlockState from, @Nullable BlockState state, String face) {
    if (state == null || !RoadWater.letsWaterIn(from, state, face)) {
      return false;
    }
    var level = RoadCheck.waterLevel(state);
    return level == null
        ? !RoadWater.canReceive(state) && RoadMaterials.washesAway(state)
        : !level.equals("0");
  }

  private boolean drop(Position at, BlockState current, boolean possible) {
    if (!RoadWater.openFromBelow(current)) {
      return false;
    }
    var below = finished.apply(new Position(at.x(), at.y() - 1, at.z()));
    if (below == null) {
      return possible;
    }
    return RoadWater.openFromAbove(below)
        && (RoadCheck.waterLevel(below) != null
            || !RoadWater.canReceive(below) && RoadMaterials.washesAway(below));
  }
}
