package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// Member-only geometry, using the documented street, lane, avenue and roundabout dimensions.
final class JunctionRingTest {
  private static final Position CENTER = at(0, 0);
  private static final Box SITE = new Box(new Position(-200, 0, -200), new Position(200, 100, 200));

  private static Position at(long x, long z) {
    return new Position(x, 64, z);
  }

  private static RecordValue raised(String name, int use, long width) {
    return strip(
        Map.of(
            "name", new Name(name), "use", use, "width", width, "up", 1L, "paint", new Name(name)));
  }

  private static RoadDeck street(String name, Position start, Position end) {
    return road(
        name,
        start,
        end,
        13,
        2,
        List.of(
            raised("left", 2, 2),
            strip("bank", 1, 1),
            remainder("lanes", 0),
            strip("curb", 1, 1),
            raised("right", 2, 2)));
  }

  private static RoadDeck lane(String name, Position start, Position end) {
    return road(
        name,
        start,
        end,
        7,
        0,
        List.of(strip("left", 1, 1), remainder("lanes", 0), strip("right", 1, 1)));
  }

  private static RoadDeck avenue(String name, Position start, Position end) {
    return avenue(name, start, end, 21);
  }

  private static RoadDeck avenue(String name, Position start, Position end, long width) {
    return road(
        name,
        start,
        end,
        width,
        3,
        List.of(
            raised("left", 2, 2),
            strip("west", 0, 7),
            raised("median", 1, 3),
            remainder("east", 0),
            raised("right", 2, 2)));
  }

  private static RoadDeck road(
      String name, Position start, Position end, long width, long rank, List<RecordValue> strips) {
    return RoadDeck.lay(
        element(name, Map.of("line", List.of(start, end), "width", width)),
        type(Map.of("rank", rank, "strips", strips)));
  }

  private static List<RoadDeck> crossing() {
    return List.of(street("west", at(-80, 0), at(80, 0)), street("north", at(0, -80), at(0, 80)));
  }

  private static RecordValue ring(long radius, long width, long walk, long splitter) {
    var row = new HashMap<String, Object>();
    row.put("radius", radius);
    row.put("width", width);
    row.put("walk", walk);
    row.put("splitter", splitter);
    row.put("paint", new Name("asphalt"));
    row.put("curb", new Name("curb"));
    if (walk > 0) {
      row.put("sidewalk", new Name("sidewalk"));
    }
    return strip(row);
  }

  private static Element design(RecordValue ring) {
    return type(
        Map.of(
            "ring", List.of(ring), "island", List.of(strip(Map.of("paint", new Name("planter"))))));
  }

  private static Element standard() {
    return standard(8);
  }

  private static Element standard(long radius) {
    return standard(radius, 1);
  }

  private static Element standard(long radius, long gap) {
    var island =
        List.of(
            strip(Map.of("width", 2L, "paint", new Name("sidewalk"), "up", 1L)),
            strip(Map.of("paint", new Name("planter"), "up", 1L)));
    var mark =
        strip(
            Map.of(
                "name",
                new Name("crossing"),
                "back",
                1L,
                "deep",
                3L,
                "on",
                1L,
                "off",
                gap,
                "paint",
                new Name("line")));
    var post = strip(Map.of("part", new Name("sign_post"), "back", 5L));
    return type(
        Map.of(
            "corner",
            3L,
            "ring",
            List.of(ring(radius, 5, 2, 1)),
            "island",
            island,
            "marks",
            List.of(mark),
            "parts",
            List.of(post)));
  }

  private static Element square(long radius, long outside) {
    var ring =
        strip(
            Map.of(
                "shape",
                1,
                "radius",
                radius,
                "width",
                7L,
                "walk",
                2L,
                "paint",
                new Name("asphalt"),
                "curb",
                new Name("curb"),
                "sidewalk",
                new Name("sidewalk")));
    var island =
        List.of(
            strip(Map.of("width", outside, "paint", new Name("sidewalk"), "up", 1L)),
            strip(Map.of("paint", new Name("surface"), "up", 1L, "part", new Name("fountain"))));
    return type(Map.of("corner", 3L, "ring", List.of(ring), "island", island));
  }

