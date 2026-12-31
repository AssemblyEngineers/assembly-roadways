package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.InterchangeFixture.AT;
import static roadways.authoring.InterchangeFixture.BACKWARD;
import static roadways.authoring.InterchangeFixture.CLEARANCE;
import static roadways.authoring.InterchangeFixture.DIRECT;
import static roadways.authoring.InterchangeFixture.FIRST;
import static roadways.authoring.InterchangeFixture.FORWARD;
import static roadways.authoring.InterchangeFixture.LOOP;
import static roadways.authoring.InterchangeFixture.SECOND;
import static roadways.authoring.InterchangeFixture.SITE;
import static roadways.authoring.InterchangeFixture.WIDTH;
import static roadways.authoring.InterchangeFixture.move;
import static roadways.authoring.InterchangeFixture.pattern;
import static roadways.authoring.InterchangeFixture.road;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadPlan;

/// Check the requests against the fitted keys, independent of their order in the pattern.
class InterchangeOfferTest {
  @Test
  void reviewReportsEachActualLoopRadiusAlongsideTheTightestBend() throws Exception {
    var roads = InterchangeFixture.crossing(false, false);
    var result = offer(roads, InterchangeFixture.clover());
    var lines = PlanWriter.read(result.data()).lines();
    for (var line : lines) {
      if (line.radii().get(1) > InterchangeFixture.MIN_RADIUS) {
        assertTrue(
            result
                .summary()
                .contains(
                    line.name().text()
                        + " proposes valley_"
                        + line.name().text()
                        + ". Loop radius "
                        + line.radii().get(1)
                        + " blocks. Tightest curve 16 blocks"));
      }
    }
    assertEquals(4, result.summary().lines().filter(line -> line.contains("Loop radius")).count());
  }

  @Test
  void aRequestedLoopRadiusIsWrittenToThePlanAndReviewed() throws Exception {
    var moves = pattern(List.of(move("bend", FIRST, FORWARD, BACKWARD, LOOP, 0)));
    var result = offer(InterchangeFixture.crossing(false, false), moves, 64L);
    var line = PlanWriter.read(result.data()).lines().getFirst();
    assertEquals(List.of(16L, 64L, 64L, 64L, 16L), line.radii());
    assertTrue(result.summary().contains("Loop radius 64 blocks. Tightest curve 16 blocks"));
  }

  @Test
  void changingTheRadiusRetainsTheSavedNameAndUpdatesOnlyThePlan() throws Exception {
    var roads = InterchangeFixture.crossing(false, false);
    var moves = pattern(List.of(move("bend", FIRST, FORWARD, BACKWARD, LOOP, 0)));
    var before = PlanWriter.read(offer(roads, moves, 64L).data());
    var result = offer(roads, moves, 80L, before.proposals());
    var after = PlanWriter.read(result.data());
    assertTrue(result.edits().isEmpty());
    assertEquals(1, after.proposals().size());
    assertEquals(before.proposals().getFirst().line(), after.proposals().getFirst().line());
    assertEquals(before.proposals().getFirst().road(), after.proposals().getFirst().road());
    assertEquals(List.of(16L, 80L, 80L, 80L, 16L), after.lines().getFirst().radii());
    assertTrue(result.summary().contains("bend last proposed valley_bend. Loop radius 80 blocks"));
  }

  @Test
  void warnsAtBothEndsOfTheDiamondOnlyOnTheRoadWithTheRestriction() throws Exception {
    var roads = InterchangeFixture.libraryRoads(true, false, 64);
    var pattern = InterchangeFixture.declared("std_diamond");
    var ordinary = offer(roads, pattern);
    assertFalse(ordinary.summary().contains("Warning."));

    var restricted = withType(roads.getLast(), "express", Map.of("merge_only", 1));
    var result = offer(List.of(roads.getFirst(), restricted), pattern);
    assertEquals(ordinary.edits(), result.edits());
    assertEquals(4, result.edits().size());
    for (var turn : List.of("first_right", "first_left", "second_right", "second_left")) {
      assertTrue(
          result.summary().contains("Warning. Move " + turn + " uses a junction on crossroad"),
          result.summary());
    }
  }

  @Test
  void anUnmarkedTypeAllowsJunctionsRegardlessOfItsNameAndRank() throws Exception {
    var roads = InterchangeFixture.libraryRoads(true, false, 64);
    var second = withType(roads.getLast(), "std_freeway", Map.of("rank", 4L));
    var result =
        offer(List.of(roads.getFirst(), second), InterchangeFixture.declared("std_half_diamond"));
    assertFalse(result.summary().contains("Warning."));
  }

