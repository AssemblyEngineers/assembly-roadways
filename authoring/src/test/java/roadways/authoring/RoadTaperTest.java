package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// The same member-only calculation is available at either end and to a third crossing road.
final class RoadTaperTest {
  private static final Position JOINT = new Position(0, 64, 0);
  private static final Element STREET =
      type(
          strip("walk_left", 2, 2),
          strip("curb_left", 1, 1),
          remainder("lanes", 0),
          strip("curb_right", 1, 1),
          strip("walk_right", 2, 2));
  private static final Element LANE =
      type(strip("left", 1, 1), remainder("road", 0), strip("right", 1, 1));
  private static final Element AVENUE =
      type(
          strip("left", 2, 2),
          strip("west", 0, 7),
          strip("median", 1, 3),
          remainder("east", 0),
          strip("right", 2, 2));

  @Test
  void theFarGradeFillsAHalfWalkOnlyOnceAfterTapering() {
    var half = new Rational(1, 2);
    var walk =
        strip(Map.of("name", new Name("walk"), "use", 2, "paint", new Name("brick"), "up", half));
    var members =
        element("wide", Map.of("line", List.of(new Position(-32, 65, 0), JOINT), "width", 5L));
    var wide = RoadDeck.lay(members, type(walk), Long.MAX_VALUE, null);
    var continuation = element("narrow", Map.of("line", List.of(JOINT, point(16)), "width", 3L));
    var narrow = RoadDeck.lay(continuation, type(walk), Long.MAX_VALUE, null);
    var tapered = new RoadTapers(wide, List.of(narrow)).apply(wide);
    assertTrue(tapered.tapered());
    var low =
        wide.columns().stream().filter(c -> c.strip().actual().equals(new Rational(1, 1))).toList();
    assertEquals(5, low.size());
    for (var column : low) {
      assertTrue(tapered.taperedEnd(column.station()).isEmpty());
      var retained = find(tapered, (int) column.at().x(), (int) column.at().z());
      assertEquals(column, retained);
      assertEquals(65, retained.top());
      assertTrue(retained.step().isEmpty());
    }
  }

  @Test
  void streetAndLaneAgreeOnTheJointInAllWrittenDirections() {
    for (boolean reverse : List.of(false, true)) {
      for (boolean otherReverse : List.of(false, true)) {
        var street = deck("street", STREET, 13, point(-20), JOINT, reverse);
        var lane = deck("lane", LANE, 7, JOINT, point(20), otherReverse);
        var joined = street.meet(List.of(lane), 4);
        var other = lane.meet(List.of(street), 4);

        assertEquals(13, joined.width());
        assertEquals(street.stations(), joined.stations());
        assertEquals(lane.columns(), other.columns());
        assertEquals(List.of(7, 7, 9, 9, 11, 11, 11, 13, 13), widths(joined, 0, -1, 9));
        var expected =
            List.of("curb_left", "lanes", "lanes", "lanes", "lanes", "lanes", "curb_right");
        assertEquals(reverse ? expected.reversed() : expected, strips(joined, 0));
        assertEquals(JOINT, joined.taperedEnd(reverse ? 0 : 20).orElseThrow());
        assertTrue(joined.taperedEnd(reverse ? 8 : 12).isEmpty());
        checkSurface(joined, other);
      }
    }
  }

  @Test
  void aRailedTaperReportsOneRequestedWidthAndTheNarrowestClearSection() {
    var wide = type(strip("left", 2, 3), remainder("lanes", 0), strip("right", 2, 3));
    var narrow = type(strip("left", 2, 2), remainder("lanes", 0), strip("right", 2, 2));
    var street = deck("west", wide, 13, point(-20), JOINT, false);
    var continuation = deck("east", narrow, 11, JOINT, point(20), false);
    var joined = street.meet(List.of(continuation), 4);
    var rails = new HashMap<Position, Part>();
    var wall =
        Part.of(
            RoadForms.role(3), "railing", new BlockState("minecraft:stone_brick_wall", Map.of()));
    // The written bridge covers the full-width section and the standing taper.
    for (var column : joined.ownedColumns()) {
      var strip = column.strip();
      if (strip.use() == Use.WALK && Math.abs(column.offset()) == strip.width() + 3) {
        var at = column.at();
        rails.put(new Position(at.x(), column.top() + 1, at.z()), wall);
      }
    }
    var summary = new StringBuilder();
    var railed = new BitSet();
    railed.set(0, joined.stations().size());
    RoadRailings.warnAboutWidth(summary, joined, rails, railed);
    var warnings = summary.toString().lines().filter(line -> !line.isEmpty()).toList();
    assertEquals(2, warnings.size());
    for (int i = 0; i < 2; i++) {
      var side = i == 0 ? "left" : "right";
      var expected =
          "Warning. Road west requests 3 blocks on walk strip "
              + side
              + ". The railing leaves 1 block clear. The walk narrows at (";
      assertTrue(warnings.get(i).startsWith(expected));
    }
    railed.clear(13, joined.stations().size());
    var early = new StringBuilder();
    RoadRailings.warnAboutWidth(early, joined, rails, railed);
    assertEquals(
        2, early.toString().lines().filter(line -> line.contains("2 blocks clear.")).count());
  }

