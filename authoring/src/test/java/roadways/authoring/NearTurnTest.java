package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.InterchangeFixture.AT;
import static roadways.authoring.InterchangeFixture.CLEARANCE;
import static roadways.authoring.InterchangeFixture.DIRECT;
import static roadways.authoring.InterchangeFixture.FIRST;
import static roadways.authoring.InterchangeFixture.FORWARD;
import static roadways.authoring.InterchangeFixture.SITE;
import static roadways.authoring.InterchangeFixture.WIDTH;
import static roadways.authoring.InterchangeFixture.crossing;
import static roadways.authoring.InterchangeFixture.declared;
import static roadways.authoring.InterchangeFixture.move;
import static roadways.authoring.InterchangeFixture.pattern;
import static roadways.authoring.InterchangeFixture.ramp;
import static roadways.authoring.InterchangeFixture.road;
import static roadways.authoring.InterchangeFixture.solve;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadPlan;
import roadways.authoring.InterchangeGeometry.Stop;

/// The physical directions are checked from the actual lane offsets, independently of the rows.
final class NearTurnTest {
  @Test
  void diamondKeepsEachConnectionWhenEitherLineIsReversed() throws IOException {
    var diamond = declared("std_diamond");
    for (boolean right : List.of(true, false)) {
      checkOrders(diamond, crossing(false, false), right);
      checkOrders(diamond, crossing(true, false), right);
      checkOrders(diamond, compact(), right);
    }
  }

  private static List<RoadDeck> compact() {
    return List.of(
        road("highway", 13, List.of(new Position(-200, 72, 0), new Position(200, 72, 0))),
        road("avenue", 13, List.of(new Position(0, 64, -200), new Position(0, 64, 200))));
  }

  private static void checkOrders(Element diamond, List<RoadDeck> roads, boolean right) {
    var baseline = solve(roads, diamond, right);
    var rows = new java.util.ArrayList<org.assemblyengine.extension.api.RecordValue>();
    for (var row : TurnMove.read(diamond, AT)) {
      rows.add(
          move("ramp_" + row.index(), row.from(), row.depart(), TurnMove.NEAR, DIRECT, 0, true));
    }
    var renamed = solve(roads, pattern(rows.reversed()), right).reversed();
    assertEquals(
        baseline.stream().map(t -> t.corners()).toList(),
        renamed.stream().map(t -> t.corners()).toList());
    for (boolean first : List.of(false, true)) {
      for (boolean second : List.of(false, true)) {
        var parents =
            List.of(
                first ? roads.getFirst().reversed() : roads.getFirst(),
                second ? roads.getLast().reversed() : roads.getLast());
        var turns = solve(parents, diamond, right);
        assertEquals(baseline, turns);
        var decks = InterchangeGeometryTest.verify("near", parents, diamond, right, turns);
        InterchangeDrive.check(decks, diamond, right);
        for (int i = 0; i < turns.size(); i++) {
          var corners = turns.get(i).corners();
          var from = parents.get(i % 2);
          var to = parents.get(1 - i % 2);
          var source = heading(from, corners.getFirst(), right);
          var target = heading(to, corners.getLast(), right);
          assertTrue(source.cross(target) * (right ? 1 : -1) > 0);
        }
      }
    }
  }

  private static TurnPoint heading(RoadDeck road, Position mouth, boolean right) {
    var lane = road.columns().stream().filter(c -> c.at().equals(mouth)).findFirst().orElseThrow();
    var chord = TurnApproach.tangent(road, lane.station());
    return lane.offset() * (right ? 1 : -1) > 0 ? chord : chord.right(1).right(1);
  }

  @Test
  void rejectsUnsupportedAndDuplicateNearConnections() {
    var near = move("nearby", FIRST, FORWARD, TurnMove.NEAR, DIRECT, 0);
    var roads = crossing(false, false);
    var divided =
        List.of(
            roads.getFirst(),
            roads.getLast(),
            road("west", 13, List.of(new Position(1200, 72, 30), new Position(-1200, 72, 30))));
    assertTrue(
        assertThrows(Stop.class, () -> solve(divided, pattern(List.of(near)), true))
            .getMessage()
            .contains("undivided"));
    var loop = move("loop", FIRST, FORWARD, TurnMove.NEAR, 1, 0);
    assertTrue(
        assertThrows(Stop.class, () -> solve(roads, pattern(List.of(loop)), true))
            .getMessage()
            .contains("form = direct"));
    var both = pattern(List.of(near, move("direct", FIRST, FORWARD, FORWARD, DIRECT, 0)));
    assertTrue(
        assertThrows(Stop.class, () -> solve(roads, both, true))
            .getMessage()
            .contains("duplicates"));
  }

  @Test
  void directedReversalAdviceChecksTheWholePattern() {
    var roads = compact();
    var reversed = List.of(roads.getFirst().reversed(), roads.getLast());
    var directed = pattern(InterchangeFixture.direct());
    var stop = assertThrows(Stop.class, () -> solve(reversed, directed, true));
    assertTrue(stop.getMessage().contains("whole pattern fits"), stop.getMessage());
    assertTrue(stop.getMessage().contains("first_right leaves"), stop.getMessage());
    assertTrue(stop.getMessage().contains("first_left joins"), stop.getMessage());
    assertEquals(4, solve(roads, directed, true).size());
  }

