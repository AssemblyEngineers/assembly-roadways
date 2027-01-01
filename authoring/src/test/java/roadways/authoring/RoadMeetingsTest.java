package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// Independent member-only solves. No peer has a solution, a kit or a known solve order.
final class RoadMeetingsTest {
  private static final Position CENTER = new Position(0, 64, 0);
  private static final List<Position> LINE =
      List.of(new Position(-12, 64, 0), new Position(12, 64, 0));

  @Test
  void indexesActiveOutlinesByNameAndHorizontalColumnWithoutARoadTarget() {
    var west = straight("west", 64, 0, 0);
    var site = new Box(new Position(-30, 0, -30), new Position(30, 100, 30));
    var name = new Name("meeting");
    var outline =
        JunctionOutline.lay(name, CENTER, List.of(west.name()), 0, List.of(west), site, 4);
    var active = new LinkedHashMap<Name, JunctionOutline>();
    active.put(name, outline);
    var meetings = new RoadMeetings(null, List.of(west), active);
    active.clear();

    assertEquals(List.of(name), List.copyOf(meetings.activeJunctions()));
    assertEquals(
        outline.columns().stream().map(c -> GroundWire.column(c.at())).toList(),
        List.copyOf(meetings.junctionColumns(name)));
    assertTrue(meetings.junctionColumns(west.name()).isEmpty());
    assertTrue(new RoadMeetings(west, List.of()).activeJunctions().isEmpty());
    assertThrows(UnsupportedOperationException.class, () -> meetings.activeJunctions().clear());
    assertThrows(UnsupportedOperationException.class, () -> meetings.junctionColumns(name).clear());
  }

  @Test
  void theSameOutlineReplacesBothRoadsAndReservesItsOwnLayers() {
    var type = type(remainder("way", 0));
    var west = element("west", Map.of("line", LINE, "width", 3L, "type", type.name()));
    var north =
        element(
            "north",
            Map.of(
                "line", List.of(new Position(0, 64, -12), new Position(0, 64, 12)),
                "width", 3L,
                "type", type.name()));
    var corners = element("rounded", Map.of("corner", 3L));
    var junction =
        element(
            "meeting",
            Map.of(
                "at",
                List.of(0L, 64L, 0L),
                "roads",
                List.of(west.name(), north.name()),
                "type",
                corners.name()));
    var left =
        RoadMeetings.read(
            problem(west, List.of(north), List.of(junction), corners, type),
            RoadDeck.lay(west, type),
            List.of(type),
            4);
    var right =
        RoadMeetings.read(
            problem(north, List.of(west), List.of(junction), corners, type),
            RoadDeck.lay(north, type),
            List.of(type),
            4);
    var center =
        RoadMeetings.readJunction(
            problem(junction, List.of(west, north), List.of(), corners, type), List.of(type), 4);

    assertEquals(left.junctionColumns(junction.name()), right.junctionColumns(junction.name()));
    assertEquals(left.junctionColumns(junction.name()), center.junctionColumns(junction.name()));
    var outline = center.junctions().get(junction.name());
    var corner =
        outline.columns().stream()
            .filter(c -> c.original().isEmpty())
            .findFirst()
            .orElseThrow()
            .at();
    var above = new Position(corner.x(), 65, corner.z());
    var positions = java.util.Set.of(CENTER, corner, above);
    for (var meetings : List.of(left, right, center)) {
      var clearances = new HashMap<Position, RoadMeetings.Clearance>();
      assertEquals(
          Map.of(CENTER, junction.name(), corner, junction.name()),
          meetings.coverage(positions, 4, clearances));
      assertEquals(junction.name(), clearances.get(above).road());
      assertEquals(
          List.of(above),
          meetings.vegetationRooms(List.of(above), 4).get(junction.name()).triggers());
    }
    for (var deck : List.of(left.deck(), right.deck())) {
      for (var column : deck.columns()) {
        assertEquals(
            outline.owns(column.at()) ? junction.name() : deck.name(), deck.winner(column));
      }
    }
  }

