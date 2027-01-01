package roadways.authoring;

import earthworks.authoring.Refusal;
import java.nio.ByteBuffer;
import java.util.BitSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// A carrier can explain a change only at a winning column of the same following road and within
/// its written stretch. Bridge bodies and tunnel clears have different evidence.
final class RouteCarriers {
  private static final Name ROAD = new Name("road");
  private static final Name TUNNEL_RAILINGS = new Name("tunnel_railings");
  private final RouteRequest request;
  private final Problem problem;
  private final GroundCatalog catalog;
  private final Map<Name, Map<Position, RoadDeck.Column>> bridges = new HashMap<>();
  private @Nullable List<Element> followers;
  private @Nullable Map<Position, RoadDeck.Column> tunnels;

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
    var column = columns.get(GroundWire.column(at));
    return column != null
        && at.y() < column.at().y()
        && prior.equals(problem.firstBlocks(List.of(at)).get(at));
  }

  /// A clear leaves no builder or first block. Require the Engine's original for this exact cell
  /// and limit the exception to the saved deck's travel clearance.
  boolean cleared(Position at, BlockState prior) {
    if (tunnels == null) {
      tunnels = tunnelColumns();
    }
    var column = tunnels.get(GroundWire.column(at));
    if (column == null) {
      return false;
    }
    long top = clearanceTop(column);
    return at.y() > top
        && at.y() <= top + request.settings.clearance()
        && prior.equals(problem.originalBlocks(List.of(at)).get(at));
  }

  /// The deck includes steps and raised strips. Only the same writer's accepted railing immediately
  /// above that surface can raise the clearance by another block.
  private long clearanceTop(RoadDeck.Column column) {
    long top = column.top();
    if (!request.type.has(TUNNEL_RAILINGS) || request.type.choice(TUNNEL_RAILINGS) != 1) {
      return top;
    }
    var base = column.at();
    var rail = new Position(base.x(), top + 1, base.z());
    var writer = Objects.requireNonNull(catalog.entries.get(base)).writer();
    return writer != null && placed(writer, rail) && catalog.lists(writer, rail) ? top + 1 : top;
  }

  /// Collect the inclusive stretches before laying each road once. An invalid range supplies no
  /// reservation, and a gap between stretches stays open.
  private Map<Position, RoadDeck.Column> tunnelColumns() {
    var result = new HashMap<Position, RoadDeck.Column>();
    for (var road : followers()) {
      var stations = new BitSet();
      for (var row : problem.incoming(CarrierLine.tunnelLink(road))) {
        request.poll();
        try {
          var line = TunnelCover.read(problem, road, row).line();
          stations.set(line.first(), line.last() + 1);
        } catch (Refusal refused) {
          // The tunnel review reports the invalid range.
        }
      }
      if (!stations.isEmpty()) {
        result.putAll(columns(road, stations));
      }
    }
    return result;
  }

  /// A crossing alone does not reserve the road's deck. Ask for bridges that carry this road.
  private Map<Position, RoadDeck.Column> reserved(Name bridge) {
    for (var road : followers()) {
      for (var row : problem.incoming(BridgeCover.link(road))) {
        if (row.name().equals(bridge) && !BridgeCover.removed(row)) {
          try {
            var line = BridgeCover.read(problem, road, row).line();
            var stations = new BitSet();
            stations.set(line.first(), line.last() + 1);
            return columns(road, stations);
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

  /// Include standing stations at the ends, but only the road's own saved deck can reserve a
  /// column.
  private Map<Position, RoadDeck.Column> columns(Element road, BitSet stations) {
    request.poll();
    var deck = RoadDeck.lay(road, request.type, Long.MAX_VALUE, null);
    var result = new HashMap<Position, RoadDeck.Column>();
    int scanned = 0;
    for (var column : deck.fullColumns()) {
      if ((scanned++ & 255) == 0) {
        request.poll();
      }
      if (stations.get(column.station()) && placed(road.name(), column.at())) {
        result.put(GroundWire.column(column.at()), column);
      }
    }
    return result;
  }

  private boolean placed(Name writer, Position at) {
    var entry = catalog.entries.get(at);
    return entry != null && writer.equals(entry.writer()) && !RoadCheck.air(entry.target());
  }
}