  private static JunctionOutline lay(Element design, List<RoadDeck> roads) {
    return lay(design, roads, 0, SITE, () -> false);
  }

  private static JunctionOutline lay(
      Element design, List<RoadDeck> roads, int side, Box site, BooleanSupplier cancelled) {
    return lay(design, roads, side, site, cancelled, CENTER);
  }

  private static JunctionOutline lay(
      Element design,
      List<RoadDeck> roads,
      int side,
      Box site,
      BooleanSupplier cancelled,
      Position center) {
    var junction =
        element(
            "plaza",
            Map.of(
                "type",
                design.name(),
                "at",
                List.of(center.x(), center.y(), center.z()),
                "roads",
                roads.stream().map(RoadDeck::name).toList()));
    var spec = JunctionSpec.read(junction, List.of(design), site, () -> side, null);
    return JunctionOutline.lay(
        spec.name(),
        spec.at(),
        spec.roads(),
        spec.corner(),
        roads,
        site,
        4,
        spec.style(),
        cancelled);
  }

  private static Column column(JunctionOutline outline, long x, long z) {
    return outline.columns().stream()
        .filter(c -> c.at().equals(at(x, z)))
        .findFirst()
        .orElseThrow();
  }

  private static void band(JunctionOutline outline, long x, long z, String name, long top) {
    var column = column(outline, x, z);
    assertEquals(name, column.strip().name().text(), column.at().toString());
    assertEquals(top, column.top());
    assertTrue(column.original().isEmpty());
  }

  private static RoadPlacement place(JunctionOutline outline, long reach) {
    var kit =
        (Kit)
            Proxy.newProxyInstance(
                Kit.class.getClassLoader(),
                new Class<?>[] {Kit.class},
                (proxy, method, args) -> {
                  if (!method.getName().equals("part")) {
                    throw new AssertionError(method);
                  }
                  var paint =
                      ((KitPainter) args[1])
                          .paint(new Name("post"), new BlockState("minecraft:stone", Map.of()))
                          .orElseThrow();
                  var model =
                      new HashMap<Position, org.assemblyengine.extension.api.lowering.Part>();
                  for (int offset = 0; offset <= reach; offset++) {
                    model.put(new Position(offset, 0, 0), paint);
                  }
                  return model;
                });
    var limit = new JunctionLimit(outline.name(), outline.center(), () -> false);
    return new JunctionFittings(outline, kit, limit, new HashMap<>()).place();
  }

  @Test
  void theRingWalkAndIslandCanHaveDifferentFractionalHeights() {
    var half = new Rational(1, 2);
    var quarter = new Rational(1, 4);
    var ring =
        strip(
            Map.of(
                "radius",
                8L,
                "width",
                5L,
                "walk",
                2L,
                "splitter",
                1L,
                "paint",
                new Name("asphalt"),
                "curb",
                new Name("curb"),
                "sidewalk",
                new Name("sidewalk"),
                "up",
                half));
    var island = strip(Map.of("paint", new Name("plant"), "up", quarter));
    var outline = lay(type(Map.of("ring", List.of(ring), "island", List.of(island))), crossing());
    assertEquals(quarter, column(outline, 0, 0).height());
    var walking =
        outline.columns().stream()
            .filter(c -> c.strip().name().text().equals("ring_walk"))
            .findFirst()
            .orElseThrow();
    assertEquals(half, walking.height());
    assertEquals(65, walking.top());
    new JunctionMarkCheck(outline, new JunctionLimit(outline.name(), CENTER, () -> false)).check();
  }

