package roadways.authoring;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import roadways.authoring.RoadConnections.Passage;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.RouteEndpoints.Deck;

/// A proposed road has no kit or final name. Compare the fitted strips with the verified named
/// decks, using the saved occupied layers where a named road supplies a surface.
final class RouteConnections {
  private final RouteRequest request;
  private final RoadDeck deck;
  private final Map<String, Deck> roads;
  private final List<RoadTapers.Approach> approaches;
  private final Map<Position, Column> local = new LinkedHashMap<>();
  private final boolean drives;

  RouteConnections(
      RouteRequest request,
      RoadDeck deck,
      Map<String, Deck> roads,
      List<RoadTapers.Approach> approaches) {
    this.request = request;
    this.deck = deck;
    this.roads = roads;
    this.approaches = approaches;
    drives = deck.strips().stream().anyMatch(strip -> strip.use() == Use.DRIVE);
    for (var column : deck.columns()) {
      local.put(GroundWire.column(column.at()), column);
    }
  }

  /// A pass-over contributes no contacts. Keep each named road's overlap separate, even when both
  /// roads share a column and one has surrendered it.
  void check(List<Integer> support, Set<Position> rails) {
    boolean hanging = support.stream().anyMatch(kind -> kind != 0);
    for (var peer : roads.values()) {
      var overlap = new LinkedHashSet<Position>();
      int index = 0;
      for (var entry : local.entrySet()) {
        if ((index++ & 255) == 0) {
          request.poll();
        }
        var key = entry.getKey();
        var saved = peer.columns().get(key);
        if (saved == null || !joins(entry.getValue(), saved)) {
          continue;
        }
        overlap.add(key);
        if (drives && peer.drives()) {
          steps(peer, key);
        }
        if (hanging || peer.detail().stations().get(saved.station()).support() != 0) {
          walk(peer, key, rails);
        }
      }
      if (drives && peer.drives()) {
        mouths(peer, overlap);
      }
    }
    for (var approach : approaches) {
      taper(approach);
    }
  }

  private static boolean joins(Column own, RoadDetail.Column peer) {
    return Math.abs(own.at().y() - peer.at().y()) <= 1;
  }

  private boolean drive(Position key) {
    var column = local.get(key);
    return column != null && column.strip().use() == Use.DRIVE;
  }

  private static boolean drive(Deck peer, Position key) {
    var column = peer.columns().get(key);
    return column != null && column.use() == Use.DRIVE.ordinal();
  }

  /// Compare each possible winning drive to the opposite approach. A local drive can replace a
  /// named border at the contact, even when the named drive is one column farther along.
  private void steps(Deck peer, Position key) {
    if (!drive(key) && !drive(peer, key)) {
      return;
    }
    for (var next : RoadLanes.neighbors(key)) {
      if (drive(key) && drive(peer, next) && joins(local.get(key), peer.columns().get(next))) {
        step(peer, key, next);
      }
      if (drive(peer, key) && drive(next) && joins(local.get(next), peer.columns().get(key))) {
        step(peer, next, key);
      }
    }
  }

  /// Use the saved top at the named approach. Where two drives overlap, the future follower's name
  /// or the other type's rank can still affect the winner.
  private void step(Deck peer, Position localKey, Position peerKey) {
    var own = local.get(localKey);
    if (Math.abs(own.top() - peer.top(peerKey)) > 1) {
      throw new RouteMeasure.Rejected(
          own.at(),
          "the lane cannot meet road "
              + peer.name().text()
              + " in one step because the height changes by more than one block. Adjust the heights or strip raises");
    }
  }

  /// Either road can supply the walk. The crossing must have a usable top on the other road,
  /// including where a drive or border takes the place of a walking strip.
  private void walk(Deck peer, Position key, Set<Position> rails) {
    var own = local.get(key);
    var saved = peer.columns().get(key);
    boolean localWalk = !drives && own.strip().use() == Use.WALK;
    boolean namedWalk = !peer.drives() && saved.use() == Use.WALK.ordinal();
    if (localWalk
        && !rails.contains(new Position(key.x(), own.top() + 1, key.z()))
        && !walkable(peer, key, own)) {
      blockedWalk(peer, own);
    }
    if (namedWalk && own.strip().use() != Use.WALK) {
      boolean travel = own.strip().use() == Use.DRIVE;
      if (!RoadConnections.walkableCrossing(travel, false, false, own.top() != own.at().y())
          || Math.abs(own.top() - saved.at().y()) > 1) {
        blockedWalk(peer, own);
      }
    }
  }

