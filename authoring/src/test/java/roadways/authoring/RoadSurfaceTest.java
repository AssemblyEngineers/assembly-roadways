package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.Surface;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadSurface.Cell;

/// Exercise marking precedence, steps and role checks with names supplied entirely by the type.
final class RoadSurfaceTest {
  private static final Name BAND = new Name("band");
  private static final Name BASE = new Name("base");
  private static final Name DASH = new Name("dash");
  private static final Name DOT = new Name("dot");
  private static final Name STEP = new Name("half");
  private static final Name RAIL = new Name("fence");
  private static final Set<Name> ROLES = Set.of(BASE, DASH, DOT, STEP, RAIL);

  @Test
  void theFixtureRowStaysAtRoadLevelBesideTheHalfStep() {
    var members = RoadMembers.road(7, List.of(new Position(0, 64, 0), new Position(6, 64, 0)));
    var road = road(ROLES, members, Set.of(BASE));
    var row = strip(Map.of("name", BAND, "use", 1, "fixtures", 1, "width", 1L, "paint", DOT));
    var walk =
        strip(
            Map.of(
                "name",
                new Name("walk"),
                "use",
                2,
                "up",
                new Rational(1, 2),
                "width",
                1L,
                "paint",
                BASE));
    var lane = strip(Map.of("name", new Name("lane"), "use", 0, "paint", DASH));
    var type = type(Map.of("strips", List.of(lane, row, walk), "step", STEP, "railing", RAIL));
    var deck = RoadDeck.lay(road, type);
    var cells = RoadSurface.paint(road, type, deck);
    assertEquals(2L, RoadSlots.placeOffsets(deck.strips()).get(BAND));
    assertEquals(7, cells.stream().filter(c -> c.role().equals(DOT) && c.at().y() == 64).count());
    assertEquals(
        7,
        cells.stream()
            .filter(c -> c.block().block().equals("minecraft:brick_slab") && c.at().y() == 65)
            .count());
  }

  @Test
  void aFractionalStripKeepsTheFullBaseAndUsesTheNearestTop() {
    var members = RoadMembers.road(1, List.of(new Position(0, 64, 0), new Position(3, 64, 0)));
    var road = road(ROLES, members, Set.of(BASE));
    var type = raised(new Rational(5, 4));
    var deck = RoadDeck.lay(road, type);
    var strip = deck.strips().getFirst();
    assertEquals(new Rational(5, 4), strip.requested());
    assertEquals(new Rational(3, 2), strip.actual());
    assertEquals(2, strip.up());
    var cells = RoadSurface.paint(road, type, deck);
    assertEquals(
        List.of("minecraft:bricks", "minecraft:bricks", "minecraft:brick_slab"),
        cells.subList(0, 3).stream().map(c -> c.block().block()).toList());
    assertEquals(66, cells.get(2).at().y());
    assertEquals(2, new RoadBand(road, type).footprint().values().iterator().next().raise());
  }

  @Test
  void aRisingHalfHeightWalkFillsTheLowTreadWithoutAddingAnotherLayer() {
    var road =
        road(
            ROLES,
            RoadMembers.road(1, List.of(new Position(0, 64, 0), new Position(6, 65, 0))),
            Set.of(BASE));
    var type = raised(new Rational(1, 2));
    var deck = RoadDeck.lay(road, type);
    var cells = RoadSurface.paint(road, type, deck);
    var low =
        deck.columns().stream()
            .filter(c -> c.strip().actual().denominator() == 1)
            .findFirst()
            .orElseThrow();
    assertEquals(65, low.top());
    assertTrue(low.step().isEmpty());
    assertEquals(2 * deck.columns().size(), cells.size());
    var top =
        cells.stream()
            .filter(c -> c.at().equals(new Position(low.at().x(), low.top(), low.at().z())))
            .findFirst()
            .orElseThrow();
    assertEquals("minecraft:bricks", top.block().block());
  }