  @Test
  void standardStreetRoundaboutKeepsItsCenterAndMarksAllFourArms() {
    var roads = crossing();
    var outline = lay(standard(), roads);
    assertEquals(4, outline.arms().size());
    assertEquals(outline.columns(), lay(standard(), roads.reversed()).columns());
    assertEquals("north", column(outline, 0, 0).road().name().text());
    band(outline, 0, 0, "ring_island_1", 65);
    band(outline, 5, 0, "ring_island_1", 65);
    band(outline, 7, 0, "ring_island_0", 65);
    band(outline, 8, 0, "ring_inner", 64);
    band(outline, 13, 0, "ring_drive", 64);
    band(outline, 14, 0, "ring_splitter", 65);
    band(outline, 16, 0, "ring_splitter", 65);
    assertEquals(Use.DRIVE, column(outline, 15, 1).strip().use());
    assertEquals(4, place(outline, 0).fittings().size());
    for (var arm : outline.arms()) {
      assertTrue(
          outline.columns().stream()
              .anyMatch(c ->
                  c.road() == arm.road()
                      && c.station() == arm.station(1)
                      && c.paint().isPresent()));
      assertFalse(outline.owns(arm.exit()));
    }
    assertTrue(
        outline.columns().stream()
            .anyMatch(c -> c.original().isEmpty() && c.strip().name().text().equals("lanes")));
  }

  @Test
  void eachCircularBoundaryOmitsOnlyTheSingleCellAtEachCompassPoint() {
    for (long radius : List.of(1L, 2L, 8L, 20L, 100L)) {
      var ring = JunctionRing.read(design(ring(radius, 5, 2, 1)), CENTER);
      assertNotNull(ring);
      for (var direction : List.of(at(0, 1), at(1, 0), at(0, -1), at(-1, 0))) {
        long x = direction.x() * radius;
        long z = direction.z() * radius;
        assertTrue(ring.bandDistance(CENTER, at(x, z)) > radius * radius);
        for (int offset = -1; offset <= 1; offset++) {
          var next =
              at(
                  x - direction.x() + offset * direction.z(),
                  z - direction.z() - offset * direction.x());
          if (radius > 1 || offset == 0) {
            assertTrue(ring.bandDistance(CENTER, next) <= radius * radius);
          }
        }
      }
      assertEquals(0, ring.bandDistance(CENTER, CENTER));
    }
  }

  @Test
  void squareKeepsItsCornersAndAnUnturnedFountainWithFiveArms() {
    var roads =
        List.of(
            street("north", CENTER, at(0, -80)),
            street("east", CENTER, at(80, 0)),
            street("southeast", CENTER, at(50, 70)),
            street("southwest", CENTER, at(-50, 70)),
            street("west", CENTER, at(-80, 0)));
    var outline = lay(square(16, 4), roads);
    assertEquals(
        List.of("north", "east", "southeast", "southwest", "west"),
        outline.arms().stream().map(a -> a.road().name().text()).toList());
    band(outline, 12, 12, "ring_island_1", 65);
    band(outline, 16, 16, "ring_island_0", 65);
    band(outline, 17, 17, "ring_inner", 64);
    band(outline, 24, 24, "ring_drive", 64);
    band(outline, 25, 25, "ring_outer", 64);
    band(outline, 27, 27, "ring_walk", 65);
    var fittings = place(outline, 12).fittings();
    assertEquals(13, fittings.size());
    assertEquals(0, fittings.get(new Position(12, 66, 0)).turn());
    assertEquals(new Position(0, 66, 0), fittings.get(new Position(12, 66, 0)).origin());
    assertThrows(Refusal.class, () -> place(outline, 13));
  }

  @Test
  void tWithEvenSplitterTracksBothTrafficSides() {
    var roads = List.of(lane("west", at(-50, 0), at(50, 0)), lane("north", CENTER, at(0, -50)));
    var type = design(ring(3, 3, 1, 2));
    var right = lay(type, roads);
    var left = lay(type, roads, 1, SITE, () -> false);
    assertEquals(3, right.arms().size());
    band(right, 7, -1, "ring_splitter", 65);
    band(right, -7, 1, "ring_splitter", 65);
    band(left, 7, 1, "ring_splitter", 65);
    band(left, -7, -1, "ring_splitter", 65);
    assertEquals(Use.DRIVE, column(right, 7, 1).strip().use());
    assertEquals(Use.DRIVE, column(left, 7, -1).strip().use());
    band(right, 8, -1, "ring_splitter", 65);
    band(right, 8, 0, "ring_splitter", 65);
  }