  @Test
  void completeStationProfilesUseTheSameTapersBeforeAndAfterMeetingDecisions() {
    var first = deck("first", LANE, 7, point(-20), JOINT, false);
    var middle = deck("middle", STREET, 13, JOINT, point(9), false);
    var last = deck("last", LANE, 7, point(9), point(30), true);
    var tapered = new RoadTapers(middle, List.of(first, last)).apply(middle);
    var settled = middle.meet(List.of(first, last), 4);
    for (int i = 0; i < middle.stations().size(); i++) {
      var profile = tapered.stripsAt(i);
      assertEquals(profile, settled.stripsAt(i));
      assertEquals(
          widths(tapered, i, 1, 1).getFirst().longValue(),
          profile.stream().mapToLong(RoadDeck.Strip::width).sum());
    }
    assertEquals(middle.strips(), settled.stripsAt(5));
    assertEquals(
        List.of("curb_left", "lanes", "curb_right"),
        settled.stripsAt(9).stream().map(s -> s.name().text()).toList());
    assertThrows(IndexOutOfBoundsException.class, () -> settled.stripsAt(-1));
    assertThrows(IndexOutOfBoundsException.class, () -> settled.stripsAt(10));
  }

  @Test
  void theMedianClosesAndTheCarriagewaysMeet() {
    var avenue = deck("avenue", AVENUE, 21, point(-24), JOINT, false);
    var street = deck("street", STREET, 13, JOINT, point(24), false);
    var joined = avenue.meet(List.of(street), 4);

    assertEquals(List.of(13, 15, 15, 17, 17, 19, 19, 21, 21), widths(joined, 0, -1, 9));
    assertEquals(
        List.of(
            "left", "left", "west", "west", "west", "west", "west", "east", "east", "east", "east",
            "right", "right"),
        strips(joined, 0));
    assertEquals(1, strips(joined, -3).stream().filter("median"::equals).count());
    assertEquals(2, strips(joined, -4).stream().filter("median"::equals).count());
    assertEquals(3, strips(joined, -8).stream().filter("median"::equals).count());
    checkSurface(joined, street.meet(List.of(avenue), 4));
  }

  @Test
  void asymmetricStripsMatchInTheWiderRoadsDirection() {
    var wide =
        type(strip("curb", 1, 1), strip("in", 0, 4), strip("out", 0, 2), strip("walk", 2, 2));
    var narrow = type(strip("walk", 2, 1), strip("road", 0, 3), strip("curb", 1, 1));
    var road = deck("wide", wide, 9, point(-20), JOINT, false);
    var next = deck("narrow", narrow, 5, JOINT, point(20), true);
    var joined = road.meet(List.of(next), 4);

    assertEquals(List.of("curb", "in", "in", "out", "walk"), strips(joined, 0));
    assertEquals(List.of("curb", "in", "in", "in", "out", "out", "walk"), strips(joined, -4));
    assertEquals(
        List.of("curb", "in", "in", "in", "in", "out", "out", "walk", "walk"), strips(joined, -8));
  }

  @Test
  void aOneColumnWalkKeepsItsWidthAcrossAMirroredDriveBoundary() {
    var mixed =
        type(strip("left", 1, 2), remainder("run", 0), strip("walk", 2, 1), strip("right", 1, 2));
    checkTranslation(mixed, 9, 7, List.of(-4L, -2L, 2L, 3L), List.of(-3L, -1L, 1L, 2L));
  }

