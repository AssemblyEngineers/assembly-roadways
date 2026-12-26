package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

/// Paint the two outside offset walks, leaving shared edges and approaches open.
final class RoadRailings {
  private static final Name RAILING = new Name("railing");
  private static final Name TUNNEL = new Name("tunnel_railings");

  private RoadRailings() {}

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
    boolean tunnels = type.has(TUNNEL) && type.choice(TUNNEL) == 1;
    if (deck.ownedColumns().stream()
        .noneMatch(c -> needsRail(ground.support(c.station()), tunnels))) {
      return result;
    }
    var geometry = new Rim(deck, meetings.winningBases());
    for (var column : deck.ownedColumns()) {
      if (!needsRail(ground.support(column.station()), tunnels) || !geometry.rails(column)) {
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

  /// Confirm a successor's upper layer from its exact winning base, offset walk and first survey.
  /// The earlier keeper retains the claim. Only the successor resolves kit paint.
  static void reservePeers(
      RoadMeetings meetings,
      Map<Name, Element> types,
      RoadHistory history,
      Set<Position> relevant,
      Map<Position, Name> coverage) {
    if (relevant.isEmpty()) {
      return;
    }
    Map<Position, List<Position>> winners = null;
    RoadGround ground = null;
    for (var peer : meetings.others()) {
      var type = types.get(peer.name());
      if (type == null) {
        continue;
      }
      boolean tunnels = type.has(TUNNEL) && type.choice(TUNNEL) == 1;
      Rim geometry = null;
      var support = new HashMap<Position, Integer>();
      for (var column : peer.columns()) {
        var at = above(column);
        if (!relevant.contains(at)
            || coverage.containsKey(at)
            || !peer.name().equals(coverage.get(column.at()))) {
          continue;
        }
        if (winners == null) {
          winners = meetings.winningBases();
          ground = history.peerGround();
        }
        if (geometry == null) {
          geometry = new Rim(peer, winners);
        }
        if (geometry.rails(column)) {
          var center = peer.stations().get(column.station());
          int code = support.computeIfAbsent(center, ground::peerSupport);
          if (needsRail(code, tunnels)) {
            requireRoom(peer, column);
            coverage.put(at, peer.name());
          }
        }
      }
    }
  }

  private static boolean needsRail(int support, boolean tunnels) {
    return support != 0 && (support != 3 || tunnels);
  }

  private static Position above(Column column) {
    return new Position(column.at().x(), column.top() + 1, column.at().z());
  }

  /// A walking strip must offer a face-connected path between the written ends. An actual joining
  /// deck can supply a lost column. Diagonally touching free cells cannot join a path.
  private static void requireWalk(RoadDeck deck, Set<Position> rails) {
    var open = new HashMap<Position, Column>();
    for (var column : deck.columns()) {
      if (column.strip().use() == Use.WALK && !rails.contains(above(column))) {
        open.put(GroundWire.column(column.at()), column);
      }
    }
    var start = GroundWire.column(deck.stations().getFirst());
    var end = GroundWire.column(deck.stations().getLast());
    var queue = new ArrayDeque<Position>();
    queue.add(start);
    while (!queue.isEmpty()) {
      var at = queue.remove();
      var here = open.remove(at);
      if (here == null) {
        continue;
      }
      if (at.equals(end)) {
        return;
      }
      for (var next : RoadLanes.neighbors(at)) {
        var beside = open.get(next);
        if (beside != null && Math.abs(here.top() - beside.top()) <= 1) {
          queue.add(next);
        }
      }
    }
    throw new Refusal(
        new StopSubject(deck.name(), new Name("width")),
        deck.stations().getFirst(),
        "The railings leave no continuous walking route. Widen the path or straighten its line.");
  }

  /// A bridge needs one column on each edge and an unobstructed way along its travel strips.
  private static void requireRoom(RoadDeck deck, Column column) {
    boolean drive = deck.strips().stream().anyMatch(strip -> strip.use() == Use.DRIVE);
    if (deck.width() < 3
        || column.strip().use() == Use.DRIVE
        || !drive && column.strip().use() == Use.WALK && column.strip().width() < 2) {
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
    private final Map<Position, List<Position>> winners;
    private final Map<Position, Column> footprint = new HashMap<>();
    private final Set<Position> rim = new HashSet<>();
    private final Set<Position> openings = new HashSet<>();
    private final Set<Position> exposed = new HashSet<>();

    Rim(RoadDeck deck, Map<Position, List<Position>> winners) {
      this.deck = deck;
      this.winners = winners;
      for (var column : deck.columns()) {
        footprint.put(GroundWire.column(column.at()), column);
      }
      for (long offset : List.of(-deck.width() / 2, deck.width() / 2)) {
        var walk = deck.rim(offset);
        rim.addAll(walk);
        for (var at : walk) {
          var column = footprint.get(at);
          if (column != null) {
            sides(column, at, walk);
          }
        }
      }
    }

    /// A diagonal rim alternates the outermost face and the cell immediately behind it. Open the
    /// latter only when its neighbors on the rim reach a joined deck.
    boolean rails(Column column) {
      var at = GroundWire.column(column.at());
      if (!rim.contains(at) || openings.contains(at)) {
        return false;
      }
      if (exposed.contains(at)) {
        return true;
      }
      if (column.strip().use() == Use.DRIVE) {
        return false;
      }
      for (var neighbor : RoadLanes.neighbors(at)) {
        if (openings.contains(neighbor)) {
          return false;
        }
      }
      return true;
    }

    private void sides(Column column, Position at, List<Position> walk) {
      for (var side : RoadLanes.neighbors(at)) {
        if (footprint.containsKey(side) || endFace(at, side, walk)) {
          continue;
        }
        var heights = winners.get(side);
        if (heights != null
            && heights.stream().anyMatch(y -> Math.abs(y.y() - column.at().y()) <= 1)) {
          openings.add(at);
        } else {
          exposed.add(at);
        }
      }
    }

    private boolean endFace(Position at, Position side, List<Position> walk) {
      var corners = deck.corners();
      return at.equals(walk.getFirst()) && pointsOut(at, side, corners.getFirst(), corners.get(1))
          || at.equals(walk.getLast())
              && pointsOut(at, side, corners.getLast(), corners.get(corners.size() - 2));
    }

    private static boolean pointsOut(Position at, Position side, Position end, Position next) {
      return (side.x() - at.x()) * (end.x() - next.x()) + (side.z() - at.z()) * (end.z() - next.z())
          > 0;
    }
  }
}
