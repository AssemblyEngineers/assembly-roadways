package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.road;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Refusal;

/// Boundary examples for the road's members and the limits of its type.
final class RoadLimitsTest {
  private static final Position START = new Position(0, 64, 0);
  private static final Position END = new Position(12, 64, 0);
  private static final List<Position> STRAIGHT = List.of(START, END);
  private static final List<Position> BEND = List.of(START, END, new Position(12, 64, 12));

  @Test
  void takesTheMinimumRadiusButStopsOneBlockBelowItEvenWhenOmitted() {
    var type = type(Map.of("strips", List.of(remainder("path", 2)), "min_radius", 4L));

    var deck = RoadDeck.lay(road(3, BEND, 4L), type);
    assertEquals(List.of(0L, 4L, 0L), deck.radii());

    Stop tight = refused(road(3, BEND, 3L), type, "radius", "min_radius");
    assertEquals(new Box(END, END), tight.box());
    assertEquals(0, tight.subject().orElseThrow().row().orElseThrow());
    Stop sharp = refused(road(3, BEND), type, "radius", "min_radius");
    assertTrue(sharp.subject().orElseThrow().row().isEmpty());
  }

  @Test
  void aRoadCanOverrideBothLimitsAndAStraightGradeChangeNeedsNoRadius() {
    var type =
        type(
            Map.of(
                "strips",
                List.of(remainder("path", 2)),
                "min_radius",
                8L,
                "max_grade",
                new Rational(0, 1)));
    var climb = List.of(START, new Position(12, 66, 0), new Position(12, 68, 12));
    var road =
        road(Map.of("line", climb, "width", 3L, "min_radius", 0L, "max_grade", new Rational(1, 6)));

    assertEquals(List.of(0, 12, 24), RoadDeck.lay(road, type).cornerStations());
    refused(road(3, climb, 8L), type, "line", "max_grade");
    var straight = road(3, List.of(START, END, new Position(24, 64, 0)));
    assertEquals(List.of(0, 12, 24), RoadDeck.lay(straight, type).cornerStations());
    var stricter = road(Map.of("line", BEND, "width", 3L, "min_radius", 9L, "radius", List.of(8L)));
    refused(stricter, type, "radius", "min_radius");
  }

  @Test
  void gradeCountsStationsAndComparesFractionsExactlyOnAClimbAndAFall() {
    var type = type(remainder("lane", 0));
    var climb = List.of(START, new Position(6, 66, 6));
    var fall = List.of(climb.getLast(), START);
    var limit = new Rational(1, 6);
    var justBelow = new Rational(1_000_000_000_000_000_000L, 6_000_000_000_000_000_001L);

    for (var line : List.of(climb, fall)) {
      var at = road(Map.of("line", line, "width", 3L, "max_grade", limit));
      var over = road(Map.of("line", line, "width", 3L, "max_grade", justBelow));
      assertEquals(13, RoadDeck.lay(at, type).stations().size());
      Stop stop = refused(over, type, "line", "max_grade");
      assertEquals(new Box(START, climb.getLast()), stop.box());
      assertEquals(1, stop.subject().orElseThrow().row().orElseThrow());
    }
    refused(road(3, List.of(START, new Position(11, 66, 0))), type, "line", "max_grade");
  }

  @Test
  void zeroGradeAdmitsOnlyLevelRunsEvenWhenTheTotalRiseIsZero() {
    var type =
        type(Map.of("strips", List.of(remainder("walk", 2)), "max_grade", new Rational(0, 1)));
    assertEquals(13, RoadDeck.lay(road(1, STRAIGHT), type).columns().size());
    var hill = List.of(START, new Position(6, 65, 0), END);
    refused(road(1, hill), type, "line", "max_grade");
  }

  @Test
  void aGradeOverrideCannotRaiseOneStationByTwoBlocks() {
    var type =
        type(Map.of("strips", List.of(remainder("lane", 0)), "max_grade", new Rational(2, 1)));
    var limit = List.of(START, new Position(12, 76, 0));
    var over = List.of(START, new Position(12, 77, 0));

    assertEquals(
        12,
        RoadDeck.lay(road(1, limit), type).columns().stream()
            .filter(c -> c.step().isPresent())
            .count());
    refused(road(1, over), type, "line", "one block");
    var extremes = List.of(new Position(0, Long.MIN_VALUE, 0), new Position(1, Long.MAX_VALUE, 0));
    refused(road(1, extremes), type, "line", "max_grade");
  }