  /// A saved wall can occupy just one layer. Use the finished material as well as the strip height,
  /// and keep the ordinary rule for a flush, bearing border.
  private boolean walkable(Deck peer, Position key, Column own) {
    var saved = peer.columns().get(key);
    var cell = peer.tops().get(key);
    if (cell == null) {
      return false;
    }
    boolean walk = saved.use() == Use.WALK.ordinal();
    boolean travel = saved.use() == Use.DRIVE.ordinal() || walk && !peer.drives();
    long top = cell.at().y();
    return RoadConnections.walkableCrossing(travel, false, walk, top != saved.at().y())
        && RoadConnections.walkableBlock(cell.target())
        && Math.abs(top - own.top()) <= 1;
  }

  private static void blockedWalk(Deck peer, Column own) {
    throw new RouteMeasure.Rejected(
        own.at(),
        "the crossing with "
            + peer.name().text()
            + " blocks the walk. Check the border, paint and step heights");
  }

  private void mouths(Deck peer, Set<Position> overlap) {
    var end =
        RoadConnections.shortMouth(
            overlap,
            this::drive,
            key -> drive(peer, key),
            (key, own) -> touches(peer, key, own),
            (key, own) -> own && tapersInto(peer, key));
    if (end != null) {
      var entering = end.local() ? deck.name() : peer.name();
      var other = end.local() ? peer.name() : deck.name();
      throw new RouteMeasure.Rejected(
          local.get(end.at()).at(),
          "the lane of "
              + entering.text()
              + " ends short of the lanes of "
              + other.text()
              + ". Extend the lane until the drive surfaces meet");
    }
  }

  private boolean touches(Deck peer, Position key, boolean own) {
    for (var next : RoadLanes.neighbors(key)) {
      if (own && drive(peer, next) && joins(local.get(key), peer.columns().get(next))) {
        return true;
      }
      if (!own && drive(next) && joins(local.get(next), peer.columns().get(key))) {
        return true;
      }
    }
    return false;
  }

  /// A jagged end can split the overlap. The taper's individual drive components are checked below,
  /// so only a selected partner can supply this exception.
  private boolean tapersInto(Deck peer, Position key) {
    int station = local.get(key).station();
    return deck.taperedEnd(station).isPresent()
        && approaches.stream()
            .anyMatch(approach ->
                approach.partner().equals(peer.name())
                    && approach.includes(station, deck.stations().size() - 1));
  }

  private void taper(RoadTapers.Approach approach) {
    var peer = roads.get(approach.partner().text());
    var zone = new LinkedHashSet<Position>();
    for (var entry : local.entrySet()) {
      if (approach.includes(entry.getValue().station(), deck.stations().size() - 1)) {
        zone.add(entry.getKey());
      }
    }
    var sealed =
        RoadConnections.sealedDrive(zone, this::drive, (at, next) -> passage(peer, zone, at, next));
    if (sealed != null) {
      throw new RouteMeasure.Rejected(
          local.get(sealed).at(),
          "a drive strip ends inside the taper to "
              + peer.name().text()
              + " without an opening. Open the median or adjust the strips");
    }
  }

  private Passage passage(Deck peer, Set<Position> zone, Position at, Position next) {
    var here = local.get(at);
    if (local.containsKey(next)) {
      return zone.contains(next) && drive(next) && Math.abs(here.top() - local.get(next).top()) <= 1
          ? Passage.DRIVE
          : Passage.BLOCKED;
    }
    var saved = peer.columns().get(next);
    if (saved != null
        && drive(peer, next)
        && joins(here, saved)
        && Math.abs(here.top() - peer.top(next)) <= 1) {
      return Passage.EXIT;
    }
    return Passage.BLOCKED;
  }
}
