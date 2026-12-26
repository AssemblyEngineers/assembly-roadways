package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Reconstruct the election from road members and the walked strips. A peer contributes its bare
/// deck heights, never a saved decision. Accepted blocks can establish physical contact only.
final class MeetingCheck {
  private static final Name LINE = new Name("line");

  private record Deck(Name road, long rank, Position base, RoadLanes.Strip strip, boolean step) {
    Position top() {
      return new Position(base.x(), base.y() + strip.raise() + (step ? 1 : 0), base.z());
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
  private final BiPredicate<Position, BlockState> vegetation;
  private final Function<Position, RoadCheck.WalkingSurface> localSurface;
  private final Map<Position, RoadMeeting.Column> records = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> peers = new LinkedHashMap<>();
  private final Map<Position, List<Position>> writes = new LinkedHashMap<>();
  private final Map<Position, Deck> winners = new LinkedHashMap<>();
  private final Map<Name, Map<Position, Deck>> approaches = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> joins = new LinkedHashMap<>();
  private final Map<Name, Element> roadPeers = new LinkedHashMap<>();
  private final Set<Name> driveRoads = new HashSet<>();
  private final long clear;

  MeetingCheck(
      Problem problem,
      Map<Position, LoweredCell> cells,
      RoadLanes lanes,
      RoadMeeting evidence,
      BiPredicate<Position, LoweredCell> restoration,
      BiPredicate<Position, BlockState> vegetation,
      Function<Position, RoadCheck.WalkingSurface> localSurface) {
    this.problem = problem;
    this.road = problem.element().name();
    this.cells = cells;
    this.lanes = lanes;
    this.evidence = evidence;
    this.restoration = restoration;
    this.vegetation = vegetation;
    this.localSurface = localSurface;
    if (lanes.footprint().values().stream().anyMatch(RoadLanes.Strip::drive)) {
      driveRoads.add(road);
    }
    clear =
        problem
            .setting(new Name("urban_infrastructure"), new Name("clear_over_road"))
            .integerOrDefault();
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
    var peerFailure = readPeers();
    if (peerFailure != null) {
      return peerFailure;
    }
    if (records.isEmpty()) {
      return null;
    }
    var writeFailure = indexWrites();
    if (writeFailure != null) {
      return writeFailure;
    }
    var rank = lanes.band(road).rank();
    for (var entry : records.entrySet()) {
      var column = entry.getKey();
      var target =
          new Deck(road, rank, entry.getValue().at(), lanes.footprint().get(column), false);
      var failure = elect(column, target, clear);
      if (failure != null) {
        return failure;
      }
    }

    for (var entry : winners.entrySet()) {
      var failure = checkBlocks(entry.getKey(), entry.getValue(), clear);
      if (failure != null) {
        return failure;
      }
    }
    return connections();
  }

  /// The surface must end at the tapered band. Clears and restorations can still lie outside it.
  private Stop indexWrites() {
    boolean tapered = lanes.band(road).tapered();
    for (var at : cells.keySet()) {
      var column = plan(at);
      var part = cells.get(at).part().orElse(null);
      if (tapered
          && !records.containsKey(column)
          && part != null
          && (part.role().spatialClass() == SpatialClass.SURFACE
              || part.role().spatialClass() == SpatialClass.EDGE)) {
        return stop(at, "The road places a surface outside its taper. Check the line and width.");
      }
      writes.computeIfAbsent(column, _ -> new ArrayList<>()).add(at);
    }
    return null;
  }

  /// Match the supplied active decks to the peer members. A removed or unreadable peer has no place
  /// in this election. Neither a peer's kit nor any of its saved files is available here.
  private Stop readPeers() {
    for (var peer : problem.peers(new Name("road"))) {
      roadPeers.put(peer.name(), peer);
      var band = lanes.band(peer.name());
      if (band == null || band.invalid() != null) {
        continue;
      }
      var positions = evidence.peers().get(peer.name());
      if (positions == null) {
        return stop(
            peer.positions(LINE).getFirst(),
            "The road omits the deck of "
                + peer.name().text()
                + ". Check both lines and solve again.");
      }
      var failure = indexPeer(peer, band, positions);
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// Match the peer's bare heights to the independently walked band, then index its full deck.
  private Stop indexPeer(Element peer, RoadBand band, List<Position> positions) {
    var footprint = band.footprint();
    var columns = new LinkedHashMap<Position, Deck>();
    long rank = band.rank();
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
      columns.put(column, new Deck(peer.name(), rank, at, strip, false));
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
    var stepFailure = addSteps(peer.name(), columns);
    if (stepFailure != null) {
      return stepFailure;
    }
    approaches.put(peer.name(), columns);
    if (footprint.values().stream().anyMatch(RoadLanes.Strip::drive)) {
      driveRoads.add(peer.name());
    }
    for (var entry : columns.entrySet()) {
      peers.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>()).add(entry.getValue());
    }
    return null;
  }

  /// Only the one extra layer above the raised strip can be a peer's climbing step.
  private Stop addSteps(Name name, Map<Position, Deck> columns) {
    for (var at : evidence.peerSteps().getOrDefault(name, List.of())) {
      var column = plan(at);
      var deck = columns.get(column);
      if (deck == null || deck.step() || at.y() != deck.top().y() + 1) {
        return stop(
            at,
            "The step of "
                + name.text()
                + " does not match its deck. "
                + "Check the line and strip raises and solve again.");
      }
      columns.put(column, new Deck(name, deck.rank(), deck.base(), deck.strip(), true));
    }
    return null;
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
  private Stop checkBlocks(Position column, Deck winner, long clear) {
    if (!winner.road().equals(road)) {
      for (var at : writes.getOrDefault(column, List.of())) {
        var cell = cells.get(at);
        if (covers(at)
            || !(restoration.test(at, cell) || vegetationClear(column, at, cell, winner, clear))) {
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

    if (!joins.containsKey(column) && !lanes.band(road).tapered()) {
      return null;
    }
    boolean crossing =
        joins.getOrDefault(column, List.of()).stream().anyMatch(peer -> peer.strip().drive());
    for (long y = winner.base().y(); y <= winner.top().y(); y++) {
      var at = new Position(column.x(), y, column.z());
      var strip = winner.strip();
      var cell = cells.get(at);
      if (!surface(cell, strip, crossing)
          || lanes.band(road).tapered()
              && !crossing
              && y == winner.top().y()
              && strip.marking() != null
              && !strip.marking().equals(cell.part().orElseThrow().tag())) {
        return stop(
            at,
            "The winning road has a gap or the wrong surface here. Check the strip "
                + "paint and leave the meeting open, then solve again.");
      }
    }
    return null;
  }

  /// A tree can extend through this column from a different road's clearance. Only a guarded
  /// removal outside the winner's full envelope and every separate pass-over can be shared.
  private boolean vegetationClear(
      Position column, Position at, LoweredCell cell, Deck winner, long clear) {
    if (cell.part().isPresent()
        || !RoadCheck.air(cell.state())
        || reserved(winner, at.y(), clear)
        || !vegetation.test(at, evidence.guardedClears().get(at))) {
      return false;
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var peer : nearby) {
      if (!joins.getOrDefault(column, List.of()).contains(peer)
          && winsAmongPeers(peer, nearby)
          && reserved(peer, at.y(), clear)) {
        return false;
      }
    }
    return true;
  }

  /// Reserve an extra layer only for a confirmed step or a possible low side of a rise when the
  /// first solve has no accepted blocks at this column.
  private boolean reserved(Deck deck, long y, long clear) {
    if (y < deck.base().y()) {
      return false;
    }
    var top = deck.top();
    var states = evidence.surfaces().get(deck.road());
    var step = new Position(top.x(), top.y() + 1, top.z());
    if (states != null && states.containsKey(new Position(top.x(), y, top.z()))) {
      return true;
    }
    boolean extra =
        states == null || !states.containsKey(top) ? couldStep(deck) : states.containsKey(step);
    return y - top.y() <= clear + (extra ? 1 : 0);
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

  /// The lowered top includes the extra step on the low side of a rise. Use a peer's design height
  /// for the nominal clearance test, independently of any accepted surface evidence.
  private Position top(Position column) {
    var winner = winners.get(column);
    return winner.road().equals(road)
        ? lanes.tops().getOrDefault(column, winner.top())
        : winner.top();
  }

  /// Only the elected deck occupies its layers. A separate pass-over can cover another height in
  /// the same column. A moved or removed road may have no current column at a former meeting.
  boolean covers(Position at) {
    var column = plan(at);
    var winner = winners.get(column);
    if (winner != null && at.y() >= winner.base().y() && at.y() <= top(column).y()) {
      return true;
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var candidate : nearby) {
      if (joins.getOrDefault(column, List.of()).contains(candidate)) {
        continue;
      }
      if (at.y() >= candidate.base().y()
          && at.y() <= candidate.top().y()
          && winsAmongPeers(candidate, nearby)) {
        return true;
      }
    }
    return false;
  }

  boolean writesDeck(Position at) {
    var column = plan(at);
    var winner = winners.get(column);
    return winner != null
        && road.equals(winner.road())
        && at.y() >= winner.base().y()
        && at.y() <= top(column).y();
  }

  /// Find the route whose headroom contains this layer, including a separate passing deck or a peer
  /// that remains after this road moves away. Count the actual step above a raised strip.
  Position clearanceBase(Position at) {
    var column = plan(at);
    var winner = winners.get(column);
    if (winner != null && needsClearance(winner) && aboveDeck(at, clearanceTop(winner))) {
      return winner.base();
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var candidate : nearby) {
      if (needsClearance(candidate)
          && !joins.getOrDefault(column, List.of()).contains(candidate)
          && winsAmongPeers(candidate, nearby)
          && aboveDeck(at, candidate.top())) {
        return candidate.base();
      }
    }
    return null;
  }

  /// Where there is no drive strip, the walk itself is the route. A curb or a sidewalk beside a
  /// drive does not reserve the lane's headroom.
  private boolean needsClearance(Deck deck) {
    return deck.strip().drive() || deck.strip().use() == 2 && !driveRoads.contains(deck.road());
  }

  /// A local walk can have its own step even though the drive tops omit this strip.
  private Position clearanceTop(Deck deck) {
    var top = top(plan(deck.base()));
    if (!road.equals(deck.road()) || deck.strip().drive()) {
      return top;
    }
    var step = new Position(top.x(), top.y() + 1, top.z());
    var cell = cells.get(step);
    return surface(cell, deck.strip(), false)
            && cell.part().orElseThrow().tag().equals(deck.strip().step())
        ? step
        : top;
  }

  private boolean aboveDeck(Position at, Position top) {
    return at.y() > top.y() && at.y() - top.y() <= clear;
  }

  /// A continued plant clear needs the same captured vegetation and any explicit guard.
  boolean guardedVegetation(Position at, BlockState original) {
    return original.equals(evidence.guardedClears().getOrDefault(at, original))
        && vegetation.test(at, original);
  }

  boolean joins(Position at, Name name) {
    for (var peer : joins.getOrDefault(plan(at), List.of())) {
      if (peer.road().equals(name) && at.y() >= peer.base().y() && at.y() <= peer.top().y()) {
        return true;
      }
    }
    return false;
  }

  boolean roadExists(Name name) {
    return road.equals(name) || roadPeers.containsKey(name);
  }

  boolean departing(Name name) {
    var peer = roadPeers.get(name);
    var remove = new Name("remove");
    return peer != null && peer.has(remove) && peer.choice(remove) == 1;
  }

  /// The winning top has to meet each peer's drive approaches within one step. Where the approach
  /// is itself shared, use its winner. An intervening median is never a lane.
  private Stop connections() {
    var contacts = new LinkedHashMap<Name, Map<Position, Deck>>();
    for (var entry : joins.entrySet()) {
      var column = entry.getKey();
      var winner = winners.get(column);
      if (winner.strip().drive()
          && (lanes.lost(column) || !lanes.footprint().get(column).drive())) {
        var failure = approachSteps(column, winner, road);
        if (failure != null) {
          return failure;
        }
      }
      for (var peer : entry.getValue()) {
        contacts.computeIfAbsent(peer.road(), _ -> new LinkedHashMap<>()).put(column, peer);
        if (!winner.strip().drive()) {
          continue;
        }
        var failure = approachSteps(column, winner, peer.road());
        if (failure != null) {
          return failure;
        }
      }
    }
    var failure = mouths(contacts);
    if (failure != null) {
      return failure;
    }
    var zones = lanes.band(road).approaches();
    var partners = new HashSet<Name>();
    for (var zone : zones) {
      partners.add(zone.partner());
    }
    for (var zone : zones) {
      var sealed = sealedDrive(zone, partners);
      if (sealed != null) {
        return stop(
            sealed,
            "A drive strip ends inside the taper without an opening. "
                + "Open the median or adjust the strips so the lane can reach another drive surface.");
      }
    }
    return null;
  }

  /// Start at each designed drive in this approach, then follow actual winners. A road through a
  /// median can open a route, but neighboring sealed strips cannot supply one for each other.
  private Position sealedDrive(RoadBand.Approach zone, Set<Name> partners) {
    var visited = new HashSet<Position>();
    for (var start : zone.local()) {
      var strip = lanes.footprint().get(start);
      if (strip == null || !strip.drive() || !visited.add(start)) {
        continue;
      }
      if (!reachesExit(start, zone, visited, partners)) {
        return top(start);
      }
    }
    return null;
  }

  /// Flood each component once. A side road through the continuation's median must still reach a
  /// designed lane of that continuation or leave both road footprints.
  private boolean reachesExit(
      Position start, RoadBand.Approach zone, Set<Position> visited, Set<Name> partners) {
    var queue = new ArrayDeque<Deck>();
    queue.add(winners.get(start));
    var continuation = approaches.get(zone.partner());
    boolean open = false;
    while (!queue.isEmpty()) {
      var surface = queue.remove();
      for (var next : RoadLanes.neighbors(plan(surface.base()))) {
        var neighbor = winners.get(next);
        if (neighbor != null) {
          if (zone.local().contains(next)) {
            follow(surface, neighbor, next, visited, queue);
          }
          continue;
        }

        var member = continuation.get(next);
        if (member == null || Math.abs(member.base().y() - surface.base().y()) > 1) {
          open |= leavesRoad(surface, next, partners);
        } else if (zone.continuation().contains(next)) {
          var actual = projected(next, member);
          if (member.strip().drive()) {
            open |= meets(surface, actual);
          } else {
            follow(surface, actual, next, visited, queue);
          }
        }
      }
    }
    return open;
  }

  /// Walk only an elected drive at a reachable height. A failed side can still be reached through
  /// another neighbor, so mark the column only after its step passes.
  private void follow(
      Deck surface, Deck neighbor, Position next, Set<Position> visited, ArrayDeque<Deck> queue) {
    if (neighbor.strip().drive() && !visited.contains(next) && meets(surface, neighbor)) {
      visited.add(next);
      queue.add(neighbor);
    }
  }

  /// A separate pass-over or a raised border cannot carry a drive out. Use the elected approach at
  /// the neighboring column and the same physical step test as at a shared surface.
  private boolean leavesRoad(Deck surface, Position next, Set<Name> partners) {
    Deck side = null;
    for (var peer : peers.getOrDefault(next, List.of())) {
      if (Math.abs(surface.base().y() - peer.base().y()) > 1) {
        continue;
      }
      // A side road drawn over the opposite continuation is still inside that continuation.
      if (partners.contains(peer.road())) {
        return false;
      }
      if (peer.strip().drive() && (side == null || peer.outranks(side))) {
        side = peer;
      }
    }
    return side != null && meets(surface, projected(next, side));
  }

  /// A lane that ends on a sidewalk must reach another drive surface. Check each connected overlap
  /// separately so a crossing elsewhere cannot excuse a short approach.
  private Stop mouths(Map<Name, Map<Position, Deck>> contacts) {
    if (lanes.footprint().values().stream().noneMatch(RoadLanes.Strip::drive)) {
      return null;
    }
    for (var entry : contacts.entrySet()) {
      var peer = entry.getKey();
      if (approaches.get(peer).values().stream().noneMatch(deck -> deck.strip().drive())) {
        continue;
      }
      var visited = new HashSet<Position>();
      for (var column : entry.getValue().keySet()) {
        if (visited.add(column)) {
          var failure = mouth(column, entry.getValue(), visited);
          if (failure != null) {
            return failure;
          }
        }
      }
    }
    return null;
  }

  private Stop mouth(Position first, Map<Position, Deck> overlap, Set<Position> visited) {
    var queue = new ArrayDeque<Position>();
    queue.add(first);
    Position shortEnd = null;
    Name entering = null;
    boolean connected = false;
    while (!queue.isEmpty()) {
      var column = queue.remove();
      var peer = overlap.get(column);
      boolean ownDrive = lanes.footprint().get(column).drive();
      boolean peerDrive = peer.strip().drive();
      if (ownDrive && peerDrive) {
        connected = true;
      } else if (ownDrive || peerDrive) {
        shortEnd = column;
        entering = ownDrive ? road : peer.road();
        var other = ownDrive ? peer.road() : road;
        connected |= touchesDrive(column, other);
      }
      for (var next : RoadLanes.neighbors(column)) {
        if (overlap.containsKey(next) && visited.add(next)) {
          queue.add(next);
        }
      }
    }
    if (connected || shortEnd == null) {
      return null;
    }
    var other = entering.equals(road) ? overlap.get(shortEnd).road() : road;
    if (throughTaper(shortEnd, entering, other)) {
      return null;
    }
    return stop(
        top(shortEnd),
        "The lane of "
            + entering.text()
            + " ends short of the lanes of "
            + other.text()
            + ". Extend the lane"
            + direction(shortEnd, entering, overlap)
            + " until the drive surfaces meet.");
  }

  /// A jagged end can split the shared columns even while the wider drive continues along a column
  /// of its own. Follow only the entering lane's selected taper to a real drive contact.
  private boolean throughTaper(Position first, Name entering, Name other) {
    var band = lanes.band(entering);
    if (!band.tapersInto(first, other)) {
      return false;
    }
    var queue = new ArrayDeque<Position>();
    var visited = new HashSet<Position>();
    visited.add(first);
    queue.add(first);
    while (!queue.isEmpty()) {
      var at = queue.remove();
      var surface = approach(at, entering);
      for (var next : RoadLanes.neighbors(at)) {
        var across = approach(next, other);
        if (across != null && meets(surface, across)) {
          return true;
        }
        if (!band.tapersInto(next, other) || visited.contains(next)) {
          continue;
        }
        var along = approach(next, entering);
        if (along != null && meets(surface, along)) {
          visited.add(next);
          queue.add(next);
        }
      }
    }
    return false;
  }

  /// Use known walking heights and the same low-side step allowance as ordinary approaches.
  private boolean meets(Deck a, Deck b) {
    if (Math.abs(a.base().y() - b.base().y()) > 1) {
      return false;
    }
    var first = walkingSurface(a);
    var second = walkingSurface(b);
    if (first == null || second == null) {
      return mayMeet(a, first, b, second);
    }
    return Math.abs(first.height() - second.height()) <= 32;
  }

  private boolean touchesDrive(Position column, Name other) {
    var winner = winners.get(column);
    for (var next : RoadLanes.neighbors(column)) {
      var approach = approach(next, other);
      if (approach != null
          && approach.strip().drive()
          && Math.abs(approach.base().y() - winner.base().y()) <= 1) {
        return true;
      }
    }
    return false;
  }

  /// A single incoming side fixes the direction of extension. A bend or a wide mouth may have
  /// several possible approaches, in which case name the two roads without guessing a direction.
  private String direction(Position column, Name entering, Map<Position, Deck> overlap) {
    Position incoming = null;
    for (var next : RoadLanes.neighbors(column)) {
      if (!overlap.containsKey(next) && approach(next, entering) != null) {
        if (incoming != null) {
          return "";
        }
        incoming = next;
      }
    }
    if (incoming == null) {
      return "";
    }
    if (incoming.x() != column.x()) {
      return incoming.x() < column.x() ? " east" : " west";
    }
    return incoming.z() < column.z() ? " south" : " north";
  }

  /// Follow the actual winner at each side of a meeting, including a peer's earlier loss. An
  /// entering lane may end on the curb immediately beside the other road's drive strip.
  private Stop approachSteps(Position column, Deck winner, Name entering) {
    for (var neighbor : RoadLanes.neighbors(column)) {
      var approach = approach(neighbor, entering);
      if (approach == null || !approach.strip().drive()) {
        continue;
      }
      var first = walkingSurface(winner);
      var second = walkingSurface(approach);
      if (first != null && second != null) {
        if (Math.abs(first.height() - second.height()) <= 32) {
          continue;
        }
      } else if (mayMeet(winner, first, approach, second)) {
        continue;
      }
      var at = first == null ? winner.top() : first.at();
      if (entering.equals(road)) {
        return stop(
            at,
            "Neighboring lane columns step by more than one block. "
                + "Adjust the heights or strip raises.");
      }
      return stop(
          at,
          "The lane of "
              + entering.text()
              + " cannot meet this surface in one step. Adjust the heights or strip raises.");
    }
    return null;
  }

  /// A missing kit cannot establish an extra layer. Defer a two-cell difference only where the
  /// lower road actually rises beside that column and its step could occupy the intervening cell. A
  /// known low-side step is already part of the occupied height on a first solve.
  private boolean mayMeet(
      Deck first, RoadCheck.WalkingSurface a, Deck second, RoadCheck.WalkingSurface b) {
    long firstY = a == null ? first.top().y() : a.at().y();
    long secondY = b == null ? second.top().y() : b.at().y();
    long difference = firstY - secondY;
    if (Math.abs(difference) <= 1) {
      return true;
    }
    if (Math.abs(difference) != 2 || (difference < 0 ? a : b) != null) {
      return false;
    }
    return couldStep(difference < 0 ? first : second);
  }

  private boolean couldStep(Deck lower) {
    var deck = approaches.get(lower.road());
    if (deck == null) {
      return false;
    }
    for (var neighbor : RoadLanes.neighbors(plan(lower.base()))) {
      var beside = deck.get(neighbor);
      if (beside != null && beside.top().y() == lower.top().y() + 1) {
        return true;
      }
    }
    return false;
  }

  private Deck approach(Position column, Name entering) {
    if (entering.equals(road)) {
      var strip = lanes.footprint().get(column);
      return strip != null && strip.drive() ? winners.get(column) : null;
    }
    var deck = approaches.get(entering).get(column);
    if (deck == null || !deck.strip().drive()) {
      return null;
    }
    return projected(column, deck);
  }

  /// Elect the surface at the member's elevation, including a drive that opens a median.
  private Deck projected(Position column, Deck deck) {
    if (joins.getOrDefault(column, List.of()).contains(deck)) {
      return winners.get(column);
    }
    var winner = deck;
    for (var other : peers.getOrDefault(column, List.of())) {
      if (Math.abs(other.base().y() - deck.base().y()) <= 1 && other.outranks(winner)) {
        winner = other;
      }
    }
    return winner;
  }

  /// The first road to solve cannot read the other kit. Until that road has current accepted
  /// states, defer fractional comparisons. An extra bearing layer is the low side of a step.
  private RoadCheck.WalkingSurface walkingSurface(Deck deck) {
    var column = plan(deck.base());
    if (deck.road().equals(road)) {
      return localSurface.apply(lanes.tops().getOrDefault(column, deck.top()));
    }
    var states = evidence.surfaces().get(deck.road());
    if (states == null) {
      return null;
    }
    var at = deck.top();
    var step = new Position(at.x(), at.y() + 1, at.z());
    var extra = states.get(step);
    if (extra != null && RoadLanes.bearing(extra)) {
      return RoadCheck.walkingSurface(step, extra, states.get(at));
    }
    var state = states.get(at);
    if (state == null || !RoadLanes.bearing(state)) {
      return null;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    return RoadCheck.walkingSurface(at, state, states.get(below));
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  private Stop stop(Position at, String reason) {
    return new Stop(reason, new Box(at, at), new StopSubject(road, LINE));
  }
}