  @Test
  void aHalfBlockLaneNeedsNoStepAgainstTheFlatLane() {
    var road =
        road(
            ROLES,
            RoadMembers.road(3, List.of(new Position(0, 64, 0), new Position(3, 64, 0))),
            Set.of(BASE));
    var low = strip(Map.of("name", new Name("low"), "use", 0, "paint", DASH, "width", 1L));
    var high =
        strip(Map.of("name", new Name("high"), "use", 0, "paint", BASE, "up", new Rational(1, 2)));
    var deck = RoadDeck.lay(road, type(low, high));
    assertTrue(deck.columns().stream().noneMatch(c -> c.step().isPresent()));
  }

  @Test
  void aGradeRefusesAMissingIntermediateVariant() {
    var members = RoadMembers.road(1, List.of(new Position(0, 64, 0), new Position(6, 65, 0)));
    var road = road(ROLES, members, Set.of(BASE), new Rational(1, 4));
    var type = raised(new Rational(1, 4));
    var deck = RoadDeck.lay(road, type);
    var refusal = assertThrows(Refusal.class, () -> RoadSurface.paint(road, type, deck));
    assertTrue(refusal.stop().reason().contains("3/4 height for base"));
  }

  @Test
  void aWholeOnlyKitCanRoundToTheBaseOrUpAtATie() {
    var road =
        road(ROLES, RoadMembers.road(1, List.of(new Position(0, 64, 0), new Position(3, 64, 0))));
    for (int denominator : List.of(2, 3)) {
      var type = raised(new Rational(1, denominator));
      var deck = RoadDeck.lay(road, type);
      int expected = denominator == 2 ? 1 : 0;
      assertEquals(new Rational(expected, 1), deck.strips().getFirst().actual());
      assertEquals(4 * (1 + expected), RoadSurface.paint(road, type, deck).size());
      assertEquals(
          expected, new RoadBand(road, type).footprint().values().iterator().next().raise());
    }
  }

  @Test
  void aMarkingNeedsTheSamePartialHeightAsTheStrip() {
    var members = RoadMembers.road(1, List.of(new Position(0, 64, 0), new Position(3, 64, 0)));
    var type = raised(new Rational(1, 2), mark(DASH, new Rational(0, 1), 1, 0));
    var road = road(ROLES, members, Set.of(BASE));
    var deck = RoadDeck.lay(road, type);
    var refusal = assertThrows(Refusal.class, () -> RoadSurface.paint(road, type, deck));
    assertTrue(refusal.stop().reason().contains("1/2 height for dash"));
    var marked = road(ROLES, members, Set.of(BASE, DASH));
    var top = RoadSurface.paint(marked, type, RoadDeck.lay(marked, type)).get(1);
    assertEquals(DASH, top.role());
    assertEquals("minecraft:brick_slab", top.block().block());
  }

  private static Element raised(Rational up, RecordValue... marks) {
    var band = strip(Map.of("name", BAND, "use", 2, "paint", BASE, "up", up));
    return type(
        Map.of("strips", List.of(band), "lines", List.of(marks), "step", STEP, "railing", RAIL));
  }

  @Test
  void threeBlockDashesFollowTheDiagonalInBothDirections() {
    var type = painted(mark(DASH, new Rational(1, 2), 3, 3));
    var line = List.of(new Position(80, 65, 82), new Position(128, 65, 130));
    for (var travel : List.of(line, line.reversed())) {
      var start = travel.getFirst();
      int direction = start.x() == 80 ? 1 : -1;
      var expected = new HashSet<Position>();
      for (int n = 0; n <= 48; n++) {
        if ((int) (n * Math.sqrt(2)) % 6 < 3) {
          expected.add(new Position(start.x() + direction * n, 67, start.z() + direction * n));
        }
      }

      assertStripe(RoadMembers.road(13, travel), type, expected);
    }
  }

