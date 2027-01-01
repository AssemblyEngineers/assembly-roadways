package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionStyle.Fitting;
import roadways.authoring.JunctionStyle.Mark;
import roadways.authoring.RoadDeck.Refusal;

/// Exercise the common member-only geometry without access to files, kit or ground.
final class JunctionMarksTest {
  private static final Name MEETING = new Name("meeting");
  private static final Position CENTER = new Position(7, 64, 7);
  private static final Box SITE = new Box(new Position(-80, 0, -80), new Position(80, 100, 80));
  private static final Mark CROSSING =
      new Mark(new Name("crossing"), 1, 3, false, 1, 1, new Name("line"), 0);

  private static RoadDeck street(String name, Position first, Position last) {
    return street(name, first, last, new Rational(1, 1));
  }

  private static RoadDeck street(String name, Position first, Position last, Rational up) {
    var walk = Map.of("use", 2, "width", 2L, "up", up, "paint", new Name("walk"));
    var left = new java.util.HashMap<String, Object>(walk);
    var right = new java.util.HashMap<String, Object>(walk);
    left.put("name", new Name("left"));
    right.put("name", new Name("right"));
    return RoadDeck.lay(
        RoadMembers.element(name, Map.of("line", List.of(first, last), "width", 13L)),
        type(
            strip(left),
            strip("curb_left", 1, 1),
            remainder("lane", 0),
            strip("curb_right", 1, 1),
            strip(right)),
        Long.MAX_VALUE,
        null);
  }

  private static JunctionOutline outline(JunctionStyle style, long corner, RoadDeck... roads) {
    var decks = List.of(roads);
    return JunctionOutline.lay(
        MEETING,
        CENTER,
        decks.stream().map(RoadDeck::name).toList(),
        corner,
        decks,
        SITE,
        4,
        style,
        () -> false);
  }