  @Test
  void aMarkRoundedToFlatKeepsItsWrittenReserveUntilWithdrawal() {
    var type = type(remainder("way", 0));
    var west = element("west", Map.of("line", LINE, "width", 3L, "type", type.name()));
    var north =
        element(
            "north",
            Map.of(
                "line",
                List.of(new Position(0, 64, -12), new Position(0, 64, 12)),
                "width",
                3L,
                "type",
                type.name()));
    var paint = new Name("white");
    var mark =
        strip(
            Map.of(
                "name",
                new Name("crossing"),
                "paint",
                paint,
                "back",
                1L,
                "deep",
                2L,
                "up",
                new Rational(1, 4)));
    var style = element("crossing", Map.of("marks", List.of(mark)));
    var fields = new HashMap<String, Object>();
    fields.put("at", List.of(0L, 64L, 0L));
    fields.put("roads", List.of(west.name(), north.name()));
    fields.put("type", style.name());
    var junction = RoadSurfaceTest.road(Set.of(paint), element("meeting", fields), Set.of());

    var left =
        RoadMeetings.read(
            problem(west, List.of(north), List.of(junction), style, type),
            RoadDeck.lay(west, type),
            List.of(type),
            4);
    var right =
        RoadMeetings.read(
            problem(north, List.of(west), List.of(junction), style, type),
            RoadDeck.lay(north, type),
            List.of(type),
            4);
    var center =
        RoadMeetings.readJunction(
            problem(junction, List.of(west, north), List.of(), style, type), List.of(type), 4);
    var outline = center.junctions().get(junction.name());
    assertEquals(new Rational(0, 1), outline.style().marks().getFirst().actual());
    assertEquals(
        new Rational(1, 4),
        left.junctions().get(junction.name()).style().marks().getFirst().actual());
    new JunctionMarkCheck(outline, new JunctionLimit(junction.name(), CENTER, () -> false)).check();

    fields.put("remove", 1);
    var withdrawn =
        RoadMeetings.readJunction(
            problem(element("meeting", fields), List.of(west, north), List.of(), style, type),
            List.of(type),
            4);
    for (var arm : outline.arms()) {
      assertEquals(3, arm.extent());
      var at = arm.road().stations().get(arm.last());
      for (var meetings : List.of(left, right, center)) {
        assertEquals(
            center.junctionColumns(junction.name()), meetings.junctionColumns(junction.name()));
        assertEquals(
            Map.of(at, junction.name()), meetings.coverage(Set.of(at), 4, new HashMap<>()));
      }
      assertEquals(
          Map.of(at, arm.road().name()), withdrawn.coverage(Set.of(at), 4, new HashMap<>()));
    }
  }