  @Test
  void anotherOffsetCanHaveOnlyTheOtherHalfOfTheStair() {
    var type = painted(mark(DASH, new Rational(5, 6), 3, 3));
    var line = List.of(new Position(0, 64, 0), new Position(12, 64, 12));
    var expected = new HashSet<Position>();
    for (int n : List.of(0, 1, 2, 5, 6, 9, 10)) {
      expected.add(new Position(n - 1, 66, n + 2));
    }

    assertStripe(RoadMembers.road(7, line), type, expected);
  }

  @Test
  void anOffsetCannotSupplyPaintAtAnotherOffsetsSharedEndpoint() {
    var type = painted(mark(DASH, new Rational(2, 3), 3, 3), mark(DASH, new Rational(5, 6), 3, 3));
    var line = List.of(new Position(0, 64, 0), new Position(15, 64, 15));
    var expected = new HashSet<Position>();
    for (int n = 0; n <= 15; n++) {
      if ((int) (n * Math.sqrt(2)) % 6 < 3) {
        expected.add(new Position(n - 1, 66, n + 1));
        if (n < 15) {
          expected.add(new Position(n - 1, 66, n + 2));
        }
      }
    }
    assertStripe(RoadMembers.road(7, line), type, expected);
  }

  @Test
  void shallowerAndSteeperSlopesCarryBothFaceAndDiagonalLengths() {
    var type = painted(mark(DASH, new Rational(1, 2), 3, 3));
    for (boolean steep : List.of(false, true)) {
      var start = new Position(0, 64, 0);
      var end = steep ? new Position(6, 64, 12) : new Position(12, 64, 6);
      var expected = new HashSet<Position>();
      for (int major : List.of(0, 1, 2, 5, 6, 7, 10, 11, 12)) {
        int minor = (major + 1) / 2;
        expected.add(steep ? new Position(minor, 66, major) : new Position(major, 66, minor));
      }
      assertStripe(RoadMembers.road(3, List.of(start, end)), type, expected);
    }
  }

  @Test
  void solidPaintKeepsTheWrittenCornerAtTheEndOfAStair() {
    var type = painted(mark(DASH, new Rational(1, 2), 1, 0));
    var line = List.of(new Position(0, 64, 0), new Position(6, 64, 6), new Position(12, 64, 6));
    var expected = new HashSet<Position>();
    for (int x = 0; x <= 12; x++) {
      expected.add(new Position(x, 66, Math.min(x, 6)));
    }

    assertStripe(RoadMembers.road(3, line), type, expected);
  }

  @Test
  void aRoundedTurnJoinsItsLegsWithoutRestartingTheDash() {
    var type = painted(mark(DASH, new Rational(1, 2), 3, 3));
    var line = List.of(new Position(0, 64, 0), new Position(18, 64, 0), new Position(18, 64, 18));
    var expected = new HashSet<Position>();
    // After 13 faces the walk takes a diagonal, a face and three diagonals.
    for (int i = 0; i <= 14; i++) {
      if (i <= 13 && i % 6 < 3) {
        expected.add(new Position(i, 66, 0));
      }
      if ((int) (14 + 4 * Math.sqrt(2) + i) % 6 < 3) {
        expected.add(new Position(18, 66, 4 + i));
      }
    }
    expected.add(new Position(14, 66, 1));
    expected.add(new Position(17, 66, 3));

    assertStripe(RoadMembers.road(3, line, 6L), type, expected);
  }

  /// Compare both independent readers to explicit top cells. Every deck column still has a top.
  private static void assertStripe(Element members, Element type, Set<Position> expected) {
    var road = road(ROLES, members);
    var deck = RoadDeck.lay(road, type);
    var cells = RoadSurface.paint(road, type, deck);
    var painted = new HashSet<Position>();
    for (var cell : cells) {
      if (cell.role().equals(DASH)) {
        painted.add(cell.at());
      }
    }
    assertEquals(expected, painted);
    assertEquals(3 * deck.columns().size(), cells.size());

    var footprint = new RoadBand(members, type).footprint();
    var checked = new HashSet<Position>();
    footprint.forEach((at, strip) -> {
      if (DASH.text().equals(strip.marking())) {
        checked.add(new Position(at.x(), deck.stations().getFirst().y() + strip.raise(), at.z()));
      }
    });
    assertEquals(expected, checked);
  }

