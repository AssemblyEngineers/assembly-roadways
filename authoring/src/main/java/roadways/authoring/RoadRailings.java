package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntPredicate;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

/// Paint the two outside offset walks, leaving shared edges and approaches open.
final class RoadRailings {
  private static final Name RAILING = new Name("railing");
  private static final Name LIMIT = new Name("standing_rail_limit");
  private static final Name TUNNEL = new Name("tunnel_railings");

  private RoadRailings() {}

  /// Read the type once for the bare deck and its tapered and elected copies.
  static Rule rule(Element type, Position start) {
    long limit = type.has(LIMIT) ? type.integer(LIMIT) : 0;
    if (limit < 0) {
      throw new Refusal(
          new StopSubject(type.name(), LIMIT),
          start,
          "The standing railing limit cannot be negative.");
    }
    return new Rule(limit, type.has(TUNNEL) && type.choice(TUNNEL) == 1);
  }

  /// Count the entire standing run before deciding to rail it. A tunnel without railings breaks the
  /// run. Apply openings and ownership to the resulting stations separately.
  record Rule(long limit, boolean tunnels) {
    BitSet stations(int count, IntUnaryOperator support) {
      return stations(count, support, new BitSet());
    }

    /// A written or offered bridge can rail a standing bank.
    BitSet stations(int count, IntUnaryOperator support, BitSet banks) {
      var railed = new BitSet(count);
      int previous = -1;
      for (int i = 0; i < count; i++) {
        int code = support.applyAsInt(i);
        if (!requiresRail(code, banks.get(i))) {
          if (code == 3) {
            previous = -1;
          }
          continue;
        }
        if (previous >= 0 && i - previous - 1 <= limit) {
          railed.set(previous + 1, i);
        }
        railed.set(i);
        previous = i;
      }
      return railed;
    }

    private boolean requiresRail(int code, boolean bank) {
      return code == 0 ? bank : code != 3 || tunnels;
    }

    /// An unsolved successor may extend beyond the capture. Read only the stations that can
    /// determine a candidate's rail, sharing surveys across both rims and adjacent candidates.
    IntPredicate peerStations(RoadDeck peer, RoadGround ground) {
      var points = peer.stations();
      var banks = ground.peerBanks(peer);
      var supports = new HashMap<Integer, Integer>();
      IntUnaryOperator support =
          i -> supports.computeIfAbsent(i, station -> ground.peerSupport(points.get(station)));
      return i -> railedAt(i, points.size(), support, banks);
    }

    /// A standing candidate needs a rail on each side within one shared budget.
    boolean railedAt(int station, int count, IntUnaryOperator support, BitSet banks) {
      int code = support.applyAsInt(station);
      if (requiresRail(code, banks.get(station))) {
        return true;
      }
      if (code != 0 || limit == 0 || station == 0 || station == count - 1) {
        return false;
      }

      // The nearer end can rule out a rail before we need any survey on the far side.
      int direction = station <= count - 1 - station ? -1 : 1;
      var near = boundary(station, direction, count, limit, support, banks);
      if (near.distance < 0) {
        return false;
      }
      var far = boundary(station, -direction, count, limit - near.distance + 1, support, banks);
      if (far.distance < 0) {
        return false;
      }

      // Only an unresolved boundary that can still close the run needs more evidence.
      if (near.missing != null) {
        throw near.missing;
      }
      if (far.missing != null) {
        throw far.missing;
      }
      return true;
    }

    /// A missing survey gives the nearest possible rail. A negative distance rules out a rail.
    private record Boundary(int distance, @Nullable Refusal missing) {}

    /// Stop at the first rail, an open tunnel, the end of the road or the remaining limit.
    private Boundary boundary(
        int station,
        int direction,
        int count,
        long budget,
        IntUnaryOperator support,
        BitSet banks) {
      for (int i = station + direction; i >= 0 && i < count; i += direction) {
        int distance = Math.abs(i - station);
        if (distance > budget) {
          break;
        }
        int code;
        try {
          code = support.applyAsInt(i);
        } catch (Refusal missing) {
          return new Boundary(distance, missing);
        }
        if (requiresRail(code, banks.get(i))) {
          return new Boundary(distance, null);
        }
        if (code != 0) {
          break;
        }
      }
      return new Boundary(-1, null);
    }
  }

