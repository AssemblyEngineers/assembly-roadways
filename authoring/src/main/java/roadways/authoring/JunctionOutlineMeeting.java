package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The selected side-connected contact and the station bounds that the core must include.
record JunctionOutlineMeeting(
    Position center, Set<Position> contact, List<Approach> approaches, long initialRadius) {
  record Approach(JunctionOutlineRoad road, int anchor, int first, int last, long farthest) {}

  /// For several roads, retain only contact components that touch every named road. A side contact
  /// contributes both cells. Only contacts at the requested deck height count.
  static JunctionOutlineMeeting find(
      Name junction,
      Position at,
      List<JunctionOutlineRoad> roads,
      long corner,
      JunctionLimit limit,
      @Nullable JunctionRing ring) {
    Set<Position> contact =
        roads.size() == 1
            ? single(junction, at, roads.getFirst())
            : select(junction, at, roads, limit);
    return resolve(junction, at, roads, corner, limit, ring, contact);
  }

  /// Resolve a previously elected component using the same station bounds as a fresh meeting.
  static JunctionOutlineMeeting resolve(
      Name junction,
      Position at,
      List<JunctionOutlineRoad> roads,
      long corner,
      JunctionLimit limit,
      @Nullable JunctionRing ring,
      Set<Position> contact) {
    limit.columns(contact.size());
    Position center = nearest(at, contact);
    long widest = roads.stream().mapToLong(road -> road.deck().width()).max().orElseThrow();
    if (center.y() != at.y() || 4 * JunctionOutline.distance(at, center) > widest * widest) {
      throw JunctionOutline.stop(
          junction,
          at,
          "Set at within half the widest road's width of "
              + "a meeting of the named roads at height "
              + at.y()
              + ".");
    }

    long farthest = 0;
    long exterior = 0;
    for (Position cell : contact) {
      limit.poll();
      farthest = Math.max(farthest, distance(center, cell, ring));
    }
    var approaches = new ArrayList<Approach>();
    for (var road : roads) {
      limit.poll();
      var approach = anchor(road, center, contact, ring);
      approaches.add(approach);
      exterior = Math.max(exterior, road.exterior());
      farthest = Math.max(farthest, approach.farthest);
    }

    long radius =
        Math.max(widest / 2, Math.max(JunctionOutline.radius(farthest), corner + exterior));
    return new JunctionOutlineMeeting(center, contact, List.copyOf(approaches), radius);
  }

  private static Set<Position> single(Name junction, Position at, JunctionOutlineRoad road) {
    int nearest = road.nearest(at);
    var stations = road.deck().stations();
    if (nearest == 0 || nearest == stations.size() - 1) {
      throw JunctionOutline.stop(
          junction,
          at,
          "Choose an interior station on road "
              + road.deck().name().text()
              + " with room for both arms.");
    }
    return Set.of(stations.get(nearest));
  }

  private static long distance(Position center, Position at, @Nullable JunctionRing ring) {
    return ring == null ? JunctionOutline.distance(center, at) : ring.distance(center, at);
  }

  private static Approach anchor(
      JunctionOutlineRoad road,
      Position center,
      Set<Position> contact,
      @Nullable JunctionRing ring) {
    int anchor = road.nearest(center);
    int first = anchor;
    int last = anchor;
    var stations = road.deck().stations();
    long farthest = distance(center, stations.get(anchor), ring);
    for (var at : contact) {
      var column = road.columns().get(at);
      if (column != null) {
        first = Math.min(first, column.station());
        last = Math.max(last, column.station());
        farthest = Math.max(farthest, distance(center, stations.get(column.station()), ring));
      }
    }
    return new Approach(road, anchor, first, last, farthest);
  }

  private static Set<Position> select(
      Name junction, Position at, List<JunctionOutlineRoad> roads, JunctionLimit limit) {
    Set<Position> best = Set.of();
    for (var group : contacts(roads, at.y(), limit)) {
      if (best.isEmpty() || closer(at, nearest(at, group), nearest(at, best))) {
        best = group;
      }
    }
    if (best.isEmpty()) {
      var names = roads.stream().map(road -> road.deck().name().text()).toList();
      throw JunctionOutline.stop(
          junction,
          at,
          "No meeting of roads "
              + String.join(", ", names)
              + " at height "
              + at.y()
              + " for junction "
              + junction.text()
              + ".");
    }
    return best;
  }

  /// Search across all levels only for relocation. The side walk keeps levels separate and accepts
  /// a component only if it touches every named road.
  static List<Set<Position>> contacts(
      List<JunctionOutlineRoad> roads, @Nullable Long height, JunctionLimit limit) {
    var decks = new HashMap<Position, List<Name>>();
    for (var road : roads) {
      for (var cell : road.columns().keySet()) {
        limit.poll();
        if (height == null || cell.y() == height) {
          decks.computeIfAbsent(cell, _ -> new ArrayList<>()).add(road.deck().name());
        }
      }
    }

    var pending = new LinkedHashSet<Position>();
    for (var cell : decks.keySet().stream().sorted(JunctionOutline.PLAN).toList()) {
      limit.poll();
      List<Name> names = Objects.requireNonNull(decks.get(cell));
      if (names.size() > 1 || touchesOther(cell, names.getFirst(), decks)) {
        pending.add(cell);
      }
    }

    var groups = new ArrayList<Set<Position>>();
    while (!pending.isEmpty()) {
      var group = group(pending, decks, roads.size(), limit);
      if (!group.isEmpty()) {
        groups.add(group);
      }
    }
    return groups;
  }

  private static boolean touchesOther(Position at, Name name, Map<Position, List<Name>> decks) {
    for (var side : JunctionOutline.sides(at)) {
      for (var neighbor : decks.getOrDefault(side, List.of())) {
        if (!neighbor.equals(name)) {
          return true;
        }
      }
    }
    return false;
  }

  private static Set<Position> group(
      Set<Position> pending, Map<Position, List<Name>> decks, int required, JunctionLimit limit) {
    var queue = new ArrayDeque<Position>();
    var group = new LinkedHashSet<Position>();
    var touched = new HashSet<Name>();
    queue.add(pending.iterator().next());
    while (!queue.isEmpty()) {
      limit.poll();
      Position cell = queue.removeFirst();
      if (pending.remove(cell)) {
        group.add(cell);
        touched.addAll(decks.get(cell));
        queue.addAll(JunctionOutline.sides(cell));
      }
    }
    return touched.size() == required ? group : Set.of();
  }

  private static Position nearest(Position at, Set<Position> group) {
    Position nearest = null;
    for (Position cell : group) {
      if (nearest == null || closer(at, cell, nearest)) {
        nearest = cell;
      }
    }
    return Objects.requireNonNull(nearest);
  }

  static boolean closer(Position at, Position a, Position b) {
    long first = JunctionOutline.distance(at, a);
    long second = JunctionOutline.distance(at, b);
    return first < second || first == second && JunctionOutline.PLAN.compare(a, b) < 0;
  }
}