  @Test
  void aGuardedTaperDistinguishesACornerOnlyWalkFromAnEndedWalk() {
    var mixed =
        type(strip("left", 1, 2), remainder("run", 0), strip("walk", 2, 1), strip("right", 1, 2));
    var ended = type(strip("left", 1, 2), remainder("run", 0), strip("right", 1, 2));
    var joint = new Position(40, 65, 40);
    var wide = deck("west", mixed, 9, new Position(16, 65, 40), joint, false);
    var wall =
        Part.of(
            RoadForms.role(3), "railing", new BlockState("minecraft:stone_brick_wall", Map.of()));
    var railed = new BitSet();
    railed.set(0, wide.stations().size());
    for (var narrow : List.of(mixed, ended)) {
      var other = deck("east", narrow, 7, joint, new Position(64, 65, 40), false);
      var joined = wide.meet(List.of(other), 4);
      var rails = new HashMap<Position, Part>();
      for (var column : joined.ownedColumns()) {
        if (column.at().z() == (column.at().x() <= 36 ? 44 : 43)) {
          rails.put(RoadRailings.above(column), wall);
        }
      }
      var summary = new StringBuilder();
      RoadRailings.warnAboutWidth(summary, joined, rails, railed);
      if (narrow == mixed) {
        assertTrue(
            summary
                .toString()
                .contains(
                    "walk strip walk. The railing leaves 0 blocks clear."
                        + " The walk is blocked at (37, 65, 42)."));
      } else {
        assertTrue(summary.isEmpty(), summary.toString());
      }
    }
  }

  @Test
  void aOneColumnMedianKeepsItsWidthAcrossAMirroredDriveBoundary() {
    var mixed =
        type(strip("left", 1, 2), remainder("run", 0), strip("median", 1, 1), strip("right", 0, 2));
    checkTranslation(mixed, 13, 11, List.of(-6L, -4L, 4L, 5L), List.of(-5L, -3L, 3L, 4L));
  }

  /// Verify the two readers independently against the four expected starts at every station.
  private static void checkTranslation(
      Element type, int wide, int narrow, List<Long> outer, List<Long> inner) {
    var checked = CheckedStrips.read(type, wide);
    var joint = checked.joint(CheckedStrips.read(type, narrow), false);
    for (boolean reverse : List.of(false, true)) {
      var main = deck("wide", type, wide, point(-20), JOINT, reverse);
      var peer = deck("narrow", type, narrow, JOINT, point(20), reverse);
      var joined = main.meet(List.of(peer), 4);
      for (int d = 0; d <= 8; d++) {
        var expected = d < 4 ? inner : outer;
        var section = joined.stripsAt(reverse ? d : 20 - d);
        assertEquals(expected, section.stream().map(RoadDeck.Strip::offset).toList());
        assertEquals(expected, List.copyOf(checked.section(joint, d, 8).starts().keySet()));
      }
    }
  }

  @Test
  void aShortTurnLaneReachesFullWidthBetweenBothTapers() {
    var first = deck("first", LANE, 7, point(-20), JOINT, false);
    var middle = deck("middle", STREET, 13, JOINT, point(9), false);
    var last = deck("last", LANE, 7, point(9), point(30), true);
    var joined = middle.meet(List.of(first, last), 4);
    assertEquals(List.of(7, 9, 9, 11, 11, 13, 11, 11, 9, 7), widths(joined, 0, 1, 10));
    assertEquals(joined.columns(), middle.meet(List.of(last, first), 4).columns());
    assertTrue(joined.taperedEnd(5).isEmpty());
    assertEquals(point(9), joined.taperedEnd(6).orElseThrow());
  }

