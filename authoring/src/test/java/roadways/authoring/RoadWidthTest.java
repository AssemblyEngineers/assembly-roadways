package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.road;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

class RoadWidthTest {
  private static final Position START = new Position(0, 65, 0);
  private static final Position END = new Position(100, 65, 0);

  private static final Set<Name> ROLES =
      Set.of(
          new Name("stone"),
          new Name("exit_paint"),
          new Name("brick"),
          new Name("step"),
          new Name("railing"),
          new Name("dash"),
          new Name("side"),
          new Name("dot"));

  private static RecordValue stretch(int side, long from, long to) {
    return strip(Map.of("side", side, "from", from, "to", to));
  }

  private static Element roadWith(List<Position> line, RecordValue... rows) {
    return road(Map.of("width", 7L, "line", line, "widen_by", 3L, "widen", List.of(rows)));
  }

  private static RecordValue auxiliary() {
    return strip(
        Map.of(
            "name", new Name("exit"), "use", 0, "paint", new Name("exit_paint"), "auxiliary", 1));
  }

  private static Element section() {
    return type(
        Map.of(
            "taper",
            6L,
            "strips",
            List.of(
                strip("left", 1, 1), remainder("through", 0), auxiliary(), strip("right", 1, 1))));
  }

  private static RecordValue stripe(String strip, String paint, Object at, long gap) {
    return strip(
        Map.of("on_strip", new Name(strip), "paint", new Name(paint), "at", at, "off", gap));
  }

  private static Element painted() {
    return painted(
        List.of(
            stripe("through", "dash", new Rational(1, 2), 2L),
            stripe("exit", "dot", new Rational(1, 2), 3L),
            stripe("left", "side", 0L, 0L),
            stripe("right", "side", 1L, 0L)));
  }

  private static Element painted(List<RecordValue> lines) {
    return type(
        Map.of(
            "strips",
            List.of(
                strip("left", 1, 1), remainder("through", 0), auxiliary(), strip("right", 1, 1)),
            "taper",
            6L,
            "rank",
            2L,
            "lines",
            lines));
  }

  private static Map<Position, String> paint(Element members, Element type) {
    var road = RoadSurfaceTest.road(ROLES, members, Set.of());
    var deck = RoadDeck.lay(road, type);
    var checked = new RoadBand(members, type).footprint();
    var result =
        RoadSurface.paint(road, type, deck).stream()
            .collect(Collectors.toMap(c -> GroundWire.column(c.at()), c -> c.role().text()));
    assertEquals(checked.keySet(), result.keySet());
    checked.forEach((at, lane) ->
        assertEquals(
            lane.marking() == null ? lane.paint() : lane.marking(), result.get(at), at.toString()));
    return result;
  }

  @Test
  void overlappingStripesKeepTheLastEquivalentPatternAndValidateHiddenRoles() {
    var solid = stripe("exit", "side", new Rational(1, 2), 0L);
    var dash = stripe("exit", "dash", new Rational(1, 2), 2L);
    var other = stripe("exit", "dot", new Rational(2, 3), 3L);
    var expected = painted(List.of(other, solid, dash));
    var rows = new ArrayList<RecordValue>();
    var hidden = stripe("exit", "missing", new Rational(1, 2), 0L);
    for (int i = 0; i < 30_000; i++) {
      rows.add(hidden);
      rows.add(dash);
    }
    rows.add(other);
    rows.add(solid);
    rows.add(dash);
    var members = roadWith(List.of(START, new Position(60, 65, 40)), stretch(1, 16, 64));
    var withKit = RoadSurfaceTest.road(ROLES, members, Set.of());
    var type = painted(rows);
    var deck = RoadDeck.lay(withKit, type);
    var failure =
        assertThrows(RoadDeck.Refusal.class, () -> RoadSurface.paint(withKit, type, deck));
    assertTrue(failure.getMessage().contains("lacks the role missing"));
    rows.replaceAll(row -> row == hidden ? solid : row);
    assertEquals(paint(members, expected), paint(members, painted(rows)));
  }