  /// The railing occupies a distinct body layer above the painted surface, including its step.
  static Map<Position, Part> paint(
      Problem problem, Element type, RoadMeetings meetings, RoadGround ground) {
    var deck = meetings.deck();
    var result = new LinkedHashMap<Position, Part>();
    if (deck == null) {
      return result;
    }
    var name = type.has(RAILING) ? type.name(RAILING) : RAILING;
    var kit = problem.element().kitOrDefault(RoadSurface.KIT);
    var railed = ground.railed();
    if (railed.isEmpty()) {
      return result;
    }
    var geometry = new Rim(deck, meetings.winningFaces());
    for (var column : deck.ownedColumns()) {
      if (!railed.get(column.station()) || !geometry.rails(column)) {
        continue;
      }
      requireRoom(deck, column);
      var at = above(column);
      if (at.y() > problem.bounds().max().y() || at.y() > Solved.MAX_HEIGHT) {
        throw new Refusal(
            new StopSubject(deck.name(), new Name("line")),
            at,
            "The railing leaves the site here. Lower the road or its raised strip.");
      }
      result.put(at, Part.of(RoadForms.role(3), name.text(), kit.role(name)));
    }
    if (!result.isEmpty() && deck.strips().stream().noneMatch(strip -> strip.use() == Use.DRIVE)) {
      requireWalk(deck, result.keySet());
    }
    return result;
  }

  /// A taper can change the available width at each station without changing the requested strip.
  private record RailedSection(long width, Set<Long> offsets) {
    long clear() {
      return width - offsets.size();
    }
  }

  /// Report the narrowest railed section of each walk. A bend can give several cells the same
  /// offset. Count that offset only once, and only where the final placement actually has a rail.
  static void warnAboutWidth(StringBuilder summary, RoadDeck deck, Map<Position, Part> parts) {
    var occupied = new LinkedHashMap<Name, Map<Integer, RailedSection>>();
    for (var column : deck.ownedColumns()) {
      var strip = column.strip();
      if (strip.use() != Use.WALK) {
        continue;
      }
      var part = parts.get(above(column));
      if (part != null && part.role().equals(RoadForms.role(3))) {
        occupied
            .computeIfAbsent(strip.name(), ignored -> new LinkedHashMap<>())
            .computeIfAbsent(
                column.station(), ignored -> new RailedSection(strip.width(), new HashSet<>()))
            .offsets()
            .add(column.offset());
      }
    }

    for (var strip : deck.strips()) {
      var sections = occupied.get(strip.name());
      if (sections == null) {
        continue;
      }
      long clear = sections.values().stream().mapToLong(RailedSection::clear).min().orElseThrow();
      summary
          .append("\nWarning. Road ")
          .append(deck.name().text())
          .append(" requests ")
          .append(RoadSummary.blocks(strip.width()))
          .append(" on walk strip ")
          .append(strip.name().text())
          .append(". The railing leaves ")
          .append(RoadSummary.blocks(clear))
          .append(" clear.");
    }
  }

  /// Check a proposed deck before a following road and its kit exist. Use the ordinary exposed
  /// rims, room and walk checks. Only verified named surfaces can open an edge.
  static Set<Position> exposedRails(
      RoadDeck deck, List<Integer> support, Map<Position, List<RoadMeetings.Face>> faces) {
    var railed = deck.railRule().stations(support.size(), support::get);
    if (support.stream().allMatch(code -> code == 0)) {
      return Set.of();
    }
    var rails = new HashSet<Position>();
    if (!railed.isEmpty()) {
      var geometry = new Rim(deck, faces);
      for (var column : deck.ownedColumns()) {
        if (railed.get(column.station()) && geometry.rails(column)) {
          requireRoom(deck, column);
          rails.add(above(column));
        }
      }
    }
    if (deck.strips().stream().noneMatch(strip -> strip.use() == Use.DRIVE)) {
      requireWalk(deck, rails, true);
    }
    return rails;
  }