  @Test
  void axialSplitterConnectsAcrossTheNewOuterRowEvenWithoutAWalk() {
    var roads = List.of(lane("west", at(-40, 0), at(40, 0)), lane("north", CENTER, at(0, -40)));
    for (int side : List.of(0, 1)) {
      var outline = lay(design(ring(3, 3, 0, 2)), roads, side, SITE, () -> false);
      band(outline, 7, 0, "ring_splitter", 65);
      band(outline, 7, side == 0 ? -1 : 1, "ring_splitter", 65);
      verify(outline);
    }
    var narrow = lay(design(ring(3, 3, 0, 1)), roads);
    band(narrow, 0, -7, "ring_splitter", 65);
    assertFalse(narrow.columns().stream().anyMatch(c -> c.strip().use() == Use.WALK));
  }

  @Test
  void boundsTheRoundFootprintAtTheLastOccupiedRowButKeepsTheNominalCore() {
    var roads = List.of(lane("west", at(-40, 0), at(40, 0)), lane("north", CENTER, at(0, -40)));
    var type = design(ring(3, 3, 0, 2));
    var exact = new Box(SITE.min(), new Position(200, 100, 7));
    var outline = lay(type, roads, 0, exact, () -> false);
    assertEquals(8, outline.radius());
    band(outline, 0, 7, "ring_outer", 64);
    assertFalse(outline.columns().stream().anyMatch(c -> c.at().z() > 7));
    verify(outline);

    var shortSite = new Box(SITE.min(), new Position(200, 100, 6));
    var failure = assertThrows(Refusal.class, () -> lay(type, roads, 0, shortSite, () -> false));
    assertTrue(failure.getMessage().contains("outside the assembly or coordinate limits"));
  }

  @Test
  void checksTheLastOccupiedRowAtTheCoordinateLimit() {
    long edge = RoadLine.MAX_RADIUS;
    var site = new Box(SITE.min(), new Position(200, 100, edge + 1));
    var type = design(ring(3, 3, 0, 2));
    for (long z : List.of(edge - 7, edge - 6)) {
      var center = at(0, z);
      var roads =
          List.of(lane("west", at(-40, z), at(40, z)), lane("north", center, at(0, z - 40)));
      if (z == edge - 7) {
        var outline = lay(type, roads, 0, site, () -> false, center);
        assertTrue(outline.columns().stream().anyMatch(c -> c.at().equals(at(0, edge))));
      } else {
        var failure =
            assertThrows(Refusal.class, () -> lay(type, roads, 0, site, () -> false, center));
        assertTrue(failure.getMessage().contains("outside the assembly or coordinate limits"));
      }
    }
  }

  private static List<RoadDeck> narrowCrossing() {
    var strips = List.of(remainder("lanes", 0));
    return List.of(
        road("west", at(-40, 0), at(40, 0), 3, 0, strips),
        road("north", at(0, -40), at(0, 40), 3, 0, strips));
  }

  @Test
  void retriesTheBrokenOneBlockLaneAtTheConnectedRadius() {
    var roads = narrowCrossing();
    var failure = assertThrows(Refusal.class, () -> lay(design(ring(2, 1, 0, 0)), roads));
    assertTrue(failure.getMessage().contains("least fitting ring radius is 3 blocks"));
    var outline = lay(design(ring(3, 1, 0, 0)), roads);
    verify(outline);
    assertEquals(
        32,
        outline.columns().stream()
            .filter(c -> c.strip().name().text().equals("ring_drive"))
            .count());
    band(outline, 4, 0, "ring_drive", 64);
    band(outline, 3, 4, "ring_drive", 64);
    var mouth = column(outline, 5, 0);
    assertEquals("lanes", mouth.strip().name().text());
    assertEquals(64, mouth.top());
    assertTrue(mouth.original().isPresent());
  }