  @Test
  void boundsDistinctOverlappingPatternsAtTheSameLimitForPaintAndChecking() {
    var lines =
        LongStream.rangeClosed(1, 410).mapToObj(gap -> stripe("through", "dash", 0L, gap)).toList();
    var type = painted(lines);
    // One unchanged through placement and one candidate column per station.
    long last = WidenedMarks.LIMIT / lines.size() - 2;
    assertEquals(WidenedMarks.LIMIT, (last + 2) * lines.size());
    var atLimit = roadWith(List.of(START, new Position(last, 65, 0)), stretch(1, 16, 64));
    assertEquals("dash", paint(atLimit, type).get(new Position(0, 0, -2)));
    var slanted = roadWith(List.of(START, new Position(last, 65, 1)), stretch(1, 16, 64));
    var deckAtLimit = RoadDeck.lay(slanted, type);
    assertEquals(last + 1, deckAtLimit.columns().stream().filter(c -> c.offset() == -2).count());
    paint(slanted, type);
    for (long z : List.of(0L, 500L)) {
      var members = roadWith(List.of(START, new Position(last + 1, 65, z)), stretch(1, 16, 64));
      var withKit = RoadSurfaceTest.road(ROLES, members, Set.of());
      var deck = RoadDeck.lay(withKit, type);
      var failure =
          assertThrows(RoadDeck.Refusal.class, () -> RoadSurface.paint(withKit, type, deck));
      var checked =
          assertThrows(RoadDeck.Refusal.class, () -> new RoadBand(members, type).footprint());
      assertTrue(failure.getMessage().contains("Reduce overlapping lines"));
      assertEquals(failure.getMessage(), checked.getMessage());
    }
  }

  @Test
  void dormantAuxiliaryValidatesRolesButNeverClaimsAColumn() {
    var members = road(7, List.of(START, END));
    var type = painted();
    var result = paint(members, type);
    assertFalse(result.containsValue("dot"));
    assertFalse(result.containsValue("exit_paint"));
    for (var missing : List.of("dot", "exit_paint")) {
      var roles = new HashSet<>(ROLES);
      roles.remove(new Name(missing));
      var road = RoadSurfaceTest.road(roles, members, Set.of());
      var deck = RoadDeck.lay(road, type);
      var refusal = assertThrows(RoadDeck.Refusal.class, () -> RoadSurface.paint(road, type, deck));
      assertTrue(refusal.getMessage().contains("lacks the role " + missing));
    }
  }

  @Test
  void cardinalPaintUsesTheWrittenStationAndTheCurrentStripInBothDirections() {
    for (var line : List.of(List.of(START, END), List.of(END, START))) {
      var members = roadWith(line, stretch(1, 16, 64), stretch(0, 75, 95));
      var result = paint(members, painted());
      var deck = RoadDeck.lay(members, painted());
      for (var c : deck.columns()) {
        int station = c.station();
        long offset = c.offset();
        long left = deck.outside(station, -1);
        long right = deck.outside(station, 1);
        String expected = "exit_paint";
        if (offset == left || offset == right) {
          expected = "side";
        } else if (Math.abs(offset) <= 2) {
          expected = offset == 0 && station % 3 == 0 ? "dash" : "brick";
        } else if (station % 4 == 0 && offset == (offset < 0 ? (left - 2) / 2 : (right + 3) / 2)) {
          expected = "dot";
        }
        assertEquals(expected, result.get(GroundWire.column(c.at())), c.toString());
      }
    }
  }

