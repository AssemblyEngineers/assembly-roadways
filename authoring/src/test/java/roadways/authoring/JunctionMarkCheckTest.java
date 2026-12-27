package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionStyle.Mark;

/// Independent observations of paint and steps at shared walk-only crossings.
final class JunctionMarkCheckTest {
  @Test
  void ignoresEnteringAndAppliesBothWalkPatternsInOrder() {
    var center = new Position(0, 0, 0);
    var name = new Name("path_crossing");
    var road =
        RoadDeck.lay(
            RoadMembers.road(3, List.of(new Position(-4, 0, 0), new Position(4, 0, 0))),
            RoadMembers.type(RoadMembers.remainder("path", 2)));
    var under = new Name("under");
    var stripe = new Name("stripe");
    var style =
        new JunctionStyle(
            List.of(
                new Mark(new Name("first"), 1, 1, false, 1, 0, under, 0),
                new Mark(new Name("second"), 1, 1, false, 1, 1, stripe, 0),
                new Mark(new Name("stop"), 2, 1, true, 1, 0, new Name("bar"), 0)),
            List.of(),
            1);
    var surface = new LinkedHashMap<Position, Column>();
    for (var original : road.columns()) {
      var at = original.at();
      if (Math.abs(at.x()) <= 1) {
        var column = Column.from(road, original);
        if (at.x() == 0) {
          column = column.marked(0, Optional.of(at.z() == 0 ? under : stripe));
        }
        surface.put(at, column);
      }
    }
    var outline =
        new JunctionOutline(
            name, center, 1, List.of(new Arm(road, 3, -1), new Arm(road, 5, 1)), surface, style);
    new JunctionMarkCheck(outline, new JunctionLimit(name, center, () -> false)).check();
  }

  @Test
  void rejectsACompleteStationTableThatLacksOneWalkAtTheCrossing() {
    var center = new Position(0, 0, 0);
    var name = new Name("crossing");
    var full =
        RoadDeck.lay(
            RoadMembers.road(3, List.of(new Position(-4, 0, 0), new Position(4, 0, 0))),
            RoadMembers.type(
                RoadMembers.strip("left", 2, 1),
                RoadMembers.remainder("lane", 0),
                RoadMembers.strip("right", 2, 1)));
    var road =
        full.tapered(
            full.columns().stream().filter(c -> !c.at().equals(new Position(0, 0, 1))).toList(),
            RoadTapers.Profiles.NONE);
    var line = new Name("line");
    var mark = new Mark(new Name("crossing"), 1, 1, false, 1, 0, line, 0);
    var surface = new LinkedHashMap<Position, Column>();
    for (var source : road.columns()) {
      var at = source.at();
      if (Math.abs(at.x()) > 1) {
        continue;
      }
      var column = Column.from(road, source);
      if (at.x() == 0) {
        column = column.marked(0, at.z() == 0 ? Optional.of(line) : Optional.empty());
      }
      surface.put(at, column);
    }
    var outline =
        new JunctionOutline(
            name,
            center,
            1,
            List.of(new Arm(road, 3, -1), new Arm(road, 5, 1)),
            surface,
            new JunctionStyle(List.of(mark), List.of(), 0));
    var checker = new JunctionMarkCheck(outline, new JunctionLimit(name, center, () -> false));
    var failure = assertThrows(RoadDeck.Refusal.class, checker::check);
    assertEquals("The crossing does not reach every walk on this arm.", failure.getMessage());
  }

  @Test
  void requiresTheLastLowStepBeforeTheRoadClimbsOutsideTheArm() {
    checkApproach(true);
    var failure = assertThrows(RoadDeck.Refusal.class, () -> checkApproach(false));
    assertEquals(new Position(2, 0, 0), failure.stop().box().min());
  }

  private static void checkApproach(boolean step) {
    var name = new Name("crossing");
    var center = new Position(0, 0, 0);
    var road =
        RoadDeck.lay(
            RoadMembers.road(
                1,
                List.of(
                    new Position(-5, 0, 0),
                    new Position(2, 0, 0),
                    new Position(3, 1, 0),
                    new Position(6, 1, 0))),
            RoadMembers.type(
                Map.of(
                    "strips",
                    List.of(RoadMembers.remainder("lane", 0)),
                    "max_grade",
                    new Rational(1, 1))));
    var line = new Name("line");
    var stop = new Mark(new Name("stop"), 1, 1, true, 1, 0, line, 0);
    var surface = new LinkedHashMap<Position, Column>();
    for (var source : road.columns()) {
      var at = source.at();
      if (Math.abs(at.x()) > 2) {
        continue;
      }
      var column = Column.from(road, source);
      if (Math.abs(at.x()) == 2) {
        column = column.marked(0, Optional.of(line));
      }
      if (step && at.x() == 2) {
        column = column.withStep(new Position(2, 1, 0));
      }
      surface.put(at, column);
    }
    var outline =
        new JunctionOutline(
            name,
            center,
            1,
            List.of(new Arm(road, 4, -1, 1), new Arm(road, 6, 1, 1)),
            surface,
            new JunctionStyle(List.of(stop), List.of(), 0));
    new JunctionMarkCheck(outline, new JunctionLimit(name, center, () -> false)).check();
  }

  @Test
  void aFlatReplacementRemovesBothStepsAndRejectsALeftover() {
    checkReplacement(1, false);
    var failure = assertThrows(RoadDeck.Refusal.class, () -> checkReplacement(1, true));
    assertEquals(new Position(-1, 0, 0), failure.stop().box().min());
  }

  @Test
  void aFlatMiddleLeavesTwoRaisedEndsAndOneStepInTheMiddle() {
    checkReplacement(3, false);
  }

  /// A single walk offset isolates the boundary rule from ordinary drive-side steps.
  private static void checkReplacement(int depth, boolean leftover) {
    var name = new Name("crossing");
    var center = new Position(0, 0, 0);
    var road =
        RoadDeck.lay(
            RoadMembers.road(1, List.of(new Position(-5, 0, 0), new Position(5, 0, 0))),
            RoadMembers.type(RoadMembers.remainder("path", 2)));
    var high = new Name("high");
    var flat = new Name("flat");
    var style =
        new JunctionStyle(
            List.of(
                new Mark(new Name("raised"), 1, depth, false, 1, 0, high, 1),
                new Mark(new Name("level"), 1, 1, false, 1, 0, flat, 0)),
            List.of(),
            0);
    var surface = new LinkedHashMap<Position, Column>();
    for (var source : road.columns()) {
      var at = source.at();
      if (Math.abs(at.x()) > 2) {
        continue;
      }
      var column = Column.from(road, source);
      if (at.x() == 0) {
        column = column.marked(0, Optional.of(flat));
      } else if (depth == 3 && Math.abs(at.x()) == 1) {
        column = column.marked(1, Optional.of(high));
      }
      if (depth == 3 && Math.abs(at.x()) != 1 || leftover && at.x() == -1) {
        column = column.withStep(new Position(at.x(), 1, 0));
      }
      surface.put(at, column);
    }
    var outline =
        new JunctionOutline(
            name, center, 2, List.of(new Arm(road, 3, -1), new Arm(road, 7, 1)), surface, style);
    new JunctionMarkCheck(outline, new JunctionLimit(name, center, () -> false)).check();
  }
}
