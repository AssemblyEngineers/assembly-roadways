package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Isolate the ownership answers that a successful real receipt normally supplies together.
class RouteCarriersTest {
  private final RouteFixture site = new RouteFixture();
  private final GroundCatalog catalog = new GroundCatalog();
  private final Name bridge = new Name("span");
  private final Position deck = new Position(12, 65, 0);
  private final Position body = new Position(12, 64, 0);
  private final BlockState prior = new BlockState("minecraft:water", Map.of("level", "0"));
  private final Builder owner = new Builder(bridge, true);
  private Map<Position, BlockState> first = Map.of(body, prior);
  private Map<Position, BlockState> originals = Map.of();
  private boolean carriesTunnel;
  private boolean secondTunnel;

  @Test
  void aReceiptMustConfirmTheExactSavedState() {
    var carriers = carriers();
    assertTrue(carriers.restores(body, prior, owner));
    first = Map.of();
    assertFalse(carriers.restores(body, prior, owner));
    first = Map.of(body, new BlockState("minecraft:water", Map.of("level", "1")));
    assertFalse(carriers.restores(body, prior, owner));
  }

  @Test
  void aDifferentOwnerOrAnUnreservedColumnCannotBorrowTheOriginal() {
    var carriers = carriers();
    assertFalse(carriers.restores(body, prior, new Builder(new Name("other"), true)));
    assertFalse(carriers.restores(body, prior, new Builder(bridge, false)));
    first = Map.of(deck, prior);
    assertFalse(carriers.restores(deck, prior, owner));
    var outside = new Position(4, 64, 0);
    first = Map.of(outside, prior);
    assertFalse(carriers.restores(outside, prior, owner));
    first = Map.of(body, prior);
    var fresh = carriers();
    catalog.entries.remove(deck);
    assertFalse(fresh.restores(body, prior, owner));
  }

  @Test
  void aTunnelClearNeedsTheExactOriginalAndTheWinningDeck() {
    carriesTunnel = true;
    var carriers = carriers();
    var cut = new Position(12, 66, 0);
    var stone = new BlockState("minecraft:stone", Map.of());
    assertFalse(carriers.cleared(cut, stone));
    originals = Map.of(cut, prior);
    assertFalse(carriers.cleared(cut, stone));
    originals = Map.of(cut, stone);
    assertTrue(carriers.cleared(cut, stone));

    for (var outside : List.of(new Position(4, 66, 0), body, deck, new Position(12, 70, 0))) {
      originals = Map.of(outside, stone);
      assertFalse(carriers.cleared(outside, stone));
    }
    var fresh = carriers();
    catalog.entries.remove(deck);
    originals = Map.of(cut, stone);
    assertFalse(fresh.cleared(cut, stone));
  }

  @Test
  void onlyTheAcceptedWritersRailExtendsTheClearance() {
    carriesTunnel = true;
    var rail = new Position(12, 66, 0);
    var cut = new Position(12, 70, 0);
    var above = new Position(12, 71, 0);
    var stone = new BlockState("minecraft:stone", Map.of());
    originals = Map.of(cut, stone, above, stone);
    var tunnelRailings = new Name("tunnel_railings");
    site.type =
        CapturedView.forward(
            Element.class,
            site.type,
            (method, args) ->
                switch (method) {
                  case "has" -> tunnelRailings.equals(args[0]) ? true : null;
                  case "choice" -> tunnelRailings.equals(args[0]) ? 1 : null;
                  default -> null;
                });
    var carriers = carriers();
    var road = new Name("street");
    var member = catalog.members.get(road.text());
    catalog.members.put(
        road.text(),
        new GroundCatalog.Member(
            member.detail(), member.road(), member.type(), false, List.of(deck, rail), List.of()));
    var wall = new BlockState("minecraft:stone_brick_wall", Map.of());
    catalog.entries.put(rail, new GroundCatalog.Entry(road, new Name("other"), wall, 0));
    assertFalse(carriers.cleared(cut, stone));
    catalog.entries.put(rail, new GroundCatalog.Entry(road, road, wall, 0));
    assertTrue(carriers.cleared(cut, stone));
    assertFalse(carriers.cleared(above, stone));
  }

