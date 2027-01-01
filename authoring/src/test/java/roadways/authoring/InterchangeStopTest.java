package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.InterchangeFixture.AT;
import static roadways.authoring.InterchangeFixture.BACKWARD;
import static roadways.authoring.InterchangeFixture.CLEARANCE;
import static roadways.authoring.InterchangeFixture.DIRECT;
import static roadways.authoring.InterchangeFixture.FIRST;
import static roadways.authoring.InterchangeFixture.FORWARD;
import static roadways.authoring.InterchangeFixture.OVER;
import static roadways.authoring.InterchangeFixture.SECOND;
import static roadways.authoring.InterchangeFixture.SITE;
import static roadways.authoring.InterchangeFixture.WIDTH;
import static roadways.authoring.InterchangeFixture.crossing;
import static roadways.authoring.InterchangeFixture.direct;
import static roadways.authoring.InterchangeFixture.move;
import static roadways.authoring.InterchangeFixture.pattern;
import static roadways.authoring.InterchangeFixture.ramp;
import static roadways.authoring.InterchangeFixture.road;
import static roadways.authoring.InterchangeFixture.type;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.InterchangeGeometry.Stop;

/// A rejected turn identifies the unavailable resource, even when the other turns would fit.
final class InterchangeStopTest {
  private static final Element EXIT = pattern(List.of(direct().getFirst()));

  @Test
  void aShallowLoopCanRunOutOfApproach() {
    shallowLoop(21, 7, "approach");
  }

  @Test
  void aShallowLoopCanRunOutOfArrival() {
    shallowLoop(7, 21, "arrival");
  }

  private static void shallowLoop(int first, int second, String end) {
    var roads =
        List.of(
            road("highway", first, List.of(new Position(-400, 72, 0), new Position(400, 72, 0))),
            road(
                "avenue", second, List.of(new Position(394, 64, -69), new Position(-394, 64, 69))));
    var moves = pattern(List.of(move("shallow", FIRST, FORWARD, BACKWARD, 1, 0)));
    check(roads, moves, ramp(), "shallow", "needs 2 more blocks for the loop " + end);
  }

