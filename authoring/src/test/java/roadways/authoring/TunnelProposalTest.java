package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;

/// The captured road owns the design question even when its follower supplies a different line.
final class TunnelProposalTest {
  private final FollowerSite site = new FollowerSite();

  @Test
  void projectedPlacesSplitTheEditedRoadAtTheWrittenCarrier() {
    var road = site.road("west", List.of(at(-12), at(12)), null);
    road.follows = false;
    road.width = 3;
    road.radii = List.of();
    var source = site.problem(road);
    var captured = source.element();
    var edited =
        CapturedView.forward(
            Element.class,
            captured,
            (method, args) -> method.equals("positions") ? List.of(at(-16), at(12)) : null);
    var problem =
        CapturedView.forward(
            Problem.class,
            source,
            (method, args) -> {
              if (method.equals("incoming")) {
                var link = (DesignLink) args[0];
                assertSame(captured, link.subject());
                if (link.kind().equals(urban_infrastructure.Bridge.KIND)) {
                  return List.of();
                }
                assertEquals(Tunnel.KIND, link.kind());
                return List.of(tunnel());
              }
              return null;
            });
    var view =
        CapturedView.forward(
            Problem.class, problem, (method, args) -> method.equals("element") ? edited : null);
    var type = source.named(FollowerSite.TYPE);
    var deck = RoadDeck.lay(edited, type);
    var history = RoadHistory.open(view, type, List.of(), deck);
    var ground = new RoadGround(view, history, 6, 8);
    ground.survey(deck, site.job, captured, new java.util.BitSet());
    var review =
        TunnelReview.read(
            problem,
            edited,
            deck,
            new RoadPlacement(deck.ownedColumns(), Map.of()),
            List.of(),
            ground,
            history,
            4);
    assertTrue(review.need(8, 21).contains("Covered by an existing tunnel"));
    assertTrue(review.need(7, 21).contains("Needs a tunnel"));
    assertTrue(review.need(8, 22).contains("Needs a tunnel"));
    var line = TunnelProposal.stretch(problem, edited, deck, 0, 7);
    assertEquals(at(-16), line.stations().get(line.first()));
    assertEquals(at(-9), line.stations().get(line.last()));
  }

  private static DesignRow tunnel() {
    return new DesignRow(
        "urban_infrastructure",
        Tunnel.KIND,
        new Name("tube"),
        StructureMembers.CARRIES.name(),
        List.of(new Name("west")),
        false,
        Map.of(
            StructureMembers.FROM_AT.name(),
            new DesignValue.Integers(List.of(-8L, 52L, 0L)),
            StructureMembers.TO_AT.name(),
            new DesignValue.Integers(List.of(4L, 52L, 0L))));
  }

  private static Position at(long x) {
    return new Position(x, 52, 0);
  }
}