  private static Problem problem(
      Element target,
      List<Element> roads,
      List<Element> junctions,
      Element type,
      Element roadType) {
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" -> target;
                  case "bounds" -> new Box(new Position(-30, 0, -30), new Position(30, 100, 30));
                  case "peersNear" -> RoadMembers.nearby(roads, junctions, args);
                  case "peersAtEnds" -> RoadMembers.atEnds(roads, target.name(), args);
                  case "peer" -> RoadMembers.named(roads, junctions, args);
                  case "peers" ->
                      switch (((Name) args[0]).text()) {
                        case "road" -> roads;
                        case "junction" -> junctions;
                        case "road_type" -> List.of(roadType);
                        case "junction_type" -> List.of(type);
                        default -> throw new AssertionError(args[0]);
                      };
                  default -> throw new AssertionError(method);
                });
  }

  @Test
  void useThenRankThenNameDecideEvenAtTheLimitsOfRank() {
    var a = straight("a", 64, Long.MAX_VALUE, 2);
    var b = straight("b", 64, Long.MIN_VALUE, 1);
    var c = straight("c", 64, Long.MIN_VALUE, 0);
    var d = straight("d", 64, Long.MAX_VALUE, 0);
    var e = straight("e", 64, Long.MAX_VALUE, 0);

    assertEquals(a.name(), winner(a, List.of(b)));
    var opening =
        RoadDeck.lay(
            element("opening", Map.of("line", b.corners(), "width", 3L)),
            type(
                strip(
                    Map.of(
                        "name",
                        new Name("edge"),
                        "use",
                        1,
                        "opens_walk",
                        1,
                        "paint",
                        new Name("stone")))));
    assertEquals(opening.name(), winner(a, List.of(opening)));
    assertEquals(c.name(), winner(b, List.of(c)));
    assertEquals(d.name(), winner(c, List.of(d)));
    assertEquals(d.name(), winner(e, List.of(d)));
    for (var road : List.of(a, b, c, d, e)) {
      assertEquals(d.name(), winner(road, List.of(a, b, c, d, e)));
      assertEquals(d.name(), winner(road, List.of(e, d, c, b, a)));
      assertTrue(road.owns(road.columns().getFirst()));
    }
  }

  @Test
  void anEndOnlyClosesTheNamedFaceAndTheOtherWalkerStillGetsItsStep() {
    var east = new Position(1, 64, 0);
    var west = new Position(-1, 64, 0);
    var trail =
        RoadDeck.lay(
            element(
                "trail",
                Map.of(
                    "line",
                    List.of(CENTER, new Position(0, 64, 5)),
                    "width",
                    1L,
                    "walk_ends",
                    List.of(CENTER, east))),
            type(remainder("run", 2)));
    var raised =
        type(
            strip(
                Map.of("name", new Name("walk"), "use", 2, "up", 1L, "paint", new Name("stone"))));
    var left =
        RoadDeck.lay(
            element("left", Map.of("line", List.of(west, new Position(-5, 64, 0)), "width", 1L)),
            raised);
    var right =
        RoadDeck.lay(
            element("right", Map.of("line", List.of(east, new Position(5, 64, 0)), "width", 1L)),
            raised);
    var joined = trail.meet(List.of(right), 4);
    assertTrue(joined.walkSteps().isEmpty());
    for (var order : List.of(List.of(left, right), List.of(right, left))) {
      joined = trail.meet(order, 4);
      assertEquals(Map.of(CENTER, List.of(west)), joined.walkSteps());
      assertEquals(65, joined.columns().getFirst().top());
      assertTrue(joined.graded().getFirst().step().isEmpty());
      var withdrawal = RoadMeetings.join(null, List.of(left, right, trail), 4);
      var at = new Position(0, 65, 0);
      assertEquals(trail.name(), withdrawal.coverage(Set.of(at), 4, new HashMap<>()).get(at));
    }
  }

  @Test
  void anOverpassCanLeaveRoomForTheWalkButNotAnExtraLayer() {
    var low = straight("low", 64, 0, 2);
    var above = straight("above", 69, 0, 0);
    var next =
        RoadDeck.lay(
            element(
                "path",
                Map.of(
                    "line",
                    List.of(new Position(13, 65, 0), new Position(20, 65, 0)),
                    "width",
                    1L)),
            type(remainder("run", 2)));
    var free = low.meet(List.of(next), 4);
    assertEquals(1, free.walkSteps().size());
    assertTrue(low.meet(List.of(next, above), 4).walkSteps().isEmpty());
  }

  @Test
  void heightGroupsStaySeparateAndAChainCannotJoinAcrossAnOverpass() {
    var low = straight("low", 64, 0, 0);
    var mid = straight("mid", 65, 1, 0);
    var high = straight("high", 66, 2, 0);
    var upper = straight("upper", 70, 3, 0);
    assertEquals(mid.name(), winner(low, List.of(mid, upper)));
    assertEquals(upper.name(), winner(upper, List.of(low, mid)));
    assertFalse(upper.meet(List.of(low, mid), 4).crossed(upper.columns().getFirst()));
    for (var road : List.of(low, mid, high)) {
      var refusal = assertThrows(Refusal.class, () -> road.meet(List.of(high, low, mid), 1));
      assertTrue(refusal.getMessage().contains("low and high"));
    }
  }

  @Test
  void passingRoadsClearTheWinningSurfaceIncludingItsRaisedLayers() {
    var lower = element("lower", Map.of("line", LINE, "width", 3L));
    var raised =
        strip(Map.of("name", new Name("bank"), "use", 1, "up", 1L, "paint", new Name("stone")));
    var curb = RoadDeck.lay(lower, type(raised));
    var crossing = straight("middle", 64, 0, 0);
    var upper = straight("upper", 69, 0, 0);
    for (var road : List.of(curb, upper)) {
      var refusal = assertThrows(Refusal.class, () -> road.meet(List.of(curb, upper), 4));
      assertTrue(refusal.getMessage().contains("Raise upper by 1 block"));
      assertEquals(upper.name(), winner(upper, List.of(curb, crossing)));
      assertEquals(crossing.name(), winner(curb, List.of(upper, crossing)));
    }
  }

  @Test
  void theClearanceBoundaryAndBothWaysToMoveAreExplicit() {
    var low = straight("low", -58, 0, 0);
    var high = straight("high", -55, 0, 0);
    var refusal = assertThrows(Refusal.class, () -> low.meet(List.of(high), 4));
    assertEquals(new Position(-12, -58, -1), refusal.stop().box().min());
    assertEquals(
        "Roads low and high are 3 blocks apart at (-12, -58, -1). "
            + "Raise low or lower high by 2 blocks to join. "
            + "To pass over, raise high or lower low by 2 blocks.",
        refusal.stop().reason());
    assertThrows(Refusal.class, () -> high.meet(List.of(low), 3));
    assertEquals(low.name(), low.meet(List.of(high), 2).winner(low.columns().getFirst()));
    assertEquals(high.name(), high.meet(List.of(low), 2).winner(high.columns().getFirst()));
  }

  @Test
  void unreadableAndRemovedPeersHaveNoVoteEvenWhereTheirNamesWouldWin() {
    var type = type(remainder("way", 0));
    var own = straight("west", 64, 0, 0);
    var missing = element("a", Map.of("type", new Name("missing"), "line", LINE, "width", 3L));
    var bad = element("b", Map.of("type", type.name(), "line", LINE, "width", 2L));
    var removed = element("c", Map.of("type", type.name(), "line", LINE, "width", 3L, "remove", 1));
    var ok = element("z", Map.of("type", type.name(), "line", LINE, "width", 3L));
    var target = element("west", Map.of("type", type.name(), "line", LINE, "width", 3L));
    var problem = problem(target, List.of(missing, bad, removed, ok), List.of(), type, type);

    var result = RoadMeetings.read(problem, own, List.of(type), 4);
    assertEquals(List.of(ok.name()), result.others().stream().map(RoadDeck::name).toList());
    assertEquals(own.columns(), result.deck().ownedColumns());
    assertTrue(result.deck().columns().stream().allMatch(result.deck()::crossed));
  }

  @Test
  void oneThousandPairsAgreeOnEveryColumnFromBothSides() {
    var random = new Random(448);
    for (int pair = 0; pair < 1000; pair++) {
      int y = 64 + random.nextInt(2);
      var left = randomDeck(random, "west", 64, false);
      var right = randomDeck(random, "east", y, true);
      var fromLeft = left.meet(List.of(right), 4);
      var fromRight = right.meet(List.of(left), 4);
      compare(pair, fromLeft, fromRight);
      compare(pair, fromRight, fromLeft);
    }
  }

  /// Cross through the origin or end there. Vary slope in plan, travel direction, widths, strip
  /// uses, ranks and the one-block height difference.
  private static RoadDeck randomDeck(Random random, String name, int y, boolean north) {
    int shift = random.nextInt(-10, 11);
    int length = random.nextInt(12, 25);
    Position start = new Position(north ? shift : -length, y, north ? -length : shift);
    Position end = new Position(north ? -shift : length, y, north ? length : -shift);
    var points = random.nextBoolean() ? List.of(start, end) : List.of(start, CENTER);
    if (random.nextBoolean()) {
      points = points.reversed();
    }
    long width = 3 + 2L * random.nextInt(5);
    var road = element(name, Map.of("line", points, "width", width));
    var strips =
        List.of(
            strip("left", random.nextInt(3), 1),
            remainder("middle", random.nextInt(3)),
            strip("right", random.nextInt(3), 1));
    return RoadDeck.lay(road, type(Map.of("strips", strips, "rank", random.nextLong(-2, 3))));
  }

  /// Check the original geometry, the two independently chosen winners and the one placement.
  private static void compare(int pair, RoadDeck ours, RoadDeck theirs) {
    var other = new HashMap<Position, Column>();
    for (var column : theirs.columns()) {
      other.put(plan(column), column);
    }
    int shared = 0;
    for (var column : ours.columns()) {
      var neighbor = other.get(plan(column));
      if (neighbor == null) {
        assertTrue(ours.owns(column));
        assertFalse(ours.crossed(column));
        continue;
      }
      shared++;
      Name expected = expected(ours, column, theirs, neighbor);
      String where = "Pair " + pair + " at " + column.at();
      assertEquals(expected, ours.winner(column), where);
      assertEquals(expected, theirs.winner(neighbor), where);
      assertTrue(ours.owns(column) != theirs.owns(neighbor), where);
      assertEquals(neighbor.strip().use() == Use.DRIVE, ours.crossed(column), where);
    }
    assertTrue(shared > 0);
  }

  private static Position plan(Column column) {
    return new Position(column.at().x(), 0, column.at().z());
  }

  private static Name expected(RoadDeck a, Column left, RoadDeck b, Column right) {
    if (left.strip().priority() != right.strip().priority()) {
      return left.strip().priority() < right.strip().priority() ? a.name() : b.name();
    }
    if (a.rank() != b.rank()) {
      return a.rank() > b.rank() ? a.name() : b.name();
    }
    return a.name().text().compareTo(b.name().text()) < 0 ? a.name() : b.name();
  }

  private static Name winner(RoadDeck road, List<RoadDeck> peers) {
    return road.meet(peers, 4).winner(road.columns().getFirst());
  }

  private static RoadDeck straight(String name, long y, long rank, int use) {
    var line = List.of(new Position(-12, y, 0), new Position(12, y, 0));
    var road = element(name, Map.of("line", line, "width", 3L));
    return RoadDeck.lay(road, type(Map.of("strips", List.of(remainder("way", use)), "rank", rank)));
  }
}