  @Test
  void anOwnedCrossingSuppressesStripesWithoutRestartingEitherPattern() {
    var members = roadWith(List.of(START, END), stretch(1, 16, 64));
    var road = RoadSurfaceTest.road(ROLES, members, Set.of());
    var type = painted();
    var bare = RoadDeck.lay(road, type);
    var lane =
        RoadMembers.element(
            "lane",
            Map.of(
                "line", List.of(new Position(24, 65, -8), new Position(24, 65, 8)), "width", 1L));
    var peer = RoadDeck.lay(lane, type(remainder("lanes", 0)));
    var joined = bare.meet(List.of(peer), 4);
    var actual =
        RoadSurface.paint(road, type, joined).stream()
            .collect(Collectors.toMap(c -> GroundWire.column(c.at()), c -> c.role().text()));
    assertEquals("brick", actual.get(new Position(24, 0, 0)));
    assertEquals("exit_paint", actual.get(new Position(24, 0, 4)));
    assertEquals("dash", actual.get(new Position(27, 0, 0)));
    assertEquals("dot", actual.get(new Position(28, 0, 4)));
    var checked = new RoadBand(members, type).footprint();
    assertFalse(checked.get(new Position(28, 0, 4)).accepts("dash"));
    assertFalse(checked.get(new Position(28, 0, 3)).accepts("dot"));
    assertFalse(checked.get(new Position(64, 0, 3)).accepts("dot"));
  }

  @Test
  void slantKeepsThroughPhaseAndClipsAuxiliaryPaintToTheActualDrive() {
    for (long z : List.of(40L, 60L)) {
      var line = List.of(START, new Position(60, 65, z));
      for (var direction : List.of(line, line.reversed())) {
        var members = roadWith(direction, stretch(1, 16, 64));
        var type = painted();
        var result = paint(members, type);
        var uniform = paint(road(7, direction), type);
        var deck = RoadDeck.lay(members, type);
        int dots = 0;
        int returned = 0;
        for (var c : deck.columns()) {
          var at = GroundWire.column(c.at());
          if (c.strip().name().text().equals("through")) {
            assertEquals(uniform.get(at), result.get(at), at.toString());
          }
          if (result.get(at).equals("dot")) {
            assertEquals("exit", c.strip().name().text());
            dots++;
          }
          if (c.strip().name().text().equals("right") && c.offset() < c.strip().offset()) {
            assertEquals("stone", result.get(at));
            returned++;
          }
        }
        assertTrue(dots > 0);
        assertTrue(returned > 0);
      }
    }
  }

  @Test
  void aDiagonalAuxiliaryCountsFromTheFullOffsetBeforeTheFirstWiderStation() {
    var line = List.of(START, new Position(60, 65, 60));
    var members = roadWith(line, stretch(1, 16, 64));
    var type = painted();
    var deck = RoadDeck.lay(members, type);
    var result = paint(members, type);
    var first = deck.path().cells(4).getFirst().at();
    int samples = 0;
    for (var column : deck.columns()) {
      if (column.station() < 24 || column.station() > 56 || column.offset() != 4) {
        continue;
      }
      var at = GroundWire.column(column.at());
      long dx = at.x() - first.x();
      long dz = at.z() - first.z();
      boolean diagonal = dx == dz;
      boolean active = diagonal && (int) (dx * Math.sqrt(2)) % 4 == 0;
      assertEquals(active ? "dot" : "exit_paint", result.get(at), at.toString());
      if (active) {
        samples++;
      }
    }
    assertTrue(samples > 0);
  }

  @Test
  void dormantAuxiliaryNeitherOpensEdgesNorInterruptsTheirAdjacencyToADrive() {
    var left = strip("left", 1, 1);
    var right = strip("right", 1, 1);
    var dormant = type(left, auxiliary(), right, remainder("walk", 2));
    assertArrayEquals(new boolean[] {false, false, false, false}, WalkRules.openings(dormant));
    var uniform = RoadDeck.lay(road(7, List.of(START, END)), dormant);
    assertTrue(uniform.strips().stream().noneMatch(RoadDeck.Strip::opensWalk));
    var drive = type(left, auxiliary(), right, remainder("through", 0));
    assertArrayEquals(new boolean[] {true, false, true, false}, WalkRules.openings(drive));
  }