  @Test
  void aWideClimbingTurnCanNeedMoreThanOneBlockEvenWithLegalRuns() {
    var type =
        type(Map.of("strips", List.of(remainder("lane", 0)), "max_grade", new Rational(1, 1)));
    var line = List.of(START, new Position(12, 76, 0), new Position(12, 88, 12));

    assertEquals(25, RoadDeck.lay(road(1, line), type).columns().size());
    refused(road(9, line), type, "line", "one block");
  }

  @Test
  void shallowTurnsWithinOnePassMayChangeHeight() {
    var line =
        List.of(START, new Position(24, 64, 8), new Position(30, 65, 8), new Position(54, 65, 0));
    var deck = RoadDeck.lay(road(13, line), type(remainder("lane", 0)));

    assertEquals(List.of(0, 32, 38, 70), deck.cornerStations());
    assertEquals(64, deck.stations().get(25).y());
    assertEquals(65, deck.stations().get(41).y());
    assertTrue(deck.columns().stream().anyMatch(c -> c.step().isPresent()));
  }

  @Test
  void splittingAStraightApproachOnTheSameGradeKeepsEveryColumn() {
    var type = type(remainder("lane", 0));
    var start = new Position(0, 62, 0);
    var bend = new Position(18, 65, 0);
    var end = new Position(18, 65, 18);
    var unsplit = RoadDeck.lay(road(13, List.of(start, bend, end)), type);
    var split = RoadDeck.lay(road(13, List.of(start, new Position(12, 64, 0), bend, end)), type);

    assertEquals(unsplit.stations(), split.stations());
    assertEquals(unsplit.columns(), split.columns());
  }

  @Test
  void aGradeChangeBeforeATurnDoesNotCreateAReturn() {
    var line = List.of(START, END, new Position(18, 65, 0), new Position(18, 65, 18));
    var deck = RoadDeck.lay(road(13, line), type(remainder("lane", 0)));

    assertEquals(List.of(0, 12, 18, 36), deck.cornerStations());
    assertEquals(64, deck.stations().get(12).y());
    assertEquals(65, deck.stations().get(18).y());
  }

  @Test
  void twoTurnsInOneContinuingBendDoNotOverlapAtTheInsideEdge() {
    var line = List.of(START, END, new Position(16, 65, 4), new Position(16, 65, 22));
    var deck = RoadDeck.lay(road(13, line), type(remainder("lane", 0)));

    assertEquals(List.of(0, 12, 20, 38), deck.cornerStations());
    assertEquals(line.getLast(), deck.stations().getLast());
  }

  @Test
  void aWideMonotoneBendKeepsItsSingleSweepInEveryQuadrant() {
    var type = type(remainder("lane", 0));
    for (int x : List.of(-1, 1)) {
      for (int z : List.of(-1, 1)) {
        var line =
            List.of(
                START,
                new Position(24 * x, 64, 0),
                new Position(27 * x, 65, 3 * z),
                new Position(27 * x, 65, 27 * z));
        var deck = RoadDeck.lay(road(15, line), type);
        assertEquals(List.of(0, 24, 30, 54), deck.cornerStations());
        assertEquals(line.getLast(), deck.stations().getLast());
        assertTrue(deck.columns().stream().anyMatch(c -> c.step().isPresent()));
      }
    }
  }

  @Test
  void reportsTheTurnWhereTheWalkUndoesTooManySteps() {
    var line = List.of(START, END, new Position(0, 64, 1));
    Stop stop = refused(road(1, line), type(remainder("lane", 0)), "line", "corner 2");

    assertEquals(
        new StopSubject(new Name("street"), new Name("line"), 1), stop.subject().orElseThrow());
    assertEquals(new Box(END, END), stop.box());
  }

  @Test
  void aReturnAtTheSameHeightIsAllowedButNotACrossingAtAnotherHeight() {
    var type = type(remainder("lane", 0));
    var level =
        List.of(
            START,
            new Position(24, 64, 0),
            new Position(24, 64, 24),
            new Position(12, 64, 24),
            new Position(12, 64, -12));
    var rising =
        List.of(
            START,
            new Position(24, 68, 0),
            new Position(24, 72, 24),
            new Position(12, 74, 24),
            new Position(12, 80, -12));

    var deck = RoadDeck.lay(road(3, level), type);
    assertEquals(
        1, deck.columns().stream().filter(c -> c.at().equals(new Position(12, 64, 0))).count());
    Stop stop = refused(road(3, rising), type, "line", "another height");
    assertTrue(stop.box().min().x() <= 12 && stop.box().max().x() >= 12);
    assertTrue(stop.box().min().z() >= 0 && stop.box().max().z() <= 3);
    assertTrue(stop.box().max().y() > stop.box().min().y());
  }