  @Test
  void anOuterSolidBridgesARepairedNotchWithoutPaintingTheInnerCell() {
    var left = mark(DASH, new Rational(0, 1), 1, 0);
    var right = mark(DASH, new Rational(1, 1), 1, 0);
    for (var cells : List.of(shallowTaper(4, false, left), shallowTaper(5, true, right))) {
      for (int x = 26; x <= 28; x++) {
        assertEquals(DASH, cells.get(new Position(x, 67, 22)));
      }
      assertEquals(BASE, cells.get(new Position(27, 67, 23)));
      assertEquals(BASE, cells.get(new Position(27, 66, 22)));
    }
  }

  @Test
  void aDriveCrossingStillClearsAnOwnedRepairedNotch() {
    var joint = new Position(24, 65, 24);
    var road = road(ROLES, RoadMembers.road(7, List.of(joint, new Position(36, 65, 28))));
    var band = strip(Map.of("name", BAND, "use", 0, "paint", BASE));
    var type =
        type(
            Map.of(
                "strips",
                List.of(band),
                "rank",
                2L,
                "step",
                STEP,
                "railing",
                RAIL,
                "lines",
                List.of(mark(DASH, new Rational(0, 1), 1, 0))));
    var peer =
        RoadMembers.element(
            "west", Map.of("width", 5L, "line", List.of(new Position(12, 65, 20), joint)));
    var crossing =
        RoadMembers.element(
            "crossing",
            Map.of(
                "width", 1L, "line", List.of(new Position(27, 65, 12), new Position(27, 65, 36))));
    var lane = type(RoadMembers.remainder("lane", 0));
    var deck =
        RoadDeck.lay(road, type)
            .meet(List.of(RoadDeck.lay(peer, lane), RoadDeck.lay(crossing, lane)), 4);
    var notch = new Position(27, 65, 22);
    var column =
        deck.ownedColumns().stream().filter(c -> c.at().equals(notch)).findFirst().orElseThrow();
    assertTrue(deck.crossed(column));
    var cells = RoadSurface.paint(road, type, deck);
    assertEquals(
        BASE, cells.stream().filter(c -> c.at().equals(notch)).findFirst().orElseThrow().role());
  }

  @Test
  void aRepairedNotchCannotThickenAnAlreadyConnectedStripe() {
    var cells = shallowTaper(5, false, mark(DASH, new Rational(0, 1), 1, 0));
    assertEquals(DASH, cells.get(new Position(26, 67, 23)));
    assertEquals(DASH, cells.get(new Position(27, 67, 23)));
    assertEquals(DASH, cells.get(new Position(28, 67, 22)));
    assertEquals(BASE, cells.get(new Position(27, 67, 22)));
  }

  @Test
  void onlyAnUncontestedSolidCanBridgeARepairedNotch() {
    var edge = new Rational(0, 1);
    var solid = mark(DASH, edge, 1, 0);
    var dash = mark(DOT, edge, 3, 3);
    var neighbor = mark(DOT, new Rational(1, 10), 1, 2);
    var notch = new Position(27, 67, 22);
    assertEquals(BASE, shallowTaper(4, false, dash).get(notch));
    assertEquals(BASE, shallowTaper(4, false, solid, neighbor).get(notch));
    assertEquals(DASH, shallowTaper(4, false, solid, dash).get(notch));
    assertEquals(DOT, shallowTaper(4, false, solid, mark(DOT, edge, 1, 0)).get(notch));
  }

