package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// The settled road and the member-only decks visible to an independent check. Peer files,
/// including kits, never enter the calculation.
record RoadMeetings(RoadDeck deck, List<RoadDeck> others) {
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");
  private static final Name LINE = new Name("line");

  record Decision(Name winner, boolean crossed) {}

  /// A winning drive, or the walking surface of a road without driving lanes.
  record Clearance(Name road, Use use) {
    String surface() {
      return use == Use.DRIVE ? "lane" : "walk";
    }
  }

  private record Candidate(RoadDeck deck, Column column) {
    boolean needsClearance() {
      var use = column.strip().use();
      return use == Use.DRIVE
          || use == Use.WALK && deck.strips().stream().noneMatch(strip -> strip.use() == Use.DRIVE);
    }

    long height() {
      return column.at().y();
    }
  }

  private static final Comparator<Candidate> STRENGTH =
      Comparator.comparing((Candidate c) -> c.column.strip().use())
          .thenComparing(Comparator.comparingLong((Candidate c) -> c.deck.rank()).reversed())
          .thenComparing(c -> c.deck.name().text());

  /// Validate neighbors with the same member and site rules as the target. Only an unreadable
  /// neighbor is skipped. A conflict between readable roads must reach the solver.
  static RoadMeetings read(Problem problem, RoadDeck bare, List<Element> types, int clearance) {
    var byName = new HashMap<Name, Element>();
    for (Element type : types) {
      byName.put(type.name(), type);
    }

    var others = new ArrayList<RoadDeck>();
    for (Element peer : problem.peers(new Name("road"))) {
      try {
        if (peer.has(REMOVE) && peer.choice(REMOVE) == 1) {
          continue;
        }
        Element type = byName.get(peer.element(TYPE));
        if (type != null) {
          RoadDeck deck = RoadSolver.deck(peer, type, problem.bounds());
          others.add(deck);
        }
      } catch (Refusal
          | IllegalArgumentException
          | IllegalStateException
          | ArithmeticException bad) {
        // The peer's own solve reports its member and place. Its invalid deck has no vote.
      }
    }
    return join(bare, others, clearance);
  }

  /// Read all terminal directions before clipping any road. In particular, a third road crossing
  /// the taper must see its actual columns and strips on every solve.
  static RoadMeetings join(RoadDeck bare, List<RoadDeck> peers, int clearance) {
    var tapers = new RoadTapers(bare, peers);
    RoadDeck target = bare == null ? null : tapers.apply(bare);
    var others = new ArrayList<RoadDeck>();
    for (RoadDeck peer : peers) {
      if (bare == null || !peer.name().equals(bare.name())) {
        try {
          others.add(tapers.apply(peer));
        } catch (Refusal invalid) {
          // As for an unreadable bare deck, only the affected road reports this stop.
        }
      }
    }
    return new RoadMeetings(
        target == null ? null : target.settled(settle(target, others, clearance)),
        List.copyOf(others));
  }

  /// A road can move away from a column it still keeps in trust. Elect the current winner there
  /// from all active members, including heights that no longer meet the target's new line.
  Map<Position, Name> coverage(
      Set<Position> positions, int clearance, Map<Position, Clearance> clearances) {
    var plans = new java.util.HashSet<Position>();
    positions.forEach(at -> plans.add(plan(at)));
    var candidates = new HashMap<Position, List<Candidate>>();
    for (var peer : others) {
      index(peer, plans, candidates);
    }
    if (deck != null) {
      index(deck, plans, candidates);
    }

    var result = new HashMap<Position, Name>();
    for (var at : positions) {
      var column = candidates.get(plan(at));
      if (column == null) {
        continue;
      }
      for (var candidate : List.copyOf(column)) {
        if (at.y() < candidate.height() || at.y() > candidate.column.top() + clearance) {
          continue;
        }
        var decision = decide(candidate, column, clearance);
        if (candidate.deck.name().equals(decision.winner())) {
          if (at.y() <= candidate.column.top()) {
            result.put(at, decision.winner());
          } else if (candidate.needsClearance()) {
            clearances.put(at, new Clearance(decision.winner(), candidate.column.strip().use()));
          }
        }
      }
    }
    return result;
  }