  private static JunctionOutline.Column column(JunctionOutline outline, int x, int z) {
    return outline.columns().stream()
        .filter(c -> c.at().x() == x && c.at().z() == z)
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aGradeImmediatelyOutsideTheJunctionStepsTheLaneButKeepsTheFixtureRowFull() {
    var fixture =
        strip(
            Map.of(
                "name",
                new Name("posts"),
                "use",
                1,
                "fixtures",
                1,
                "width",
                1L,
                "paint",
                new Name("grass")));
    var type =
        type(
            Map.of(
                "strips", List.of(remainder("lane", 0), fixture), "max_grade", new Rational(1, 1)));
    for (int grade : List.of(-1, 1)) {
      var line =
          List.of(new Position(-5, 64, 7), new Position(8, 64, 7), new Position(9, 64 + grade, 7));
      var road =
          RoadDeck.lay(RoadMembers.element("street", Map.of("line", line, "width", 3L)), type);
      var answer = outline(JunctionStyle.EMPTY, 0, road);
      var inside =
          answer.columns().stream()
              .filter(c -> c.at().x() == 8 && c.strip().fixtureRow())
              .findFirst()
              .orElseThrow();
      var outside =
          road.columns().stream()
              .filter(c -> c.at().x() == 9 && c.strip().fixtureRow())
              .findFirst()
              .orElseThrow();
      assertFalse(answer.owns(outside.at()));
      assertEquals(64, inside.top());
      assertEquals(64 + grade, outside.top());
      assertEquals(grade == 1, column(answer, 8, 7).step().isPresent());
      new JunctionMarkCheck(answer, new JunctionLimit(MEETING, CENTER, () -> false)).check();
    }
  }

  @Test
  void aFlatCrossingAddsAStepOnlyAtTheFullHeightWalk() {
    for (var height : List.of(new Rational(1, 2), new Rational(1, 1))) {
      var road = street("street", new Position(0, 64, 7), new Position(15, 64, 7), height);
      var answer = outline(new JunctionStyle(List.of(CROSSING), List.of(), 0), 2, road);
      var crossing = column(answer, 6, 1);
      assertEquals(new Rational(0, 1), crossing.height());
      assertEquals(height.denominator() == 1, crossing.step().isPresent());
      assertEquals(height, column(answer, 5, 1).height());
      new JunctionMarkCheck(answer, new JunctionLimit(MEETING, CENTER, () -> false)).check();
    }
  }

  @Test
  void theLastCrossingStationMeetsTheRoadsWalkOnEveryArm() {
    for (var height : List.of(new Rational(1, 2), new Rational(1, 1))) {
      var east = street("east", new Position(-36, 64, 7), new Position(50, 64, 7), height);
      var south = street("south", new Position(7, 64, -36), new Position(7, 64, 50), height);
      var answer = outline(new JunctionStyle(List.of(CROSSING), List.of(), 0), 4, east, south);
      assertEquals(4, answer.arms().size());
      for (var arm : answer.arms()) {
        assertEquals(3, arm.extent());
        var walks =
            answer.columns().stream()
                .filter(c -> c.road() == arm.road() && c.station() == arm.last())
                .filter(c -> c.strip().use() == RoadDeck.Use.WALK)
                .toList();
        assertEquals(4, walks.size());
        for (var walk : walks) {
          var outside =
              arm.road().columns().stream()
                  .filter(c -> c.station() == arm.station(4) && c.offset() == walk.offset())
                  .findFirst()
                  .orElseThrow();
          assertFalse(answer.owns(outside.at()));
          assertEquals(height, outside.strip().actual());
          assertEquals(new Rational(0, 1), walk.height());
          assertEquals(height.denominator() == 1, walk.step().isPresent());
          assertEquals(height.denominator() == 1 ? 65 : 64, walk.top());
        }
      }
      new JunctionMarkCheck(answer, new JunctionLimit(MEETING, CENTER, () -> false)).check();
    }
  }

  @Test
  void aHalfHeightMarkRaisesGapsWithoutAddingStepsAtItsEnds() {
    var road = street("street", new Position(0, 64, 7), new Position(15, 64, 7));
    var half = new Rational(1, 2);
    var mark = new Mark(new Name("crossing"), 2, 3, false, 2, 1, new Name("line"), half, half);
    var answer = outline(new JunctionStyle(List.of(mark), List.of(), 0), 2, road);
    assertEquals(half, column(answer, 7, 6).height());
    assertTrue(column(answer, 7, 6).paint().isEmpty());
    assertTrue(column(answer, 5, 6).step().isEmpty());
    assertTrue(column(answer, 9, 6).step().isEmpty());
    new JunctionMarkCheck(answer, new JunctionLimit(MEETING, CENTER, () -> false)).check();
  }

  @Test
  void longRoadsOnlyTryStationsNearTheirSharedContact() {
    var first = new Position(-3000, 64, -3000);
    var last = new Position(3000, 64, 3000);
    var slant =
        RoadDeck.lay(
            RoadMembers.road(7, List.of(first, last)),
            type(strip("left", 1, 1), remainder("lanes", 0), strip("right", 1, 1)));
    var west =
        RoadDeck.lay(
            RoadMembers.element(
                "west",
                Map.of(
                    "line",
                    List.of(new Position(-50, 64, 7), new Position(64, 64, 7)),
                    "width",
                    7L)),
            type(strip("left", 1, 1), remainder("lanes", 0), strip("right", 1, 1)));
    var roads = List.of(west, slant);
    var style = new JunctionStyle(List.of(CROSSING), List.of(), 0);
    var polls = new AtomicInteger();
    var bounds = new Box(new Position(-3100, 0, -3100), new Position(3100, 100, 3100));
    var failure =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    MEETING,
                    CENTER,
                    roads.stream().map(RoadDeck::name).toList(),
                    0,
                    roads,
                    bounds,
                    4,
                    style,
                    () -> polls.incrementAndGet() > 10_000_000));
    assertTrue(failure.getMessage().contains("No usable place on this road"), failure.getMessage());
    assertTrue(polls.get() < 10_000_000, "The search revisited distant stations.");
  }

  @Test
  void medianSeparatesSolidPaintAndSplitsOneRepeatWithoutRestartingThePhase() {
    var road =
        RoadDeck.lay(
            RoadMembers.road(17, List.of(new Position(-28, 64, 7), new Position(42, 64, 7))),
            type(strip("west", 0, 7), strip("median", 1, 3), remainder("east", 0)));
    for (var mark :
        List.of(
            new Mark(new Name("solid"), 1, 3, false, 1, 0, new Name("white"), 0),
            new Mark(new Name("pattern"), 1, 3, false, 4, 2, new Name("white"), 0))) {
      var answer = outline(new JunctionStyle(List.of(mark), List.of(), 0), 0, road);
      for (int offset = -8; offset <= 8; offset++) {
        int index = offset < -1 ? offset + 8 : offset + 5;
        boolean painted = Math.abs(offset) > 1 && mark.paints(index);
        assertEquals(painted, column(answer, 7, 7 + offset).paint().isPresent());
      }
    }
  }

  @Test
  void aTightBendNeedsWholeBarsAndARealAlternative() {
    var road =
        RoadDeck.lay(
            RoadMembers.road(
                7,
                List.of(
                    new Position(16, 65, 40), new Position(40, 65, 40), new Position(40, 65, 76)),
                8L),
            type(strip("left", 1, 1), remainder("lanes", 0), strip("right", 1, 1)));
    var style = new JunctionStyle(List.of(CROSSING), List.of(), 0);
    var bend = new Position(38, 65, 42);
    var failure =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    MEETING,
                    bend,
                    List.of(road.name()),
                    0,
                    List.of(road),
                    SITE,
                    4,
                    style,
                    () -> false));
    assertTrue(
        failure.getMessage().contains("nearest usable place on this road is (32, 65, 40)"),
        failure.getMessage());
    var later = new Position(40, 65, 48);
    var other =
        JunctionOutline.lay(
            MEETING, later, List.of(road.name()), 0, List.of(road), SITE, 4, style, () -> false);
    assertEquals(9, other.columns().stream().filter(c -> c.paint().isPresent()).count());
    assertEquals(
        JunctionOutline.distance(bend, later),
        JunctionOutline.distance(bend, new Position(32, 65, 40)));

    var obstacle =
        RoadDeck.lay(
            RoadMembers.element(
                "side",
                Map.of(
                    "width",
                    1L,
                    "line",
                    List.of(new Position(31, 65, 20), new Position(31, 65, 36)))),
            type(remainder("lanes", 0)));
    var blocked =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    MEETING,
                    bend,
                    List.of(road.name()),
                    0,
                    List.of(road, obstacle),
                    SITE,
                    4,
                    style,
                    () -> false));
    assertTrue(
        blocked.getMessage().contains("nearest usable place on this road is (40, 65, 48)"),
        blocked.getMessage());
  }

  @Test
  void millLaneHasOneSharedBandInWrittenOrder() {
    var road =
        RoadDeck.lay(
            RoadMembers.road(7, List.of(new Position(0, 64, 7), new Position(15, 64, 7))),
            type(strip("left", 1, 1), remainder("lanes", 0), strip("right", 1, 1)));
    var answer = outline(new JunctionStyle(List.of(CROSSING), List.of(), 1), 0, road);
    assertEquals(3, answer.radius());
    assertEquals(49, answer.columns().size());
    assertEquals(9, answer.columns().stream().filter(c -> c.paint().isPresent()).count());
    for (int x = 6; x <= 8; x++) {
      for (int z = 4; z <= 10; z++) {
        assertEquals(List.of(5, 7, 9).contains(z), column(answer, x, z).paint().isPresent());
      }
    }
    assertTrue(answer.arms().stream().allMatch(arm -> arm.extent() == 0));
  }

  @Test
  void aSharedCrossingCannotEndAtTheCurbWithoutAWalk() {
    var road = street("street", new Position(0, 64, 7), new Position(15, 64, 7));
    var sparse =
        road.tapered(
            road.columns().stream()
                .filter(c -> Math.abs(c.at().x() - 7) > 1 || c.at().z() > 2)
                .toList(),
            RoadTapers.Profiles.NONE);
    var refusal =
        assertThrows(
            Refusal.class,
            () -> outline(new JunctionStyle(List.of(CROSSING), List.of(), 0), 0, sparse));
    assertTrue(refusal.getMessage().contains("walk"));
  }

  @Test
  void anEmptyStyleKeepsTheSitesTrafficSide() {
    for (int side : List.of(0, 1)) {
      var style = JunctionStyle.read(type(Map.of("corner", 4L)), CENTER, SITE, () -> side);
      assertEquals(side, style.driveOn());
      assertTrue(style.marks().isEmpty());
      assertTrue(style.parts().isEmpty());
    }
  }

  @Test
  void aLaterFlatMarkCancelsTheEarlierRiseAndBothLaneSteps() {
    var road = street("street", new Position(0, 64, 7), new Position(15, 64, 7));
    var raised = new Mark(new Name("raised"), 1, 3, false, 1, 0, new Name("line"), 1);
    var flat = new Mark(new Name("flat"), 1, 3, false, 1, 0, new Name("white"), 0);
    var answer = outline(new JunctionStyle(List.of(raised, flat), List.of(), 0), 0, road);
    assertTrue(
        answer.columns().stream()
            .filter(c -> c.strip().use() == RoadDeck.Use.DRIVE)
            .noneMatch(c -> c.step().isPresent()));
    assertTrue(column(answer, 6, 1).step().isPresent());
    assertTrue(column(answer, 8, 13).step().isPresent());
    assertEquals(64, column(answer, 7, 7).top());
    assertEquals(flat.paint(), column(answer, 7, 7).paint().orElseThrow());
  }

  @Test
  void aFlatMarkInsideARaisedWalkNeedsItsOwnLowSideStep() {
    var path =
        RoadDeck.lay(
            RoadMembers.road(3, List.of(new Position(0, 64, 7), new Position(15, 64, 7))),
            type(remainder("path", 2)));
    var raised = new Mark(new Name("raised"), 1, 3, false, 1, 0, new Name("line"), 1);
    var flat = new Mark(new Name("flat"), 1, 1, false, 1, 0, new Name("white"), 0);
    var answer = outline(new JunctionStyle(List.of(raised, flat), List.of(), 0), 0, path);
    for (int x : List.of(5, 7, 9)) {
      for (int z = 6; z <= 8; z++) {
        assertEquals(new Position(x, 65, z), column(answer, x, z).step().orElseThrow());
      }
    }
    assertEquals(9, answer.columns().stream().filter(c -> c.step().isPresent()).count());
  }

  @Test
  void raisedCrossingIncludesTheGapsAndTheTwoLowSteps() {
    var road = street("street", new Position(0, 64, 7), new Position(15, 64, 7));
    var mark = new Mark(new Name("crossing"), 2, 3, false, 2, 1, new Name("line"), 1);
    var answer = outline(new JunctionStyle(List.of(mark), List.of(), 0), 2, road);
    for (int x = 6; x <= 8; x++) {
      for (int z = 1; z <= 13; z++) {
        assertEquals(65, column(answer, x, z).top());
        assertEquals(List.of(4, 5, 7, 8, 10).contains(z), column(answer, x, z).paint().isPresent());
      }
    }
    for (int x : List.of(5, 9)) {
      for (int z = 4; z <= 10; z++) {
        assertEquals(new Position(x, 65, z), column(answer, x, z).step().orElseThrow());
      }
    }
    assertEquals(14, answer.columns().stream().filter(c -> c.step().isPresent()).count());
  }

  @Test
  void approachingTrafficChangesSidesWhenTheRoadOrTheTrafficReverses() {
    var stop = new Mark(new Name("stop"), 5, 1, true, 1, 0, new Name("white"), 0);
    var west = new Position(-36, 64, 7);
    var east = new Position(50, 64, 7);
    var crossing = street("south", new Position(7, 64, -36), new Position(7, 64, 50));
    for (int side : List.of(0, 1)) {
      for (var road : List.of(street("east", west, east), street("east", east, west))) {
        var style =
            new JunctionStyle(
                List.of(CROSSING, stop), List.of(new Fitting(new Name("signal"), 5, 0)), side);
        var answer = outline(style, 4, road, crossing);
        assertEquals(10, answer.radius());
        assertEquals(
            12,
            answer.columns().stream()
                .filter(c -> c.paint().equals(java.util.Optional.of(stop.paint())))
                .count());
        assertEquals(0, column(answer, 18, 1).rise());
        assertEquals(1, column(answer, 22, 1).rise());
        assertFalse(column(answer, 22, 7).paint().isPresent());
        assertEquals(side == 0, column(answer, 22, 4).paint().isPresent());
        assertEquals(side == 1, column(answer, 22, 10).paint().isPresent());
        assertEquals(side == 1, column(answer, -8, 4).paint().isPresent());
        assertEquals(side == 0, column(answer, -8, 10).paint().isPresent());
      }
    }
  }

  @Test
  void anEmptyEnteringBandNeedsAnotherSetbackButADeeperMarkCanReachTheLanes() {
    var west = street("west", new Position(-33, 64, 7), new Position(47, 64, 7));
    var lane = street("lane", new Position(47, 64, 47), new Position(-33, 64, -33));
    var stop = new Mark(new Name("stop"), 5, 1, true, 1, 0, new Name("white"), 0);
    var refusal =
        assertThrows(
            Refusal.class,
            () -> outline(new JunctionStyle(List.of(stop), List.of(), 0), 4, west, lane));
    assertTrue(refusal.getMessage().contains("Mark stop has no selected lanes on road lane"));
    assertTrue(refusal.getMessage().contains("(24, 64, 24)"));
    assertTrue(refusal.getMessage().contains("setback"));

    var deep = new Mark(new Name("stop"), 5, 2, true, 1, 0, new Name("white"), 0);
    var answer = outline(new JunctionStyle(List.of(deep), List.of(), 0), 4, west, lane);
    var arm =
        answer.arms().stream()
            .filter(a -> a.road() == lane && a.direction() < 0)
            .findFirst()
            .orElseThrow();
    var painted =
        answer.columns().stream()
            .filter(c -> c.road() == lane && c.paint().isPresent())
            .map(JunctionOutline.Column::station)
            .toList();
    assertFalse(painted.contains(arm.station(5)));
    assertTrue(painted.contains(arm.station(6)));
  }

  @Test
  void walkOnlyApproachesSkipEnteringMarksEvenWhenThoseWouldRunOffTheRoad() {
    var path =
        RoadDeck.lay(
            RoadMembers.road(3, List.of(new Position(0, 64, 7), new Position(15, 64, 7))),
            type(remainder("path", 2)));
    var stop = new Mark(new Name("stop"), 100, 1, true, 1, 0, new Name("white"), 0);
    var answer = outline(new JunctionStyle(List.of(stop, CROSSING), List.of(), 0), 0, path);
    assertEquals(2, answer.radius());
    assertEquals(6, answer.columns().stream().filter(c -> c.paint().isPresent()).count());
    assertEquals(15, answer.columns().size());
  }

  @Test
  void refusesBadDimensionsAndAnInsufficientSharedReserveBeforeAllocating() {
    var fields = new java.util.HashMap<String, Object>();
    fields.put("name", new Name("line"));
    fields.put("paint", new Name("white"));
    fields.put("back", 1L);
    fields.put("deep", 1L);
    for (var field : List.of("deep", "back", "on", "off", "up")) {
      var invalid = new java.util.HashMap<>(fields);
      invalid.put(field, Long.MAX_VALUE);
      var design = type(Map.of("marks", List.of(strip(invalid))));
      assertThrows(Refusal.class, () -> JunctionStyle.read(design, CENTER, SITE, () -> 0));
    }
    var shortRoad = street("street", new Position(5, 64, 7), new Position(9, 64, 7));
    assertThrows(
        Refusal.class,
        () -> outline(new JunctionStyle(List.of(CROSSING), List.of(), 0), 0, shortRoad));
  }
}