  /// The wide leg rises by four or five blocks in plan. Reversing the written line changes the
  /// offset walk, so the five-block version supplies the matching right edge.
  private static Map<Position, Name> shallowTaper(int rise, boolean reverse, RecordValue... marks) {
    var start = new Position(12, 65, 24 - rise);
    var joint = new Position(24, 65, 24);
    var end = new Position(36, 65, 24 + rise);
    var peer = RoadMembers.element("west", Map.of("width", 5L, "line", List.of(start, joint)));
    var narrow = RoadDeck.lay(peer, painted());
    var line = reverse ? List.of(end, joint) : List.of(joint, end);
    var road = road(ROLES, RoadMembers.road(7, line));
    var type = painted(marks);
    var deck = RoadDeck.lay(road, type).meet(List.of(narrow), 4);
    var cells = new LinkedHashMap<Position, Name>();
    for (var cell : RoadSurface.paint(road, type, deck)) {
      cells.put(cell.at(), cell.role());
    }
    return cells;
  }

  @Test
  void aDashOverAMovingSolidLineChangesOnlyItsPaint() {
    var fraction = new Rational(3, 5);
    var start = new Position(16, 65, 40);
    var joint = new Position(40, 65, 40);
    var peer =
        RoadMembers.element(
            "peer", Map.of("width", 5L, "line", List.of(joint, new Position(64, 65, 40))));
    for (int on : List.of(1, 2)) {
      var type = painted(mark(DASH, fraction, 1, 0), mark(DOT, fraction, on, 4 - on));
      for (boolean reverse : List.of(false, true)) {
        var road =
            road(
                ROLES,
                RoadMembers.road(7, reverse ? List.of(joint, start) : List.of(start, joint)));
        var deck = RoadDeck.lay(road, type).meet(List.of(RoadDeck.lay(peer, type)), 4);
        var actual = new LinkedHashMap<Position, Name>();
        for (var cell : RoadSurface.paint(road, type, deck)) {
          if (cell.role().equals(DASH) || cell.role().equals(DOT)) {
            actual.put(cell.at(), cell.role());
          }
        }
        var expected = new LinkedHashMap<Position, Name>();
        for (int x = 16; x < 40; x++) {
          int phase = reverse ? 40 - x : x - 16;
          int z = x > 36 ? 40 : reverse ? 39 : 41;
          expected.put(new Position(x, 67, z), phase % 4 < on ? DOT : DASH);
        }
        assertEquals(expected, actual);
      }
    }
  }

  @Test
  void aRepeatedSolidWinsTheConnectorWithoutAddingAnotherCell() {
    var fraction = new Rational(3, 4);
    var first = mark(DASH, fraction, 1, 0);
    var type = painted(first, mark(DOT, fraction, 1, 0), first);
    var joint = new Position(27, 65, 27);
    var peer =
        RoadMembers.element(
            "peer", Map.of("width", 5L, "line", List.of(joint, new Position(39, 65, 39))));
    var road = road(ROLES, RoadMembers.road(7, List.of(new Position(12, 65, 12), joint)));
    var deck = RoadDeck.lay(road, type).meet(List.of(RoadDeck.lay(peer, type)), 4);
    var painted = new LinkedHashMap<Position, Name>();
    for (var cell : RoadSurface.paint(road, type, deck)) {
      if (cell.role().equals(DASH) || cell.role().equals(DOT)) {
        painted.put(cell.at(), cell.role());
      }
    }
    assertEquals(15, painted.size());
    assertEquals(DASH, painted.get(new Position(24, 67, 26)));
    assertTrue(painted.values().stream().allMatch(DASH::equals));
  }

