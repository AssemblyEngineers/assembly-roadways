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
    for (var column : deck.ownedColumns()) {
      int support = ground.support(column.station());
      if (support == 0
          || support == 3 && !tunnels
          || Math.abs(column.offset()) != deck.width() / 2
          || joins(column, openings)) {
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

  private static boolean joins(Column column, Map<Position, List<Long>> openings) {
    var plan = GroundWire.column(column.at());
    if (touches(column, openings.get(plan))) {
      return true;
    }
    for (var neighbor : RoadLanes.neighbors(plan)) {
      if (touches(column, openings.get(neighbor))) {
        return true;
      }
    }
    return false;
  }

  private static boolean touches(Column column, List<Long> heights) {
    return heights != null && heights.stream().anyMatch(y -> Math.abs(y - column.at().y()) <= 1);
  }
}
