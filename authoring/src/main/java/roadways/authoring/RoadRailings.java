package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
    var openings = openings(meetings);
    var rims = deck.rims();
    var footprint = new HashMap<Position, Long>();
    for (var column : deck.columns()) {
      footprint.put(GroundWire.column(column.at()), column.offset());
    }
    for (var column : deck.ownedColumns()) {
      int support = ground.support(column.station());
      if (support == 0
          || support == 3 && !tunnels
          || !rims.contains(GroundWire.column(column.at()))
          || !exposed(column, footprint, openings)) {
        continue;
      }
      requireRoom(deck, column);
      var at = new Position(column.at().x(), column.top() + 1, column.at().z());
      if (at.y() > problem.bounds().max().y() || at.y() > Solved.MAX_HEIGHT) {
        throw new Refusal(
            new StopSubject(deck.name(), new Name("line")),
            at,
            "The railing leaves the site here. Lower the road or its raised strip.");
      }
      result.put(at, Part.of(RoadForms.role(3), name.text(), kit.role(name)));
    }
    return result;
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

  /// Include peer columns that touch the outside of the band even without an overlap. A road
  /// passing above or below the deck has no opening at this height.
  private static Map<Position, List<Long>> openings(RoadMeetings meetings) {
    var index = new HashMap<Position, List<Long>>();
    for (var peer : meetings.others()) {
      for (var column : peer.columns()) {
        var at = column.at();
        index.computeIfAbsent(GroundWire.column(at), _ -> new ArrayList<>()).add(at.y());
      }
    }
    for (var outline : meetings.junctions().values()) {
      for (var column : outline.columns()) {
        var at = column.at();
        index.computeIfAbsent(GroundWire.column(at), _ -> new ArrayList<>()).add(at.y());
      }
    }
    return index;
  }

  /// A peer on the same column or farther inside leaves an exposed drop on the outside. A smaller
  /// offset can win a cell of the outer walk at a corner. Where all four faces belong to this deck,
  /// keep the inner strip clear of a railing.
  private static boolean exposed(
      Column column, Map<Position, Long> footprint, Map<Position, List<Long>> openings) {
    var at = GroundWire.column(column.at());
    boolean outside = false;
    for (var neighbor : RoadLanes.neighbors(at)) {
      if (footprint.containsKey(neighbor)) {
        continue;
      }
      // At the end of a rim, a road can meet its end face without entering from the side.
      var behind = new Position(2 * at.x() - neighbor.x(), 0, 2 * at.z() - neighbor.z());
      if (column.offset() != 0 && footprint.getOrDefault(behind, 0L) == column.offset()) {
        continue;
      }
      outside = true;
      var heights = openings.get(neighbor);
      if (heights != null && heights.stream().anyMatch(y -> Math.abs(y - column.at().y()) <= 1)) {
        return false;
      }
    }
    return outside || column.strip().use() != Use.DRIVE;
  }
}