  private static void index(
      RoadDeck deck, Set<Position> plans, Map<Position, List<Candidate>> candidates) {
    for (var column : deck.columns()) {
      Position plan = plan(column.at());
      if (plans.contains(plan)) {
        candidates.computeIfAbsent(plan, _ -> new ArrayList<>()).add(new Candidate(deck, column));
      }
    }
  }

  /// A road's occupied columns and the vegetation touching its required clearance.
  record VegetationRoom(Set<Position> columns, List<Position> triggers) {
    boolean owns(Position at) {
      return columns.contains(plan(at));
    }
  }

  /// Find every winning room that might require the same removals as this road. Restrict the
  /// election to the affected columns so a separate conflict elsewhere stays with its participants.
  Map<Name, VegetationRoom> vegetationRooms(List<Position> vegetation, int clearance) {
    var affected = new HashMap<Position, List<Position>>();
    for (var at : vegetation) {
      affected.computeIfAbsent(plan(at), _ -> new ArrayList<>()).add(at);
    }
    var nearby = new LinkedHashMap<Position, List<Candidate>>();
    var roads = new ArrayList<>(others);
    roads.add(deck);
    for (var road : roads) {
      for (var column : road.columns()) {
        var key = plan(column.at());
        if (affected.containsKey(key)) {
          nearby.computeIfAbsent(key, _ -> new ArrayList<>()).add(new Candidate(road, column));
        }
      }
    }

    var rooms = new LinkedHashMap<Name, VegetationRoom>();
    nearby.forEach((key, candidates) -> {
      for (var candidate : candidates) {
        if (wins(candidate, candidates)) {
          var room =
              rooms.computeIfAbsent(
                  candidate.deck.name(),
                  _ -> new VegetationRoom(new LinkedHashSet<>(), new ArrayList<>()));
          room.columns().add(key);
          for (var at : affected.get(key)) {
            if (at.y() >= candidate.height() && at.y() <= candidate.column.top() + clearance) {
              room.triggers().add(at);
            }
          }
        }
      }
    });
    return rooms;
  }

  /// Only a winning deck can require clearance or reserve a block in the meeting.
  private static boolean wins(Candidate candidate, List<Candidate> candidates) {
    for (var other : candidates) {
      if (Math.abs(candidate.height() - other.height()) <= 1
          && STRENGTH.compare(other, candidate) < 0) {
        return false;
      }
    }
    return true;
  }