  @Test
  void theCheckerRejectsAConnectorThatReversesAlongTheMinorAxis() {
    var mark = new CheckedStrips.Mark(BAND, new Rational(3, 5), 1, 0, DASH.text(), 0);
    var strip = new RoadLanes.Strip(0, 0, 0, "base", "step", null);
    var first = new Position(0, 0, 0);
    var last = new Position(3, 0, 1);
    var sites =
        Map.of(
            first,
            new CheckedConnect.Site(0, 0, BAND, List.of(mark)),
            new Position(1, 0, 1),
            new CheckedConnect.Site(1, 1, BAND, null),
            new Position(2, 0, 0),
            new CheckedConnect.Site(2, 0, BAND, null),
            last,
            new CheckedConnect.Site(3, 1, BAND, List.of(mark)));
    var kept = new LinkedHashMap<Position, RoadLanes.Strip>();
    sites.keySet().forEach(at -> kept.put(at, strip));
    kept.put(first, strip.marked(DASH.text()));
    kept.put(last, strip.marked(DASH.text()));
    var anchors =
        Map.of(
            first, new CheckedConnect.Anchor(0, List.of(mark)),
            last, new CheckedConnect.Anchor(3, List.of(mark)));
    CheckedConnect.fill(sites, anchors, Map.of(), kept);
    assertEquals(2, kept.values().stream().filter(s -> s.marking() != null).count());
  }

  @Test
  void paintReplacesOnlyTheTopOfARaisedStripAndTheStepSitsAboveIt() {
    var road = road(ROLES);
    var type = painted(mark(DASH, new Rational(1, 2), 2, 1), mark(DOT, new Rational(1, 2), 1, 3));
    var deck = RoadDeck.lay(road, type);

    var cells = RoadSurface.paint(road, type, deck);

    var centerPaint = List.of(DOT, DASH, BASE, DASH, DOT, BASE, DASH);
    for (int station = 0; station < centerPaint.size(); station++) {
      int x = station;
      int deckY = x < 3 ? 64 : 65;
      for (int z = -1; z <= 1; z++) {
        int offset = z;
        var column = cells.stream().filter(c -> c.at().x() == x && c.at().z() == offset).toList();
        Name top = z == 0 ? centerPaint.get(station) : BASE;
        var expected = x == 2 ? List.of(BASE, BASE, top, STEP) : List.of(BASE, BASE, top);

        assertEquals(expected, column.stream().map(Cell::role).toList(), "Column " + x + ", " + z);
        for (int layer = 0; layer < expected.size(); layer++) {
          assertEquals(new Position(x, deckY + layer, z), column.get(layer).at());
        }
      }
    }
    assertEquals(3, cells.stream().filter(c -> c.role().equals(STEP)).count());
    assertEquals(3 * 7 * 3 + 3, cells.size());
    assertEquals(cells.size(), cells.stream().map(Cell::at).distinct().count());
  }

  @Test
  void aLostColumnLosesAllItsLayersAndAWeakerWalkLeavesTheMarkingAlone() {
    var road = road(ROLES);
    var type = painted(mark(DASH, new Rational(1, 2), 1, 0));
    var bare = RoadDeck.lay(road, type);
    var drive =
        RoadMembers.element(
            "lane",
            Map.of("line", List.of(new Position(2, 64, -4), new Position(2, 64, 4)), "width", 1L));
    var peer = RoadDeck.lay(drive, type(RoadMembers.remainder("lanes", 0)));
    var joined = bare.meet(List.of(peer), 4);
    var cells = RoadSurface.paint(road, type, joined);
    assertEquals(3, bare.columns().size() - joined.ownedColumns().size());
    assertTrue(cells.stream().noneMatch(c -> c.at().x() == 2));

    var walk =
        RoadDeck.lay(
            drive, type(Map.of("strips", List.of(RoadMembers.remainder("path", 2)), "rank", -1L)));
    var retained = bare.meet(List.of(walk), 4);
    assertEquals(bare.columns(), retained.ownedColumns());
    assertEquals(RoadSurface.paint(road, type, bare), RoadSurface.paint(road, type, retained));
  }

