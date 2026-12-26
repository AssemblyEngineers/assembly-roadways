package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.InterchangeFixture.AT;
import static roadways.authoring.InterchangeFixture.CLEARANCE;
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
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.InterchangeGeometry.Stop;

/// Small measured cases for the constraints on a fitted line.
final class InterchangeFitTest {
  @Test
  void twoTangentsNeedMoreRoomOnTheirCommonLeg() {
    var move = first();
    var path =
        TurnPath.from(
            List.of(
                new Position(-50, 64, 0), new Position(0, 64, 0),
                new Position(0, 64, 20), new Position(50, 64, 20)),
            0,
            3,
            16);
    var stop = assertThrows(Stop.class, () -> path.lay(move, limits(move), null));
    assertTrue(stop.getMessage().contains("12 more blocks on leg 2 for min_radius 16"));
  }

  @Test
  void aSecondContactOutsideTheMouthCannotJoinTheParent() {
    var roads = crossing(false, false);
    var move = first();
    var line =
        road(
            "first_right",
            7,
            List.of(
                new Position(-200, 72, 5),
                new Position(-150, 72, 40),
                new Position(-100, 72, 5),
                new Position(-60, 72, 50),
                new Position(-3, 64, 200)),
            16L,
            16L,
            16L);
    var fit = new TurnFit(move, 0, 1, line, 0, line.stations().size() - 1);
    var crossing = new InterchangeRoads(roads, move, 1, CLEARANCE);
    var stop =
        assertThrows(Stop.class, () -> TurnFit.check(fit, crossing, List.of(), limits(move)));
    assertTrue(stop.getMessage().contains("outside its mouth"));
  }

  @Test
  void fractionalClimbsCannotBePooledAcrossACorner() {
    var move = first();
    var limits = limits(move);
    var points = List.of(new Position(0, 64, 0), new Position(12, 64, 0), new Position(24, 65, 0));
    var profile = new TurnProfile(move, limits, List.of(0, 12, 24), points);
    var stop = assertThrows(Stop.class, () -> profile.climb(0, 2));
    assertTrue(stop.getMessage().contains("1 more station"));
  }

  @Test
  void countsStepsAndRaisedStripsWhenMeasuringClearance() {
    var strip = new RoadDeck.Strip(new Name("walk"), RoadDeck.Use.WALK, 0, 1, 1, new Name("stone"));
    var lower = new RoadDeck.Column(AT, 0, 0, strip, Optional.of(new Position(0, 66, 0)));
    var upper = new RoadDeck.Column(new Position(0, 69, 0), 0, 0, strip, Optional.empty());
    var stop =
        assertThrows(
            Stop.class,
            () ->
                TurnFit.clear(
                    first(), lower, upper, CLEARANCE, new Name("lower"), new Name("upper")));
    assertTrue(stop.getMessage().contains("2 more blocks"));
  }

  @Test
  void aCircuitCannotReturnOverTheFirstRun() {
    var points =
        List.of(
            new Position(-90, 64, 0),
            new Position(80, 64, 0),
            new Position(80, 64, 80),
            new Position(0, 64, 80),
            new Position(0, 72, -80));
    var move = first();
    var path = TurnPath.from(points, 0, 4, 16);
    var stop = assertThrows(Stop.class, () -> path.lay(move, limits(move), null));
    assertTrue(stop.getMessage().contains("itself"));
  }

  @Test
  void oneBlockOfHeightStillJoinsAtZeroClearance() {
    var moves =
        TurnMove.read(
            pattern(
                List.of(
                    move("upper", SECOND, FORWARD, FORWARD, OVER, 1),
                    move("lower", FIRST, FORWARD, 1, OVER, 0))),
            AT);
    var under = road("lower", 7, List.of(new Position(-100, 72, 0), new Position(100, 72, 0)));
    var lower = new TurnFit(moves.getLast(), 0, 1, under, 0, 0);
    var limits = new TurnLimits(ramp(), WIDTH, 0, SITE, moves.getFirst());
    for (int y : List.of(72, 73, 74)) {
      var above = road("upper", 7, List.of(new Position(0, y, -100), new Position(0, y, 100)));
      var upper = new TurnFit(moves.getFirst(), 1, 0, above, 0, 0);
      if (y == 74) {
        upper.ramp(lower, limits);
      } else {
        var stop = assertThrows(Stop.class, () -> upper.ramp(lower, limits));
        assertTrue(stop.getMessage().contains(y == 72 ? "2 more blocks" : "1 more block for"));
      }
    }
  }

  @Test
  void aHigherRampNeedsRoomAboveTheLowerOne() {
    var moves =
        TurnMove.read(
            pattern(
                List.of(
                    move("upper", SECOND, FORWARD, FORWARD, OVER, 1),
                    move("lower", FIRST, FORWARD, 1, OVER, 0))),
            AT);
    var under = road("lower", 7, List.of(new Position(-100, 72, 0), new Position(100, 72, 0)));
    var above = road("upper", 7, List.of(new Position(0, 74, -100), new Position(0, 74, 100)));
    var lower = new TurnFit(moves.getLast(), 0, 1, under, 0, 0);
    var upper = new TurnFit(moves.getFirst(), 1, 0, above, 0, 0);
    var stop = assertThrows(Stop.class, () -> upper.ramp(lower, limits(moves.getFirst())));
    assertTrue(stop.getMessage().contains("3 more blocks"));
    assertTrue(stop.getMessage().contains("clear_over_road"));
  }

  @Test
  void sameHeightCrossingNeedsRoomInPlan() {
    var moves =
        TurnMove.read(
            pattern(
                List.of(
                    move("upper", SECOND, FORWARD, FORWARD, OVER, 0),
                    move("lower", FIRST, FORWARD, 1, OVER, 0))),
            AT);
    var under = road("lower", 7, List.of(new Position(-100, 72, 0), new Position(100, 72, 0)));
    var above = road("upper", 7, List.of(new Position(0, 72, -100), new Position(0, 72, 100)));
    var lower = new TurnFit(moves.getLast(), 0, 1, under, 0, 0);
    var upper = new TurnFit(moves.getFirst(), 1, 0, above, 0, 0);
    var stop = assertThrows(Stop.class, () -> upper.ramp(lower, limits(moves.getFirst())));
    assertTrue(stop.getMessage().contains("same level"));
    assertTrue(stop.getMessage().contains("lower"));
  }

  @Test
  void aLevelRoadNeedsNoGradeAllowance() {
    var roads =
        List.of(
            road("first", 13, List.of(new Position(-400, 64, 0), new Position(400, 64, 0))),
            crossing(false, false).getLast());
    var moves = pattern(List.of(direct().getFirst()));
    var result =
        InterchangeGeometry.plan(
            roads, AT, moves, type(16, new Rational(0, 1)), WIDTH, true, CLEARANCE, SITE);
    assertEquals(new Rational(0, 1), result.getFirst().steepest());
  }

  private static TurnMove first() {
    return TurnMove.read(pattern(List.of(direct().getFirst())), AT).getFirst();
  }

  private static TurnLimits limits(TurnMove move) {
    return new TurnLimits(ramp(), WIDTH, CLEARANCE, SITE, move);
  }
}