  /// Index the target once. Keep only peer columns at the same plan positions. Resolve each group
  /// in the target's walked order, independently of the order in which peers were read.
  private static Map<Position, Decision> settle(
      RoadDeck target, List<RoadDeck> peers, int clearance) {
    if (clearance < 0 || clearance > 64) {
      throw new IllegalArgumentException("Set clear_over_road from 0 to 64 blocks.");
    }
    if (peers.isEmpty()) {
      return Map.of();
    }
    var plan = new HashMap<Position, Column>();
    for (Column column : target.columns()) {
      plan.put(plan(column.at()), column);
    }
    var meetings = new HashMap<Position, List<Candidate>>();
    for (RoadDeck peer : peers) {
      if (peer.name().equals(target.name())) {
        continue;
      }
      for (Column column : peer.columns()) {
        Column own = plan.get(plan(column.at()));
        if (own != null) {
          meetings
              .computeIfAbsent(own.at(), _ -> new ArrayList<>())
              .add(new Candidate(peer, column));
        }
      }
    }

    var result = new HashMap<Position, Decision>();
    for (Column column : target.columns()) {
      var candidates = meetings.get(column.at());
      if (candidates != null) {
        var own = new Candidate(target, column);
        candidates.add(own);
        result.put(column.at(), decide(own, candidates, clearance));
      }
    }
    return result;
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  /// Group consecutive deck heights. A winning column may have a step or raised strip, so check
  /// passing roads against the actual winning layers after settling each group.
  private static Decision decide(Candidate own, List<Candidate> candidates, int clearance) {
    candidates.sort(
        Comparator.comparingLong(Candidate::height).thenComparing(c -> c.deck.name().text()));
    var groups = new ArrayList<List<Candidate>>();
    List<Candidate> joined = List.of();
    int start = 0;
    while (start < candidates.size()) {
      int end = start + 1;
      while (end < candidates.size() && joins(candidates.get(end - 1), candidates.get(end))) {
        end++;
      }
      var group = candidates.subList(start, end);
      if (group.contains(own)) {
        joined = group;
      } else {
        groups.add(group);
      }
      start = end;
    }

    if (!joins(joined.getFirst(), joined.getLast())) {
      throw conflict(own, joined.getFirst(), joined.getLast(), clearance, 0);
    }
    var winner = winner(joined);
    for (var other : groups) {
      if (other.getFirst().height() < own.height()) {
        checkPassage(own, other, joined, clearance);
      } else {
        checkPassage(own, joined, other, clearance);
      }
    }
    boolean crossed =
        joined.stream().anyMatch(c -> c != own && c.column.strip().use() == Use.DRIVE);
    return new Decision(winner.deck.name(), crossed);
  }

  private static Candidate winner(List<Candidate> group) {
    return group.stream().min(STRENGTH).orElseThrow();
  }

  /// A chain elsewhere is judged by its own participants. Check the nearest deck heights first,
  /// then the clearance from the winning lower surface to the winning upper road's first block.
  private static void checkPassage(
      Candidate own, List<Candidate> below, List<Candidate> above, int clearance) {
    Candidate low = below.getLast();
    Candidate high = above.getFirst();
    if (high.height() - low.height() <= clearance) {
      long required = winner(below).column.top() + clearance + 1 - high.height();
      throw conflict(own, low, high, clearance, required);
    }
    if (!joins(below.getFirst(), low) || !joins(high, above.getLast())) {
      return;
    }

    low = winner(below);
    high = winner(above);
    long needed = low.column.top() + clearance + 1 - high.height();
    if (needed > 0) {
      String reason =
          "Road "
              + high.deck.name().text()
              + " needs room over "
              + low.deck.name().text()
              + " at "
              + own.column.at()
              + ". Raise "
              + high.deck.name().text()
              + " by "
              + distance(needed)
              + " to clear the lower road's top at "
              + low.column.top()
              + ".";
      throw new Refusal(new StopSubject(own.deck.name(), LINE), own.column.at(), reason);
    }
  }

  private static boolean joins(Candidate low, Candidate high) {
    return low.height() == high.height() || low.height() + 1 == high.height();
  }

  /// Give the shortest change toward a join and, for a clearance conflict, the change away.
  private static Refusal conflict(
      Candidate own, Candidate first, Candidate second, int clearance, long required) {
    Candidate low = first.height() < second.height() ? first : second;
    Candidate high = low == first ? second : first;
    long gap = high.height() - low.height();
    String a = low.deck.name().text();
    String b = high.deck.name().text();
    String reason =
        "Roads "
            + a
            + " and "
            + b
            + " are "
            + gap
            + " blocks apart at "
            + own.column.at()
            + ". Raise "
            + a
            + " or lower "
            + b
            + " by "
            + distance(gap - 1)
            + " to join.";
    if (gap <= clearance) {
      reason +=
          " To pass over, raise "
              + b
              + " or lower "
              + a
              + " by "
              + distance(Math.max(required, clearance + 1 - gap))
              + ".";
    } else {
      reason +=
          " The joining roads span both heights. Separate the decks or bring them to one height.";
    }
    return new Refusal(new StopSubject(own.deck.name(), LINE), own.column.at(), reason);
  }

  private static String distance(long blocks) {
    return blocks + (blocks == 1 ? " block" : " blocks");
  }
}