  @Test
  void preservesTheThroughLineAndRoundsBothTapersSymmetrically() {
    var road = roadWith(List.of(START, END), stretch(1, 16, 64));
    var deck = RoadDeck.lay(road, section());
    var uniform = RoadDeck.lay(road(7, List.of(START, END)), section());
    assertEquals(uniform.stations(), deck.stations());
    assertEquals(uniform.strips(), deck.strips());
    assertEquals(7, deck.width());
    assertEquals(10, deck.maximumWidth());
    assertEquals(
        List.of(0L, 1L, 1L, 2L, 2L, 3L, 3L),
        java.util.stream.IntStream.rangeClosed(16, 22)
            .mapToObj(i -> deck.outside(i, 1) - 3)
            .toList());
    for (int i = 16; i <= 64; i++) {
      assertEquals(deck.stripsAt(i), deck.stripsAt(80 - i));
    }
    assertEquals(7, deck.stripsAt(0).stream().mapToLong(RoadDeck.Strip::width).sum());
    assertEquals(
        List.of(-3L, -2L, 3L, 6L), deck.stripsAt(22).stream().map(RoadDeck.Strip::offset).toList());
    assertEquals(
        List.of(1L, 5L, 3L, 1L), deck.stripsAt(58).stream().map(RoadDeck.Strip::width).toList());
    assertEquals(707 + 129, deck.columns().size());
    assertEquals(
        129, deck.columns().stream().filter(c -> c.strip().name().text().equals("exit")).count());
    var checked = new RoadBand(road, section()).footprint();
    assertEquals(deck.columns().size(), checked.size());
    for (var c : deck.columns()) {
      assertEquals(c.strip().name().text(), checked.get(GroundWire.column(c.at())).name());
      assertEquals(c.station(), c.at().x());
    }
  }

  @Test
  void reversalSwapsTheSideAndKeepsEveryPhysicalDriveCell() {
    var forward = RoadDeck.lay(roadWith(List.of(START, END), stretch(1, 16, 64)), section());
    var backward = RoadDeck.lay(roadWith(List.of(END, START), stretch(0, 36, 84)), section());
    assertEquals(forward.stations(), backward.stations().reversed());
    for (int i = 0; i < forward.columns().size(); i++) {
      var a = forward.columns().get(i);
      var b = backward.columns().get(i);
      assertEquals(a.at(), b.at());
      assertEquals(a.offset(), -b.offset());
      assertEquals(a.station(), 100 - b.station());
      assertEquals(a.strip().use(), b.strip().use());
    }
  }

  @Test
  void shortRunsUseTheAvailableHalfAndDisjointRowsCanSwitchSides() {
    var deck =
        RoadDeck.lay(
            roadWith(List.of(START, END), stretch(1, 90, 100), stretch(0, 0, 6)), section());
    assertEquals(-6, deck.outside(3, -1));
    assertEquals(6, deck.outside(95, 1));
    assertEquals(-3, deck.outside(6, -1));
    assertEquals(3, deck.outside(100, 1));
    assertEquals(7, deck.stripsAt(7).stream().mapToLong(RoadDeck.Strip::width).sum());
    assertEquals(7, deck.stripsAt(0).stream().mapToLong(RoadDeck.Strip::width).sum());
  }