  @Test
  void overlappingEndsAtDifferentHeightsStopEvenOnAShortReturn() {
    var line =
        List.of(START, new Position(4, 64, 0), new Position(4, 65, 6), new Position(0, 65, 6));
    var type = type(remainder("lane", 0));

    Stop stop = refused(road(7, line), type, "line", "another height");
    assertEquals(new Box(new Position(0, 64, 3), new Position(0, 65, 3)), stop.box());
    assertEquals(5, RoadDeck.lay(road(5, line), type).width());
  }

  @Test
  void aFoldedOffsetCanCoverBothArmsEvenWhenTheEndsAreStaggered() {
    var type = type(remainder("lane", 0));
    for (int end : List.of(-1, 1)) {
      var line =
          List.of(START, new Position(4, 64, 0), new Position(4, 65, 6), new Position(end, 65, 6));
      Stop stop = refused(road(7, line), type, "line", "another height");
      assertEquals(3, stop.box().min().z());
    }
  }

  @Test
  void nearbyEndsWithNoSharedColumnMayHaveDifferentHeights() {
    var line =
        List.of(
            START,
            new Position(24, 64, 0),
            new Position(24, 64, 30),
            new Position(-24, 64, 30),
            new Position(-24, 64, 6),
            new Position(-5, 67, 6));

    var deck = RoadDeck.lay(road(7, line), type(remainder("lane", 0)));

    assertEquals(List.of(0, 24, 54, 102, 126, 145), deck.cornerStations());
    assertEquals(line.getLast(), deck.stations().getLast());
  }

  @Test
  void aRadiusAtAStraightGradePointDoesNotRoundTheEndsOfItsRuns() {
    var line =
        List.of(START, new Position(6, 65, 0), new Position(12, 65, 0), new Position(18, 65, 0));
    var deck = RoadDeck.lay(road(3, line, 1L, 0L), type(remainder("lane", 0)));

    assertEquals(List.of(0L, 1L, 0L, 0L), deck.radii());
    assertEquals(List.of(0, 6, 12, 18), deck.cornerStations());
    assertEquals(57, deck.columns().size());
  }

  @Test
  void aRoundedLoopChecksTheActualColumnsOfBothPasses() {
    var type = type(remainder("lane", 0));
    var line =
        List.of(
            START,
            new Position(24, 64, 0),
            new Position(24, 64, 30),
            new Position(-24, 65, 30),
            new Position(-24, 65, 6),
            new Position(0, 65, 6));

    Stop stop = refused(road(7, line, 4L, 4L, 4L, 4L), type, "line", "another height");
    assertEquals(new Box(new Position(0, 64, 3), new Position(0, 65, 3)), stop.box());
    refused(road(7, line, 4L, 0L, 4L, 4L), type, "line", "another height");
    assertEquals(5, RoadDeck.lay(road(5, line, 4L, 4L, 4L, 4L), type).width());
    var separated = new ArrayList<>(line);
    separated.set(5, new Position(-5, 65, 6));
    assertEquals(7, RoadDeck.lay(road(7, separated, 4L, 4L, 4L, 4L), type).width());
    var level = line.stream().map(p -> new Position(p.x(), 64, p.z())).toList();
    assertEquals(7, RoadDeck.lay(road(7, level, 4L, 4L, 4L, 4L), type).width());
  }

  @Test
  void aClimbingBendWithMixedCornersKeepsOnePass() {
    var line =
        List.of(
            START,
            new Position(24, 65, 0),
            new Position(24, 66, 24),
            new Position(48, 67, 24),
            new Position(48, 68, 48));
    var deck = RoadDeck.lay(road(7, line, 4L, 0L, 4L), type(remainder("lane", 0)));
    assertEquals(line.getLast(), deck.stations().getLast());
  }

  @Test
  void aRoundedRunCannotVisitTheSameColumnAtTwoHeights() {
    var line =
        List.of(
            START,
            new Position(24, 64, 0),
            new Position(24, 64, 24),
            new Position(12, 64, 24),
            new Position(12, 68, -12));

    Stop stop =
        refused(road(3, line, 3L, 3L, 3L), type(remainder("lane", 0)), "line", "another height");

    assertEquals(12, stop.box().min().x());
    assertEquals(0, stop.box().min().z());
    assertEquals(stop.box().min().x(), stop.box().max().x());
    assertEquals(stop.box().min().z(), stop.box().max().z());
  }