  @Test
  void equalHeightLevelsNeedTwoBlocksEvenAtZeroClearance() {
    var moves =
        pattern(
            List.of(
                move("lower", FIRST, FORWARD, FORWARD, DIRECT, 0),
                move("upper", FIRST, FORWARD, BACKWARD, DIRECT, 1)));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false), AT, moves, ramp(), WIDTH, true, 0, SITE));
    assertTrue(stop.getMessage().contains("upper"));
    assertTrue(stop.getMessage().contains("2 more blocks of height"), stop.getMessage());
  }

  @Test
  void aCurvedLoopCannotLeaveThroughTheOpposingLanes() {
    checkWrongSide(true, true);
  }

  @Test
  void aCurvedLoopCannotJoinThroughTheOpposingLanes() {
    checkWrongSide(true, false);
  }

  @Test
  void mirroredLoopsKeepTheirLeftHandTrafficSideAtBothMouths() {
    checkWrongSide(false, true);
    checkWrongSide(false, false);
  }

  private static void checkWrongSide(boolean right, boolean departure) {
    var avenue = road("avenue", 9, List.of(new Position(0, 64, -400), new Position(0, 64, 400)));
    int x = departure ? 1 : -1;
    int z = right ? 1 : -1;
    var highway =
        road(
            "highway",
            13,
            List.of(
                new Position(-400 * x, 72, 0),
                new Position(55 * x, 72, 0),
                new Position(146 * x, 72, 338 * z)),
            48L);
    var roads = departure ? List.of(highway, avenue) : List.of(avenue, highway);
    int depart = departure || right ? FORWARD : BACKWARD;
    int arrive = !departure || right ? BACKWARD : FORWARD;
    var moves = pattern(List.of(move("loop", FIRST, depart, arrive, 1, 0)));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(roads, AT, moves, ramp(), WIDTH, right, CLEARANCE, SITE));
    assertTrue(stop.getMessage().contains("wrong traffic side"), stop.getMessage());
    assertTrue(stop.getMessage().contains("highway"));
    assertTrue(stop.getMessage().contains(departure ? "departure" : "arrival"));
  }

  @Test
  void aThirdParentCannotJoinTwoDecksTwoBlocksApart() {
    var roads =
        List.of(
            road("east", 9, List.of(new Position(-400, 64, 3), new Position(400, 64, 3))),
            road("south", 9, List.of(new Position(0, 65, -400), new Position(0, 65, 400))),
            road("west", 9, List.of(new Position(400, 66, -3), new Position(-400, 66, -3))));
    for (int clearance : List.of(0, 1)) {
      var stop =
          assertThrows(
              Stop.class,
              () ->
                  InterchangeGeometry.plan(roads, AT, EXIT, ramp(), WIDTH, true, clearance, SITE));
      assertTrue(stop.getMessage().contains("first_right"));
      assertTrue(stop.getMessage().contains("east"));
      assertTrue(stop.getMessage().contains("south"));
      assertTrue(stop.getMessage().contains("west"));
      assertTrue(stop.getMessage().contains("1 block"));
    }
  }

  @Test
  void aMouthCannotRejoinACurvedParentAfterParting() {
    var highway =
        road(
            "highway",
            13,
            List.of(
                new Position(-400, 72, 0), new Position(-151, 72, 0),
                new Position(-135, 72, -10), new Position(-110, 72, 12),
                new Position(-65, 72, 0), new Position(400, 72, 0)),
            16L,
            16L,
            16L,
            16L);
    var avenue = road("avenue", 9, List.of(new Position(0, 64, -400), new Position(0, 64, 400)));
    check(List.of(highway, avenue), EXIT, ramp(), "first_right", "highway", "rejoin", "block");
  }

  @Test
  void aCurvedArrivalCannotHaveASeparateContactBeforeTheMouth() {
    var highway =
        road(
            "highway",
            13,
            List.of(
                new Position(-400, 72, 0), new Position(-151, 72, 0),
                new Position(-135, 72, 10), new Position(-110, 72, -12),
                new Position(-65, 72, 0), new Position(400, 72, 0)),
            16L,
            16L,
            16L,
            16L);
    var avenue = road("avenue", 9, List.of(new Position(0, 64, -400), new Position(0, 64, 400)));
    var moves = pattern(List.of(direct().get(3)));
    check(List.of(highway, avenue), moves, ramp(), "second_left", "highway", "rejoin", "block");
  }

  @Test
  void aPatternNeedsOneToEightTurns() {
    check(crossing(false, false), pattern(List.of()), ramp(), "pattern", "1 to 8 moves");
    check(
        crossing(false, false),
        pattern(java.util.Collections.nCopies(9, direct().getFirst())),
        ramp(),
        "pattern",
        "1 to 8 moves");
  }

  @Test
  void theSiteMustAccommodateTheFullWidth() {
    var site =
        new org.assemblyengine.extension.api.space.Box(
            new Position(-2, 0, -2), new Position(2, 120, 2));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false), AT, EXIT, ramp(), WIDTH, true, CLEARANCE, site));
    assertTrue(stop.getMessage().contains("2 more blocks of assembly width"));
  }

  @Test
  void shortApproachNamesTheShortfall() {
    var roads =
        List.of(
            road("short", 13, List.of(new Position(-20, 72, 0), new Position(20, 72, 0))),
            crossing(false, false).getLast());
    check(roads, EXIT, ramp(), "first_right", "approach", "blocks");
  }

  @Test
  void radiusCannotFitTheAvailableLegs() {
    check(
        crossing(false, false),
        EXIT,
        type(4000, new Rational(2, 25)),
        "first_right",
        "min_radius",
        "blocks");
  }

  @Test
  void zeroGradeCannotChangeDeckHeight() {
    check(
        crossing(false, false),
        EXIT,
        type(16, new Rational(0, 1)),
        "first_right",
        "max_grade",
        "8 blocks");
  }

  @Test
  void insufficientClearanceCountsTheEmptyBlocks() {
    var roads =
        List.of(
            road("high", 13, List.of(new Position(-300, 67, 0), new Position(300, 67, 0))),
            crossing(false, false).getLast());
    check(roads, EXIT, ramp(), "first_right", "clear_over_road", "2 more blocks");
  }

  @Test
  void crossingMustBeAtTheNamedHeight() {
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false),
                    new Position(0, 63, 0),
                    EXIT,
                    ramp(),
                    WIDTH,
                    true,
                    CLEARANCE,
                    SITE));
    assertTrue(stop.getMessage().contains("at"));
    assertTrue(stop.getMessage().contains("1 block"));
  }

  @Test
  void duplicateDirectedTurnsCannotShareAPath() {
    var moves =
        pattern(List.of(direct().getFirst(), move("again", FIRST, FORWARD, FORWARD, OVER, 2)));
    check(crossing(false, false), moves, ramp(), "again", "first_right", "directed");
  }

  @Test
  void aRoadCannotTurnBackIntoItself() {
    var move =
        RoadMembers.strip(
            Map.of(
                "name",
                new Name("back"),
                "from",
                FIRST,
                "to",
                FIRST,
                "depart",
                FORWARD,
                "arrive",
                BACKWARD,
                "level",
                0L,
                "form",
                DIRECT));
    check(crossing(false, false), pattern(List.of(move)), ramp(), "back", "same road");
  }

  @Test
  void aReverseCarriagewayMustRunTheOtherWay() {
    var roads =
        List.of(
            crossing(false, false).getFirst(),
            crossing(false, false).getLast(),
            road("wrong", 9, List.of(new Position(-300, 72, -15), new Position(300, 72, -15))));
    check(roads, EXIT, ramp(), "first_right", "wrong", "reverse");
  }

  @Test
  void reverseCarriagewayNeedsClearanceEvenWhenUnused() {
    var roads =
        List.of(
            road("east", 9, List.of(new Position(-1200, 72, 3), new Position(1200, 72, 3))),
            crossing(false, false).getLast(),
            road("west", 9, List.of(new Position(1200, 75, -3), new Position(-1200, 75, -3))));
    check(roads, EXIT, ramp(), "first_right", "east", "west", "clear_over_road", "2 more blocks");
  }

  @Test
  void reverseCarriagewayNeedsClearanceAwayFromTheCrossing() {
    var roads =
        List.of(
            crossing(false, false).getFirst(),
            road("south", 9, List.of(new Position(-10, 64, -600), new Position(-10, 64, 600))),
            road("west", 9, List.of(new Position(600, 72, -10), new Position(-600, 72, -10))),
            road(
                "north",
                9,
                List.of(
                    new Position(10, 67, 600),
                    new Position(10, 67, -250),
                    new Position(-5, 67, -500)),
                0L));
    check(roads, EXIT, ramp(), "first_right", "north", "south", "clear_over_road", "2 more blocks");
  }

  @Test
  void zeroClearanceStillNeedsASeparatePassage() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-500, 65, 0), new Position(500, 65, 0))),
            crossing(false, true).getLast());
    var moves = pattern(List.of(move("loop", FIRST, FORWARD, BACKWARD, 1, 0)));
    var stop =
        assertThrows(
            Stop.class,
            () -> InterchangeGeometry.plan(roads, AT, moves, ramp(), WIDTH, true, 0, SITE));
    assertTrue(stop.getMessage().contains("loop"));
    assertTrue(stop.getMessage().contains("highway"));
    assertTrue(stop.getMessage().contains("1 more block"));
  }

  @Test
  void aLoopNeedsTheOppositeTurnForItsTrafficSide() {
    var moves = pattern(List.of(move("opposite", FIRST, FORWARD, FORWARD, 1, 0)));
    check(crossing(false, false), moves, ramp(), "opposite", "traffic side");
  }

  @Test
  void aDividedCrossingMustContainTheReferencePoint() {
    var roads =
        List.of(
            road("east", 9, List.of(new Position(-300, 72, 10), new Position(300, 72, 10))),
            crossing(false, false).getLast(),
            road("west", 9, List.of(new Position(300, 72, -10), new Position(-300, 72, -10))));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    roads, new Position(0, 64, 150), EXIT, ramp(), WIDTH, true, CLEARANCE, SITE));
    assertTrue(stop.getMessage().contains("divided crossing"));
    assertTrue(stop.getMessage().contains("blocks closer"));
  }

  @Test
  void aClimbingParentMustMatchTheMouthThroughTheOverlap() {
    var roads =
        List.of(
            road("slope", 13, List.of(new Position(-300, 57, 0), new Position(300, 87, 0))),
            crossing(false, false).getLast());
    check(roads, EXIT, ramp(), "first_right", "slope", "through the mouth", "block");
  }

  @Test
  void clearanceMustBeInRange() {
    for (int invalid : List.of(-1, 65)) {
      var stop =
          assertThrows(
              Stop.class,
              () ->
                  InterchangeGeometry.plan(
                      crossing(false, false), AT, EXIT, ramp(), WIDTH, true, invalid, SITE));
      assertTrue(stop.getMessage().contains("first_right"));
      assertTrue(stop.getMessage().contains("clear_over_road"));
    }
  }

  @Test
  void missingStemCannotCarryTheExit() {
    check(crossing(false, true), EXIT, ramp(), "first_right", "approach", "blocks");
  }

  @Test
  void aFlatSiteCannotContainAnOverpass() {
    var moves = pattern(List.of(move("fly", SECOND, FORWARD, FORWARD, OVER, 1)));
    var roof =
        new org.assemblyengine.extension.api.space.Box(SITE.min(), new Position(1800, 73, 1800));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false), AT, moves, ramp(), WIDTH, true, CLEARANCE, roof));
    assertTrue(stop.getMessage().contains("fly"));
    assertTrue(stop.getMessage().contains("blocks"));
  }

  @Test
  void overlappingParallelRoadsDoNotSelectACrossing() {
    var roads =
        List.of(
            crossing(false, false).getFirst(),
            road("parallel", 9, List.of(new Position(-400, 64, 0), new Position(400, 64, 0))));
    check(roads, EXIT, ramp(), "first_right", "ambiguous crossing");
  }

  @Test
  void noIntersectionBetweenNamedRoads() {
    var roads =
        List.of(
            crossing(false, false).getFirst(),
            road("far", 9, List.of(new Position(0, 64, 30), new Position(0, 64, 300))));
    check(roads, EXIT, ramp(), "first_right", "far", "crossing");
  }

  @Test
  void aRoadWithoutADriveStripCannotSupplyAMouth() {
    var walk =
        RoadDeck.lay(
            RoadMembers.road(7, List.of(new Position(-400, 72, 0), new Position(400, 72, 0))),
            RoadMembers.type(RoadMembers.remainder("walk", 2)));
    check(
        List.of(walk, crossing(false, false).getLast()),
        EXIT,
        ramp(),
        "first_right",
        "traffic side",
        "drive strip");
  }

  @Test
  void aTypeCannotAskForNegativeGrade() {
    check(crossing(false, false), EXIT, type(16, new Rational(-1, 2)), "first_right", "max_grade");
  }

  @Test
  void aTypeCannotAskForNegativeRadius() {
    check(crossing(false, false), EXIT, type(-1, new Rational(1, 10)), "first_right", "min_radius");
  }

  @Test
  void repeatedRoadNamesDoNotSupplySeparateCarriageways() {
    var roads = crossing(false, false);
    check(
        List.of(roads.getFirst(), roads.getLast(), roads.getFirst()),
        EXIT,
        ramp(),
        "first_right",
        "highway",
        "twice");
  }

  @Test
  void cannotJoinAHigherTurnBelowALowerTurn() {
    var pattern =
        pattern(
            List.of(
                move("under", FIRST, FORWARD, BACKWARD, OVER, 2),
                move("over", SECOND, FORWARD, FORWARD, OVER, 1)));
    var moves = TurnMove.read(pattern, AT);
    var below = road("under", 7, List.of(new Position(-100, 64, 0), new Position(100, 64, 0)));
    var above = road("over", 7, List.of(new Position(0, 80, -100), new Position(0, 80, 100)));
    var lower = new TurnFit(moves.getFirst(), 0, 1, below, 0, 0);
    var higher = new TurnFit(moves.getLast(), 1, 0, above, 0, 0);
    var limits = new TurnLimits(ramp(), WIDTH, CLEARANCE, SITE, moves.getFirst());
    var stop = assertThrows(Stop.class, () -> lower.ramp(higher, limits));
    assertTrue(stop.getMessage().contains("wrong height for level"));
    assertTrue(stop.getMessage().contains("21 more blocks"));
  }

  @Test
  void aMissingOrOffSiteCrossingNamesTheDistance() {
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false),
                    new Position(20, 64, 0),
                    EXIT,
                    ramp(),
                    WIDTH,
                    true,
                    CLEARANCE,
                    SITE));
    assertTrue(stop.getMessage().contains("at on both decks"));
    assertTrue(stop.getMessage().contains("16"));
  }

  @Test
  void theWidthMustFitTheType() {
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    crossing(false, false), AT, EXIT, ramp(), 1, true, CLEARANCE, SITE));
    assertTrue(stop.getMessage().contains("width"));
    assertTrue(stop.getMessage().contains("first_right"));
  }

  @Test
  void duplicateTurnNamesCannotGiveTwoRoadsOneLineKey() {
    var moves =
        pattern(
            List.of(
                direct().getFirst(), move("first_right", SECOND, FORWARD, BACKWARD, DIRECT, 0)));
    check(crossing(false, false), moves, ramp(), "first_right", "duplicate name");
  }

  @Test
  void aSingleRoadCannotSupplyBothMainRoads() {
    check(List.of(crossing(false, false).getFirst()), EXIT, ramp(), "first_right", "two to four");
  }

  private static void check(List<RoadDeck> roads, Element moves, Element type, String... expected) {
    var stop =
        assertThrows(
            Stop.class,
            () -> InterchangeGeometry.plan(roads, AT, moves, type, WIDTH, true, CLEARANCE, SITE));
    for (String part : expected) {
      assertTrue(stop.getMessage().contains(part), stop.getMessage());
    }
  }
}