  @Test
  void rejectsTouchingAndOverlappingIntervalsWithTheExactStations() {
    for (int last : List.of(16, 20)) {
      var road = roadWith(List.of(START, END), stretch(1, 16, 64), stretch(0, 0, last));
      var stopped = assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road, section()));
      assertTrue(
          stopped
              .getMessage()
              .contains("street widen rows 1 (16 to 64) and 2 (0 to " + last + ")"));
      assertTrue(stopped.getMessage().contains("stations 16 to " + last));
    }
  }

  @Test
  void refusesImpossibleRunsAndUnsupportedLayouts() {
    for (var row :
        List.of(
            stretch(0, -1, 20),
            stretch(1, 0, 5),
            stretch(1, 80, 101),
            stretch(1, Long.MIN_VALUE, Long.MAX_VALUE))) {
      assertThrows(
          RoadDeck.Refusal.class,
          () -> RoadDeck.lay(roadWith(List.of(START, END), row), section()));
    }
    var stretch = stretch(1, 16, 64);
    var road = roadWith(List.of(START, END), stretch);
    assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road, type(remainder("through", 0))));
    assertThrows(
        RoadDeck.Refusal.class, () -> RoadDeck.lay(road, type(auxiliary(), remainder("walk", 2))));
    assertThrows(
        RoadDeck.Refusal.class,
        () ->
            RoadDeck.lay(
                roadWith(List.of(START, END, new Position(100, 65, 20)), stretch), section()));
  }

  @Test
  void rejectsIncompleteOptionsAndInvalidAuxiliaryStrips() {
    var line = List.of(START, END);
    var rows = List.of(stretch(1, 16, 64));
    for (var members :
        List.of(
            Map.of("width", 7L, "line", line, "widen", rows),
            Map.of("width", 7L, "line", line, "widen_by", 3L),
            Map.of("width", 7L, "line", line, "widen_by", 3L, "widen", List.of()),
            Map.of("width", 7L, "line", line, "widen_by", Long.MAX_VALUE, "widen", rows))) {
      assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road(members), section()));
    }
    var through = remainder("through", 0);
    for (var invalid :
        List.of(
            type(
                through,
                auxiliary(),
                strip(
                    Map.of(
                        "name",
                        new Name("other"),
                        "use",
                        0,
                        "paint",
                        new Name("stone"),
                        "auxiliary",
                        1))),
            type(
                through,
                strip(
                    Map.of(
                        "name",
                        new Name("aux"),
                        "use",
                        1,
                        "paint",
                        new Name("stone"),
                        "auxiliary",
                        1))),
            type(
                through,
                strip(
                    Map.of(
                        "name",
                        new Name("aux"),
                        "use",
                        0,
                        "paint",
                        new Name("stone"),
                        "auxiliary",
                        1,
                        "width",
                        1L))),
            type(
                Map.of(
                    "strips",
                    List.of(through, auxiliary()),
                    "lines",
                    List.of(stripe("absent", "dash", 0L, 0L)))))) {
      assertThrows(
          RoadDeck.Refusal.class, () -> RoadDeck.lay(roadWith(line, rows.getFirst()), invalid));
    }
  }

  @Test
  void keepsTheThroughStationsOnAGradeAndUsesTheActualAddedArea() {
    var line = List.of(START, new Position(0, 68, 100));
    var deck = RoadDeck.lay(roadWith(line, stretch(1, 16, 64)), section());
    assertEquals(RoadDeck.lay(road(7, line), section()).stations(), deck.stations());
    for (var column : deck.columns()) {
      assertEquals(deck.stations().get(column.station()).y(), column.at().y());
      assertEquals(-column.offset(), column.at().x());
    }
    var longLine = List.of(START, new Position(119800, 65, 0));
    var shortRoad = roadWith(longLine, stretch(1, 0, 20));
    var type = section();
    var walk = RoadLine.read(shortRoad, type);
    var strips = RoadStrips.read(shortRoad.name(), 7, type, START);
    var profile = RoadWidth.read(shortRoad, type, walk, 6, strips, null);
    assertEquals(3, profile.at(10));
    var longer = roadWith(longLine, stretch(1, 0, 100));
    assertThrows(RoadDeck.Refusal.class, () -> RoadWidth.read(longer, type, walk, 6, strips, null));
  }

  @Test
  void keepsTheOrdinaryBandAndUsesOnlyTheRequestedSideOnSlants() {
    for (long z : List.of(60L, 40L)) {
      for (int side : List.of(0, 1)) {
        var line = List.of(START, new Position(60, 68, z));
        int last = 60 + (int) z;
        checkSlant(line, side, 16, 64);
        checkSlant(line.reversed(), 1 - side, last - 64, last - 16);
      }
    }
  }

  private static void checkSlant(List<Position> line, int side, int from, int to) {
    var road = roadWith(line, stretch(side, from, to));
    var deck = RoadDeck.lay(road, section());
    var ordinary = RoadDeck.lay(road(7, line), section());
    assertEquals(ordinary.stations(), deck.stations());
    var actual =
        deck.columns().stream().collect(Collectors.toMap(c -> GroundWire.column(c.at()), c -> c));
    var band = new RoadBand(road, section());
    var footprint = band.footprint();
    assertEquals(actual.keySet(), footprint.keySet());
    for (var c : ordinary.columns()) {
      var retained = actual.get(GroundWire.column(c.at()));
      assertEquals(c.at(), retained.at());
      assertEquals(c.station(), retained.station());
      assertEquals(c.offset(), retained.offset());
      if (c.strip().use() == RoadDeck.Use.DRIVE) {
        assertEquals(c.strip(), retained.strip());
      }
    }

    var rim = new HashSet<>(deck.rim(side == 0 ? -3 : 3));
    int sign = side == 0 ? -1 : 1;
    var expanded =
        deck.path().band(side == 0 ? -6 : -3, side == 0 ? 3 : 6).stream()
            .collect(Collectors.toMap(c -> c.at(), c -> c.across()));
    var offsets = new HashSet<Long>();
    for (var c : deck.columns()) {
      var at = GroundWire.column(c.at());
      assertEquals(c.strip().name().text(), footprint.get(at).name());
      assertEquals(c.at().y(), deck.stations().get(c.station()).y());
      if (Math.abs(c.offset()) > 3) {
        assertEquals(c.offset(), expanded.get(at));
        assertTrue(sign * c.offset() > 3);
        assertTrue(c.station() > from && c.station() < to);
        assertTrue(sign * c.offset() <= sign * deck.outside(c.station(), sign));
        if (c.station() >= from + 6 && c.station() <= to - 6) {
          offsets.add(c.offset() * sign);
        }
      }
      if (rim.contains(at)) {
        assertTrue(band.rim(at));
        assertTrue(band.outside(at).stream().noneMatch(actual::containsKey));
      }
    }
    assertEquals(java.util.Set.of(4L, 5L, 6L), offsets);
    assertConnected(actual.keySet(), line.getFirst());
  }

  private static void assertConnected(java.util.Set<Position> plan, Position start) {
    var pending = new ArrayDeque<Position>();
    var unseen = new HashSet<>(plan);
    pending.add(GroundWire.column(start));
    while (!pending.isEmpty()) {
      for (var next : RoadLanes.neighbors(pending.remove())) {
        if (unseen.remove(next)) {
          pending.add(next);
        }
      }
    }
    assertTrue(unseen.isEmpty());
  }

  @Test
  void keepsOpenTerminalFacesOffTheRimAndPreservesOrdinaryRailPositions() {
    var line = List.of(START, new Position(60, 65, 60));
    var uniform = road(7, line);
    var wider = roadWith(line, stretch(1, 16, 64));
    var ordinary = RoadDeck.lay(uniform, section());
    var deck = RoadDeck.lay(wider, section());
    var checked = new RoadBand(wider, section());
    var ordinaryBand = new RoadBand(uniform, section());
    var cap = new Position(1, 0, -1);
    assertTrue(
        deck.columns().stream()
            .anyMatch(c ->
                GroundWire.column(c.at()).equals(cap) && c.strip().use() == RoadDeck.Use.DRIVE));
    assertFalse(checked.rim(cap));
    for (long offset : List.of(-3L, 3L)) {
      var actual = deck.rim(offset);
      var original = ordinary.rim(offset);
      assertFalse(actual.contains(cap));
      for (var column : ordinary.columns()) {
        // Keep the comparison clear of faces that turn through a changed neighboring station.
        if (column.station() >= 12 && column.station() <= 68) {
          continue;
        }
        var at = GroundWire.column(column.at());
        assertEquals(original.contains(at), actual.contains(at), at.toString());
        assertEquals(ordinaryBand.rim(at), checked.rim(at), at.toString());
        assertEquals(ordinaryBand.outside(at), checked.outside(at), at.toString());
      }
    }
  }

  @Test
  void countsAnAuxiliaryDriveInsideTheOriginalTwoBlockEdge() {
    var line = List.of(START, new Position(60, 65, 60));
    var road =
        road(
            Map.of(
                "width", 9L, "line", line, "widen_by", 1L, "widen", List.of(stretch(1, 16, 64))));
    var type =
        type(strip("left", 1, 2), remainder("through", 0), auxiliary(), strip("right", 1, 2));
    var deck = RoadDeck.lay(road, type);
    var checked = new RoadBand(road, type).footprint();
    var offsets = new HashSet<Long>();
    for (var column : deck.columns()) {
      if (column.station() < 24 || column.station() > 56 || column.offset() < 3) {
        continue;
      }
      String expected = column.offset() == 3 ? "exit" : "right";
      assertEquals(expected, column.strip().name().text());
      assertEquals(expected, checked.get(GroundWire.column(column.at())).name());
      offsets.add(column.offset());
    }
    assertEquals(java.util.Set.of(3L, 4L, 5L), offsets);
  }

  @Test
  void refusesAStretchWhoseReturnedEdgeConsumesTheOnlyAuxiliaryCell() {
    var line = List.of(START, new Position(60, 65, 60));
    var road =
        road(
            Map.of(
                "width",
                9L,
                "line",
                line,
                "widen_by",
                1L,
                "widen",
                List.of(stretch(1, 2, 4), stretch(1, 16, 64))));
    var refusal = assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road, section()));
    assertTrue(refusal.getMessage().contains("station 4 leaves no auxiliary drive"));
    assertThrows(RoadDeck.Refusal.class, () -> new RoadBand(road, section()));
  }

  @Test
  void refusesAnIntervalWhosePeakCannotFitOnTheWalkedSlant() {
    var line = List.of(START, new Position(4, 65, 2));
    var road = roadWith(line, stretch(1, 0, 6));
    var refusal = assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road, section()));
    assertTrue(refusal.getMessage().contains("cannot reach its full width"));
  }

  @Test
  void clipsBothSidesIndependentlyAndLeavesTheInterveningSlantUntouched() {
    var line = List.of(START, new Position(60, 65, 40));
    var road = roadWith(line, stretch(0, 8, 38), stretch(1, 50, 80));
    var deck = RoadDeck.lay(road, section());
    var ordinary = RoadDeck.lay(road(7, line), section());
    var gap =
        ordinary.columns().stream().filter(c -> c.station() >= 38 && c.station() <= 50).toList();
    assertEquals(
        gap, deck.columns().stream().filter(c -> c.station() >= 38 && c.station() <= 50).toList());
    assertTrue(deck.columns().stream().anyMatch(c -> c.offset() == -6 && c.station() < 38));
    assertTrue(deck.columns().stream().anyMatch(c -> c.offset() == 6 && c.station() > 50));
    var footprint =
        deck.columns().stream().map(c -> GroundWire.column(c.at())).collect(Collectors.toSet());
    var band = new RoadBand(road, section());
    assertEquals(footprint, band.footprint().keySet());
    for (var at : footprint) {
      for (var gapCell : RoadLanes.neighbors(at)) {
        if (!footprint.contains(gapCell)) {
          assertTrue(RoadLanes.neighbors(gapCell).stream().filter(footprint::contains).count() < 3);
        }
      }
    }
  }

  @Test
  void boundsTheFullSlantedBandBeforeWalkingItsOffsets() {
    var road = roadWith(List.of(START, new Position(60000, 65, 40000)), stretch(1, 0, 12));
    var type = section();
    var line = RoadLine.read(road, type);
    var strips = RoadStrips.read(road.name(), 7, type, START);
    assertThrows(RoadDeck.Refusal.class, () -> RoadWidth.read(road, type, line, 6, strips, null));
  }

  @Test
  void checksTheActualOutsideEdgeAndAnInclusiveCarrierSpan() {
    var deck = RoadDeck.lay(roadWith(List.of(START, END), stretch(1, 16, 64)), section());
    var site = new Box(new Position(0, 0, -3), new Position(100, 100, 5));
    assertThrows(RoadDeck.Refusal.class, () -> deck.requireWithin(site));
    deck.requireCarrierRoom(0, 16);
    deck.requireCarrierRoom(64, 100);
    var stopped = assertThrows(RoadDeck.Refusal.class, () -> deck.requireCarrierRoom(15, 17));
    assertTrue(stopped.getMessage().contains("station 17"));
    assertTrue(stopped.getMessage().contains("End the wider part before the carrier"));
  }
}
