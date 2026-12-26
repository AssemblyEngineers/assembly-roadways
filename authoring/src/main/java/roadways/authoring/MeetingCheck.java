package roadways.authoring;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Reconstruct the election from road members and the walked strips. A peer contributes its bare
/// deck heights, never a saved decision. Only the target supplies actual lowered blocks.
final class MeetingCheck {
  private static final Name LINE = new Name("line");
  private static final Name TYPE = new Name("type");
  private static final Name RANK = new Name("rank");

  private record Deck(Name road, long rank, Position base, RoadLanes.Strip strip) {
    Position top() {
      return new Position(base.x(), base.y() + strip.raise(), base.z());
    }

    boolean outranks(Deck other) {
      if (strip.use() != other.strip.use()) {
        return strip.use() < other.strip.use();
      }
      if (rank != other.rank) {
        return rank > other.rank;
      }
      return road.text().compareTo(other.road.text()) < 0;
    }
  }

  private final Problem problem;
  private final Name road;
  private final RoadLanes lanes;
  private final RoadMeeting evidence;
  private final Map<Position, LoweredCell> cells;
  private final BiPredicate<Position, LoweredCell> restoration;
  private final Map<Position, RoadMeeting.Column> records = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> peers = new LinkedHashMap<>();
  private final Map<Position, List<Position>> writes = new LinkedHashMap<>();
  private final Map<Position, Deck> winners = new LinkedHashMap<>();
  private final Map<Name, Map<Position, Deck>> approaches = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> joins = new LinkedHashMap<>();

  MeetingCheck(
      Problem problem,
      Map<Position, LoweredCell> cells,
      RoadLanes lanes,
      RoadMeeting evidence,
      BiPredicate<Position, LoweredCell> restoration) {
    this.problem = problem;
    this.road = problem.element().name();
    this.cells = cells;
    this.lanes = lanes;
    this.evidence = evidence;
    this.restoration = restoration;
  }

  /// A column table has exactly one entry per designed column, including every loss.
  Stop check() {
    for (var record : evidence.columns()) {
      var column = plan(record.at());
      if (!lanes.footprint().containsKey(column) || records.put(column, record) != null) {
        return stop(
            record.at(), "The road has an extra or duplicate column. Check the line and width.");
      }
    }
    if (records.size() != lanes.footprint().size()) {
      var first = problem.element().positions(LINE).getFirst();
      for (var column : lanes.footprint().keySet()) {
        if (!records.containsKey(column)) {
          var at = new Position(column.x(), first.y(), column.z());
          return stop(at, "The road omits a column. Check the line and width and solve again.");
        }
      }
    }
    if (records.isEmpty()) {
      return null;
    }

    var peerFailure = readPeers();
    if (peerFailure != null) {
      return peerFailure;
    }
    for (var at : cells.keySet()) {
      writes.computeIfAbsent(plan(at), _ -> new ArrayList<>()).add(at);
    }
    var rank = rank(problem.named(problem.element().element(TYPE)));
    long clear =
        problem
            .setting(new Name("urban_infrastructure"), new Name("clear_over_road"))
            .integerOrDefault();
    for (var entry : records.entrySet()) {
      var column = entry.getKey();
      var target = new Deck(road, rank, entry.getValue().at(), lanes.footprint().get(column));
      var failure = elect(column, target, clear);
      if (failure != null) {
        return failure;
      }
    }

    for (var entry : winners.entrySet()) {
      var failure = checkBlocks(entry.getKey(), entry.getValue());
      if (failure != null) {
        return failure;
      }
    }
    return connections();
  }