  @Test
  void largerOneBlockLanesCannotBridgeEveryAdjacentRow() {
    // In the first quadrant, crossing from x = r - j to x - 1 needs a shared
    // row with (r - 1)^2 - (x - 1)^2 < z^2 <= r^2 - x^2. For j = 1
    // this forces r = floor(z^2 / 2) + 1. Check the next two crossings
    // for every candidate outer radius beyond five within the coordinate limit.
    for (long z = 4; z * z / 2 + 1 <= RoadLine.MAX_RADIUS; z++) {
      long r = z * z / 2 + 1;
      assertFalse(overlap(r, 2) && overlap(r, 3), "outer radius " + r);
    }
  }

  private static boolean overlap(long radius, long offset) {
    long inner = 2 * (radius - 1) * offset - offset * offset;
    long outer = 2 * radius * offset - offset * offset;
    long row = (long) Math.sqrt(outer);
    return row * row > inner;
  }

  @Test
  void retriesWhenTheFixedSidewalkWouldDisappearIntoTheCenter() {
    var roads = narrowCrossing();
    var strips =
        List.of(
            strip(Map.of("width", 1L, "paint", new Name("sidewalk"), "up", 1L)),
            strip(Map.of("paint", new Name("planter"))));
    var small = type(Map.of("ring", List.of(ring(1, 2, 0, 0)), "island", strips));
    var failure = assertThrows(Refusal.class, () -> lay(small, roads));
    assertTrue(failure.getMessage().contains("least fitting ring radius is 2 blocks"));

    var larger = type(Map.of("ring", List.of(ring(2, 2, 0, 0)), "island", strips));
    var outline = lay(larger, roads);
    band(outline, 0, 0, "ring_island_1", 64);
    band(outline, 1, 0, "ring_island_0", 65);
    band(outline, 2, 0, "ring_inner", 64);
    verify(outline);
  }

  @Test
  void rejectsAnImpossibleSplitterAndAnIsolatedCircularLane() {
    var roads = crossing();
    var splitter = assertThrows(Refusal.class, () -> lay(design(ring(8, 5, 2, 7)), roads));
    assertTrue(splitter.getMessage().contains("splitter"));
    var lane = assertThrows(Refusal.class, () -> lay(design(ring(8, 1, 2, 0)), roads));
    assertTrue(lane.getMessage().contains("faces"));
  }

  @Test
  void slantedMouthsOpenToTheSameCirculation() {
    var roads =
        List.of(
            street("east", CENTER, at(80, 0)),
            street("south", CENTER, at(-35, 80)),
            street("north", CENTER, at(-40, -80)));
    var broken = assertThrows(Refusal.class, () -> lay(standard(), roads));
    assertTrue(broken.getMessage().contains("whole, parallel bars"));
    var outline = lay(standard(8, 0), roads);
    assertEquals(3, outline.arms().size());
    assertTrue(
        outline.columns().stream()
            .filter(column -> column.strip().name().text().equals("ring_drive"))
            .allMatch(column -> column.top() == 64 && column.step().isEmpty()));
  }

  @Test
  void avenueKeepsItsMedianAndGetsTwoCirculatingLanes() {
    var roads =
        List.of(avenue("west", at(-80, 0), at(80, 0)), street("east", at(0, -80), at(0, 80)));
    var row =
        strip(
            Map.of(
                "radius",
                20L,
                "width",
                5L,
                "lanes",
                2L,
                "walk",
                2L,
                "sidewalk",
                new Name("sidewalk"),
                "paint",
                new Name("asphalt"),
                "curb",
                new Name("curb")));
    var outline = lay(design(row), roads);
    assertEquals(10, outline.style().ring().laneWidth());
    band(outline, 30, 0, "ring_drive", 64);
    assertEquals("median", column(outline, 32, 0).strip().name().text());
    assertEquals("west", column(outline, 0, 0).road().name().text());
    assertEquals(Use.DRIVE, column(outline, 32, 4).strip().use());
  }

