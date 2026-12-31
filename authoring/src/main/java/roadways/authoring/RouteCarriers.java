package roadways.authoring;

import earthworks.authoring.Refusal;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// A carried span reserves its deck, but its body is a separate builder's work. Recover only the
/// saved ground under a winning column of the same following road and the same written stretch.
final class RouteCarriers {
  private static final Name ROAD = new Name("road");
  private final RouteRequest request;
  private final Problem problem;
  private final GroundCatalog catalog;
  private final Map<Name, Map<Position, Long>> bridges = new HashMap<>();
  private @Nullable List<Element> followers;

  RouteCarriers(RouteRequest request, Problem problem, GroundCatalog catalog) {
    this.request = request;
    this.problem = problem;
    this.catalog = catalog;
  }

  /// Only a following road with the accepted ground record can explain a downstream change. First
  /// proposals do not query peers, since they may add a road.
  List<Element> followers() {
    if (!request.route.has(RouteRequest.SOLVED)) {
      return List.of();
    }
    if (followers == null) {
      followers =
          problem
              .incoming(
                  new DesignLink(request.route, "roadways", ROAD, new Name("follows"), List.of()))
              .stream()
              .flatMap(row -> problem.peer(ROAD, row.name()).stream())
              .filter(this::matches)
              .toList();
    }
    return followers;
  }

  /// Builders confirms the live write. A receipt must independently confirm the entire original
  /// state, including properties. An adoption or a gap in the ownership run cannot supply it.
  boolean restores(Position at, BlockState prior, Builder builder) {
    if (!builder.followsTarget()) {
      return false;
    }
    var columns = bridges.computeIfAbsent(builder.element(), this::reserved);
    var base = columns.get(GroundWire.column(at));
    return base != null && at.y() < base && prior.equals(problem.firstBlocks(List.of(at)).get(at));
  }

  /// A crossing alone does not reserve the road's deck. Ask for bridges that carry this road.
  private Map<Position, Long> reserved(Name bridge) {
    for (var road : followers()) {
      for (var row : problem.incoming(BridgeCover.link(road))) {
        if (row.name().equals(bridge) && !BridgeCover.removed(row)) {
          try {
            return columns(road, BridgeCover.read(problem, road, row));
          } catch (Refusal refused) {
            // An invalid written range supplies no reservation.
            return Map.of();
          }
        }
      }
    }
    return Map.of();
  }

  private boolean matches(Element road) {
    var member = catalog.members.get(road.name().text());
    return member != null
        && !member.removed()
        && !member.junction()
        && road.element(RouteRequest.TYPE).equals(request.type.name())
        && ByteBuffer.wrap(member.type()).equals(request.type.digest())
        && ByteBuffer.wrap(member.road()).equals(road.digest());
  }

  /// Include the standing stations at the abutments. A bridge can carry more than the hanging
  /// stations, but only the road's own saved deck can reserve a column.
  private Map<Position, Long> columns(Element road, BridgeCover bridge) {
    var deck = RoadDeck.lay(road, request.type);
    var result = new HashMap<Position, Long>();
    for (var column : deck.fullColumns()) {
      int index = column.station();
      if (index < bridge.line().first() || index > bridge.line().last()) {
        continue;
      }
      var at = column.at();
      var entry = catalog.entries.get(at);
      if (entry != null && road.name().equals(entry.writer()) && !RoadCheck.air(entry.target())) {
        result.put(GroundWire.column(at), at.y());
      }
    }
    return result;
  }
}