  @Test
  void shortLengthsGiveAnActionableStopOrAConnectedEdge() {
    var first = deck("first", LANE, 7, point(-20), JOINT, false);
    var last = deck("last", LANE, 7, point(5), point(30), false);
    var shortRoad = deck("short", STREET, 13, JOINT, point(5), false);
    var reason = assertThrows(Refusal.class, () -> shortRoad.meet(List.of(first, last), 4));
    assertTrue(reason.getMessage().contains("at least 6 blocks of line"));

    for (long length : List.of(2L, 3L, Long.MAX_VALUE)) {
      var roadType = type(Map.of("taper", length, "strips", List.of(remainder("lanes", 0))));
      var wide = deck("wide", roadType, 13, JOINT, point(20), false);
      if (length == 2) {
        var refused = assertThrows(Refusal.class, () -> wide.meet(List.of(first), 4));
        assertTrue(refused.getMessage().contains("taper of at least 3 blocks"));
      } else {
        var joined = wide.meet(List.of(first), 4);
        assertEquals(7, widths(joined, 0, 1, 1).getFirst());
        assertEquals(13, widths(joined, 20, 1, 1).getFirst());
        checkSurface(joined, first.meet(List.of(wide), 4));
      }
    }
  }

  @Test
  void aShortTaperNamesTheJointInDesignOrder() {
    var joint = new Position(-20, -61, -40);
    var roadType = type(Map.of("taper", 2L, "strips", List.of(remainder("lanes", 0))));
    var street = deck("street", roadType, 25, new Position(-44, -61, -40), joint, false);
    var lane = deck("lane", LANE, 7, joint, new Position(4, -61, -40), false);

    var refusal = assertThrows(Refusal.class, () -> street.meet(List.of(lane), 4));
    assertEquals(joint, refusal.stop().box().min());
    assertEquals(
        "Road street needs a taper of at least 9 blocks at (-20, -61, -40) "
            + "to keep its edges connected to lane. Increase taper or reduce the width change.",
        refusal.stop().reason());
  }

  @Test
  void anUnbuildablePeerTaperDoesNotStopOtherRoads() {
    var narrow = deck("near", LANE, 7, point(-15), JOINT, false);
    var shortType = type(Map.of("taper", 1L, "strips", List.of(remainder("road", 0))));
    var bad = deck("bad", shortType, 13, JOINT, point(15), false);
    var unrelated = deck("far", STREET, 13, point(40), point(60), false);
    assertThrows(Refusal.class, () -> bad.meet(List.of(narrow), 4));
    assertEquals(narrow.columns(), narrow.meet(List.of(bad), 4).ownedColumns());
    assertEquals(unrelated.columns(), unrelated.meet(List.of(narrow, bad), 4).ownedColumns());
  }

  @Test
  void angledEndsDifferentHeightsAndOverlappingLegsAreOrdinaryMeetings() {
    var wide = deck("wide", STREET, 13, point(-20), JOINT, false);
    var angled = deck("angled", LANE, 7, JOINT, new Position(20, 64, 1), false);
    var beside = deck("beside", LANE, 7, point(-20), JOINT, false);
    var above = deck("above", LANE, 7, new Position(0, 65, 0), new Position(20, 65, 0), false);
    for (var peer : List.of(angled, beside, above)) {
      assertEquals(wide.columns(), wide.meet(List.of(peer), 4).columns());
    }
  }

  @Test
  void theWidestContinuationAndTheThirdRoadSeeTheSameNarrowing() {
    var wide = deck("wide", STREET, 13, point(-24), JOINT, false);
    var narrow = deck("narrow", LANE, 7, JOINT, point(24), false);
    var other = deck("other", LANE, 9, JOINT, point(20), false);
    var cross = deck("cross", LANE, 7, new Position(-1, 64, -20), new Position(-1, 64, 20), false);

    var joined = wide.meet(List.of(narrow, other, cross), 4);
    assertEquals(9, widths(joined, 0, -1, 1).getFirst());
    assertEquals(joined.columns(), wide.meet(List.of(cross, other, narrow), 4).columns());
    var seen = cross.meet(List.of(wide, narrow, other), 4);
    assertTrue(seen.owns(find(seen, -1, 6)));
    assertFalse(seen.crossed(find(seen, -1, 6)));
    assertTrue(seen.crossed(find(seen, -1, 0)));
    assertEquals(joined.winner(find(joined, -1, 0)), seen.winner(find(seen, -1, 0)));
  }