  @Test
  void onlyTheRealApproachGetsGradeStepsRegardlessOfSourceRankTie() {
    var row =
        strip(
            Map.of(
                "shape",
                1,
                "radius",
                8L,
                "width",
                2L,
                "walk",
                1L,
                "sidewalk",
                new Name("sidewalk"),
                "paint",
                new Name("asphalt"),
                "curb",
                new Name("curb")));
    var south = street("south", at(0, 32), at(0, -32));
    for (String name : List.of("east", "west")) {
      var line = List.of(at(-32, 0), at(10, 0), new Position(18, 65, 0), new Position(32, 65, 0));
      var rising =
          RoadDeck.lay(
              element(name, Map.of("line", line, "width", 13L)),
              type(
                  Map.of(
                      "rank",
                      2L,
                      "strips",
                      south.strips().stream()
                          .map(s ->
                              strip(
                                  Map.of(
                                      "name",
                                      s.name(),
                                      "use",
                                      s.use().ordinal(),
                                      "width",
                                      s.width(),
                                      "up",
                                      s.up(),
                                      "paint",
                                      s.paint())))
                          .toList(),
                      "max_grade",
                      new Rational(1, 8))));
      var outline = lay(design(row), List.of(rising, south));
      assertEquals(13, outline.radius());
      for (int z = -6; z <= 6; z++) {
        var column = column(outline, 13, z);
        assertEquals(65, column.top());
        assertEquals(Math.abs(z) <= 3, column.step().isPresent());
        if (Math.abs(z) > 3) {
          assertEquals("ring_walk", column.strip().name().text());
        }
      }
      verify(outline);
    }
  }

  @Test
  void unequalCarriagewaysBothReachTheRingAcrossADividedTrafficHalf() {
    var roads =
        List.of(avenue("west", at(-80, 0), at(80, 0), 23), street("east", at(0, -80), at(0, 80)));
    var row =
        strip(
            Map.of(
                "shape",
                1,
                "radius",
                20L,
                "width",
                5L,
                "lanes",
                2L,
                "walk",
                2L,
                "sidewalk",
                new Name("sidewalk"),
                "paint",
                new Name("asphalt"),
                "curb",
                new Name("curb")));
    var outline = lay(design(row), roads);
    assertEquals(4, outline.arms().size());
    assertEquals("west", column(outline, 32, -5).strip().name().text());
    assertEquals("median", column(outline, 32, -1).strip().name().text());
    assertEquals("east", column(outline, 32, 1).strip().name().text());
    verify(outline);
  }

  private static void verify(JunctionOutline outline) {
    var limit = new JunctionLimit(outline.name(), outline.center(), () -> false);
    assertEquals(outline.columns().size(), new JunctionMarkCheck(outline, limit).check().size());
  }

  private static List<RoadDeck> raisedLanes(long rise) {
    var drive =
        strip(
            Map.of("name", new Name("lanes"), "use", 0, "up", rise, "paint", new Name("asphalt")));
    var strips = List.of(strip("left", 1, 1), drive, strip("right", 1, 1));
    return List.of(
        road("west", at(-40, 0), at(40, 0), 7, 0, strips),
        road("north", at(0, -40), at(0, 40), 7, 0, strips));
  }

  @Test
  void raisedLanesMeetFlushCirculationWithoutAddingAStepToIt() {
    var type = design(ring(8, 5, 0, 0));
    var outline = lay(type, raisedLanes(1));
    band(outline, 13, 0, "ring_drive", 64);
    assertEquals(65, column(outline, 15, 0).top());
    assertTrue(
        outline.columns().stream()
            .filter(c -> c.strip().name().text().equals("ring_drive"))
            .allMatch(c -> c.step().isEmpty() && c.top() == 64));
    verify(outline);
    var refused = assertThrows(Refusal.class, () -> lay(type, raisedLanes(2)));
    assertTrue(refused.getMessage().contains("more than one block"));
  }

