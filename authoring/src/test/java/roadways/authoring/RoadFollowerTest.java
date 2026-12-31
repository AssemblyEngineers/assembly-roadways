package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import roadways.RoadDetail;
import roadways.RoadPlan;

/// Exercise the actual road solve with saved plans and a synthetic, level capture.
final class RoadFollowerTest {
  private final FollowerSite site = new FollowerSite();

  @Test
  void aMissingOrUnsolvedPlanCannotMoveTheRoad() throws LoweringRefusal {
    var road = site.road("west", horizontal(2), "first");
    var missing =
        assertInstanceOf(Stopped.class, new RoadSolver().solve(site.problem(road), site.job));
    assertTrue(missing.summary().contains("valley"));
    var route = new RouteFixture();
    site.route(route);
    route.members.remove("solved");
    var unsolved =
        assertInstanceOf(Stopped.class, new RoadSolver().solve(site.problem(road), site.job));
    assertTrue(unsolved.summary().contains("Solve plan ridge first"));
    assertTrue(road.predicted.isEmpty());
    assertEquals(horizontal(2), road.corners);
  }

  @Test
  void aStaleDesignOrIncompatibleWidthCannotAuthorizeAnEdit() throws LoweringRefusal {
    var route = new RouteFixture();
    site.route(route);
    var road = site.road("west", horizontal(2), null);
    var wrongWidth =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(wrongWidth.summary().contains("needs width 13"));
    road.width = 13;
    route.members.put("choice", 1);
    var stale = assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(stale.summary().contains("stale_solution"));
    assertTrue(road.predicted.isEmpty());
  }

  @Test
  void aDroppedTurnStopsOnlyAfterThePlanIsCurrent() throws LoweringRefusal {
    var road = site.road("west", horizontal(2), "first");
    site.interchange(line("second", horizontal(8)));
    var stopped =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(stopped.summary().contains("Plan valley no longer has turn first"));
    assertTrue(road.predicted.isEmpty());
    road.turn = null;
    var unnamed =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(unnamed.summary().contains("Name the turn"));
  }

  @Test
  void aRouteSuppliesMainAndAnUnchangedLineNeedsNoEdit() throws LoweringRefusal {
    var route = new RouteFixture();
    route.members.put("choice", 0);
    route.bounds = new Box(new Position(-32, 40, -32), new Position(32, 100, 32));
    route.members.put("through", horizontal(6));
    site.route(route);
    var road = site.road("west", horizontal(2), null);
    road.width = 13;
    var offer = site.solve(road);
    assertTrue(
        offer.summary().contains("Plan ridge supplied main. Moved the road by up to 4 blocks."));
    assertEquals(horizontal(6), road.corners);
    assertEquals(List.of(), road.radii);
    var settled = site.solve(road);
    assertTrue(settled.edits().isEmpty());
    assertEquals(offer.data(), settled.data());

    road.turn = new Name("first");
    var stopped =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(stopped.summary().contains("Leave out move"));
  }

