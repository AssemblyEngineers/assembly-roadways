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
import static roadways.authoring.InterchangeFixture.crossing;
import static roadways.authoring.InterchangeFixture.move;
import static roadways.authoring.InterchangeFixture.pattern;
import static roadways.authoring.InterchangeFixture.ramp;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.InterchangeGeometry.Stop;

/// Explicit requests constrain the central bends. The leads still use the ramp limits.
class LoopRadiusTest {
  @Test
  void allFourLoopsUseTheSameRadiusAndDirectTurnsKeepTheirOwnBends() {
    var fit = plan(InterchangeFixture.clover(), 64L);
    assertEquals(4, fit.loopRadii().size());
    for (var turn : fit.turns()) {
      if (fit.loopRadii().containsKey(turn.name())) {
        assertEquals(List.of(16L, 64L, 64L, 64L, 16L), turn.radii());
      } else {
        assertFalse(turn.radii().contains(64L));
      }
    }
  }

  @Test
  void aTurnOverridesTheInterchangeAndWorksWithoutADefault() {
    var moves = pattern(List.of(loop(80), move("opposite", FIRST, BACKWARD, FORWARD, LOOP, 0)));
    var fit = plan(moves, 64L);
    assertEquals(Map.of(new Name("bend"), 80L, new Name("opposite"), 64L), fit.loopRadii());
    var mixed = plan(moves, null);
    assertEquals(fit.turns().getFirst(), mixed.turns().getFirst());
    assertEquals(
        plan(pattern(List.of(move("opposite", FIRST, BACKWARD, FORWARD, LOOP, 0))), null)
            .turns()
            .getFirst(),
        mixed.turns().getLast());
  }

  @Test
  void anImpossibleChoiceNamesTheObstructionAndAVerifiedAlternative() {
    var moves = pattern(List.of(move("bend", FIRST, FORWARD, BACKWARD, LOOP, 0)));
    var automatic = plan(moves, null).loopRadii().get(new Name("bend"));
    for (long requested : List.of(8L, 1500L)) {
      var stop = assertThrows(Stop.class, () -> plan(moves, requested));
      assertTrue(
          stop.getMessage().contains(requested == 8 ? "min_radius 16" : "approach on highway"),
          stop.getMessage());
      assertTrue(
          stop.getMessage().contains("fits with loop_radius " + automatic), stop.getMessage());
      assertEquals(automatic, plan(moves, automatic).loopRadii().get(new Name("bend")));
    }
  }

  @Test
  void aGradeShortfallDoesNotEnlargeTheChosenCircuit() {
    var moves = pattern(List.of(loop(16)));
    var roads =
        List.of(
            InterchangeFixture.road(
                "highway", 13, List.of(new Position(-1200, 80, 0), new Position(1200, 80, 0))),
            crossing(false, false).getLast());
    var stop =
        assertThrows(
            Stop.class,
            () -> InterchangeGeometry.plan(roads, AT, moves, ramp(), WIDTH, true, CLEARANCE, SITE));
    assertTrue(stop.getMessage().contains("max_grade 2/25"), stop.getMessage());
    assertTrue(stop.getMessage().contains("fits with loop_radius"), stop.getMessage());
  }

  @Test
  void aSuggestedSharedRadiusFitsAllTheLoopsAndTheOtherRamps() {
    var moves = InterchangeFixture.clover();
    var stop = assertThrows(Stop.class, () -> plan(moves, 1500L));
    var message = stop.getMessage();
    var marker = "fits with loop_radius ";
    assertTrue(message.contains(marker), message);
    var radius =
        Long.parseLong(message.substring(message.indexOf(marker) + marker.length()).split(" ")[0]);
    var revised = plan(moves, radius);
    assertEquals(4, revised.loopRadii().size());
    assertTrue(revised.loopRadii().values().stream().allMatch(value -> value == radius));
  }