  /// Match the supplied active decks to the peer members. A removed or unreadable peer has no place
  /// in this election. Neither a peer's kit nor any of its saved files is available here.
  private Stop readPeers() {
    if (evidence.peers().isEmpty()) {
      return null;
    }
    var types = new LinkedHashMap<Name, Element>();
    for (var type : problem.peers(new Name("road_type"))) {
      types.put(type.name(), type);
    }
    for (var peer : problem.peers(new Name("road"))) {
      var positions = evidence.peers().get(peer.name());
      var remove = new Name("remove");
      if (positions == null || (peer.has(remove) && peer.choice(remove) == 1)) {
        continue;
      }
      var type = types.get(peer.element(TYPE));
      if (type == null) {
        continue;
      }

      var footprint = RoadLanes.footprint(peer, type);
      var columns = new LinkedHashMap<Position, Deck>();
      long rank = rank(type);
      for (var at : positions) {
        var column = plan(at);
        var strip = footprint.get(column);
        if (strip == null || columns.containsKey(column)) {
          return stop(
              at,
              "The deck of "
                  + peer.name().text()
                  + " has an extra or duplicate column. Check the lines and solve again.");
        }
        columns.put(column, new Deck(peer.name(), rank, at, strip));
      }
      for (var column : footprint.keySet()) {
        if (!columns.containsKey(column)) {
          var at = new Position(column.x(), peer.positions(LINE).getFirst().y(), column.z());
          return stop(
              at,
              "The deck of "
                  + peer.name().text()
                  + " omits a column. Check the lines and solve again.");
        }
      }
      approaches.put(peer.name(), columns);
      for (var entry : columns.entrySet()) {
        if (records.containsKey(entry.getKey())) {
          peers.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>()).add(entry.getValue());
        }
      }
    }
    return null;
  }

  private static long rank(Element type) {
    return type.has(RANK) ? type.integer(RANK) : 0;
  }

  /// First judge the separation of the bare decks. Then compare only the elected surfaces. A raised
  /// curb that lost to a lane contributes no height to a pass-over.
  private Stop elect(Position column, Deck target, long clear) {
    var winner = target;
    for (var peer : peers.getOrDefault(column, List.of())) {
      long difference = Math.abs(target.base().y() - peer.base().y());
      if (difference > 1) {
        if (difference <= clear) {
          return tooClose(target, peer, clear + 1 - difference);
        }
        continue;
      }
      joins.computeIfAbsent(column, _ -> new ArrayList<>()).add(peer);
      if (peer.outranks(winner)) {
        winner = peer;
      }
    }
    if (!winner.road().equals(records.get(column).winner())) {
      return stop(
          target.base(),
          "The wrong road owns this column. Check the strip uses and ranks "
              + "and solve again. The owner should be "
              + winner.road().text()
              + ".");
    }
    winners.put(column, winner);
    return passOver(column, target, winner, clear);
  }

  /// The upper or lower road can itself be in a meeting. Take its winner before checking clearance.
  /// Only this road's own lowered surface can supply an actual extra step.
  private Stop passOver(Position column, Deck target, Deck winner, long clear) {
    var nearby = peers.getOrDefault(column, List.of());
    for (var peer : nearby) {
      if (Math.abs(peer.base().y() - target.base().y()) <= 1 || !winsAmongPeers(peer, nearby)) {
        continue;
      }
      var lower = winner.base().y() < peer.base().y() ? winner : peer;
      var upper = lower == winner ? peer : winner;
      var lowerTop = lower == winner ? top(column) : lower.top();
      long needed = lowerTop.y() + clear + 1 - upper.base().y();
      if (needed > 0) {
        return tooClose(target, peer, needed);
      }
    }
    return null;
  }

  private static boolean winsAmongPeers(Deck candidate, List<Deck> nearby) {
    for (var other : nearby) {
      if (Math.abs(other.base().y() - candidate.base().y()) <= 1 && other.outranks(candidate)) {
        return false;
      }
    }
    return true;
  }

  private Stop tooClose(Deck target, Deck peer, long needed) {
    var unit = needed == 1 ? " block" : " blocks";
    return stop(
        target.base(),
        "The road is too close to "
            + peer.road().text()
            + ". Move it at least "
            + needed
            + unit
            + " farther away in height to pass over.");
  }

  /// A winner must supply all the layers of its strip. The losing road can give back an old upper
  /// layer, but it cannot set or clear a cell of the winning deck.
  private Stop checkBlocks(Position column, Deck winner) {
    if (!winner.road().equals(road)) {
      for (var at : writes.getOrDefault(column, List.of())) {
        if (at.y() <= winner.top().y() || !restoration.test(at, cells.get(at))) {
          return stop(
              at,
              "The road writes a column owned by "
                  + winner.road().text()
                  + ". Leave the winning road's column open and solve again.");
        }
      }
      lanes.join(column, winner.top());
      return null;
    }

    if (!joins.containsKey(column)) {
      return null;
    }
    boolean crossing = joins.get(column).stream().anyMatch(peer -> peer.strip().drive());
    for (long y = winner.base().y(); y <= winner.top().y(); y++) {
      var at = new Position(column.x(), y, column.z());
      if (!surface(cells.get(at), winner.strip(), crossing)) {
        return stop(
            at,
            "The winning road has a gap or the wrong surface here. Check the strip "
                + "paint and leave the meeting open, then solve again.");
      }
    }
    return null;
  }

  private static boolean surface(LoweredCell cell, RoadLanes.Strip strip, boolean crossing) {
    if (cell == null
        || cell.part().isEmpty()
        || strip.drive() && !RoadLanes.bearing(cell.state())
        || RoadCheck.air(cell.state())
        || RoadCheck.openWater(cell.state())
        || cell.state().block().equals("minecraft:lava")) {
      return false;
    }
    var part = cell.part().orElseThrow();
    var expected = strip.drive() ? SpatialClass.SURFACE : SpatialClass.EDGE;
    return part.role().spatialClass() == expected
        && strip.accepts(part.tag())
        && (!crossing || strip.paint().equals(part.tag()) || strip.step().equals(part.tag()));
  }

  /// The lowered top includes the extra step on the low side of a rise. Only a peer's own solve
  /// sees its actual blocks, so use the projected strip top for those columns.
  private Position top(Position column) {
    var winner = winners.get(column);
    return winner.road().equals(road)
        ? lanes.tops().getOrDefault(column, winner.top())
        : winner.top();
  }

  /// The winning top has to meet each peer's drive approaches within one step. Where the approach
  /// is itself shared, use its winner. An intervening median is never a lane.
  private Stop connections() {
    for (var entry : joins.entrySet()) {
      var column = entry.getKey();
      var surface = top(column);
      for (var peer : entry.getValue()) {
        if (!peer.strip().drive()) {
          continue;
        }
        var deck = approaches.get(peer.road());
        for (var neighbor : RoadLanes.neighbors(column)) {
          var approach = deck.get(neighbor);
          if (approach == null || !approach.strip().drive()) {
            continue;
          }
          var connected = joins.getOrDefault(neighbor, List.of()).contains(approach);
          var top = connected ? top(neighbor) : approach.top();
          if (Math.abs(top.y() - surface.y()) > 1) {
            return stop(
                surface,
                "The lane of "
                    + peer.road().text()
                    + " cannot meet this surface in one step. Adjust the heights or strip raises.");
          }
        }
      }
    }
    return null;
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  private Stop stop(Position at, String reason) {
    return new Stop(reason, new Box(at, at), new StopSubject(road, LINE));
  }
}