  @Test
  void followsTheCarriagewayBesideTheMedianWhenTheSplitterEnds() {
    for (var type : List.of(standard(), design(ring(8, 5, 2, 1)), design(ring(8, 5, 2, 2)))) {
      for (int side : List.of(0, 1)) {
        for (boolean reverse : List.of(false, true)) {
          var outline = lay(type, dividedApproach(reverse), side, SITE, () -> false);
          assertEquals(3, outline.arms().size());
          band(outline, -16, 0, "ring_splitter", 65);
          assertEquals("west", column(outline, -17, 0).strip().name().text());
          assertEquals("median", column(outline, -17, reverse ? -1 : 1).strip().name().text());
          verify(outline);
        }
      }
    }
  }

  private static List<RoadDeck> dividedApproach(boolean reverse) {
    var end = at(-40, 0);
    var west = avenue("west", reverse ? CENTER : end, reverse ? end : CENTER, 17);
    return List.of(west, street("north", at(0, -40), at(0, 40)));
  }

  @Test
  void noRadiusCanPlaceAPostInAnOpenCrossing() {
    var crossing =
        strip(
            Map.of(
                "name", new Name("crossing"), "back", 1L, "deep", 3L, "paint", new Name("line")));
    var post = strip(Map.of("part", new Name("post"), "back", 2L));
    var type =
        type(
            Map.of(
                "ring",
                List.of(ring(1, 2, 1, 1)),
                "island",
                List.of(strip(Map.of("paint", new Name("planter")))),
                "marks",
                List.of(crossing),
                "parts",
                List.of(post)));
    var roads =
        List.of(street("west", at(-18, 0), at(18, 0)), street("north", at(0, -18), at(0, 18)));
    var failure = assertThrows(Refusal.class, () -> lay(type, roads));
    assertFalse(failure.getMessage().contains("least fitting ring radius"));
  }

  @Test
  void skipsAnUnreadableStripedTrialBeforeRecommendingTheFirstUsableRadius() {
    var north = street("north", CENTER, at(5, -60));
    var west =
        road(
            "west",
            at(-80, 0),
            at(80, 0),
            33,
            2,
            List.of(
                raised("left", 2, 2),
                strip("bank", 1, 1),
                remainder("lanes", 0),
                strip("curb", 1, 1),
                raised("right", 2, 2)));
    var roads = List.of(north, west);
    var failure = assertThrows(Refusal.class, () -> lay(standard(6), roads));
    assertTrue(
        failure.getMessage().contains("least fitting ring radius is 10 blocks"),
        failure.getMessage());
    for (int radius : List.of(8, 9)) {
      var blocked = assertThrows(Refusal.class, () -> lay(standard(radius), roads));
      assertTrue(blocked.getMessage().contains("whole, parallel bars"));
    }
    var answer = lay(standard(10), roads);
    verify(answer);
    assertEquals(3, place(answer, 0).fittings().size());
    assertEquals(
        12,
        answer.columns().stream().filter(c -> c.road() == north && c.paint().isPresent()).count());
  }

  @Test
  void recommendedRadiusIncludesTheFixedSignFootingOnASlant() {
    var north = street("north", CENTER, at(7, -38));
    // The wider approach makes the trimmed mouths touch at radius 8. At radius 9 they part,
    // but the sign on the slant still has no footing. Use a solid mark so the sign's
    // position alone determines the recommendation after the mouths separate.
    var west =
        road(
            "west",
            at(-60, 0),
            at(60, 0),
            33,
            2,
            List.of(
                raised("left", 2, 2),
                strip("bank", 1, 1),
                remainder("lanes", 0),
                strip("curb", 1, 1),
                raised("right", 2, 2)));
    var roads = List.of(north, west);
    var failure = assertThrows(Refusal.class, () -> lay(standard(8, 0), roads));
    assertTrue(
        failure.getMessage().contains("least fitting ring radius is 14 blocks"),
        failure.getMessage());

    for (int radius = 9; radius < 14; radius++) {
      var trial = lay(standard(radius, 0), roads);
      verify(trial);
      var unsupported = assertThrows(Refusal.class, () -> place(trial, 0));
      assertTrue(
          unsupported
              .getMessage()
              .contains("Part sign_post has no supporting column on road north"));
      assertEquals(at(5, radius <= 10 ? -24 : -26), unsupported.stop().box().min());
    }

    var outline = lay(standard(14, 0), roads);
    verify(outline);
    assertEquals(26, outline.radius());
    var arm = outline.arms().stream().filter(a -> a.road() == north).findFirst().orElseThrow();
    var signs = place(outline, 0).fittings();
    assertEquals(3, signs.size());
    assertTrue(
        outline.columns().stream()
            .anyMatch(c ->
                c.road() == north
                    && c.station() == arm.station(5)
                    && signs.containsKey(new Position(c.at().x(), c.top() + 1, c.at().z()))));
  }