  @Test
  void aDirectRampCanBeBlockedByAnIndividualLoopOverride() {
    var roads = crossing(false, false);
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    roads, AT, cloverWithWestSouth(400), ramp(), WIDTH, true, CLEARANCE, SITE, 64));
    assertEquals(new Name("second_left"), stop.turn());
    assertTrue(
        stop.getMessage().contains("fits with loop_radius 64 on turn west_south"),
        stop.getMessage());
    assertFalse(stop.getMessage().contains("Requested loop_radius 64 on the interchange"));
    assertEquals(
        8,
        InterchangeGeometry.plan(
                roads, AT, cloverWithWestSouth(64), ramp(), WIDTH, true, CLEARANCE, SITE, 64)
            .size());
  }

  private static Element cloverWithWestSouth(long radius) {
    var clover = InterchangeFixture.clover();
    var moves = new ArrayList<RecordValue>();
    var field = new Name("moves");
    for (int i = 0; i < clover.count(field); i++) {
      var row = clover.record(field, i);
      if (row.name(new Name("name")).text().equals("west_south")) {
        row =
            RoadMembers.strip(
                Map.of(
                    "name",
                    new Name("west_south"),
                    "from",
                    FIRST,
                    "depart",
                    BACKWARD,
                    "to",
                    SECOND,
                    "arrive",
                    FORWARD,
                    "form",
                    LOOP,
                    "level",
                    0L,
                    "loop_radius",
                    radius));
      }
      moves.add(row);
    }
    return pattern(moves);
  }

  @Test
  void aShortExplicitLoopCanFitWhereAutomaticSizingFails() {
    var roads =
        List.of(
            crossing(false, false).getFirst(),
            InterchangeFixture.road(
                "avenue", 9, List.of(new Position(0, 64, -1200), new Position(0, 64, 30))));
    var moves = pattern(List.of(move("south_east", SECOND, FORWARD, FORWARD, LOOP, 0)));
    assertThrows(
        Stop.class,
        () -> InterchangeGeometry.plan(roads, AT, moves, ramp(), WIDTH, true, CLEARANCE, SITE));
    var stop =
        assertThrows(
            Stop.class,
            () ->
                InterchangeGeometry.plan(
                    roads, AT, moves, ramp(), WIDTH, true, CLEARANCE, SITE, 64));
    assertTrue(stop.getMessage().contains("approach on avenue"), stop.getMessage());
    var marker = "fits with loop_radius ";
    var message = stop.getMessage();
    assertTrue(message.contains(marker), message);
    var radius =
        Long.parseLong(message.substring(message.indexOf(marker) + marker.length()).split(" ")[0]);
    assertEquals(
        radius,
        InterchangeGeometry.plan(roads, AT, moves, ramp(), WIDTH, true, CLEARANCE, SITE, radius)
            .getFirst()
            .radii()
            .get(1));
  }

  @Test
  void aWrongWayLoopCannotBeFixedByChangingItsRadius() {
    var moves = pattern(List.of(move("bend", FIRST, FORWARD, FORWARD, LOOP, 0)));
    var stop = assertThrows(Stop.class, () -> plan(moves, 64L));
    assertTrue(stop.getMessage().contains("opposite turning direction"));
    assertFalse(stop.getMessage().contains("fits with loop_radius"));
  }

  @Test
  void aDirectTurnCannotRequestALoopRadius() {
    var stop = assertThrows(Stop.class, () -> plan(pattern(List.of(row(DIRECT, 64))), null));
    assertTrue(stop.getMessage().contains("needs form = loop for loop_radius"));
  }

  private static RecordValue loop(long radius) {
    return row(LOOP, radius);
  }

  private static RecordValue row(int form, long radius) {
    return RoadMembers.strip(
        Map.of(
            "name",
            new Name("bend"),
            "from",
            FIRST,
            "depart",
            FORWARD,
            "to",
            1,
            "arrive",
            BACKWARD,
            "form",
            form,
            "level",
            0L,
            "loop_radius",
            radius));
  }

  private static InterchangeGeometry.Plan plan(Element moves, Long radius) {
    return InterchangeGeometry.plan(
        crossing(false, false),
        AT,
        moves,
        ramp(),
        WIDTH,
        true,
        CLEARANCE,
        SITE,
        new SavedTurns(),
        radius);
  }
}
