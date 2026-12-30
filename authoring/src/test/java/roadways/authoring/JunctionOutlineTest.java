package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// Member-only meetings with no kit, ground, records or saved roads.
final class JunctionOutlineTest {
  private static final Name CROSSING = new Name("meeting");
  private static final Position CENTER = at(0, 0);
  private static final Box SITE = new Box(new Position(-200, 0, -200), new Position(200, 100, 200));

  private static Position at(long x, long z) {
    return new Position(x, 64, z);
  }

  private static RoadDeck street(String name, Position from, Position to) {
    return street(name, from, to, 0);
  }

  private static RoadDeck street(String name, Position from, Position to, long rank) {
    return RoadDeck.lay(
        element(name, Map.of("line", List.of(from, to), "width", 13L)),
        type(
            Map.of(
                "rank",
                rank,
                "strips",
                List.of(
                    walk("left"),
                    strip("bank", 1, 1),
                    remainder("lanes", 0),
                    strip("curb", 1, 1),
                    walk("right")))));
  }

  private static RecordValue walk(String name) {
    return strip(
        Map.of("name", new Name(name), "use", 2, "width", 2L, "up", 1L, "paint", new Name("walk")));
  }

  private static RoadDeck path(String name, Position from, Position to) {
    return RoadDeck.lay(
        element(name, Map.of("line", List.of(from, to), "width", 3L)), type(remainder("path", 2)));
  }

  private static JunctionOutline lay(Position at, long corner, RoadDeck... roads) {
    var active = List.of(roads);
    return JunctionOutline.lay(
        CROSSING, at, active.stream().map(RoadDeck::name).toList(), corner, active, SITE, 4);
  }

