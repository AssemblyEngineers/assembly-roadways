package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredSlot;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SlotPoint;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;
import urban_infrastructure.authoring.Host;

/// Check the road side of the carrier contract against the emitted formation.
final class TunnelRaisedTest {
  private static final Position WALK = new Position(36, 76, 84);
  private final FollowerSite site = new FollowerSite();
  private Map<Position, Part> parts;

  @Test
  void theStreetHoldsOnlyTheTwoRaisedWalksOverTheLevelDeck() {
    var street = street(0);
    var held = street.heldAbove();
    assertEquals(16 * 4, held.size());
    assertTrue(held.contains(WALK));
    assertTrue(held.stream().allMatch(at -> Math.abs(at.z() - 90) >= 5));
    assertEquals(held, street.placedAbove());
    assertEquals(5, street.room(5).height());
    var stop = assertThrows(RoadDeck.Refusal.class, () -> street.room(4));
    assertTrue(stop.getMessage().contains("the road needs 5 blocks"));
  }

  @Test
  void theRaisedWalksStillNeedTheFullWidth() {
    var street = street(0);
    var stop = assertThrows(RoadDeck.Refusal.class, () -> street.room(7, OptionalLong.of(11)));
    assertTrue(stop.getMessage().contains("clear_width 11 but the road is 13 blocks wide"));
  }

  @Test
  void theClimbAlsoHoldsTheStepsAndMeasuresFromTheirTops() {
    var street = street(1);
    var held = street.heldAbove();
    var steps = street.deck().ownedColumns().stream().flatMap(c -> c.step().stream()).toList();
    assertEquals(13, steps.size());
    assertTrue(held.containsAll(steps));
    assertEquals(16 * 4 + 13, held.size());
    assertEquals(held, street.placedAbove());
    assertEquals(6, street.room(6).height());
    var stop = assertThrows(RoadDeck.Refusal.class, () -> street.room(5));
    assertTrue(stop.getMessage().contains("the road needs 6 blocks"));
  }

  @Test
  void aWrittenTunnelCanCarryTheRaisedLayer() {
    var street = street(0);
    var result = new RoadSolver().solve(problem(street.road(), street.type(), true), site.job);
    assertInstanceOf(Solution.class, result);
  }

  /// Solve the 13-wide section and compare the carrier's reference layer with the road's deck.
  private Street street(int rise) {
    var road =
        site.road(
            "street", List.of(new Position(36, 75, 90), new Position(51, 75 + rise, 90)), null);
    road.follows = false;
    road.width = 13;
    road.radii = List.of();
    var type =
        RoadMembers.type(
            Map.of(
                "min_radius",
                6L,
                "max_grade",
                new Rational(1, 8),
                "strips",
                List.of(
                    walk("left"),
                    RoadMembers.strip("curb_left", 1, 1),
                    RoadMembers.remainder("lanes", 0),
                    RoadMembers.strip("curb_right", 1, 1),
                    walk("right"))));
    var problem = problem(road, type, false);
    var result = new RoadSolver().solve(problem, site.job);
    var solution = assertInstanceOf(Solution.class, result, result.toString());
    var formation =
        solution.others().stream()
            .filter(f -> f.member().equals(RoadDetail.FORMATION))
            .findFirst()
            .orElseThrow();
    var deck = RoadDeck.lay(problem.element(), type);
    var host = Host.read(problem, problem.element());
    assertEquals(
        new HashSet<>(host.deck()),
        new HashSet<>(deck.ownedColumns().stream().map(RoadDeck.Column::at).toList()));
    var placement = new RoadPlacement(deck.ownedColumns(), parts);
    return new Street(road, type, deck, placement, Formation.decode(formation.data()));
  }

  private static RecordValue walk(String name) {
    return RoadMembers.strip(
        Map.of(
            "name",
            new Name(name),
            "use",
            2,
            "width",
            2L,
            "up",
            1L,
            "paint",
            new Name("sidewalk")));
  }