  /// A raised edge can put the rail more than one layer above the winning base. Include that base
  /// in the election without adding a foreign placement to the keeper's working history.
  static void includePeerBases(
      RoadMeetings meetings, Set<Position> relevant, Set<Position> inspected) {
    if (relevant.isEmpty()) {
      return;
    }
    for (var peer : meetings.others()) {
      for (var column : peer.columns()) {
        if (column.top() > column.at().y() && relevant.contains(above(column))) {
          inspected.add(column.at());
        }
      }
    }
  }

  /// Confirm a successor's upper layer from its exact winning base, offset walk and first survey.
  /// The earlier keeper retains the claim. Only the successor resolves kit paint.
  static Set<Position> reservePeers(
      RoadMeetings meetings,
      Map<Name, Element> types,
      RoadHistory history,
      Set<Position> relevant,
      Map<Position, Name> coverage) {
    var rails = new LinkedHashSet<Position>();
    if (relevant.isEmpty()) {
      return rails;
    }
    Map<Position, List<RoadMeetings.Face>> winners = null;
    RoadGround ground = null;
    for (var peer : meetings.others()) {
      if (!types.containsKey(peer.name())) {
        continue;
      }
      Rim geometry = null;
      IntPredicate railed = null;
      for (var column : peer.columns()) {
        var at = above(column);
        if (!relevant.contains(at)
            || coverage.containsKey(at)
            || !peer.name().equals(coverage.get(column.at()))) {
          continue;
        }
        if (winners == null) {
          winners = meetings.winningFaces();
          ground = history.peerGround();
        }
        if (geometry == null) {
          geometry = new Rim(peer, winners);
        }
        if (!geometry.rails(column)) {
          continue;
        }
        if (railed == null) {
          railed = peer.railRule().peerStations(peer, Objects.requireNonNull(ground));
        }
        if (railed.test(column.station())) {
          requireRoom(peer, column);
          coverage.put(at, peer.name());
          rails.add(at);
        }
      }
    }
    return rails;
  }

  private static Position above(Column column) {
    return new Position(column.at().x(), column.top() + 1, column.at().z());
  }

  /// Consecutive walk strips share a route. A median separates routes, even when the open cells of
  /// one group alone could reach both terminals.
  private static void requireWalk(RoadDeck deck, Set<Position> rails) {
    requireWalk(deck, rails, false);
  }

  private static void requireWalk(RoadDeck deck, Set<Position> rails, boolean complete) {
    var groups = new HashMap<Name, Map<Position, Column>>();
    var routes = new ArrayList<Map<Position, Column>>();
    Map<Position, Column> route = null;
    for (var strip : deck.strips()) {
      if (strip.use() != Use.WALK) {
        route = null;
        continue;
      }
      if (route == null) {
        route = new LinkedHashMap<>();
        routes.add(route);
      }
      groups.put(strip.name(), route);
    }
    for (var column : deck.columns()) {
      var open = groups.get(column.strip().name());
      if (open != null && !rails.contains(above(column))) {
        open.put(GroundWire.column(column.at()), column);
      }
    }
    var terminals = deck.terminals();
    for (var open : routes) {
      if (complete && !open.isEmpty()) {
        var surfaces = new LinkedHashMap<Position, RoadCheck.WalkingSurface>();
        for (var entry : open.entrySet()) {
          var column = entry.getValue();
          var at = column.at();
          var top = new Position(at.x(), column.top(), at.z());
          surfaces.put(entry.getKey(), RoadCheck.WalkingSurface.pending(top));
        }
        var gap = RoadLanes.disconnectedWalk(surfaces, ignored -> false, () -> false);
        if (gap != null) {
          throw new Refusal(
              new StopSubject(deck.name(), new Name("width")),
              gap,
              "The hanging walk is disconnected. Adjust the strip heights or widen the path.");
        }
      }
      if (!reachesEnd(open, terminals)) {
        throw new Refusal(
            new StopSubject(deck.name(), new Name("width")),
            deck.stations().getFirst(),
            "The railings leave no continuous walking route. Widen the path or straighten its line.");
      }
    }
  }