  private static Column column(JunctionOutline outline, int x, int z) {
    return outline.columns().stream()
        .filter(c -> c.at().equals(at(x, z)))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void crossingRoundsBothCurbsAndWalksAndKeepsTheSmallestCore() {
    var east = street("east", at(-40, 0), at(40, 0));
    var south = street("south", at(0, -40), at(0, 40));
    var sharp = lay(CENTER, 0, east, south);
    var rounded = lay(CENTER, 4, east, south);

    // The side contacts at (7, 6) and (6, 7) are just beyond radius nine.
    assertEquals(10, sharp.radius());
    assertEquals(10, rounded.radius());
    assertEquals(
        List.of("south", "east", "south", "east"),
        rounded.arms().stream().map(a -> a.road().name().text()).toList());
    assertEquals(List.of(29, 51, 51, 29), rounded.arms().stream().map(a -> a.station(1)).toList());
    assertEquals(Use.EDGE, column(sharp, 4, 5).strip().use());
    assertEquals(Use.DRIVE, column(rounded, 4, 5).strip().use());
    assertEquals(Use.EDGE, column(rounded, 5, 5).strip().use());
    assertEquals(Use.WALK, column(rounded, 7, 7).strip().use());
    assertEquals(65, column(rounded, 7, 7).top());
    assertFalse(rounded.owns(at(8, 7)));
    assertFalse(rounded.owns(at(11, 0)));
    assertTrue(rounded.owns(at(10, 6)));
    assertTrue(column(rounded, 10, 6).original().isPresent());
    assertEquals(6, column(rounded, 10, 6).offset());
    assertEquals(50, column(rounded, 10, 6).station());
    assertTrue(column(rounded, 7, 7).original().isEmpty());
  }

  @Test
  void rankAndNameChooseBothWinnersAndFacingStripsIndependentOfInputOrder() {
    var east = street("east", at(-40, 0), at(40, 0), Long.MIN_VALUE);
    var south = street("south", at(0, -40), at(0, 40), Long.MAX_VALUE);
    var tied = street("south", at(0, -40), at(0, 40), Long.MIN_VALUE);
    var high = lay(CENTER, 4, south, east);
    var low = lay(CENTER, 4, east, tied);
    assertEquals(south, column(high, 0, 0).road());
    assertEquals(south, column(high, 4, 4).road());
    assertEquals(east, column(high, 5, 0).road());
    assertEquals(east, column(low, 0, 0).road());
    assertEquals(east, column(low, 4, 4).road());
    assertEquals("right", column(low, 7, 7).strip().name().text());
    assertEquals("left", column(high, 7, 7).strip().name().text());
    assertEquals(high.columns(), lay(CENTER, 4, east, south).columns());
  }

  @Test
  void stemEndsInsideTheCoreAndTheOppositeWalkStaysStraight() {
    var across = street("across", at(-45, 0), at(45, 0));
    var stem = street("stem", CENTER, at(0, 45));
    var outline = lay(CENTER, 4, stem, across);
    assertEquals(3, outline.arms().size());
    assertEquals(Use.WALK, column(outline, 0, -6).strip().use());
    assertFalse(outline.owns(at(0, -7)));
    assertEquals(Use.DRIVE, column(outline, 4, 5).strip().use());
    assertEquals(Use.WALK, column(outline, 7, 7).strip().use());
  }

  @Test
  void aSlantUsesActualMouthsAndReversedWrittenDirections() {
    var diagonal = street("diagonal", at(45, 45), at(-45, -45));
    var across = street("across", at(-65, 0), at(65, 0));
    var outline = lay(CENTER, 3, diagonal, across);
    assertEquals(4, outline.arms().size());
    assertEquals(
        List.of("across", "diagonal", "across", "diagonal"),
        outline.arms().stream().map(a -> a.road().name().text()).toList());
    for (var arm : outline.arms()) {
      assertTrue(outline.owns(arm.road().stations().get(arm.edge())));
      assertFalse(outline.owns(arm.outside()));
    }
    assertEquals(outline.columns(), lay(CENTER, 3, across, diagonal).columns());
  }

  @Test
  void fiveArmsShareOneSurfaceWithThePairAcrossNorth() {
    var north = street("north", CENTER, at(0, -80));
    var east = street("east", CENTER, at(80, 0));
    var southeast = street("southeast", CENTER, at(50, 70));
    var southwest = street("southwest", CENTER, at(-50, 70));
    var west = street("west", CENTER, at(-80, 0));
    var outline = lay(CENTER, 3, southwest, west, east, north, southeast);

    assertEquals(
        List.of(north, east, southeast, southwest, west),
        outline.arms().stream().map(JunctionOutline.Arm::road).toList());
    assertEquals(Use.DRIVE, column(outline, -4, -4).strip().use());
    assertEquals(Use.WALK, column(outline, -6, -6).strip().use());
  }

  @Test
  void singleRoadKeepsItsOwnEdgesAndRejectsAnEnd() {
    var one = street("one", at(-30, 0), at(30, 0));
    var outline = lay(at(0, 6), 4, one);
    assertEquals(CENTER, outline.center());
    assertEquals(7, outline.radius());
    assertEquals(2, outline.arms().size());
    assertEquals(15 * 13, outline.columns().size());
    assertTrue(outline.columns().stream().allMatch(c -> c.original().isPresent()));
    assertThrows(Refusal.class, () -> lay(at(30, 0), 0, one));
    assertThrows(Refusal.class, () -> lay(at(0, 7), 0, one));
  }

  @Test
  void aMedianIsInsideTheEnvelopeButTheCrossingDriveWins() {
    var avenue =
        RoadDeck.lay(
            element("avenue", Map.of("line", List.of(at(-50, 0), at(50, 0)), "width", 21L)),
            type(
                walk("left"),
                strip("first", 0, 7),
                strip(
                    Map.of(
                        "name",
                        new Name("median"),
                        "use",
                        1,
                        "width",
                        3L,
                        "up",
                        1L,
                        "paint",
                        new Name("planter"))),
                remainder("second", 0),
                walk("right")));
    var cross = street("cross", at(0, -50), at(0, 50));
    var outline = lay(CENTER, 4, avenue, cross);
    assertEquals("median", column(outline, 10, 0).strip().name().text());
    assertEquals(65, column(outline, 10, 0).top());
    assertEquals(cross, column(outline, 0, 0).road());
    assertEquals(Use.DRIVE, column(outline, 0, 0).strip().use());
  }

  @Test
  void sideContactIncludesBothDecksAndAParallelContactWithoutArmsStops() {
    var one = path("one", at(-25, 0), at(25, 0));
    var two = path("two", at(-25, 3), at(25, 3));
    var branch = path("branch", at(0, 4), at(0, 30));
    var shortPath = path("short", at(-25, 0), at(0, 0));
    var touching = path("touching", at(1, 0), at(25, 0));
    var outline = lay(CENTER, 0, shortPath, touching);
    assertEquals(2, outline.arms().size());
    assertTrue(outline.owns(at(0, 1)));
    assertTrue(outline.owns(at(1, 1)));
    assertThrows(Refusal.class, () -> lay(CENTER, 0, one, two, branch));
  }

  @Test
  void choosesTheNorthernContactWhenTwoMeetingsAreEquallyNear() {
    var across =
        RoadDeck.lay(
            element("across", Map.of("line", List.of(at(-40, 0), at(40, 0)), "width", 5L)),
            type(remainder("way", 0)));
    var loop =
        RoadDeck.lay(
            element(
                "loop",
                Map.of(
                    "line",
                    List.of(at(0, -3), at(0, -20), at(20, -20), at(20, 20), at(0, 20), at(0, 3)),
                    "width",
                    1L)),
            type(remainder("way", 0)));
    var outline = lay(CENTER, 0, across, loop);
    assertEquals(at(0, -2), outline.center());
    assertEquals(3, outline.arms().size());
    assertTrue(outline.owns(at(0, -3)));
    assertFalse(outline.owns(at(0, 3)));
    assertFalse(outline.owns(at(20, 0)));
  }

  @Test
  void contactStationsSeparatedByAnOutwardLoopCannotEnlargeTheInitialCore() {
    var across =
        RoadDeck.lay(
            element("across", Map.of("line", List.of(at(-40, 0), at(40, 0)), "width", 5L)),
            type(remainder("road", 0)));
    var loop =
        RoadDeck.lay(
            element(
                "loop",
                Map.of("line", List.of(at(0, -2), at(0, -12), at(1, -12), at(1, -2)), "width", 1L)),
            type(remainder("road", 0)));
    var refusal = assertThrows(Refusal.class, () -> lay(at(0, -2), 0, across, loop));
    assertTrue(refusal.getMessage().contains("between its meeting stations"));
  }

  @Test
  void aHigherReturnIntoTheCoreStillStopsBeforeNeighborValidation() {
    var loop =
        RoadDeck.lay(
            element(
                "loop",
                Map.of(
                    "line",
                    List.of(
                        at(-30, 0),
                        at(30, 0),
                        new Position(30, 66, 12),
                        new Position(0, 66, 12),
                        new Position(0, 66, 2)),
                    "width",
                    1L)),
            type(remainder("road", 0)));
    var failure = assertThrows(Refusal.class, () -> lay(CENTER, 3, loop));
    assertTrue(failure.getMessage().contains("returns into the core on a separate interval"));
  }

  @Test
  void permitsOneStationOnASingleWidePathAndDetectsTouchingJunctions() {
    var path =
        RoadDeck.lay(
            element("path", Map.of("line", List.of(at(-20, 0), at(20, 0)), "width", 1L)),
            type(remainder("way", 2)));
    var first = lay(CENTER, 0, path);
    var second =
        JunctionOutline.lay(
            new Name("second"), at(1, 0), List.of(path.name()), 0, List.of(path), SITE, 4);
    var far =
        JunctionOutline.lay(
            new Name("far"), at(2, 0), List.of(path.name()), 0, List.of(path), SITE, 4);
    assertEquals(0, first.radius());
    assertEquals(1, first.columns().size());
    JunctionOutline.requireSeparate(List.of(far, first));
    var refusal =
        assertThrows(Refusal.class, () -> JunctionOutline.requireSeparate(List.of(second, first)));
    assertTrue(refusal.getMessage().contains("meeting and second"));
    assertEquals(
        refusal.getMessage(),
        assertThrows(Refusal.class, () -> JunctionOutline.requireSeparate(List.of(first, second)))
            .getMessage());
  }

  @Test
  void aLaterContactWithTheFirstNamedNeighborTakesPrecedence() {
    var path =
        RoadDeck.lay(
            element("path", Map.of("line", List.of(at(-20, 0), at(20, 0)), "width", 3L)),
            type(remainder("way", 2)));
    var first =
        JunctionOutline.lay(
            new Name("alpha"), at(3, 0), List.of(path.name()), 0, List.of(path), SITE, 4);
    var second =
        JunctionOutline.lay(
            new Name("beta"), at(-3, 0), List.of(path.name()), 0, List.of(path), SITE, 4);
    var center = lay(CENTER, 0, path);
    var conflict =
        assertThrows(
            Refusal.class, () -> JunctionOutline.requireSeparate(List.of(second, center, first)));
    assertTrue(conflict.getMessage().contains("alpha and meeting"));
    assertEquals(at(1, -1), conflict.stop().box().min());
  }

  @Test
  void aTaperKeepsItsResolvedWalksAndCurbs() {
    var wide = street("wide", at(-40, 0), CENTER);
    var narrow =
        RoadDeck.lay(
            element("narrow", Map.of("line", List.of(CENTER, at(40, 0)), "width", 7L)),
            type(strip("left", 1, 1), remainder("way", 0), strip("right", 1, 1)));
    var tapers = new RoadTapers(wide, List.of(narrow));
    var outline = lay(CENTER, 0, tapers.apply(wide), tapers.apply(narrow));
    assertFalse(outline.owns(at(0, 4)));
    assertEquals(Use.EDGE, column(outline, 0, 3).strip().use());
    assertEquals(Use.WALK, column(outline, -6, 5).strip().use());
    assertEquals(Use.DRIVE, column(outline, -1, 2).strip().use());
  }

  @Test
  void stopsNameMissingAndUnnamedRoadsAndKeepAnOverpassSeparate() {
    var east = street("east", at(-40, 0), at(40, 0));
    var south = street("south", at(0, -40), at(0, 40));
    var unnamed = path("unnamed", at(8, -40), at(8, 40));
    var high = path("high", new Position(8, 70, -40), new Position(8, 70, 40));
    var names = List.of(east.name(), south.name());
    var missing =
        assertThrows(
            Refusal.class,
            () -> JunctionOutline.lay(CROSSING, CENTER, names, 4, List.of(east), SITE, 4));
    assertTrue(missing.getMessage().contains("south"));
    var close =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    CROSSING, CENTER, names, 4, List.of(east, south, unnamed), SITE, 4));
    assertEquals(
        "Road unnamed meets junction meeting at (7, 64, -10). Add it to roads or move it away.",
        close.stop().reason());
    assertEquals(at(7, -10), close.stop().box().min());