  /// Supply the street type to both the peer and named reads. A written carrier covers the whole
  /// road by default and needs no type reference from the road.
  private Problem problem(FollowerSite.Road road, Element type, boolean carrier) {
    var source = site.problem(road);
    var declared =
        CapturedView.forward(
            Element.class,
            type,
            (method, args) ->
                method.equals("digest") ? source.named(FollowerSite.TYPE).digest() : null);
    return CapturedView.forward(
        Problem.class,
        source,
        (method, args) -> {
          if (method.equals("bounds")) {
            return new Box(new Position(0, 40, 64), new Position(64, 100, 128));
          }
          if (method.equals("world")) {
            return ridge(source.world());
          }
          if (method.equals("lower")) {
            return lower(source, (List<?>) args[0]);
          }
          if (method.equals("peers") && args[0].equals(new Name("road_type"))) {
            return List.of(declared);
          }
          if (method.equals("named") && args[0].equals(FollowerSite.TYPE)) {
            return declared;
          }
          if (carrier
              && method.equals("incoming")
              && ((DesignLink) args[0]).kind().equals(Tunnel.KIND)) {
            return List.of(
                new DesignRow(
                    "urban_infrastructure",
                    Tunnel.KIND,
                    new Name("tube"),
                    StructureMembers.CARRIES.name(),
                    List.of(road.name),
                    false,
                    Map.of()));
          }
          return null;
        });
  }

  /// A uniform ridge places the full road above max_cut, including its highest step.
  private static SnapshotWorld ridge(SnapshotWorld source) {
    return CapturedView.forward(
        SnapshotWorld.class,
        source,
        (method, args) -> {
          if (method.equals("block") || method.equals("blockState")) {
            var state = (int) args[1] <= 88 ? FollowerSite.SOIL : FollowerSite.AIR;
            return method.equals("block") ? state.block() : state;
          }
          return null;
        });
  }

  /// Capture the road's own placement and lower straight, empty slot sweeps for this fixture.
  private Lowered lower(Problem source, List<?> forms) {
    if (parts == null && forms.getFirst() instanceof Form.Cells cells) {
      parts = cells.parts();
    }
    var sweeps =
        forms.stream()
            .filter(Form.Sweep.class::isInstance)
            .map(Form.Sweep.class::cast)
            .filter(sweep -> !sweep.slots().isEmpty())
            .toList();
    if (sweeps.isEmpty()) {
      return null;
    }
    var slots = new LinkedHashMap<Name, LoweredSlot>();
    for (var sweep : sweeps) {
      var corners = sweep.path().stream().map(a -> ((Anchor.At) a).position()).toList();
      var path = new Path(corners, sweep.radii(), sweep.laying());
      long across =
          sweep.keys().stream()
              .flatMap(key -> key.sections().stream())
              .findFirst()
              .map(section -> section.across())
              .orElse(0L);
      var points = path.cells(across).stream().map(c -> new SlotPoint(c.at(), c.facing())).toList();
      slots.put(sweep.slots().getFirst().name(), new LoweredSlot(false, points));
    }
    var blocks =
        forms.stream().filter(form -> !sweeps.contains(form)).map(Form.class::cast).toList();
    var lowered = (Lowered) source.lower(blocks);
    return new Lowered(lowered.cells(), slots);
  }

  /// Compare the exact placed cells with what Infrastructure 0.1.0 would leave to the host.
  private record Street(
      FollowerSite.Road road,
      Element type,
      RoadDeck deck,
      RoadPlacement placement,
      Formation.Decoded formation) {
    TunnelRoom room(long height) {
      return room(height, OptionalLong.empty());
    }

    TunnelRoom room(long height, OptionalLong width) {
      var tunnel =
          CapturedView.forward(
              Element.class,
              RoadMembers.element("tube", Map.of()),
              (method, args) -> method.equals("integerOrDefault") ? height : null);
      return TunnelRoom.check(deck, deck.ownedColumns(), placement, 4, tunnel, width, 0);
    }

    Set<Position> placedAbove() {
      var placed = new HashSet<>(placement.parts().keySet());
      deck.ownedColumns().forEach(c -> placed.remove(c.at()));
      return placed;
    }

    /// Intersect the actual held runs with the seven-block opening over each deck column.
    Set<Position> heldAbove() {
      var opening = new HashSet<Position>();
      for (var column : deck.ownedColumns()) {
        var at = column.at();
        for (long y = at.y() + 1; y <= at.y() + 7; y++) {
          opening.add(new Position(at.x(), y, at.z()));
        }
      }
      var held = new HashSet<Position>();
      for (var claim : formation.claims()) {
        if (claim.holding() != Formation.Holding.HELD
            || claim.cleared()
            || claim.spill()
            || claim.keptOpen()) {
          continue;
        }
        for (long y = claim.fromY(); y <= claim.toY(); y++) {
          var at = new Position(claim.x(), y, claim.z());
          if (opening.contains(at)) {
            held.add(at);
          }
        }
      }
      return held;
    }
  }
}