  /// Follow only shared faces at reachable heights from the group's open starting cells.
  private static boolean reachesEnd(Map<Position, Column> open, RoadLine.Terminals terminals) {
    var queue = new ArrayDeque<Position>();
    for (var entry : open.entrySet()) {
      if (terminals.start().contains(entry.getKey())) {
        queue.add(entry.getKey());
      }
    }
    while (!queue.isEmpty()) {
      var at = queue.remove();
      var here = open.remove(at);
      if (here == null) {
        continue;
      }
      if (terminals.finish().contains(at)) {
        return true;
      }
      for (var next : RoadLanes.neighbors(at)) {
        var beside = open.get(next);
        if (beside != null && Math.abs(here.top() - beside.top()) <= 1) {
          queue.add(next);
        }
      }
    }
    return false;
  }

  /// A railing cannot occupy a drive or leave a deck too narrow for travel.
  private static void requireRoom(RoadDeck deck, Column column) {
    if (deck.width() < 3 || column.strip().use() == Use.DRIVE) {
      throw new Refusal(
          new StopSubject(deck.name(), new Name("width")),
          column.at(),
          "Road "
              + deck.name().text()
              + " has no room for both railings and travel. "
              + "Widen the road and leave a strip on each side of the travel surface.");
    }
  }

  /// Local footprint and the walked rims. The cap direction comes from the terminal written leg,
  /// never from a coincident offset one cell behind a diagonal step.
  private static final class Rim {
    private final RoadDeck deck;
    private final Map<Position, List<RoadMeetings.Face>> winners;
    private final Map<Position, Column> footprint = new HashMap<>();
    private final Set<Position> rim = new HashSet<>();
    private final Set<Position> shared = new HashSet<>();
    private final Set<Position> openings = new HashSet<>();
    private final Set<Position> guarded = new HashSet<>();
    private final Set<Position> exposed = new HashSet<>();

    Rim(RoadDeck deck, Map<Position, List<RoadMeetings.Face>> winners) {
      this.deck = deck;
      this.winners = winners;
      for (var column : deck.columns()) {
        footprint.put(GroundWire.column(column.at()), column);
      }
      for (long offset : List.of(-deck.width() / 2, deck.width() / 2)) {
        var walk = deck.rim(offset);
        for (var at : walk) {
          if (!rim.add(at)) {
            shared.add(at);
          }
          var column = footprint.get(at);
          if (column != null) {
            sides(column, at, walk, offset);
          }
        }
      }
    }

    /// A diagonal rim alternates an exposed face and the cell immediately behind it. A rim buried
    /// in a second pass of this road has no exposed neighbor to guard.
    boolean rails(Column column) {
      var at = GroundWire.column(column.at());
      if (!rim.contains(at)) {
        return false;
      }
      // On a one-column deck both rims coincide. An opening on one face cannot
      // remove the need to guard its opposite face.
      if (exposed.contains(at)
          && (deck.width() == 1 || !openings.contains(at) || guarded.contains(at))) {
        return true;
      }
      if (openings.contains(at)) {
        return false;
      }
      if (column.strip().use() == Use.DRIVE || shared.contains(at)) {
        return false;
      }
      boolean outside = false;
      for (var neighbor : RoadLanes.neighbors(at)) {
        if (openings.contains(neighbor)) {
          return false;
        }
        outside |= rim.contains(neighbor) && exposed.contains(neighbor);
      }
      return outside;
    }

    private void sides(Column column, Position at, List<Position> walk, long offset) {
      var splits = deck.splitFaces(at, offset);
      for (var side : RoadLanes.neighbors(at)) {
        if (footprint.containsKey(side)
            || !deck.capped(at)
                && RoadLine.endFace(at, side, walk.getFirst(), walk.getLast(), deck.corners())) {
          continue;
        }
        var faces = winners.get(side);
        if (faces != null && faces.stream().anyMatch(face -> face.meets(column))) {
          openings.add(at);
          if (deck.slantedLead(at)
              || faces.stream().anyMatch(face -> face.slantedLead() && face.meets(column))) {
            guarded.add(at);
          }
        } else {
          exposed.add(at);
          if (splits.contains(side)) {
            guarded.add(at);
          }
        }
      }
    }
  }
}
