package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.InterchangeFixture.AT;
import static roadways.authoring.InterchangeFixture.BACKWARD;
import static roadways.authoring.InterchangeFixture.CLEARANCE;
import static roadways.authoring.InterchangeFixture.DIRECT;
import static roadways.authoring.InterchangeFixture.FIRST;
import static roadways.authoring.InterchangeFixture.FORWARD;
import static roadways.authoring.InterchangeFixture.LOOP;
import static roadways.authoring.InterchangeFixture.MIN_RADIUS;
import static roadways.authoring.InterchangeFixture.OVER;
import static roadways.authoring.InterchangeFixture.SECOND;
import static roadways.authoring.InterchangeFixture.SITE;
import static roadways.authoring.InterchangeFixture.WIDTH;
import static roadways.authoring.InterchangeFixture.clover;
import static roadways.authoring.InterchangeFixture.crossing;
import static roadways.authoring.InterchangeFixture.direct;
import static roadways.authoring.InterchangeFixture.move;
import static roadways.authoring.InterchangeFixture.pattern;
import static roadways.authoring.InterchangeFixture.ramp;
import static roadways.authoring.InterchangeFixture.road;
import static roadways.authoring.InterchangeFixture.solve;
import static roadways.authoring.InterchangeFixture.trumpet;
import static roadways.authoring.InterchangeFixture.type;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.InterchangeGeometry.Turn;
import roadways.authoring.RoadDeck.Column;

/// Re-lay the written ramps as ordinary roads. Use the independent road footprint and walk, with
/// the actual steps and strips, to check the planner's answer.
final class InterchangeGeometryTest {
  @Test
  void declaredPatternsFitTheLibraryRoads() throws IOException {
    for (String name :
        List.of("std_diamond", "std_half_diamond", "std_partial_clover", "town_access")) {
      checkLibrary(name, true, false, 64);
    }
    for (String name : List.of("std_clover", "std_stack", "std_turbine")) {
      checkLibrary(name, false, false, 72);
    }
    checkLibrary("std_trumpet", false, true, 72);
  }

  private static void checkLibrary(String name, boolean avenue, boolean stem, int height)
      throws IOException {
    var roads = InterchangeFixture.libraryRoads(avenue, stem, height);
    var type = InterchangeFixture.declared(name);
    var turns = solve(roads, type, true);
    var decks = verify(name + "-90", roads, type, true, turns);
    InterchangeDrive.check(decks, type);
    for (var move : resolved(roads, type, true)) {
      if (move.junction()) {
        checkSignalArm(decks, move);
      }
    }
    var copy = new ArrayList<RecordValue>();
    for (int i = 0; i < turns.size(); i++) {
      copy.add(type.record(new Name("moves"), i));
    }
    var renamed = RoadMembers.element("custom", Map.of("moves", copy));
    assertEquals(turns, solve(roads, renamed, true));
  }

  /// The second road has two arms. The ramp must leave a third, with space for the signal and stop
  /// line five stations behind the core and a clear station beyond them.
  private static void checkSignalArm(List<RoadDeck> decks, TurnMove move) {
    var ramp = decks.get(2 + move.index());
    var avenue = decks.get(1);
    var mouth = move.from() == SECOND ? ramp.corners().getFirst() : ramp.corners().getLast();
    var line = new Name("line");
    var crossing = new JunctionStyle.Mark(new Name("crosswalk"), 1, 3, false, 1, 1, line, 0);
    var stop = new JunctionStyle.Mark(new Name("stop"), 5, 1, true, 1, 0, line, 0);
    var signal = new JunctionStyle.Fitting(new Name("signal"), 5, 0);
    var style = new JunctionStyle(List.of(crossing, stop), List.of(signal), 0);
    var outline =
        JunctionOutline.lay(
            new Name("meeting"),
            mouth,
            List.of(avenue.name(), ramp.name()),
            4,
            decks,
            SITE,
            CLEARANCE,
            style,
            () -> false);
    assertEquals(3, outline.arms().size(), ramp.name().text());
    var arm = outline.arms().stream().filter(a -> a.road() == ramp).findFirst().orElseThrow();
    assertEquals(5, arm.extent());
    var exit = arm.exit();
    assertTrue(Math.abs(exit.x() - mouth.x()) > outline.radius());
    assertEquals(mouth.z(), exit.z());
    System.out.println(
        "ARM "
            + move.name().text()
            + " "
            + outline.radius()
            + " "
            + arm.extent()
            + " "
            + Math.abs(exit.x() - mouth.x()));
  }