  @Test
  void anOwnedCrossingUsesTheBasePaintAndKeepsTheMarkingPhase() {
    var road = road(ROLES);
    var band = strip(Map.of("name", BAND, "use", 0, "paint", BASE));
    var type =
        type(
            Map.of(
                "strips",
                List.of(band),
                "lines",
                List.of(mark(DASH, new Rational(1, 2), 2, 1)),
                "step",
                STEP,
                "railing",
                RAIL,
                "rank",
                2L));
    var bare = RoadDeck.lay(road, type);
    var lane =
        RoadMembers.element(
            "lane",
            Map.of("line", List.of(new Position(3, 65, -4), new Position(3, 65, 4)), "width", 1L));
    var peer = RoadDeck.lay(lane, type(RoadMembers.remainder("lanes", 0)));
    var joined = bare.meet(List.of(peer), 4);
    assertEquals(bare.columns(), joined.ownedColumns());

    var cells = RoadSurface.paint(road, type, joined);
    var center = cells.stream().filter(c -> c.at().z() == 0 && !c.role().equals(STEP)).toList();
    assertEquals(
        List.of(DASH, DASH, BASE, BASE, DASH, BASE, DASH),
        center.stream().map(Cell::role).toList());
  }

  @Test
  void halvesGoRightAndLargeFractionsAndPeriodsStayExact() {
    var road = road(ROLES);
    var type =
        painted(
            mark(DASH, new Rational(1, 4), 1, Long.MAX_VALUE),
            mark(DOT, new Rational(Long.MAX_VALUE - 1, Long.MAX_VALUE), Long.MAX_VALUE, 1));
    var cells = RoadSurface.paint(road, type, RoadDeck.lay(road, type));

    var dash = cells.stream().filter(c -> c.role().equals(DASH)).toList();
    assertEquals(List.of(new Position(0, 66, 0)), dash.stream().map(Cell::at).toList());
    var dots = cells.stream().filter(c -> c.role().equals(DOT)).toList();
    assertEquals(7, dots.size());
    assertTrue(dots.stream().allMatch(c -> c.at().z() == 1));
  }

  @Test
  void aMissingRoleStopsEvenForAHiddenMarkingOrAnUnusedRailing() {
    var type = painted(mark(DASH, new Rational(1, 2), 1, 0), mark(DOT, new Rational(1, 2), 1, 0));
    for (Name missing : ROLES) {
      var road = road(ROLES.stream().filter(role -> !role.equals(missing)).toList());
      var deck = RoadDeck.lay(road, type);

      var refusal = assertThrows(Refusal.class, () -> RoadSurface.paint(road, type, deck));

      assertEquals(
          new StopSubject(road.name(), new Name("kit")), refusal.stop().subject().orElseThrow());
      assertTrue(refusal.getMessage().contains(missing.text()));
      assertTrue(refusal.getMessage().contains("sample"));
    }
  }

  @Test
  void junctionUsesItsKitForTheWinningStripsAndStepsButOmitsLongitudinalPaint() {
    var band = strip(Map.of("name", BAND, "use", 0, "paint", BASE));
    var upper =
        strip(Map.of("name", new Name("upper"), "use", 0, "paint", DOT, "up", 1L, "width", 1L));
    var type =
        type(
            Map.of(
                "strips",
                List.of(band, upper),
                "lines",
                List.of(mark(DASH, new Rational(0, 1), 1, 0)),
                "step",
                STEP,
                "railing",
                RAIL));
    var deck =
        RoadDeck.lay(
            RoadMembers.element(
                "lane",
                Map.of(
                    "line",
                    List.of(new Position(-10, 64, 0), new Position(10, 64, 0)),
                    "width",
                    3L)),
            type);
    var outline =
        JunctionOutline.lay(
            new Name("street"),
            new Position(0, 64, 0),
            List.of(deck.name()),
            0,
            List.of(deck),
            new Box(new Position(-20, 0, -20), new Position(20, 100, 20)),
            4);
    var placement = JunctionSurface.paint(road(ROLES), outline, List.of(type));
    assertEquals(BASE.text(), placement.parts().get(new Position(0, 64, -1)).tag());
    assertEquals(STEP.text(), placement.parts().get(new Position(0, 65, 0)).tag());
    assertEquals(DOT.text(), placement.parts().get(new Position(0, 65, 1)).tag());
    assertTrue(
        placement.parts().values().stream().noneMatch(part -> part.tag().equals(DASH.text())));
    var missing = road(List.of(BASE, DOT, STEP, RAIL));
    var refusal =
        assertThrows(Refusal.class, () -> JunctionSurface.paint(missing, outline, List.of(type)));
    assertEquals(
        new StopSubject(missing.name(), new Name("kit")), refusal.stop().subject().orElseThrow());
    assertTrue(refusal.getMessage().contains(DASH.text()));
  }