    var outline =
        JunctionOutline.lay(CROSSING, CENTER, names, 4, List.of(high, east, south), SITE, 4);
    assertFalse(outline.owns(new Position(8, 70, 0)));
    assertTrue(outline.owns(at(8, 0)));
  }

  @Test
  void narrowCrossingNeedsOneStationOnEachApproachUntilTheCornerGrows() {
    var east =
        RoadDeck.lay(
            element("east", Map.of("line", List.of(at(-30, 0), at(30, 0)), "width", 1L)),
            type(remainder("road", 0)));
    var north =
        RoadDeck.lay(
            element("north", Map.of("line", List.of(at(0, 30), at(0, -30)), "width", 1L)),
            type(remainder("road", 0)));
    var sharp = lay(CENTER, 0, east, north);
    var round = lay(CENTER, 4, east, north);
    assertEquals(1, sharp.radius());
    assertEquals(5, sharp.columns().size());
    assertEquals(4, round.radius());
    assertTrue(round.owns(at(1, 1)));
    assertTrue(round.owns(at(2, 1)));
    assertFalse(round.owns(at(2, 2)));
  }

  @Test
  void dividedRoadsKeepSeparateComponentsWhenEachArmCanStillReachTheOthers() {
    var divided =
        RoadDeck.lay(
            element("divided", Map.of("line", List.of(at(-40, 0), at(40, 0)), "width", 7L)),
            type(strip("first", 0, 3), strip("median", 1, 1), remainder("last", 0)));
    var branch = path("branch", at(0, 4), at(0, 40));
    var outline = lay(CENTER, 0, divided, branch);
    assertEquals(3, outline.arms().size());
    assertEquals(Use.EDGE, column(outline, 0, 0).strip().use());
    assertEquals(Use.WALK, column(outline, 0, 4).strip().use());
  }

  @Test
  void refusesASecondIntervalAndATypeWithoutTravel() {
    var loop =
        RoadDeck.lay(
            element(
                "loop",
                Map.of("line", List.of(at(-30, 0), at(30, 0), at(30, 2), at(-30, 2)), "width", 1L)),
            type(remainder("road", 0)));
    var edge =
        RoadDeck.lay(
            element("edge", Map.of("line", List.of(at(-30, 0), at(30, 0)), "width", 3L)),
            type(remainder("border", 1)));
    var returns = assertThrows(Refusal.class, () -> lay(CENTER, 3, loop));
    assertTrue(returns.getMessage().contains("separate interval"));
    var missing = assertThrows(Refusal.class, () -> lay(CENTER, 0, edge));
    assertTrue(missing.getMessage().contains("neither drive nor walk"));
  }

  @Test
  void rejectsNonlevelRoadsAndDistantSelectionsAndShortArms() {
    var east = street("east", at(-40, 0), at(40, 0));
    var rising = street("rising", CENTER, new Position(0, 68, 40));
    var shortRoad = street("short", at(0, -7), at(0, 7));
    var level = assertThrows(Refusal.class, () -> lay(CENTER, 0, east, rising));
    assertTrue(level.getMessage().contains("rising"));
    assertThrows(Refusal.class, () -> lay(at(20, 0), 0, east, shortRoad));
    assertThrows(Refusal.class, () -> lay(CENTER, 4, east, shortRoad));
    assertThrows(Refusal.class, () -> lay(CENTER, Long.MAX_VALUE, east));
  }
}
