package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;

/// Strip purposes and intentional ends are written road data, shared by both band readers.
final class WalkRules {
  private static final Name STRIPS = new Name("strips");
  private static final Name USE = new Name("use");
  private static final Name OPENS = new Name("opens_walk");
  private static final Name ENDS = new Name("walk_ends");

  private WalkRules() {}

  /// An uninterrupted run of edges alongside a drive shares its opening, on either side.
  static boolean[] openings(Element type) {
    int count = type.count(STRIPS);
    var result = new boolean[count];
    boolean besideDrive = false;
    for (int i = 0; i < count; i++) {
      var row = type.record(STRIPS, i);
      if (RoadStrips.auxiliary(row)) {
        continue;
      }
      int use = row.choice(USE);
      if (use == 1) {
        result[i] = besideDrive || row.has(OPENS) && row.choice(OPENS) == 1;
      } else {
        besideDrive = use == 0;
      }
    }
    besideDrive = false;
    for (int i = count - 1; i >= 0; i--) {
      var row = type.record(STRIPS, i);
      if (RoadStrips.auxiliary(row)) {
        continue;
      }
      int use = row.choice(USE);
      if (use == 1) {
        result[i] |= besideDrive;
      } else {
        besideDrive = use == 0;
      }
    }
    return result;
  }

  record End(Position here, Position there) {}

  /// An elected walk before meeting steps. A grade step counts in the nominal top.
  record Walk(
      Name road, Position base, long top, Rational height, boolean adjustable, Set<End> ends) {
    boolean endsAt(Walk other) {
      return ends.contains(new End(base, other.base))
          || other.ends.contains(new End(other.base, base));
    }
  }

  /// Use the original tops on both sides. A step at one face cannot trigger another across the next
  /// face, or depend on which road happened to be solved first.
  static Map<Name, Map<Position, List<Position>>> steps(List<Walk> walks) {
    var byPlan = new LinkedHashMap<Position, List<Walk>>();
    for (var walk : walks) {
      byPlan.computeIfAbsent(GroundWire.column(walk.base), _ -> new ArrayList<>()).add(walk);
    }
    var steps = new LinkedHashMap<Name, Map<Position, List<Position>>>();
    for (var low : walks) {
      if (!low.adjustable) {
        continue;
      }
      for (var side : RoadLanes.neighbors(GroundWire.column(low.base))) {
        for (var high : byPlan.getOrDefault(side, List.of())) {
          if (low.top + 1 == high.top
              && (high.top > high.base.y() + high.height.ceil()
                  || high.height.denominator() == 1
                  || SurfaceHeight.needsStep(new Rational(high.height.floor(), 1), high.height))
              && !low.road.equals(high.road)
              && Math.abs(low.base.y() - high.base.y()) <= 1
              && !low.endsAt(high)) {
            steps
                .computeIfAbsent(low.road, _ -> new LinkedHashMap<>())
                .computeIfAbsent(low.base, _ -> new ArrayList<>())
                .add(high.base);
          }
        }
      }
    }
    return steps;
  }

  /// An open walk face needs at least one free block even when the road setting is zero.
  static long clearanceEnd(Position base, long rise, long clearance) {
    return base.y() + rise + Math.max(1, clearance);
  }

  /// Check the added clearance cell above the proposed layer, clear of any step already built
  /// there.
  static boolean room(@Nullable Problem problem, Position base, long rise, long clearance) {
    if (problem == null) {
      return true;
    }
    var at = new Position(base.x(), clearanceEnd(base, rise, clearance), base.z());
    if (at.y() > problem.bounds().max().y()) {
      return false;
    }

    var world = problem.world();
    int x = Math.toIntExact(at.x());
    int y = Math.toIntExact(at.y());
    int z = Math.toIntExact(at.z());
    try {
      var state = world.blockState(x, y, z);
      if (RoadCheck.air(state)) {
        return true;
      }
      // At zero clearance the pin ends at the step. No cut or clear reaches this cell.
      if (clearance == 0) {
        return false;
      }
      var kind = NaturalGround.read(problem).kindOf(state);
      if (kind == NaturalGround.Kind.VEGETATION) {
        return true;
      }
      return (kind == NaturalGround.Kind.SOIL || kind == NaturalGround.Kind.ROCK)
          && RoadCheck.waterLevel(state) == null
          && !problem.namedBy(new Name("fits")).isEmpty()
          && !world.hasBlockEntity(x, y, z);
    } catch (IllegalStateException missing) {
      return false;
    }
  }

  /// Keep both deck heights so an end cannot hide a new crossing after a line moves.
  static Set<End> ends(Element road) {
    var result = new LinkedHashSet<End>();
    if (!road.has(ENDS)) {
      return result;
    }
    var points = road.positions(ENDS);
    for (int i = 0; i < points.size(); i += 2) {
      var here = points.get(i);
      if (i + 1 == points.size() || !adjacent(here, points.get(i + 1))) {
        throw new Refusal(
            new StopSubject(road.name(), ENDS, i),
            here,
            "Give walk_ends in pairs of adjacent deck positions, here then across the face.");
      }
      result.add(new End(here, points.get(i + 1)));
    }
    return result;
  }

  private static boolean adjacent(Position first, Position second) {
    return Math.abs(first.x() - second.x()) + Math.abs(first.z() - second.z()) == 1
        && Math.abs(first.y() - second.y()) <= 1;
  }
}