  @Test
  void anInvalidPatternNamesItsRecordAndField() {
    var road = road(ROLES);
    checkBadMark(road, mark(DASH, new Rational(-1, 2), 1, 0), "at");
    checkBadMark(road, mark(DASH, new Rational(3, 2), 1, 0), "at");
    checkBadMark(road, mark(DASH, new Rational(0, 1), 0, 0), "on");
    checkBadMark(road, mark(DASH, new Rational(1, 1), 1, -1), "off");
  }

  private static void checkBadMark(Element road, RecordValue mark, String field) {
    var type = painted(mark);
    var deck = RoadDeck.lay(road, type);
    var refusal = assertThrows(Refusal.class, () -> RoadSurface.paint(road, type, deck));
    assertEquals(
        new StopSubject(type.name(), new Name("lines"), 0, new Name(field)),
        refusal.stop().subject().orElseThrow());
  }

  private static Element painted(RecordValue... marks) {
    var band = strip(Map.of("name", BAND, "use", 2, "paint", BASE, "up", 2L));
    return type(
        Map.of("strips", List.of(band), "lines", List.of(marks), "step", STEP, "railing", RAIL));
  }

  private static RecordValue mark(Name paint, Rational at, long on, long off) {
    return strip(Map.of("on_strip", BAND, "paint", paint, "at", at, "on", on, "off", off));
  }

  /// A six-station run rises once. The kit supplies only the requested names.
  private static Element road(Collection<Name> roles) {
    var line = List.of(new Position(0, 64, 0), new Position(6, 65, 0));
    return road(roles, RoadMembers.road(3, line));
  }

  private static Element road(Collection<Name> roles, Element members) {
    return road(roles, members, Set.of());
  }

  static Element road(Collection<Name> roles, Element members, Set<Name> partials) {
    return road(roles, members, partials, new Rational(1, 2));
  }

  private static Element road(
      Collection<Name> roles, Element members, Set<Name> partials, Rational height) {
    var kit =
        (Kit)
            Proxy.newProxyInstance(
                Kit.class.getClassLoader(),
                new Class<?>[] {Kit.class},
                (_, method, args) ->
                    switch (method.getName()) {
                      case "name" -> new Name("sample");
                      case "hasRole" -> roles.contains(args[0]);
                      case "surfaces" -> List.copyOf(partials);
                      case "wholeSurface" ->
                          new Surface(new BlockState("minecraft:bricks", Map.of()), List.of());
                      case "surface" ->
                          new Surface(
                              new BlockState("minecraft:bricks", Map.of()),
                              List.of(
                                  new Surface.Variant(
                                      height,
                                      new BlockState(
                                          "minecraft:brick_slab", Map.of("type", "bottom")))));
                      case "role" -> new BlockState("minecraft:bricks", Map.of());
                      default -> throw new AssertionError(method);
                    });
    return (Element)
        Proxy.newProxyInstance(
            Element.class.getClassLoader(),
            new Class<?>[] {Element.class},
            (_, method, args) -> {
              if (method.getName().equals("kitOrDefault")) {
                assertEquals(RoadSurface.KIT, args[0]);
                return kit;
              }
              return method.invoke(members, args);
            });
  }
}
