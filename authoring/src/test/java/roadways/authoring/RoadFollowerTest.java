package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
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