  @Test
  void sharpCornersMayOmitRadiiAndChangingOnlyRadiiStillEditsBothMembers() throws LoweringRefusal {
    var corners = List.of(at(-16, 0), at(0, 0), at(0, 16));
    var road = site.road("west", corners, "first");
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, List.of(0L)));
    assertTrue(site.solve(road).edits().isEmpty());
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, List.of(4L)));
    var curved = site.solve(road);
    assertEquals(List.of(4L), road.radii);
    assertTrue(curved.summary().contains("Changed the corner radii"));
    assertTrue(curved.summary().contains("up to 1 block"), curved.summary());
    site.interchange(line("first", horizontal(6)));
    var straight = site.solve(road);
    assertEquals(List.of(), road.radii);
    assertTrue(straight.summary().contains("Changed from 3 to 2 corners"));
  }

  @Test
  void proposedRadiusRowsUseACapturedMemberStop() throws LoweringRefusal {
    var road = site.road("west", horizontal(2), "first");
    road.minimum = 4;
    var corners = List.of(at(-16, 0), at(0, 0), at(0, 16));
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, List.of(2L)));
    var stopped =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    var subject = stopped.stops().getFirst().subject().orElseThrow();
    assertEquals(FollowerSite.RADIUS, subject.member());
    assertTrue(subject.row().isEmpty());
    assertTrue(stopped.summary().contains("Road west following first in plan valley"));
    assertTrue(stopped.summary().contains("min_radius 4"));
  }

  @Test
  void aMatchingTurnReportsThePlanAndKeepsTheWrittenRadiusRow() throws LoweringRefusal {
    var corners = List.of(at(-16, 0), at(0, 0), at(0, 16));
    var road = site.road("west", corners, "first");
    road.radii = List.of(2L);
    road.minimum = 4;
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, road.radii));
    var stopped =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    var stop = stopped.stops().getFirst();
    assertTrue(stopped.summary().contains("Road west following first in plan valley"));
    assertTrue(stop.reason().contains("Road west following first in plan valley"));
    assertTrue(stop.reason().contains("min_radius 4"));
    var subject = stop.subject().orElseThrow();
    assertEquals(FollowerSite.RADIUS, subject.member());
    assertEquals(0, subject.row().orElseThrow());
    assertTrue(road.predicted.isEmpty());
  }

  @Test
  void aChangedGradeReportsTheSteppedHeightWithTheSameHorizontalWalk() throws LoweringRefusal {
    var road = site.road("west", horizontal(0), "first");
    var raised = new Position(16, 67, 0);
    site.interchange(line("first", List.of(at(-16, 0), raised)));
    var moved = site.solve(road);
    assertTrue(moved.summary().contains("up to 2 blocks"), moved.summary());
    assertEquals(raised, RoadDetail.read(moved.data()).stations().getLast().at());

    var middle = new Position(0, 67, 0);
    site.interchange(
        new RoadPlan.Line(
            new Name("first"),
            1,
            FollowerSite.TYPE,
            List.of(at(-16, 0), middle, raised),
            List.of(0L)));
    var crest = site.solve(road);
    assertTrue(crest.summary().contains("up to 1 block"), crest.summary());
    assertEquals(middle, RoadDetail.read(crest.data()).stations().get(16).at());
  }

  @Test
  void aDetourWithFixedEndsReportsItsInteriorDisplacement() throws LoweringRefusal {
    var road = site.road("west", horizontal(0), "first");
    var corners = List.of(at(-16, 0), at(-16, 8), at(16, 8), at(16, 0));
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, List.of(0L, 0L)));
    var result = site.solve(road);
    assertTrue(result.summary().contains("up to 8 blocks"), result.summary());
  }

  @Test
  void aSharedEndRebuildsTheOldElectionAndRestoresTheVacatedDeck() throws LoweringRefusal {
    var west = site.road("west", horizontal(2), "first");
    var east = site.road("east", List.of(at(16, 8), at(32, 8)), null);
    east.follows = false;
    site.interchange(line("first", horizontal(2)));
    site.solve(west);
    site.solve(east);
    site.build(west);
    site.build(east);
    site.previousRevision(east);
    var old = RoadDetail.read(east.files.get(RoadDetail.DETAIL));
    assertThrows(LoweringRefusal.class, () -> old.requireCurrent(site.problem(east).element()));
    site.interchange(line("first", horizontal(8)));
    site.solve(west);
    site.solve(east);
    var shared = at(16, 8);
    int writers = 0;
    for (var road : List.of(west, east)) {
      var detail = RoadDetail.read(road.files.get(RoadDetail.DETAIL));
      writers += (int) detail.cells().stream().filter(cell -> cell.at().equals(shared)).count();
    }
    assertEquals(1, writers);
    site.build(west);
    site.build(east);
    assertEquals(FollowerSite.AIR, site.at(at(0, 2)));
    assertEquals(FollowerSite.PAVING, site.at(shared));
    assertEquals(FollowerSite.PAVING, site.at(at(0, 8)));
  }

  @Test
  void aChangedPlanMovesTheDeckAndGivesBackItsOriginalGround() throws LoweringRefusal {
    var road = site.road("west", horizontal(2), "first");
    site.interchange(line("first", horizontal(2)));
    site.solve(road);
    site.build(road);
    assertEquals(FollowerSite.PAVING, site.at(at(0, 2)));
    site.interchange(line("first", horizontal(8)));
    var moved = site.solve(road);
    var detail = RoadDetail.read(moved.data());
    assertEquals(at(-16, 8), detail.stations().getFirst().at());
    assertTrue(
        detail.cells().stream()
            .anyMatch(cell ->
                cell.at().equals(at(0, 2))
                    && cell.action() == 2
                    && cell.target().equals(FollowerSite.AIR)));
    site.build(road);
    assertEquals(FollowerSite.AIR, site.at(at(0, 2)));
    assertEquals(FollowerSite.PAVING, site.at(at(0, 8)));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aMovedTurnReclaimsStandingPavingInEitherOrder(boolean keeperFirst) throws LoweringRefusal {
    var first = site.road("west", horizontal(0), "first");
    var second = site.road("east", horizontal(-12), "second");
    second.paving = new BlockState("minecraft:bricks", Map.of());
    site.interchange(line("first", horizontal(0)), line("second", horizontal(-12)));
    site.stale();
    site.build(first);
    site.build(second);
    site.stale();

    site.interchange(line("first", horizontal(12)), line("second", horizontal(0)));
    var shared = at(0, 0);
    if (keeperFirst) {
      site.solve(first);
      var restore = cell(first, shared);
      assertEquals(2, restore.action());
      assertEquals(FollowerSite.PAVING, restore.predecessor());
      assertEquals(FollowerSite.AIR, restore.target());
    }
    site.solve(second);
    var proposed = site.catalog();
    assertEquals(first.name, proposed.entries.get(shared).keeper());
    assertEquals(second.name, proposed.entries.get(shared).writer());
    if (keeperFirst) {
      assertTrue(proposed.hasPending(shared));
      assertEquals(2, cell(first, shared).action());
    }
    site.solve(first);
    site.stale();
    assertTrue(site.stale().isEmpty());

    var keeper = RoadDetail.read(first.files.get(RoadDetail.DETAIL));
    assertTrue(keeper.cells().stream().noneMatch(cell -> cell.at().equals(shared)));
    var claim =
        keeper.claims().stream().filter(c -> c.at().equals(shared)).findFirst().orElseThrow();
    assertEquals(0, claim.holding());
    assertEquals(FollowerSite.AIR, claim.original());
    assertFalse(site.catalog().hasPending(shared));
    assertEquals(second.name, site.catalog().entries.get(shared).writer());
    var cell = cell(second, shared);
    assertEquals(0, cell.action());
    assertEquals(FollowerSite.PAVING, cell.predecessor());
    assertEquals(second.paving, cell.target());
    site.build(first);
    site.build(second);
    assertEquals(second.name, site.owner(shared));
    assertEquals(FollowerSite.AIR, site.at(at(0, -12)));
    assertEquals(second.paving, site.at(shared));

    site.interchange(line("first", horizontal(12)), line("second", horizontal(-24)));
    site.solve(second);
    site.solve(first);
    site.stale();
    var returned = cell(first, shared);
    assertEquals(2, returned.action());
    assertEquals(second.paving, returned.predecessor());
    assertEquals(FollowerSite.AIR, returned.target());
    site.build(second);
    site.build(first);
    assertEquals(FollowerSite.AIR, site.at(shared));
    assertNull(site.owner(shared));
  }

  @Test
  void theCheckedMainCanMoveBeforeItsFollower() throws LoweringRefusal {
    var main = site.road("main_a", horizontal(0), null);
    main.follows = false;
    var turn = site.road("turn", horizontal(-12), "first");
    site.interchange(line("first", horizontal(-12)));
    site.stale();
    site.build(main);
    site.build(turn);
    main.corners = horizontal(12);
    site.solve(main);
    site.interchange(line("first", horizontal(0)));
    var shared = at(0, 0);
    assertEquals(2, cell(main, shared).action());
    site.solve(turn);
    assertEquals(0, cell(turn, shared).action());
    assertEquals(FollowerSite.PAVING, cell(turn, shared).predecessor());
    site.stale();
    assertTrue(site.stale().isEmpty());
    assertFalse(site.catalog().hasPending(shared));
    assertTrue(
        RoadDetail.read(main.files.get(RoadDetail.DETAIL)).cells().stream()
            .noneMatch(cell -> cell.at().equals(shared)));
    assertEquals(main.name, site.catalog().entries.get(shared).keeper());
    assertEquals(turn.name, site.catalog().entries.get(shared).writer());
    site.build(main);
    site.build(turn);
    assertEquals(main.name, site.owner(shared));
    var adoption = site.catalog().entries.get(shared).transfer();
    assertEquals(main.name, adoption.builder());
    assertEquals(turn.name, adoption.successor());
    assertEquals(FollowerSite.PAVING, adoption.state());
  }

  @Test
  void aPendingReturnNeedsTheExactLiveBuilderAndCurrentPeer() throws LoweringRefusal {
    var first = site.road("first", horizontal(0), "first");
    var second = site.road("second", horizontal(-12), "second");
    site.interchange(line("first", horizontal(0)), line("second", horizontal(-12)));
    site.stale();
    site.build(first);
    site.build(second);
    site.interchange(line("first", horizontal(12)), line("second", horizontal(0)));
    site.solve(first);
    var shared = at(0, 0);
    site.owner(shared, null);
    assertPendingReturn(second, shared);
    site.owner(shared, new Name("other"));
    assertPendingReturn(second, shared);
    site.owner(shared, second.name);
    assertPendingReturn(second, shared);
    site.owner(shared, first.name);
    first.corners = horizontal(16);
    assertPendingReturn(second, at(-16, 0));
    first.corners = horizontal(12);
    site.interchange(line("first", horizontal(16)), line("second", horizontal(0)));
    assertPendingReturn(second, at(-16, 0));
    site.interchange(line("first", horizontal(12)), line("second", horizontal(0)));
    second.follows = false;
    second.corners = horizontal(0);
    assertPendingReturn(second, at(-16, 0));
    second.follows = true;
    second.corners = horizontal(-12);
    site.replaceBlock(shared, new BlockState("minecraft:bricks", Map.of()));
    assertPendingReturn(second, shared);
    assertEquals(2, cell(first, shared).action());
    assertEquals(1, site.catalog().entries.get(shared).holding());
    assertEquals(horizontal(-12), second.corners);
  }

  @Test
  void theKeeperChecksTheAcceptedRailAndBaseWithoutWritingEither() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedShoulder(elevated);
    var upper = new Position(0, 74, 0);
    var lower = new Position(0, 73, 0);
    elevated.strand(upper);
    var turn = elevated.road("turn");
    for (int pass = 0; pass < 2; pass++) {
      var detail = RoadDetail.read(elevated.solve(main).data());
      assertTrue(
          detail.cells().stream()
              .noneMatch(cell -> cell.at().equals(upper) || cell.at().equals(lower)));
      var claim =
          detail.claims().stream().filter(c -> c.at().equals(upper)).findFirst().orElseThrow();
      assertEquals(0, claim.holding());
      assertEquals(FollowerSite.AIR, claim.original());
      assertFalse(elevated.catalog().hasPending(upper));
      assertEquals(new Name("turn"), elevated.catalog().entries.get(upper).writer());
      assertEquals(FollowerSite.PAVING, elevated.at(upper));
      assertEquals(FollowerSite.AIR, elevated.at(lower));
      elevated.solve(turn);
      assertEquals(turn.railing, cell(turn, upper).target());
      assertEquals(FollowerSite.PAVING, cell(turn, upper).predecessor());
      assertEquals(turn.paving, cell(turn, lower).target());
      assertEquals(FollowerSite.AIR, cell(turn, lower).predecessor());
      assertEquals(main.name, elevated.catalog().entries.get(upper).keeper());
    }

    elevated.solve(main);
    elevated.solve(main);
    elevated.solve(turn);
    elevated.solve(turn);
    assertFalse(elevated.catalog().hasPending(upper));
    assertEquals(turn.name, elevated.catalog().entries.get(upper).writer());
  }

  @Test
  void aChangedWallCanRepeatOverTheKeepersAdoptedPaving() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedRail(elevated);
    var turn = elevated.road("turn");
    var upper = new Position(0, 75, 1);
    var lower = new Position(0, 74, 1);
    for (int pass = 0; pass < 2; pass++) {
      elevated.solve(main);
      elevated.solve(turn);
      var catalog = elevated.catalog();
      assertFalse(catalog.hasPending(upper));
      assertFalse(catalog.hasPending(lower));
      assertEquals(main.name, catalog.entries.get(upper).keeper());
      assertEquals(main.name, catalog.entries.get(lower).keeper());
      assertEquals(turn.name, catalog.entries.get(upper).writer());
      assertEquals(turn.name, catalog.entries.get(lower).writer());
      assertNull(catalog.entries.get(upper).transfer());
      var adoption = catalog.entries.get(lower).transfer();
      assertEquals(main.name, adoption.builder());
      assertEquals(turn.name, adoption.successor());
      assertEquals(FollowerSite.PAVING, adoption.state());
      assertEquals(main.railing, cell(turn, upper).predecessor());
      assertEquals(turn.railing, cell(turn, upper).target());
      assertEquals(FollowerSite.PAVING, cell(turn, lower).predecessor());
      assertEquals(FollowerSite.PAVING, cell(turn, lower).target());
    }
  }

  @Test
  void aRepeatedWallNeedsTheExactLowerAdoptionAndBothLiveBuilders() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedRail(elevated);
    var turn = elevated.road("turn");
    var upper = new Position(0, 75, 1);
    var lower = new Position(0, 74, 1);
    elevated.solve(main);
    elevated.solve(turn);
    var adoption = elevated.catalog().entries.get(lower).transfer();

    elevated.owner(lower, null);
    assertRefused(elevated, turn);
    elevated.owner(lower, turn.name);
    assertRefused(elevated, turn);
    elevated.owner(lower, new Name("other"));
    assertRefused(elevated, turn);
    elevated.owner(lower, main.name);
    elevated.owner(upper, turn.name);
    assertRefused(elevated, turn);
    elevated.owner(upper, main.name);
    elevated.replaceBlock(upper, FollowerSite.WALL);
    assertRefused(elevated, turn);
    elevated.replaceBlock(upper, main.railing);

    elevated.adoption(lower, null);
    assertRefused(elevated, turn);
    elevated.adoption(
        lower,
        new GroundCatalog.Transfer(
            new Name("other"), turn.name, adoption.detail(), adoption.state()));
    assertRefused(elevated, turn);
    elevated.adoption(
        lower, new GroundCatalog.Transfer(main.name, turn.name, new byte[32], adoption.state()));
    assertRefused(elevated, turn);
    elevated.adoption(lower, adoption);
    elevated.solve(turn);
  }

  @Test
  void aRepeatedFenceCannotUseTheWallsConnectionException() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var connected =
        new BlockState(
            "minecraft:oak_fence", Map.of("east", "true", "west", "true", "waterlogged", "false"));
    var main = movedRail(elevated, connected, FollowerSite.FENCE);
    var turn = elevated.road("turn");
    elevated.solve(main);
    var upper = new Position(0, 75, 1);
    var lower = new Position(0, 74, 1);
    assertEquals(connected, cell(turn, upper).predecessor());
    assertEquals(FollowerSite.FENCE, cell(turn, upper).target());
    assertEquals(main.name, elevated.catalog().entries.get(lower).transfer().builder());
    assertFalse(elevated.catalog().hasPending(upper));
    assertRefused(elevated, turn);
  }

  private static FollowerSite.Road movedRail(FollowerSite elevated) throws LoweringRefusal {
    var connected =
        new BlockState(
            "minecraft:stone_brick_wall",
            Map.of("east", "low", "west", "low", "up", "false", "waterlogged", "false"));
    return movedRail(elevated, connected, FollowerSite.WALL);
  }

  /// The keeper withdraws a connected rail and the paving directly underneath. The turn keeps the
  /// paving unchanged and proposes the same material with different connections.
  private static FollowerSite.Road movedRail(
      FollowerSite elevated, BlockState connected, BlockState target) throws LoweringRefusal {
    var main = elevated.road("main_a", raised(74, 0), null);
    main.follows = false;
    main.width = 3;
    main.railing = connected;
    var turn = elevated.road("turn", raised(74, -12), "first");
    turn.width = 3;
    turn.railing = target;
    elevated.interchange(
        new RoadPlan.Line(new Name("first"), 3, FollowerSite.TYPE, turn.corners, List.of()));
    elevated.solve(main);
    elevated.solve(turn);
    elevated.build(main);
    elevated.build(turn);
    main.corners = raised(74, 12);
    elevated.solve(main);
    elevated.interchange(
        new RoadPlan.Line(new Name("first"), 3, FollowerSite.TYPE, raised(74, 0), List.of()));
    elevated.solve(turn);
    var upper = new Position(0, 75, 1);
    var lower = new Position(0, 74, 1);
    assertEquals(2, cell(main, upper).action());
    assertEquals(2, cell(main, lower).action());
    assertEquals(0, cell(turn, upper).action());
    assertEquals(0, cell(turn, lower).action());
    assertTrue(elevated.catalog().hasPending(upper));
    assertTrue(elevated.catalog().hasPending(lower));
    return main;
  }

  @Test
  void aRaisedEdgeRepeatsItsRailAboveBothBearingLayers() throws LoweringRefusal {
    var elevated = new FollowerSite(2, 1);
    var main = movedShoulder(elevated, 72);
    var turn = elevated.road("turn");
    var upper = new Position(0, 74, 0);
    var below = new Position(0, 73, 0);
    var base = new Position(0, 72, 0);
    elevated.strand(upper);
    elevated.solve(main);
    elevated.solve(turn);
    elevated.solve(main);
    elevated.solve(turn);
    assertEquals(turn.railing, cell(turn, upper).target());
    assertEquals(turn.paving, cell(turn, below).target());
    assertEquals(turn.paving, cell(turn, base).target());
    assertEquals(main.name, elevated.catalog().entries.get(upper).keeper());
    assertEquals(turn.name, elevated.catalog().entries.get(upper).writer());
    assertFalse(elevated.catalog().hasPending(upper));
  }

  @Test
  void aRepeatedRailNeedsTheSameKeeperBuilderAndPaint() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedShoulder(elevated);
    var turn = elevated.road("turn");
    var upper = new Position(0, 74, 0);
    var lower = new Position(0, 73, 0);
    elevated.solve(main);
    elevated.solve(turn);

    main.corners = raised(74, 16);
    assertRefused(elevated, turn);
    main.corners = raised(74, 12);
    elevated.owner(upper, turn.name);
    assertRefused(elevated, turn);
    elevated.owner(upper, new Name("other"));
    assertRefused(elevated, turn);
    elevated.owner(upper, null);
    assertRefused(elevated, turn);
    elevated.owner(upper, main.name);
    var rail = turn.railing;
    turn.railing = new BlockState("minecraft:gold_block", Map.of());
    assertRefused(elevated, turn);
    turn.railing = rail;
    var paint = turn.paving;
    turn.paving = new BlockState("minecraft:gold_block", Map.of());
    assertRefused(elevated, turn);
    turn.paving = paint;
    elevated.replaceBlock(upper, new BlockState("minecraft:gold_block", Map.of()));
    assertRefused(elevated, turn);
    elevated.replaceBlock(upper, FollowerSite.PAVING);
    elevated.replaceBlock(lower, new BlockState("minecraft:gold_block", Map.of()));
    assertRefused(elevated, turn);
    elevated.replaceBlock(lower, FollowerSite.AIR);
    elevated.solve(turn);
  }

  private static void assertRefused(FollowerSite elevated, FollowerSite.Road turn) {
    assertInstanceOf(Stopped.class, elevated.solver().solve(elevated.problem(turn), elevated.job));
  }

  @Test
  void theKeeperStillRefusesLostSupportAndChangedBuildersOrGuards() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedShoulder(elevated);
    var upper = new Position(0, 74, 0);
    var lower = new Position(0, 73, 0);
    elevated.strand(upper);
    var turn = elevated.road("turn");
    var paint = turn.paving;
    turn.paving = FollowerSite.PAVING;
    assertUnsupported(elevated, main);
    turn.paving = paint;
    elevated.owner(upper, null);
    assertUnsupported(elevated, main);
    elevated.owner(upper, new Name("turn"));
    assertUnsupported(elevated, main);
    elevated.owner(upper, main.name);
    elevated.owner(lower, new Name("other"));
    assertUnsupported(elevated, main);
    elevated.owner(lower, null);
    elevated.replaceBlock(upper, new BlockState("minecraft:gold_block", Map.of()));
    assertChangedGuard(elevated, main);
    elevated.replaceBlock(upper, FollowerSite.PAVING);
    elevated.replaceBlock(lower, new BlockState("minecraft:gold_block", Map.of()));
    assertUnsupported(elevated, main);
    assertTrue(elevated.catalog().hasPending(upper));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void anExistingBlockStillNeedsSupportOnEitherQuery(boolean byWithdrawal) throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedShoulder(elevated);
    var upper = new Position(0, 74, 0);
    var block = new Position(0, 76, 0);
    elevated.strand(upper);
    elevated.strandBlock(block, byWithdrawal);
    var stopped =
        assertInstanceOf(
            Stopped.class, elevated.solver().solve(elevated.problem(main), elevated.job));
    assertEquals(block, stopped.stops().getFirst().box().min());
    assertTrue(stopped.summary().contains("minecraft:gold_block unsupported"), stopped.summary());
    assertTrue(elevated.catalog().hasPending(upper));
  }

  @Test
  void aMissingPeerCannotSupplyTheRailAndBase() throws LoweringRefusal {
    var elevated = new FollowerSite(2);
    var main = movedShoulder(elevated);
    var upper = new Position(0, 74, 0);
    elevated.strand(upper);
    elevated.removeRoad("turn");
    var stopped =
        assertInstanceOf(
            Stopped.class, elevated.solver().solve(elevated.problem(main), elevated.job));
    assertTrue(stopped.summary().contains("turn"), stopped.summary());
    assertTrue(elevated.catalog().hasPending(upper));
  }

  private static void assertChangedGuard(FollowerSite elevated, FollowerSite.Road main) {
    var stopped =
        assertInstanceOf(
            Stopped.class, elevated.solver().solve(elevated.problem(main), elevated.job));
    assertTrue(stopped.summary().contains("changed since"), stopped.summary());
  }

  private static void assertUnsupported(FollowerSite elevated, FollowerSite.Road main) {
    var stopped =
        assertInstanceOf(
            Stopped.class, elevated.solver().solve(elevated.problem(main), elevated.job));
    assertTrue(stopped.summary().contains("unsupported at (0, 74, 0)"), stopped.summary());
  }

  /// The first pass gives back the main's shoulder, then a checked turn supplies the rail and base.
  private static FollowerSite.Road movedShoulder(FollowerSite elevated) throws LoweringRefusal {
    return movedShoulder(elevated, 73);
  }

  private static FollowerSite.Road movedShoulder(FollowerSite elevated, int height)
      throws LoweringRefusal {
    var main = elevated.road("main_a", raised(74, 0), null);
    main.follows = false;
    main.width = 3;
    var turn = elevated.road("turn", raised(height, -12), "first");
    turn.width = 3;
    turn.paving = new BlockState("minecraft:bricks", Map.of());
    turn.railing = new BlockState("minecraft:polished_andesite", Map.of());
    elevated.interchange(
        new RoadPlan.Line(new Name("first"), 3, FollowerSite.TYPE, turn.corners, List.of()));
    elevated.solve(main);
    elevated.solve(turn);
    elevated.build(main);
    elevated.build(turn);
    main.corners = raised(74, 12);
    elevated.solve(main);
    elevated.interchange(
        new RoadPlan.Line(new Name("first"), 3, FollowerSite.TYPE, raised(height, 1), List.of()));
    elevated.solve(turn);
    var upper = new Position(0, 74, 0);
    assertEquals(2, cell(main, upper).action());
    assertEquals(0, cell(turn, upper).action());
    assertEquals(FollowerSite.PAVING, cell(turn, upper).predecessor());
    assertEquals(turn.railing, cell(turn, upper).target());
    var base = cell(turn, new Position(0, 73, 0));
    assertEquals(FollowerSite.AIR, base.predecessor());
    assertEquals(turn.paving, base.target());
    assertTrue(elevated.catalog().hasPending(upper));
    return main;
  }

  private static List<Position> raised(int height, int z) {
    return List.of(new Position(-16, height, z), new Position(16, height, z));
  }

  private void assertPendingReturn(FollowerSite.Road road, Position at) {
    var stopped =
        assertInstanceOf(Stopped.class, site.solver().solve(site.problem(road), site.job));
    assertTrue(
        stopped.summary().contains("already proposes a restoration here"), stopped.summary());
    assertEquals(at, stopped.stops().getFirst().box().min());
  }

  private static RoadDetail.Cell cell(FollowerSite.Road road, Position at) throws LoweringRefusal {
    return RoadDetail.read(road.files.get(RoadDetail.DETAIL)).cells().stream()
        .filter(write -> write.at().equals(at))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void anEarlierElectionIsRebuiltForAnUnchangedCrossingFollower() throws LoweringRefusal {
    var west = site.road("west", horizontal(0), null);
    west.follows = false;
    site.solve(west);
    site.previousRevision(west);
    var northLine = List.of(at(0, -16), at(0, 16));
    var north = site.road("north", northLine, "first");
    site.interchange(line("first", northLine));
    assertTrue(site.solve(north).edits().isEmpty());
    // The former solver saw the written peer but ignored it in the election.
    west.lastPeers = List.of(north.digest());
    var previous = RoadDetail.read(west.files.get(RoadDetail.DETAIL));
    assertThrows(
        LoweringRefusal.class, () -> previous.requireCurrent(site.problem(west).element()));
    assertTrue(previous.cells().stream().anyMatch(cell -> cell.at().equals(at(0, 0))));

    var offers = site.stale();
    assertEquals(1, offers.size());
    assertTrue(offers.getFirst().edits().isEmpty());
    var refreshed = RoadDetail.read(offers.getFirst().data());
    assertTrue(refreshed.currentRevision());
    assertTrue(refreshed.cells().stream().noneMatch(cell -> cell.at().equals(at(0, 0))));
    var follower = RoadDetail.read(north.files.get(RoadDetail.DETAIL));
    assertTrue(follower.cells().stream().anyMatch(cell -> cell.at().equals(at(0, 0))));
    assertTrue(site.stale().isEmpty());
  }

  @Test
  void crossingFollowersSettleOnTheSecondPass() throws LoweringRefusal {
    var west = site.road("west", horizontal(-24), "first");
    var north = site.road("north", List.of(at(24, -16), at(24, 16)), "second");
    site.interchange(line("first", horizontal(0)), line("second", List.of(at(0, -16), at(0, 16))));
    var first = site.stale();
    assertEquals(2, first.size());
    assertTrue(first.stream().allMatch(offer -> offer.edits().size() == 1));
    var second = site.stale();
    assertEquals(1, second.size());
    assertTrue(second.getFirst().edits().isEmpty());
    assertTrue(site.stale().isEmpty());
    var crossing = at(0, 0);
    int writers = 0;
    for (var road : List.of(west, north)) {
      var detail = RoadDetail.read(road.files.get(RoadDetail.DETAIL));
      writers += (int) detail.cells().stream().filter(cell -> cell.at().equals(crossing)).count();
    }
    assertEquals(1, writers);
  }

  @Test
  void deletingOnlyFollowsLeavesMoveInertAndAllowsHandEdits() throws LoweringRefusal {
    var road = site.road("west", horizontal(2), "first");
    site.interchange(line("first", horizontal(8)));
    site.solve(road);
    road.follows = false;
    road.corners = horizontal(12);
    var detached =
        assertInstanceOf(Solution.class, new RoadSolver().solve(site.problem(road), site.job));
    assertTrue(detached.edits().isEmpty());
    assertEquals(at(-16, 12), RoadDetail.read(detached.data()).stations().getFirst().at());
    site.solve(road);
    site.interchange(line("first", horizontal(20)));
    assertTrue(site.stale().isEmpty());
    assertEquals(horizontal(12), road.corners);
  }

  private static RoadPlan.Line line(String key, List<Position> corners) {
    return new RoadPlan.Line(new Name(key), 1, FollowerSite.TYPE, corners, List.of());
  }

  private static List<Position> horizontal(int z) {
    return List.of(at(-16, z), at(16, z));
  }

  private static Position at(int x, int z) {
    return new Position(x, 65, z);
  }
}