  @Test
  void retriesADividedApproachAtTheFirstFittingRadius() {
    var roads = dividedApproach(false);
    var failure = assertThrows(Refusal.class, () -> lay(design(ring(1, 2, 2, 1)), roads));
    var number = failure.getMessage().split("least fitting ring radius is ")[1].split(" ")[0];
    long minimum = Long.parseLong(number);
    assertTrue(minimum > 1);
    verify(lay(design(ring(minimum, 2, 2, 1)), roads));
    assertThrows(Refusal.class, () -> lay(design(ring(minimum - 1, 2, 2, 1)), roads));
  }

  @Test
  void recommendsTheFirstRadiusWithSeparatedMouthsAndConnectedEvenSplitters() {
    var roads = crossing();
    var failure = assertThrows(Refusal.class, () -> lay(design(ring(1, 2, 1, 2)), roads));
    assertTrue(failure.getMessage().contains("least fitting ring radius is 2 blocks"));
    var outline = lay(design(ring(2, 2, 1, 2)), roads);
    band(outline, 5, 0, "ring_splitter", 65);
    band(outline, 5, -1, "ring_splitter", 65);
  }

  @Test
  void reportsFirstFittingRadiusAndRebuildsIt() {
    var roads = crossing();
    var failure = assertThrows(Refusal.class, () -> lay(design(ring(1, 2, 0, 0)), roads));
    var number = failure.getMessage().split("least fitting ring radius is ")[1].split(" ")[0];
    long minimum = Long.parseLong(number);
    assertTrue(minimum > 1);
    assertEquals(minimum, lay(design(ring(minimum, 2, 0, 0)), roads).style().ring().radius());
    assertThrows(Refusal.class, () -> lay(design(ring(minimum - 1, 2, 0, 0)), roads));
  }

  @Test
  void rejectsNarrowIslandsInvalidBandsAndExtremeSiteLimits() {
    var roads = crossing();
    assertThrows(Refusal.class, () -> lay(square(8, 9), roads));
    assertThrows(Refusal.class, () -> lay(design(ring(8, Long.MAX_VALUE, 0, 0)), roads));
    assertThrows(Refusal.class, () -> lay(design(ring(8, 5, 0, 0)), roads.subList(0, 1)));
    var small = new Box(new Position(-12, 0, -12), new Position(12, 100, 12));
    assertThrows(Refusal.class, () -> lay(standard(), roads, 0, small, () -> false));
    var low = new Box(new Position(-200, 0, -200), new Position(200, 64, 200));
    assertThrows(Refusal.class, () -> lay(standard(), roads, 0, low, () -> false));
    var wide = new Box(new Position(-20000, 0, -20000), new Position(20000, 100, 20000));
    assertThrows(
        Refusal.class, () -> lay(design(ring(10000, 5, 0, 0)), roads, 0, wide, () -> false));
  }

  @Test
  void pollsCancellationDuringTheRing() {
    var roads = crossing();
    var polls = new java.util.concurrent.atomic.AtomicInteger();
    var refused =
        assertThrows(
            Refusal.class,
            () -> lay(standard(), roads, 0, SITE, () -> polls.incrementAndGet() > 12000));
    assertTrue(refused.getMessage().contains("canceled"));
  }
}