  @Test
  void oldDirectedPlanRetainsItsPhysicalNamesAfterReversal() throws Exception {
    var diamond = declared("std_diamond");
    var roads = crossing(false, false);
    var reversed = roads.stream().map(RoadDeck::reversed).toList();
    var old = solve(reversed, legacy(), true);
    var history = new SavedTurns(accept(old, new SavedTurns(null), List.of()));
    assertEquals(
        old,
        InterchangeGeometry.plan(
            roads, AT, diamond, ramp(), WIDTH, true, CLEARANCE, SITE, history));
  }

  @Test
  void aSavedFarSideTurnCannotBeSilentlyReassigned() throws Exception {
    var roads = crossing(false, false);
    var old = solve(roads, pattern(List.of(move("first_left", 1, 0, 0, DIRECT, 0, true))), true);
    var history = new SavedTurns(accept(old, new SavedTurns(null), List.of()));
    var diamond = declared("std_diamond");
    // The old southbound mouth is now on a northbound lane. A new lane cannot
    // establish the traffic direction of a historical turn.
    var moved =
        List.of(
            roads.getFirst(),
            road("avenue", 9, List.of(new Position(-6, 64, -1200), new Position(-6, 64, 1200))));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    moved,
                    new Position(-6, 64, 0),
                    diamond,
                    ramp(),
                    WIDTH,
                    true,
                    CLEARANCE,
                    SITE,
                    history));
    assertTrue(stop.getMessage().contains("saved connection"), stop.getMessage());
  }

  @Test
  void halfDiamondAndPartialCloverKeepWrittenDirections() throws IOException {
    for (var name : List.of("std_half_diamond", "std_partial_clover")) {
      var type = declared(name);
      assertTrue(TurnMove.read(type, AT).stream().noneMatch(TurnMove::near));
      var roads = crossing(false, false);
      var reversed = roads.stream().map(RoadDeck::reversed).toList();
      var initial = solve(roads, type, true);
      var changed = solve(reversed, type, true);
      assertTrue(initial.getFirst().corners().getFirst().x() < 0);
      assertTrue(changed.getFirst().corners().getFirst().x() > 0);
    }
  }

  @Test
  void omittedArmsSurviveAnAcceptedSmallerPattern() throws Exception {
    var diamond = declared("std_diamond");
    var roads = crossing(false, false);
    var old = solve(roads.stream().map(RoadDeck::reversed).toList(), legacy(), true);
    var initial = accept(old, new SavedTurns(null), List.of());
    var migrated = new SavedTurns(initial);
    assertEquals(old, refit(roads, diamond, migrated));
    var full = accept(old, migrated, initial.proposals());

    for (int omitted : List.of(1, 2)) {
      var retained = new ArrayList<RecordValue>();
      for (int i = 0; i < 4; i++) {
        if (i != 0 && (i != 2 || omitted == 1)) {
          retained.add(diamond.record(new Name("moves"), i));
        }
      }
      var smaller = new SavedTurns(full);
      var active = refit(roads, pattern(retained), smaller);
      var saved = accept(active, smaller, full.proposals());
      assertEquals(4, saved.arms().size());
      assertEquals(old, refit(roads, diamond, new SavedTurns(saved)));
    }
  }

  @Test
  void aChangedDepartureConflictsWithTheSavedDeclaration() throws Exception {
    var roads = crossing(false, false);
    var original = pattern(List.of(move("exit", FIRST, FORWARD, TurnMove.NEAR, DIRECT, 0)));
    var history = new SavedTurns(null);
    var accepted = accept(refit(roads, original, history), history, List.of());
    var edited = pattern(List.of(move("exit", FIRST, 1, TurnMove.NEAR, DIRECT, 0)));
    var stop = assertThrows(Stop.class, () -> refit(roads, edited, new SavedTurns(accepted)));
    assertTrue(stop.getMessage().contains("saved near-side declaration"));
  }

  private static List<InterchangeGeometry.Turn> refit(
      List<RoadDeck> roads, Element type, SavedTurns history) {
    return InterchangeGeometry.plan(roads, AT, type, ramp(), WIDTH, true, CLEARANCE, SITE, history);
  }

  /// Exercise the actual wire reader and writer between accepted edits.
  private static RoadPlan accept(
      List<InterchangeGeometry.Turn> turns, SavedTurns history, List<RoadPlan.Proposal> proposals)
      throws LoweringRefusal {
    var lines =
        turns.stream()
            .sorted(Comparator.comparing(t -> t.name().text()))
            .map(t -> new RoadPlan.Line(t.name(), WIDTH, ramp().name(), t.corners(), t.radii()))
            .toList();
    var prior =
        proposals.isEmpty()
            ? lines.stream().map(t -> new RoadPlan.Proposal(t.name(), t.name())).toList()
            : proposals;
    var digest = ByteBuffer.allocate(32);
    var inputs =
        List.of(
            new PlanWriter.Input(new Name("highway"), digest),
            new PlanWriter.Input(new Name("avenue"), digest));
    var plan =
        new PlanWriter.Plan(
            new Name("valley"),
            digest,
            new RoadSettings(0, 6, 8, CLEARANCE),
            new PlanWriter.Input(new Name("pattern"), digest),
            new PlanWriter.Input(ramp().name(), digest),
            inputs,
            lines,
            prior,
            history.arms());
    return PlanWriter.read(PlanWriter.write(plan));
  }

  private static Element legacy() {
    return pattern(
        List.of(
            move("first_right", FIRST, 0, 0, DIRECT, 0, true),
            move("first_left", 1, 1, 0, DIRECT, 0, true),
            move("second_right", FIRST, 1, 1, DIRECT, 0, true),
            move("second_left", 1, 0, 1, DIRECT, 0, true)));
  }
}