  @Test
  void disjointTunnelsLeaveTheGapUnreserved() {
    carriesTunnel = true;
    secondTunnel = true;
    var carriers = carriers();
    var stone = new BlockState("minecraft:stone", Map.of());
    var firstCut = new Position(12, 66, 0);
    var gap = new Position(17, 66, 0);
    var secondCut = new Position(20, 66, 0);
    var entry = catalog.entries.get(deck);
    catalog.entries.put(new Position(17, 65, 0), entry);
    catalog.entries.put(new Position(20, 65, 0), entry);
    originals = Map.of(firstCut, stone, gap, stone, secondCut, stone);
    assertTrue(carriers.cleared(firstCut, stone));
    assertFalse(carriers.cleared(gap, stone));
    assertTrue(carriers.cleared(secondCut, stone));
  }

  @Test
  void aTunnelThatOnlyCrossesTheRoadDoesNotReserveItsClearance() {
    var cut = new Position(12, 66, 0);
    var stone = new BlockState("minecraft:stone", Map.of());
    originals = Map.of(cut, stone);
    assertFalse(carriers().cleared(cut, stone));
  }

  @Test
  void aChangedRoadOrTypeCannotReserveItsOldDeck() {
    for (boolean type : List.of(false, true)) {
      var carriers = carriers();
      var member = catalog.members.get("street");
      (type ? member.type() : member.road())[0] = 1;
      assertFalse(carriers.restores(body, prior, owner));
    }
  }

  /// Use a real deck and the infrastructure range reader. The road extends beyond its bridge.
  private RouteCarriers carriers() {
    site.members.put("solved", ByteBuffer.allocate(0));
    site.type = withDigest(site.type);
    var line = List.of(new Position(0, 65, 0), new Position(24, 65, 0));
    var road =
        withDigest(
            RoadMembers.road(
                Map.of("line", line, "radius", List.of(), "width", 13L, "type", site.type.name())));
    var problem =
        CapturedView.forward(
            Problem.class,
            site.problem(),
            (method, args) ->
                switch (method) {
                  case "incoming" -> incoming((DesignLink) args[0], road);
                  case "peer" -> Optional.of(road);
                  case "firstBlocks" -> first;
                  case "originalBlocks" -> originals;
                  default -> null;
                });
    var request = new RouteRequest(problem, site);
    var member =
        new GroundCatalog.Member(
            new byte[32],
            road.digest().array(),
            site.type.digest().array(),
            false,
            List.of(deck),
            List.of());
    catalog.members.put(road.name().text(), member);
    var paving = new BlockState("minecraft:gray_concrete", Map.of());
    var entry = new GroundCatalog.Entry(road.name(), road.name(), paving, 0);
    catalog.entries.put(deck, entry);
    catalog.entries.put(new Position(4, 65, 0), entry);
    return new RouteCarriers(request, problem, catalog);
  }

  private static Element withDigest(Element element) {
    return CapturedView.forward(
        Element.class,
        element,
        (method, args) -> method.equals("digest") ? ByteBuffer.allocate(32) : null);
  }

  private List<DesignRow> incoming(DesignLink link, Element road) {
    boolean follows = link.kind().text().equals("road");
    boolean tunnel = link.kind().text().equals("tunnel");
    if (tunnel && !carriesTunnel) {
      return List.of();
    }
    assertEquals(follows ? new Name("ridge") : road.name(), link.subject().name());
    Map<Name, DesignValue> written =
        follows
            ? Map.of()
            : Map.of(
                new Name("from"), new DesignValue.IntegerValue(8),
                new Name("to"), new DesignValue.IntegerValue(16));
    var row =
        new DesignRow(
            link.component(),
            link.kind(),
            follows ? road.name() : tunnel ? new Name("bore") : bridge,
            link.reference(),
            List.of(link.subject().name()),
            false,
            written);
    if (!tunnel || !secondTunnel) {
      return List.of(row);
    }
    return List.of(
        row,
        new DesignRow(
            link.component(),
            link.kind(),
            new Name("second"),
            link.reference(),
            List.of(link.subject().name()),
            false,
            Map.of(
                new Name("from"), new DesignValue.IntegerValue(18),
                new Name("to"), new DesignValue.IntegerValue(22))));
  }
}