  @Test
  void aLoopCannotRequestASeparateJunctionArm() {
    var moves =
        pattern(List.of(InterchangeFixture.move("loop", FIRST, FORWARD, BACKWARD, LOOP, 0, true)));
    var stop =
        assertThrows(
            InterchangeGeometry.Stop.class, () -> solve(crossing(false, false), moves, true));
    assertTrue(stop.getMessage().contains("meeting = junction"));
  }

  @Test
  void diamondAtRightAngles() {
    check("diamond-90", crossing(false, false), pattern(direct()), true);
  }

  @Test
  void diamondOnASlant() {
    check("diamond-60", crossing(true, false), pattern(direct()), true);
  }

  @Test
  void trumpetAtRightAngles() {
    check("trumpet-90", crossing(false, true), trumpet(), true);
  }

  @Test
  void trumpetOnASlant() {
    check("trumpet-60", crossing(true, true), trumpet(), true);
  }

  @Test
  void aFullWidthStemCanUseAShiftedFlyover() {
    var roads =
        List.of(
            crossing(true, true).getFirst(),
            road("stem", 13, List.of(new Position(-600, 64, -1039), AT)));
    check("wide_stem", roads, trumpet(), true);
  }

  @Test
  void aRotatedDiamondCanShiftAnIsolatedContact() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-866, 72, -500), new Position(866, 72, 500))),
            road("avenue", 9, List.of(new Position(0, 64, -1000), new Position(0, 64, 1000))));
    check("rotated_diamond", roads, pattern(direct()), true);
  }

  @Test
  void aRotatedCloverMeasuresOnlyTheCentralSweep() {
    var roads =
        List.of(
            road(
                "highway", 13, List.of(new Position(-1159, 72, -311), new Position(1159, 72, 311))),
            road("avenue", 9, List.of(new Position(-311, 64, -1159), new Position(311, 64, 1159))));
    check("rotated_clover", roads, clover(), true);
  }

  @Test
  void cloverAtRightAngles() {
    check("clover-90", crossing(false, false), clover(), true);
  }

  @Test
  void cloverOnASlant() {
    check("clover-60", crossing(true, false), clover(), true);
  }

  @Test
  void junctionDepartureAndArrivalUseTheArmBesideTheThroughLane() {
    var roads = crossing(false, false);
    var exit = pattern(List.of(move("exit", SECOND, FORWARD, FORWARD, DIRECT, 0)));
    var entry = pattern(List.of(move("entry", FIRST, FORWARD, BACKWARD, DIRECT, 0)));
    for (boolean right : List.of(true, false)) {
      var start = check("junction_start", roads, exit, right).getFirst().corners().getFirst();
      var end = check("junction_end", roads, entry, right).getFirst().corners().getLast();
      assertTrue(right ? start.z() > 0 : start.z() < 0);
      assertTrue(right ? end.z() > 0 : end.z() < 0);
    }
  }

  @Test
  void ordinaryJunctionsOnASlant() {
    var roads = crossing(true, false);
    var exits = pattern(List.of(move("exit", SECOND, FORWARD, FORWARD, DIRECT, 0)));
    var entries = pattern(List.of(move("entry", FIRST, FORWARD, BACKWARD, DIRECT, 0)));
    check("slanted_exit", roads, exits, true);
    check("slanted_entry", roads, entries, true);
  }

  @Test
  void leftHandDiamondAtRightAngles() {
    check("left_diamond", crossing(false, false), pattern(direct()), false);
  }

  @Test
  void leftHandDiamondOnASlant() {
    check("left_slant", crossing(true, false), pattern(direct()), false);
  }

  @Test
  void compactDiamondFitsWideShortArms() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-200, 72, 0), new Position(200, 72, 0))),
            road("avenue", 13, List.of(new Position(0, 64, -200), new Position(0, 64, 200))));
    check("short_diamond", roads, pattern(direct()), true);
  }

  @Test
  void aLoneFlyoverUsesTheSameRoomInEitherRoadOrder() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-400, 72, 0), new Position(400, 72, 0))),
            road("avenue", 13, List.of(new Position(0, 64, -400), new Position(0, 64, 400))));
    var forward = pattern(List.of(move("fly", SECOND, FORWARD, FORWARD, OVER, 1)));
    var reverse = pattern(List.of(move("fly", FIRST, FORWARD, FORWARD, OVER, 1)));
    var original = check("fly", roads, forward, true);
    assertEquals(original, check("swapped_fly", roads.reversed(), reverse, true));
  }

  @Test
  void aTightSlantNeedsALongerChord() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-800, 72, 0), new Position(800, 72, 0))),
            road("avenue", 9, List.of(new Position(-693, 64, -400), new Position(693, 64, 400))));
    var turn = check("slanted_chord", roads, pattern(List.of(direct().get(1))), true).getFirst();
    assertTrue(turn.corners().getLast().x() > 164);
  }

  @Test
  void aMildClimbCanMoveTheMouthToAMatchingStretch() {
    var roads =
        List.of(
            road("highway", 13, List.of(new Position(-300, 69, 0), new Position(300, 75, 0))),
            road("avenue", 9, List.of(new Position(0, 64, -400), new Position(0, 64, 400))));
    var turn = check("mild_climb", roads, pattern(List.of(direct().getFirst())), true).getFirst();
    assertTrue(turn.corners().getFirst().x() < -164);
  }

  @Test
  void aLoneTurnCanUseEitherRoadAsItsSourceOnShortApproaches() {
    var roads =
        List.of(
            road("first", 13, List.of(new Position(-200, 72, 0), new Position(200, 72, 0))),
            road("second", 9, List.of(new Position(0, 64, -200), new Position(0, 64, 200))));
    check("lone", roads, pattern(List.of(direct().get(1))), true);
    check(
        "swapped",
        roads.reversed(),
        pattern(List.of(move("lone", FIRST, BACKWARD, FORWARD, DIRECT, 0))),
        true);
  }

  @Test
  void followsTheTrafficSideWithTheSameTurnNames() {
    var roads = crossing(false, false);
    var moves = pattern(List.of(direct().getFirst()));
    var right = check("right", roads, moves, true).getFirst();
    var left = check("left", roads, moves, false).getFirst();
    assertTrue(right.corners().getFirst().z() > 0);
    assertTrue(left.corners().getFirst().z() < 0);
  }

  @Test
  void crossesOnARoundedParent() {
    var bend =
        road(
            "curving",
            13,
            List.of(
                new Position(-800, 72, -400), new Position(0, 72, 0), new Position(800, 72, -400)),
            460L);
    var cross = crossing(false, false).getLast();
    var at = bend.stations().stream().filter(p -> p.x() == 0).findFirst().orElseThrow();
    var roads = List.of(bend, cross);
    var moves = pattern(direct());
    var turns =
        InterchangeGeometry.plan(
            roads, new Position(0, 64, at.z()), moves, ramp(), WIDTH, true, CLEARANCE, SITE);
    verify("bend", roads, moves, true, turns);
    assertTrue(turns.getFirst().corners().getFirst().z() < at.z());
  }

  @Test
  void followsTheWrittenDirectionsOfThePairedCarriageways() {
    var roads =
        List.of(
            road("east", 9, List.of(new Position(-900, 72, 10), new Position(900, 72, 10))),
            road("south", 9, List.of(new Position(-10, 64, -900), new Position(-10, 64, 900))),
            road("west", 9, List.of(new Position(900, 72, -10), new Position(-900, 72, -10))),
            road("north", 9, List.of(new Position(10, 64, 900), new Position(10, 64, -900))));
    var moves = pattern(List.of(direct().getFirst(), direct().get(2)));
    check("four", roads, moves, true);
    check("divided_clover", roads, clover(), true);
    check(
        "three",
        List.of(roads.getFirst(), crossing(false, false).getLast(), roads.get(2)),
        moves,
        true);
  }

  @Test
  void namesAndOrderDoNotSelectTheGeometry() {
    var roads = crossing(false, false);
    var changed = new ArrayList<>(direct());
    changed.set(0, move("renamed", FIRST, FORWARD, FORWARD, DIRECT, 0));
    var original = solve(roads, pattern(direct()), true).getFirst();
    var renamed = solve(roads, pattern(changed.reversed()), true).getLast();
    assertEquals(original.corners(), renamed.corners());
    assertEquals(original.radii(), renamed.radii());
  }

  @Test
  void cannotUseASecondCircuitForMoreClimb() {
    var moves = pattern(List.of(move("spiral", FIRST, FORWARD, BACKWARD, LOOP, 0)));
    var roads = crossing(false, false);
    var stop =
        assertThrows(
            InterchangeGeometry.Stop.class,
            () ->
                InterchangeGeometry.plan(
                    roads,
                    AT,
                    moves,
                    type(16, new Rational(1, 10000)),
                    WIDTH,
                    true,
                    CLEARANCE,
                    SITE));
    assertTrue(stop.getMessage().contains("spiral"));
    assertTrue(stop.getMessage().contains("max_grade"));
    assertTrue(stop.getMessage().contains("stations"));
  }

  @Test
  void twoFlyoversPassAtDistinctLevels() {
    var pattern =
        pattern(
            List.of(
                move("higher", SECOND, FORWARD, FORWARD, OVER, Long.MAX_VALUE),
                move("lower", FIRST, FORWARD, BACKWARD, OVER, Long.MIN_VALUE)));
    var turns = check("two_levels", crossing(false, false), pattern, true);
    assertTrue(turns.getFirst().corners().get(3).y() > turns.getLast().corners().get(3).y());
  }

  @Test
  void flyoversAtTheSameLevelSweepPastOneAnother() {
    var pattern =
        pattern(
            List.of(
                move("east", SECOND, FORWARD, FORWARD, OVER, 1),
                move("north", FIRST, FORWARD, BACKWARD, OVER, 1),
                move("west", SECOND, BACKWARD, BACKWARD, OVER, 1),
                move("south", FIRST, BACKWARD, FORWARD, OVER, 1)));
    check("sweep", crossing(false, false), pattern, true);
    var all = new ArrayList<>(direct());
    for (int i = 0; i < pattern.count(new Name("moves")); i++) {
      all.add(pattern.record(new Name("moves"), i));
    }
    check("sweep_with_outer_arms", crossing(false, false), pattern(all), true);
  }

  @Test
  void fourDirectTurnsAndFourFlyoversUseTheAvailableLevels() {
    var moves = new ArrayList<>(direct());
    moves.add(move("east_to_north", FIRST, FORWARD, BACKWARD, OVER, 1));
    moves.add(move("west_to_south", FIRST, BACKWARD, FORWARD, OVER, 1));
    moves.add(move("south_to_east", SECOND, FORWARD, FORWARD, OVER, 2));
    moves.add(move("north_to_west", SECOND, BACKWARD, BACKWARD, OVER, 2));
    check("two_layers", crossing(false, false), pattern(moves), true);
  }

  @Test
  void mirroredLoopUsesTheOtherSideOfTheRoad() {
    var pattern = pattern(List.of(move("north", FIRST, FORWARD, FORWARD, LOOP, 0)));
    check("mirrored", crossing(false, false), pattern, false);
  }

  @Test
  void aGentlerGradeCanNeedALongerSingleLoop() {
    var roads = crossing(false, false);
    var moves = pattern(List.of(move("long", FIRST, FORWARD, BACKWARD, LOOP, 0)));
    var shortTurn = solve(roads, moves, true).getFirst();
    var longer =
        InterchangeGeometry.plan(
                roads, AT, moves, type(16, new Rational(1, 100)), WIDTH, true, CLEARANCE, SITE)
            .getFirst();
    assertTrue(longer.corners().getFirst().x() > shortTurn.corners().getFirst().x());
    assertTrue(longer.steepest().numerator() * 100 <= longer.steepest().denominator());
  }

  private static List<Turn> check(
      String label, List<RoadDeck> roads, Element moves, boolean right) {
    var turns = solve(roads, moves, right);
    verify(label, roads, moves, right, turns);
    return turns;
  }

  static List<TurnMove> resolved(List<RoadDeck> roads, Element pattern, boolean right) {
    var rows = TurnMove.read(pattern, AT);
    if (rows.stream().noneMatch(TurnMove::near)) {
      return rows;
    }
    var crossing = new InterchangeRoads(roads, rows.getFirst(), right ? 1 : -1, CLEARANCE);
    return crossing.resolve(rows, new SavedTurns(null));
  }

  static List<RoadDeck> verify(
      String label, List<RoadDeck> roads, Element moves, boolean right, List<Turn> turns) {
    assertEquals(moves.count(new Name("moves")), turns.size());
    var decks = new ArrayList<>(roads);
    var levels = new ArrayList<Long>();
    var directions = resolved(roads, moves, right);
    for (int i = 0; i < turns.size(); i++) {
      var move = moves.record(new Name("moves"), i);
      var turn = turns.get(i);
      assertEquals(move.name(new Name("name")), turn.name());
      var deck =
          RoadDeck.lay(
              RoadMembers.element(
                  turn.name().text(),
                  Map.of("width", (long) WIDTH, "line", turn.corners(), "radius", turn.radii())),
              ramp());
      deck.requireWithin(SITE);
      checkLimits(deck, turn, move);
      checkMouth(roads, deck, directions.get(i), right, true);
      checkMouth(roads, deck, directions.get(i), right, false);
      decks.add(deck);
      levels.add(move.integer(new Name("level")));
    }
    var clearance = checkEveryPair(decks, roads.size(), moves, levels);
    if (label.startsWith("trumpet")) {
      var loop = columns(decks.get(roads.size()));
      var flyover = columns(decks.getLast());
      assertTrue(
          loop.keySet().stream().anyMatch(flyover::containsKey), "the flyover crosses the loop");
    }
    var settled = decks.stream().map(deck -> deck.meet(decks, CLEARANCE)).toList();

    if (label.endsWith("-90") || label.endsWith("-60")) {
      InterchangeDrawing.write(label, decks, roads.size(), clearance);
    }
    return settled;
  }

  private static void checkLimits(RoadDeck deck, Turn turn, RecordValue move) {
    var visited = new HashSet<Position>();
    for (Position station : deck.stations()) {
      assertTrue(visited.add(plan(station)), "a second pass over " + station);
    }
    long tightest = Long.MAX_VALUE;
    var steepest = new Rational(0, 1);
    double rotation = 0;
    double sweep = 0;
    boolean loop = move.choice(new Name("form")) == LOOP;
    var corners = deck.corners();
    for (int i = 1; i < corners.size(); i++) {
      var a = corners.get(i - 1);
      var b = corners.get(i);
      long rise = Math.abs(a.y() - b.y());
      int run = deck.cornerStations().get(i) - deck.cornerStations().get(i - 1);
      assertTrue(25 * rise <= 2 * run, turn.name() + " at corner " + i);
      if (rise * steepest.denominator() > run * steepest.numerator()) {
        long gcd =
            java.math.BigInteger.valueOf(rise)
                .gcd(java.math.BigInteger.valueOf(run))
                .longValueExact();
        steepest = new Rational(rise / gcd, run / gcd);
      }
      if (i == corners.size() - 1) {
        continue;
      }
      var c = corners.get(i + 1);
      long cross = (b.x() - a.x()) * (c.z() - b.z()) - (b.z() - a.z()) * (c.x() - b.x());
      long dot = (b.x() - a.x()) * (c.x() - b.x()) + (b.z() - a.z()) * (c.z() - b.z());
      double angle = Math.atan2(cross, dot);
      rotation += angle;
      // The loop's central tangents have a larger radius than the lead bends. A stem
      // may have an extra bend on its approach to the terminal road.
      if (loop && deck.radii().get(i) > MIN_RADIUS) {
        assertTrue(sweep == 0 || Math.signum(sweep) == Math.signum(angle));
        sweep += angle;
      }
      if (cross != 0) {
        assertTrue(deck.radii().get(i) >= MIN_RADIUS);
        tightest = Math.min(tightest, deck.radii().get(i));
      }
    }
    assertTrue(Math.abs(rotation) < 2 * Math.PI);
    if (loop) {
      assertTrue(Math.abs(sweep) > Math.PI, "a loop must take the long way around");
      assertTrue(Math.abs(sweep) < 2 * Math.PI, "a loop must stop before a second circuit");
    }
    assertEquals(steepest, turn.steepest());
    assertEquals(tightest, turn.tightest());
  }

  /// A divided road's reverse carriageway is already written in travel order.
  private static void checkMouth(
      List<RoadDeck> roads, RoadDeck ramp, TurnMove move, boolean right, boolean start) {
    int slot = start ? move.from() : 1 - move.from();
    boolean backward = (start ? move.depart() : move.arrive()) == BACKWARD;
    boolean divided = slot + 2 < roads.size();
    var parent = roads.get(backward && divided ? slot + 2 : slot);
    var mouth = start ? ramp.corners().getFirst() : ramp.corners().getLast();
    var column = columns(parent).get(plan(mouth));
    assertEquals(mouth, column.at());
    assertEquals(RoadDeck.Use.DRIVE, column.strip().use());
    if (parent.width() > 1) {
      int side = (backward && !divided ? -1 : 1) * (right ? 1 : -1);
      assertTrue(column.offset() * side > 0, parent.name() + " at " + mouth);
    }
    checkOverlap(parent, ramp, start);
  }

  private static int parentIndex(int count, RecordValue move, boolean start) {
    int slot = move.choice(new Name(start ? "from" : "to"));
    boolean backward = move.choice(new Name(start ? "depart" : "arrive")) == BACKWARD;
    return backward && slot + 2 < count ? slot + 2 : slot;
  }

  /// Only the joining run can touch the parent without clearance, including its outermost cells.
  private static void checkOverlap(RoadDeck parent, RoadDeck ramp, boolean start) {
    var shared = columns(parent);
    var contacts = new HashSet<Position>();
    int last = start ? 0 : ramp.stations().size() - 1;
    for (var cell : ramp.columns()) {
      var peer = shared.get(plan(cell.at()));
      if (peer != null && cell.at().y() == peer.at().y()) {
        contacts.add(plan(cell.at()));
        last = start ? Math.max(last, cell.station()) : Math.min(last, cell.station());
      }
    }
    var mouth = start ? ramp.corners().getFirst() : ramp.corners().getLast();
    checkConnected(contacts, plan(mouth), parent, ramp);
    for (var cell : ramp.columns()) {
      if (start ? cell.station() <= last : cell.station() >= last) {
        var peer = shared.get(plan(cell.at()));
        if (peer != null) {
          assertEquals(peer.at().y(), cell.at().y(), parent.name() + " at " + cell.at());
        }
      }
    }
  }

  /// Walk the shared columns from the mouth. The nearest station can skip numbers on a bend, so
  /// connectivity belongs to the actual footprint.
  private static void checkConnected(
      HashSet<Position> contacts, Position mouth, RoadDeck parent, RoadDeck ramp) {
    assertTrue(contacts.remove(mouth));
    var pending = new java.util.ArrayDeque<Position>();
    pending.add(mouth);
    while (!pending.isEmpty()) {
      var p = pending.remove();
      // Two slanted rims can share only a diagonal pair at the edge of a mouth.
      for (int dx = -1; dx <= 1; dx++) {
        for (int dz = -1; dz <= 1; dz++) {
          var neighbor = new Position(p.x() + dx, 0, p.z() + dz);
          if (contacts.remove(neighbor)) {
            pending.add(neighbor);
          }
        }
      }
    }
    assertTrue(
        contacts.isEmpty(),
        "separate junction on " + parent.name() + " for " + ramp.name() + " at " + contacts);
  }

  private static long checkEveryPair(
      List<RoadDeck> decks, int parents, Element moves, List<Long> levels) {
    long minimum = Long.MAX_VALUE;
    var footprints = decks.stream().map(InterchangeGeometryTest::columns).toList();
    for (int i = 0; i < decks.size(); i++) {
      for (int j = i + 1; j < decks.size(); j++) {
        boolean ramps = i >= parents;
        for (var a : decks.get(i).columns()) {
          var b = footprints.get(j).get(plan(a.at()));
          if (b == null) {
            continue;
          }
          var label = decks.get(i).name() + " and " + decks.get(j).name() + " at " + a.at();
          if (a.at().y() == b.at().y()) {
            assertTrue(!ramps, label);
            if (j >= parents) {
              var move = moves.record(new Name("moves"), j - parents);
              assertTrue(
                  i == parentIndex(parents, move, true) || i == parentIndex(parents, move, false),
                  label);
            }
            continue;
          }
          var low = a.at().y() < b.at().y() ? a : b;
          var high = a == low ? b : a;
          assertTrue(high.at().y() - low.at().y() >= 2, label);
          long gap = high.at().y() - low.top() - 1;
          assertTrue(gap >= CLEARANCE, label);
          minimum = Math.min(minimum, gap);
          if (ramps) {
            long first = levels.get(i - parents);
            long second = levels.get(j - parents);
            assertTrue(a == low ? first < second : second < first, label);
          }
        }
      }
    }
    return minimum;
  }

  private static Map<Position, Column> columns(RoadDeck deck) {
    return deck.columns().stream().collect(Collectors.toMap(c -> plan(c.at()), c -> c));
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }
}
