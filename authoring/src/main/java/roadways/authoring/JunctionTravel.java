package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.MeetingCheck.Deck;
import roadways.authoring.RoadDeck.Use;

/// Inspect physical travel routes using the elected surfaces. The outline supplies arm edges, not
/// proof that the submitted blocks can carry traffic. A median can separate two carriageways.
final class JunctionTravel {
  private final MeetingCheck election;
  private final CheckedJunctions junctions;
  private final Name target;
  private final Map<Position, Deck> travel = new LinkedHashMap<>();
  private final Map<Position, Set<Arm>> contacts = new HashMap<>();
  private boolean repairing;

  JunctionTravel(MeetingCheck election, CheckedJunctions junctions, Name target) {
    this.election = election;
    this.junctions = junctions;
    this.target = target;
  }

  /// Check the lowered approach and every accepted peer layer against the same current outline.
  @Nullable Stop check() {
    for (var outline : junctions.outlines()) {
      if (target.equals(outline.name())
          || outline.arms().stream().anyMatch(a -> target.equals(a.road().name()))) {
        var failure = check(outline);
        if (failure != null) {
          return failure;
        }
      }
    }
    return null;
  }

  private @Nullable Stop check(JunctionOutline outline) {
    travel.clear();
    contacts.clear();
    for (var column : outline.columns()) {
      var deck = election.junctionColumn(outline.name(), column.at());
      if (deck == null) {
        return election.stop(column.at(), "The junction is missing its checked column.");
      }
      if (!deck.travel()) {
        continue;
      }
      var failure = election.travelFailure(deck, false);
      if (failure != null) {
        return failure;
      }
      travel.put(column.at(), deck);
    }
    repairing = false;
    var failure = mouths(outline, true);
    if (failure == null) {
      failure = mouths(outline, false);
    }
    return failure == null ? connections(outline.arms()) : failure;
  }

  /// Verify the target's repair before considering a wait for another arm of this same junction.
  private @Nullable Stop mouths(JunctionOutline outline, boolean local) {
    for (var arm : outline.arms()) {
      if (target.equals(arm.road().name()) != local) {
        continue;
      }
      var failure = mouth(arm, outline);
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// A slanted or tapered approach can meet the outline at several stations. Follow every original
  /// travel contact across the cut, using the actual winner on each side.
  private @Nullable Stop mouth(Arm arm, JunctionOutline outline) {
    var road = arm.road();
    var use = road.strips().stream().anyMatch(s -> s.use() == Use.DRIVE) ? Use.DRIVE : Use.WALK;
    var inside = new HashSet<Position>();
    for (var column : road.columns()) {
      if (column.strip().use() == use && outline.owns(column.at())) {
        inside.add(column.at());
      }
    }
    for (var column : road.columns()) {
      if (column.strip().use() != use || (column.station() - arm.last()) * arm.direction() <= 0) {
        continue;
      }
      var at = column.at();
      var plan = new Position(at.x(), outline.center().y(), at.z());
      var sides = JunctionOutline.sides(plan);
      if (sides.stream().noneMatch(inside::contains)) {
        continue;
      }
      var failure = contact(arm, at, sides);
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  private @Nullable Stop contact(Arm arm, Position at, List<Position> sides) {
    var name = arm.road().name();
    var outside = election.armColumn(name, at);
    if (outside == null || outside.junction()) {
      return election.stop(at, "The junction has no road approach for " + name.text() + ".");
    }
    var failure = election.travelFailure(outside, repairing);
    if (failure != null) {
      return failure;
    }
    if (target.equals(name) && election.repairsApproach(outside)) {
      repairing = true;
    }
    boolean open = false;
    for (var side : sides) {
      var inside = travel.get(side);
      if (inside != null && meets(inside, outside)) {
        contacts.computeIfAbsent(side, _ -> new HashSet<>()).add(arm);
        open = true;
      }
    }
    return open
        ? null
        : election.stop(
            at, "The approach of " + name.text() + " cannot reach the junction in one step.");
  }

  /// Follow only side-sharing travel cells. Each component needs an exit, and each pair of arms
  /// must share a route. Two carriageways of a single road need not cross their median.
  private @Nullable Stop connections(List<Arm> arms) {
    var connected = new HashMap<Arm, Set<Arm>>();
    var visited = new HashSet<Position>();
    for (var start : travel.keySet()) {
      if (!visited.add(start)) {
        continue;
      }
      var exits = new HashSet<Arm>();
      var failure = reach(start, visited, exits);
      if (failure != null) {
        return failure;
      }
      if (exits.isEmpty()) {
        return election.stop(start, "This junction travel surface cannot reach any arm.");
      }
      for (var arm : exits) {
        connected.computeIfAbsent(arm, _ -> new HashSet<>()).addAll(exits);
      }
    }
    for (var arm : arms) {
      if (!connected.getOrDefault(arm, Set.of()).containsAll(arms)) {
        return election.stop(
            arm.exit(),
            "The travel surface of "
                + arm.road().name().text()
                + " cannot reach every arm through the junction.");
      }
    }
    return null;
  }

  private @Nullable Stop reach(Position start, Set<Position> visited, Set<Arm> exits) {
    var pending = new ArrayDeque<Position>();
    pending.add(start);
    while (!pending.isEmpty()) {
      var at = pending.remove();
      var deck = Objects.requireNonNull(travel.get(at));
      exits.addAll(contacts.getOrDefault(at, Set.of()));
      for (var side : JunctionOutline.sides(at)) {
        var next = travel.get(side);
        if (next == null) {
          continue;
        }
        if (!meets(deck, next)) {
          return election.stop(
              at, "Neighboring junction travel surfaces step by more than one block.");
        }
        if (visited.add(side)) {
          pending.add(side);
        }
      }
    }
    return null;
  }

  /// Only the current kit and matching accepted peer states can establish fractional heights. A
  /// first solve still checks the full designed top, including the step on the low side.
  private boolean meets(Deck first, Deck second) {
    var a = election.travelSurface(first);
    var b = election.travelSurface(second);
    if (a != null && b != null) {
      return Math.abs(a.height() - b.height()) <= 32;
    }
    return Math.abs(first.top().y() - second.top().y()) <= 1;
  }
}