  @Test
  void aRoadCannotDoubleBackWithinItsWidthAtAnotherHeight() {
    var type = type(remainder("lane", 0));
    var near =
        List.of(
            START,
            new Position(24, 64, 0),
            new Position(24, 64, 30),
            new Position(-24, 64, 30),
            new Position(-24, 64, 6),
            new Position(0, 68, 6));

    assertEquals(5, RoadDeck.lay(road(5, near), type).width());
    refused(road(7, near), type, "line", "another height");
  }

  @Test
  void takesOnlyOddWidthsAndFitsFixedStripsExactly() {
    var type = type(strip("edge", 1, 2), strip("path", 2, 3));
    assertEquals(5, RoadDeck.lay(road(5, STRAIGHT), type).width());
    for (long width : List.of(-1L, 0L, 2L, 4L, 6L, Long.MAX_VALUE)) {
      refused(road(width, STRAIGHT), type, "width", "odd");
    }
    refused(road(3, STRAIGHT), type, "width", "fixed strips need exactly 5 blocks");
    refused(road(7, STRAIGHT), type, "width", "fixed");
  }

  @Test
  void requiresExactlyOnePositiveRemainderWhenTheWidthIsFlexible() {
    var type = type(strip("edge", 1, 1), remainder("lane", 0), strip("bank", 1, 2));
    var deck = RoadDeck.lay(road(5, STRAIGHT), type);
    assertEquals(List.of(1L, 2L, 2L), deck.strips().stream().map(RoadDeck.Strip::width).toList());

    refused(road(3, STRAIGHT), type, "width", "remaining strip needs at least 1");
    var two = type(remainder("first", 0), remainder("second", 2));
    Stop stop = refused(road(5, STRAIGHT), two, "strips", "omit");
    assertEquals(
        new StopSubject(new Name("custom"), new Name("strips"), 1, new Name("width")),
        stop.subject().orElseThrow());
    refused(road(5, STRAIGHT), type(), "strips", "at least one");
    refused(road(5, STRAIGHT), type(strip("edge", 1, 0)), "strips", "positive");
    refused(road(5, STRAIGHT), type(strip("edge", 1, Long.MAX_VALUE)), "width", "fit");
  }

  @Test
  void paintedLaneTopsMayStepOneBlockButNoMore() {
    var low = strip("low", 0, 1);
    var high =
        strip(Map.of("name", new Name("high"), "use", 0, "paint", new Name("raised"), "up", 1L));
    var tooHigh =
        strip(Map.of("name", new Name("high"), "use", 0, "paint", new Name("raised"), "up", 2L));
    var road = road(3, STRAIGHT);

    var deck = RoadDeck.lay(road, type(low, high));
    assertEquals(13, deck.columns().stream().filter(c -> c.step().isPresent()).count());
    assertTrue(
        deck.columns().stream()
            .filter(c -> c.offset() == -1)
            .allMatch(c -> c.step().orElseThrow().y() == 65));
    Stop stop = refused(road, type(low, tooHigh), "strips", "one block");
    assertEquals(new Name("up"), stop.subject().orElseThrow().field().orElseThrow());
  }

  @Test
  void overridesCannotHideInvalidNumericLimitsOnTheType() {
    var road =
        road(
            Map.of(
                "line", STRAIGHT, "width", 3L, "min_radius", 0L, "max_grade", new Rational(1, 6)));
    var strips = List.of(remainder("lane", 0));

    Stop radius =
        refused(road, type(Map.of("strips", strips, "min_radius", -1L)), "min_radius", "between");
    Stop grade =
        refused(
            road,
            type(Map.of("strips", strips, "max_grade", new Rational(-1, 3))),
            "max_grade",
            "zero");
    assertEquals(new Name("custom"), radius.subject().orElseThrow().element());
    assertEquals(new Name("custom"), grade.subject().orElseThrow().element());
  }

  @Test
  void rejectsInvalidTypeLimitsAndStripFieldsEvenOnALevelStraight() {
    var road = road(3, STRAIGHT);
    var strips = List.of(remainder("lane", 0));
    refused(road, type(Map.of("strips", strips, "min_radius", -1L)), "min_radius", "between");
    refused(
        road, type(Map.of("strips", strips, "min_radius", 33_554_433L)), "min_radius", "between");
    refused(
        road,
        type(Map.of("strips", strips, "max_grade", new Rational(-1, 3))),
        "max_grade",
        "zero");
    var raised =
        strip(Map.of("name", new Name("walk"), "use", 2, "paint", new Name("stone"), "up", -1L));
    refused(road, type(raised), "strips", "at least 0");
    refused(road, type(strip("lane", 0, 1), remainder("lane", 2)), "strips", "twice");
    var limit = type(Map.of("strips", strips, "min_radius", 33_554_432L));
    var straight = List.of(START, END, new Position(24, 64, 0));
    assertEquals(25, RoadDeck.lay(road(1, straight, 33_554_432L), limit).stations().size());
  }