  @Test
  void warnsOnlyForMovesOnTheRestrictedReverseCarriageway() throws Exception {
    var north = road("north", 21, List.of(new Position(25, 64, 900), new Position(25, 64, -900)));
    var roads =
        List.of(
            road("east", 9, List.of(new Position(-900, 72, 10), new Position(900, 72, 10))),
            road("south", 21, List.of(new Position(-25, 64, -900), new Position(-25, 64, 900))),
            road("west", 9, List.of(new Position(900, 72, -10), new Position(-900, 72, -10))),
            withType(north, "express", Map.of("merge_only", 1)));
    var directed = InterchangeFixture.declared("std_partial_clover");
    var moves = new Name("moves");
    var pattern =
        InterchangeFixture.pattern(
            List.of(
                directed.record(moves, 0),
                directed.record(moves, 1),
                directed.record(moves, 2),
                directed.record(moves, 3)));
    var result = offer(roads, pattern);
    assertEquals(
        List.of(
            "Warning. Move first_left uses a junction on north, whose road type is meant for merges only.",
            "Warning. Move second_right uses a junction on north, whose road type is meant for merges only."),
        result.summary().lines().filter(line -> line.startsWith("Warning.")).toList());
  }

  @Test
  void warnsForAutomaticJunctionsAcrossTrafficAtArrivalAndDeparture() throws Exception {
    var roads = InterchangeFixture.libraryRoads(true, false, 64);
    var restricted = withType(roads.getLast(), "express", Map.of("merge_only", 1));
    var turns =
        List.of(
            move("entry", FIRST, FORWARD, BACKWARD, DIRECT, 0),
            move("exit", SECOND, FORWARD, FORWARD, DIRECT, 0));
    for (var turn : turns) {
      var pattern = pattern(List.of(turn));
      var ordinary = offer(roads, pattern);
      var result = offer(List.of(roads.getFirst(), restricted), pattern);
      assertFalse(ordinary.summary().contains("Warning."));
      assertEquals(ordinary.edits(), result.edits());
      assertTrue(
          result
              .summary()
              .contains(
                  "Warning. Move "
                      + turn.name(new Name("name")).text()
                      + " uses a junction on crossroad"),
          result.summary());
    }
  }

  @Test
  void mergesLoopsAndFlyoversOnMergeOnlyRoadsGiveNoWarning() throws Exception {
    var roads = InterchangeFixture.libraryRoads(false, false, 72);
    for (var name : List.of("std_clover", "std_stack", "std_turbine")) {
      var result = offer(roads, InterchangeFixture.declared(name));
      assertFalse(result.summary().contains("Warning."), result.summary());
    }
  }

  private static RoadDeck withType(RoadDeck road, String name, Map<String, ?> fields) {
    var type = InterchangeFixture.avenue(name, fields);
    var design =
        RoadMembers.element(
            road.name().text(), Map.of("width", road.width(), "line", road.corners()));
    return RoadDeck.lay(design, type);
  }

  /// Exercise the normal offer and writer with fresh ramp names and a fixed design digest.
  private static Solution offer(List<RoadDeck> roads, Element pattern) throws Exception {
    return offer(roads, pattern, null);
  }

  private static Solution offer(List<RoadDeck> roads, Element pattern, Long loopRadius)
      throws Exception {
    return offer(roads, pattern, loopRadius, List.of());
  }

  private static Solution offer(
      List<RoadDeck> roads, Element pattern, Long loopRadius, List<RoadPlan.Proposal> proposals)
      throws Exception {
    var owner =
        CapturedView.forward(
            Element.class,
            RoadMembers.element("valley", Map.of()),
            (method, _) -> method.equals("digest") ? ByteBuffer.allocate(32) : null);
    var problem =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (_, method, _) ->
                    switch (method.getName()) {
                      case "element" -> owner;
                      case "requireUnused", "requireUnlinked", "reportPrevious" -> null;
                      default -> throw new AssertionError(method);
                    });
    var ramp = InterchangeFixture.ramp();
    var history = new SavedTurns();
    var fit =
        InterchangeGeometry.plan(
            roads, AT, pattern, ramp, WIDTH, true, CLEARANCE, SITE, history, loopRadius);
    var inputs = roads.stream().map(road -> input(road.name())).toList();
    var offer =
        new InterchangeOffer(
            new RoadSettings(0, 6, 8, CLEARANCE),
            input(pattern.name()),
            input(ramp.name()),
            inputs,
            proposals,
            history.arms());
    return offer.propose(problem, WIDTH, fit);
  }

  private static PlanWriter.Input input(Name name) {
    return new PlanWriter.Input(name, ByteBuffer.allocate(32));
  }

  @Test
  void refusesAMissingTurnAndRepeatedRequests() {
    var right = new Name("right");
    var turns =
        List.of(new InterchangeGeometry.Turn(right, List.of(), List.of(), 16, new Rational(0, 1)));
    var requested = request("right", "orchard");
    var owner = RoadMembers.element("valley", Map.of("requests", List.of(requested)));
    assertEquals(Map.of(right, new Name("orchard")), InterchangeOffer.requests(owner, turns));

    var repeated =
        RoadMembers.element(
            "valley", Map.of("requests", List.of(requested, request("right", "mill"))));
    assertThrows(IllegalArgumentException.class, () -> InterchangeOffer.requests(repeated, turns));
    var absent =
        RoadMembers.element("valley", Map.of("requests", List.of(request("left", "mill"))));
    assertThrows(IllegalArgumentException.class, () -> InterchangeOffer.requests(absent, turns));
  }

  private static RecordValue request(String move, String road) {
    return RoadMembers.strip(Map.of("move", new Name(move), "road", new Name(road)));
  }
}
