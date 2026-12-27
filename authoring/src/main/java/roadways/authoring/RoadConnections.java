package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadCheck.WalkingSurface;
import roadways.authoring.RoadDeck.Column;

/// Travel through a meeting uses the actual band, whether the other road is a peer or a named
/// input. Check each connected overlap independently.
final class RoadConnections {
  private RoadConnections() {}

  /// A crossing can use a flush border, but a sidewalk beside a drive or a raised edge blocks it.
  static boolean walkableCrossing(boolean travel, boolean junction, boolean walk, boolean raised) {
    return travel || !junction && !walk && !raised;
  }

  /// A wall or fence extends beyond its cell even when its strip has no raise.
  static boolean walkableBlock(BlockState state) {
    return RoadLanes.bearing(state) && RoadMaterials.walkingHeight(state) <= 16;
  }

  /// A proposal has no kit. Use the nominal top of a full strip and the occupied layer of a step,
  /// whose actual shape the following road will determine.
  static WalkingSurface proposedTop(Column own) {
    var top = new Position(own.at().x(), own.top(), own.at().z());
    return own.step().isPresent()
        ? WalkingSurface.pending(top)
        : new WalkingSurface(top, (top.y() + 1) * 32);
  }

  /// Sidewalks meet at a change of owner. Walk-only roads meet outside the shared footprint, where
  /// each side belongs to just one road.
  static boolean walkingFace(
      boolean sidewalks, boolean guarded, boolean walkOnly, boolean separate) {
    return sidewalks ? !guarded : walkOnly && separate;
  }

  /// Each face of a crossing must reach the surface that survives there. An exposed rail closes its
  /// own column, but an open approach cannot rely on a detour around a steep face.
  static boolean meetsApproach(
      Position at,
      WalkingSurface crossing,
      Predicate<Position> approach,
      Predicate<Position> guarded,
      Function<Position, WalkingSurface> surface) {
    if (crossing == null) {
      return false;
    }
    for (var next : RoadLanes.neighbors(at)) {
      if (!approach.test(next) || guarded.test(next)) {
        continue;
      }
      var other = surface.apply(next);
      if (other == null || !crossing.meets(other)) {
        return false;
      }
    }
    return true;
  }

  record ShortEnd(Position at, boolean local) {}

  /// A component with no drive contact may still open at one of its faces or along its taper.
  static ShortEnd shortMouth(
      Set<Position> overlap,
      Predicate<Position> localDrive,
      Predicate<Position> peerDrive,
      BiPredicate<Position, Boolean> touches,
      BiPredicate<Position, Boolean> throughTaper) {
    var visited = new HashSet<Position>();
    for (var first : overlap) {
      if (!visited.add(first)) {
        continue;
      }
      var queue = new ArrayDeque<Position>();
      queue.add(first);
      ShortEnd end = null;
      boolean connected = false;
      while (!queue.isEmpty()) {
        var at = queue.remove();
        boolean local = localDrive.test(at);
        boolean peer = peerDrive.test(at);
        if (local && peer) {
          connected = true;
        } else if (local || peer) {
          end = new ShortEnd(at, local);
          connected |= touches.test(at, local);
        }
        for (var next : RoadLanes.neighbors(at)) {
          if (overlap.contains(next) && visited.add(next)) {
            queue.add(next);
          }
        }
      }
      if (end != null && !connected && !throughTaper.test(end.at(), end.local())) {
        return end;
      }
    }
    return null;
  }

  enum Passage {
    BLOCKED,
    DRIVE,
    EXIT
  }

  /// Visit each drive component in a taper once, including the first full-width station. A
  /// neighboring lane outside the approach cannot excuse a strip that closes inside it.
  static Position sealedDrive(
      Set<Position> zone,
      Predicate<Position> drive,
      BiFunction<Position, Position, Passage> passage) {
    return sealedDrive(zone, drive, passage, Set.of());
  }

  /// A lane can also end at a walking face whose step, headroom and railings have been checked.
  static Position sealedDrive(
      Set<Position> zone,
      Predicate<Position> drive,
      BiFunction<Position, Position, Passage> passage,
      Set<Position> openings) {
    var visited = new HashSet<Position>();
    for (var first : zone) {
      if (!drive.test(first) || !visited.add(first)) {
        continue;
      }
      var queue = new ArrayDeque<Position>();
      queue.add(first);
      boolean opened = false;
      while (!queue.isEmpty()) {
        var at = queue.remove();
        opened |= openings.contains(at);
        for (var next : RoadLanes.neighbors(at)) {
          var result = passage.apply(at, next);
          if (result == Passage.EXIT) {
            opened = true;
          } else if (result == Passage.DRIVE && visited.add(next)) {
            queue.add(next);
          }
        }
      }
      if (!opened) {
        return first;
      }
    }
    return null;
  }
}