  @Test
  void checksTheLineAndRadiusRangesBeforeWalking() {
    var type = type(remainder("lane", 0));
    var line = IntStream.range(0, 1025).mapToObj(x -> new Position(x, 64, 0)).toList();
    assertEquals(1024, RoadDeck.lay(road(1, line.subList(0, 1024)), type).stations().size());
    refused(road(1, line), type, "line", "1024");
    refused(road(1, List.of(START)), type, "line", "1024");
    refused(road(1, List.of(START, new Position(0, 65, 0))), type, "line", "column");
    refused(road(1, List.of(START, new Position(1_048_576, 64, 0))), type, "line", "1048575");
    refused(road(1, List.of(START, END, START)), type, "line", "folds");
    refused(road(1, BEND, 0L, 0L), type, "radius", "one radius");
    refused(road(1, BEND, -1L), type, "radius", "between");
    refused(road(1, BEND, 33_554_433L), type, "radius", "between");
    refused(road(1, BEND, 13L), type, "radius", "fit");
    assertEquals(25, RoadDeck.lay(road(1, BEND, 12L), type).stations().size());
    refused(road(27, BEND), type, "width", "cannot carry");
  }

  @Test
  void keepsRaisedPaintAndItsStepInsideTheSite() {
    var raised =
        strip(
            Map.of(
                "name",
                new Name("walk"),
                "use",
                2,
                "width",
                1L,
                "paint",
                new Name("stone"),
                "up",
                1L));
    var type = type(raised, remainder("lane", 0));
    var deck = RoadDeck.lay(road(3, List.of(START, new Position(12, 65, 0))), type);
    var start = new Position(0, 64, -1);

    deck.requireWithin(new Box(start, new Position(12, 66, 1)));
    var shortSite = new Box(start, new Position(12, 65, 1));
    var failure = assertThrows(Refusal.class, () -> deck.requireWithin(shortSite));
    assertEquals(new Name("step"), failure.stop().subject().orElseThrow().member());
    assertEquals(new Position(5, 66, -1), failure.stop().box().min());
    assertEquals("The step role leaves the assembly at (5, 66, -1).", failure.stop().reason());
  }

  @Test
  void checksDeclaredWidthEvenWhenEveryDiagonalColumnFits() {
    var line = List.of(new Position(7, 64, 7), new Position(8, 64, 8));
    var type = type(remainder("lane", 0));
    var site = new Box(START, new Position(15, 64, 15));
    var deck = RoadDeck.lay(road(21, line), type);

    assertTrue(
        deck.columns().stream()
            .allMatch(
                c -> c.at().x() >= 0 && c.at().x() <= 15 && c.at().z() >= 0 && c.at().z() <= 15));
    deck.requireWithin(new Box(START, new Position(20, 64, 15)));
    var failure = assertThrows(Refusal.class, () -> deck.requireWithin(site));
    assertEquals(new Name("width"), failure.stop().subject().orElseThrow().member());
    assertEquals(site, failure.stop().box());
    assertTrue(failure.stop().reason().contains("horizontal span of 16"));
  }

  @Test
  void checksTheSiteAtTheFullWidthAndAtTheTopOfAStep() {
    var type = type(remainder("lane", 0));
    var deck = RoadDeck.lay(road(3, List.of(START, new Position(12, 65, 0))), type);
    deck.requireWithin(new Box(new Position(0, 64, -1), new Position(12, 65, 1)));

    var narrow = new Box(new Position(0, 64, 0), new Position(12, 65, 1));
    var failure = assertThrows(Refusal.class, () -> deck.requireWithin(narrow));
    assertEquals(new Name("width"), failure.stop().subject().orElseThrow().member());
    assertEquals(new Position(0, 64, -1), failure.stop().box().min());
    assertEquals(
        "The deck at width 3 leaves the assembly at (0, 64, -1).", failure.stop().reason());
  }

  /// A stop identifies the member and the affected place for the solve report.
  private static Stop refused(Element road, Element type, String member, String reason) {
    var failure = assertThrows(Refusal.class, () -> RoadDeck.lay(road, type));
    Stop stop = failure.stop();
    assertEquals(new Name(member), stop.subject().orElseThrow().member(), stop.reason());
    assertTrue(stop.reason().contains(reason), stop.reason());
    return stop;
  }
}