  @Test
  void slantsAndClimbsHaveNoEdgeNotchesOrIsolatedLanes() {
    for (int dz = -24; dz <= 24; dz++) {
      for (boolean reverse : List.of(false, true)) {
        var low = new Position(-24, 62, -dz);
        var high = new Position(24, 66, dz);
        var street = deck("street", STREET, 13, low, JOINT, reverse);
        var lane = deck("lane", LANE, 7, JOINT, high, !reverse);
        var avenue = deck("avenue", AVENUE, 21, low, JOINT, !reverse);
        var next = deck("next", STREET, 13, JOINT, high, reverse);
        checkSurface(street.meet(List.of(lane), 4), lane.meet(List.of(street), 4));
        checkSurface(avenue.meet(List.of(next), 4), next.meet(List.of(avenue), 4));
      }
    }
  }

  @Test
  void shortSlantsCannotLeaveAnIsland() {
    var street = deck("street", STREET, 13, new Position(-3, 64, 1), JOINT, false);
    var lane = deck("lane", LANE, 7, JOINT, new Position(3, 64, -1), false);
    var reason = assertThrows(Refusal.class, () -> street.meet(List.of(lane), 4));
    assertTrue(reason.getMessage().contains("disconnected edge"));
    assertTrue(reason.getMessage().contains("Lengthen the taper"));
  }

  private static Position point(int x) {
    return new Position(x, 64, 0);
  }

  private static RoadDeck deck(
      String name, Element type, long width, Position start, Position finish, boolean reverse) {
    var points = List.of(start, finish);
    var road = element(name, Map.of("width", width, "line", reverse ? points.reversed() : points));
    return RoadDeck.lay(road, type);
  }

  private static Column find(RoadDeck deck, int x, int z) {
    return deck.columns().stream()
        .filter(c -> c.at().x() == x && c.at().z() == z)
        .findFirst()
        .orElseThrow();
  }

  private static List<Integer> widths(RoadDeck deck, int first, int step, int count) {
    var widths = new java.util.ArrayList<Integer>();
    for (int i = 0; i < count; i++) {
      int x = first + i * step;
      widths.add(Math.toIntExact(deck.columns().stream().filter(c -> c.at().x() == x).count()));
    }
    return widths;
  }

  private static List<String> strips(RoadDeck deck, int x) {
    return deck.columns().stream()
        .filter(c -> c.at().x() == x)
        .map(c -> c.strip().name().text())
        .toList();
  }

  /// Walk the owned lanes by side and check every interior face. A missing cell with three covered
  /// sides is a notch, even when the remaining lanes still connect.
  private static void checkSurface(RoadDeck a, RoadDeck b) {
    var cells = new HashMap<Position, Column>();
    var lanes = new HashSet<Position>();
    for (var deck : List.of(a, b)) {
      for (Column column : deck.ownedColumns()) {
        Position at = flat(column.at());
        assertEquals(null, cells.put(at, column), at.toString());
        if (column.strip().use() == Use.DRIVE) {
          lanes.add(at);
        }
      }
    }
    for (Position at : cells.keySet()) {
      for (Position side : sides(at)) {
        if (!cells.containsKey(side)) {
          assertTrue(
              sides(side).stream().filter(cells::containsKey).count() < 3,
              "Notch at " + side + " on " + a.corners());
        }
      }
    }
    var all = new HashSet<>(cells.keySet());
    var pending = new ArrayDeque<Position>();
    pending.add(all.iterator().next());
    while (!pending.isEmpty()) {
      Position at = pending.removeFirst();
      if (all.remove(at)) {
        pending.addAll(sides(at));
      }
    }
    assertTrue(all.isEmpty(), "Island " + all);
    var queue = new ArrayDeque<Position>();
    queue.add(lanes.iterator().next());
    var seen = new HashSet<Position>();
    while (!queue.isEmpty()) {
      Position at = queue.removeFirst();
      if (seen.add(at)) {
        for (Position side : sides(at)) {
          if (lanes.contains(side)) {
            long difference = cells.get(side).at().y() - cells.get(at).at().y();
            assertTrue(Math.abs(difference) <= 1, "Step at " + side);
            queue.add(side);
          }
        }
      }
    }
    assertEquals(lanes.size(), seen.size(), "Disconnected lanes on " + a.corners());
  }

  private static Position flat(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  private static List<Position> sides(Position at) {
    return List.of(
        new Position(at.x() + 1, 0, at.z()),
        new Position(at.x() - 1, 0, at.z()),
        new Position(at.x(), 0, at.z() + 1),
        new Position(at.x(), 0, at.z() - 1));
  }
}
