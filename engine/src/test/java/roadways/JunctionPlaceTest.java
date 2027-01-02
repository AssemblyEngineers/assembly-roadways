package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Input;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.ReferencePlace.Source;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import urban_infrastructure.Solved;

/// Exercise the same projected values the Engine supplies, including omissions and defaults.
class JunctionPlaceTest {
  @Test
  void projectsEveryTypeFieldAndLeavesMovingReferencesUncovered() {
    var inputs = JunctionPlace.declaration().inputs();
    var roads = path(inputs, "roads");
    assertEquals("road", roads.target().orElseThrow().kind());
    assertEquals("junction_type", path(inputs, "type").target().orElseThrow().kind());
    assertEquals("road_type", path(roads.children(), "type").target().orElseThrow().kind());
    assertFields(JunctionType.declaration().members(), path(inputs, "type").children());
    assertFields(RoadType.declaration().members(), path(roads.children(), "type").children());
    assertTrue(path(roads.children(), "radius").emptyAllowed());
    assertTrue(path(roads.children(), "move").omissionAllowed());
    assertTrue(roads.children().stream().noneMatch(p -> p.name().equals("follows")));
    assertTrue(roads.children().stream().noneMatch(p -> p.name().equals("bridge_type")));
    assertTrue(roads.children().stream().noneMatch(p -> p.name().equals("tunnel_type")));
  }

  private static void assertFields(List<Member> members, List<Path> paths) {
    assertEquals(members.size(), paths.size());
    for (var member : members) {
      var path = path(paths, member.name().text());
      assertEquals(member.type(), path.type());
      assertEquals(member.presence() == Member.Presence.OPTIONAL, path.omissionAllowed());
      assertFields(member.fields(), path.children());
    }
  }

  private static Path path(List<Path> paths, String name) {
    return paths.stream().filter(p -> p.name().equals(name)).findFirst().orElseThrow();
  }

  @Test
  void sixCrossingsCoverBothStationBandsAndExcludeTheNextRoadsBeforeAndAfterTheMove() {
    for (boolean moved : List.of(false, true)) {
      for (int j = 0; j < 2; j++) {
        for (int i = 0; i < 3; i++) {
          long x = 32 + 64 * i;
          long z = 32 + 64 * j;
          long west = moved && i == 0 && j == 0 ? 24 : 22;
          var east = road("east", point(x - west, z), point(x + 22, z));
          var south = road("south", point(x, z - 22), point(x, z + 22));
          var bound = calculate(point(x, z), crossing(), east, south).orElseThrow();
          checkGrid(bound, x, z, west);
        }
      }
    }
  }

  /// Enumerate both decks, including their whole common square and the face contacts.
  private static void checkGrid(Bound bound, long x, long z, long west) {
    for (int offset = -6; offset <= 6; offset++) {
      for (long station = -west; station <= 22; station++) {
        assertCovered(bound, x + station, z + offset);
      }
      for (int station = -22; station <= 22; station++) {
        assertCovered(bound, x + offset, z + station);
      }
    }
    for (int dx = -21; dx <= 21; dx++) {
      for (int dz = -21; dz <= 21; dz++) {
        assertCovered(bound, x + dx, z + dz);
      }
    }
    assertEquals(west + 2, bound.horizontal());
    assertTrue(
        bound.boxes().stream()
            .allMatch(box ->
                box.min().x() >= x - west - 2
                    && box.max().x() <= x + 24
                    && box.min().z() >= z - 24
                    && box.max().z() <= z + 24));
    // The closest other line is 40 blocks away, with a width-plus-two reach of 15.
    assertTrue(bound.horizontal() + 15 < (x == 96 && z == 32 ? 40 : 42));
  }

  @Test
  void aDisabledFixtureRowTakesNoWidthInTheJunctionBound() {
    var east = road("east", point(-22, 0), point(22, 0));
    var south = road("south", point(0, -22), point(0, 22));
    var lane = row("use", value(0));
    var fixture = row("use", value(1), "width", value(0L), "fixtures", value(1));
    var type = element("street", "strips", value(lane, fixture), "taper", value(8L));
    var withRow = change(east, "type", value(type));
    assertTrue(calculate(point(0, 0), crossing(), withRow, south).isPresent());
    var ordinary =
        element(
            "street",
            "strips",
            value(lane, change(fixture, "fixtures", value(0))),
            "taper",
            value(8L));
    assertTrue(
        calculate(point(0, 0), crossing(), change(east, "type", value(ordinary)), south).isEmpty());
  }

  @Test
  void coincidentReversedLinesKeepTheirWholeContactAndRawReachFarFromAt() {
    var east = road("east", point(-12, 0), point(90, 0));
    var west = road("west", point(90, 0), point(-12, 0));
    var bound = calculate(point(0, 0), crossing(), east, west).orElseThrow();
    assertEquals(92, bound.horizontal());
    for (int x = -12; x <= 90; x++) {
      assertCovered(bound, x, -6);
      assertCovered(bound, x, 6);
    }
  }

  @Test
  void ringAndExteriorBandsIncludeRaisedMarksFittingsAndMaximumClearance() {
    var ring =
        row(
            "radius",
            value(8L),
            "width",
            value(5L),
            "lanes",
            value(1L),
            "walk",
            value(2L),
            "sidewalk",
            value(new Name("walk")),
            "splitter",
            value(1L));
    var island = row("up", value(new Rational(1, 1)), "part", value(new Name("post")));
    var mark = row("back", value(1L), "deep", value(3L), "up", value(new Rational(1, 1)));
    var part = row("back", value(5L), "part", value(new Name("signal")));
    var type =
        element(
            "style",
            "corner",
            value(3L),
            "ring",
            value(ring),
            "island",
            value(island),
            "marks",
            value(mark),
            "parts",
            value(part));
    var bound =
        calculate(
                point(0, 0),
                type,
                road("east", point(-32, 0), point(32, 0)),
                road("south", point(0, 32), point(0, -32)))
            .orElseThrow();
    assertCovered(bound, 17, 17);
    assertCovered(bound, -22, 6);
    assertCovered(bound, 0, 0);
    assertEquals(34, bound.horizontal());
    assertEquals(4095, bound.down());
    assertEquals(4159, bound.up());
  }

  @Test
  void refusesUnboundedOrAmbiguousDesignsAsAWhole() {
    var east = road("east", point(-22, 0), point(22, 0));
    var center = point(0, 0);
    assertTrue(calculate(center, crossing(), east, east).isEmpty());
    assertTrue(
        calculate(center, crossing(), east, road("other", point(0, 0), point(0, 22))).isEmpty());
    assertTrue(
        calculate(center, crossing(), road("slant", point(-22, -1), point(22, 1))).isEmpty());
    assertTrue(
        calculate(center, crossing(), road("grade", point(-22, 0), new Position(22, 66, 0)))
            .isEmpty());
    assertTrue(
        calculate(center, crossing(), road("overflow", point(Long.MIN_VALUE, 0), point(22, 0)))
            .isEmpty());
    assertTrue(calculate(center, crossing(), road("near", point(-7, 0), point(22, 0))).isEmpty());
    assertTrue(
        calculate(center, crossing(), change(east, "move", value(new Name("turn")))).isEmpty());
    assertTrue(
        calculate(center, crossing(), change(east, "width", value(Long.MAX_VALUE))).isEmpty());
    assertTrue(calculate(center, crossing(), change(east, "remove", value(1))).isEmpty());
    assertTrue(calculate(center, crossing(), change(east, "radius", value(1L))).isEmpty());
  }

  @Test
  void rejectsOverflowInRingMarkAndBandCalculations() {
    var east = road("east", point(-22, 0), point(22, 0));
    var south = road("south", point(0, 22), point(0, -22));
    var center = point(0, 0);
    var ring = row("radius", value(8L), "width", value(Long.MAX_VALUE), "lanes", value(2L));
    var type = element("style", "ring", value(ring), "island", value(row()));
    assertTrue(calculate(center, type, east, south).isEmpty());
    var mark =
        row("back", value(1L), "deep", value(2L), "on", value(Long.MAX_VALUE), "off", value(1L));
    assertTrue(calculate(center, element("style", "marks", value(mark)), east, south).isEmpty());
    assertTrue(
        calculate(center, element("style", "corner", value(Long.MAX_VALUE)), east, south)
            .isEmpty());
    long edge = Solved.MAX_COORDINATE;
    assertTrue(
        calculate(
                point(edge - 22, 0), crossing(), road("edge", point(edge - 44, 0), point(edge, 0)))
            .isEmpty());
  }

  private static void assertCovered(Bound bound, long x, long z) {
    assertTrue(
        bound.boxes().stream()
            .anyMatch(box ->
                box.min().x() <= x
                    && x <= box.max().x()
                    && box.min().z() <= z
                    && z <= box.max().z()
                    && box.min().y() <= Solved.MIN_HEIGHT
                    && box.max().y() >= Solved.MAX_HEIGHT + 64));
  }

  private static Optional<Bound> calculate(Position at, Projection type, Projection... roads) {
    var design =
        element(
            "meeting",
            "at",
            value(at.x(), at.y(), at.z()),
            "type",
            value(type),
            "roads",
            value((Object[]) roads));
    return JunctionPlace.declaration().calculation().calculate(design);
  }

  private static Position point(long x, long z) {
    return new Position(x, 65, z);
  }

  private static Projection crossing() {
    var mark = row("back", value(1L), "deep", value(3L), "on", value(1L), "off", value(1L));
    return element("crossing", "corner", value(4L), "marks", value(mark));
  }

  private static Projection road(String name, Position start, Position end) {
    var walk = row("use", value(2), "width", value(2L), "up", value(new Rational(1, 1)));
    var curb = row("use", value(1), "width", value(1L));
    var lane = row("use", value(0));
    var street =
        element(
            "street",
            "strips",
            value(walk, curb, lane, curb, walk),
            "taper",
            new Input(Source.DEFAULT, List.of(8L)));
    return element(name, "type", value(street), "line", value(start, end), "width", value(13L));
  }

  private static Projection change(Projection projection, String key, Input input) {
    var values = new LinkedHashMap<>(projection.inputs());
    values.put(key, input);
    return new Projection(projection.elementName(), values);
  }

  private static Input value(Object... values) {
    return new Input(Source.WRITTEN, List.of(values));
  }

  private static Projection row(Object... fields) {
    return new Projection(Optional.empty(), inputs(fields));
  }

  private static Projection element(String name, Object... fields) {
    return new Projection(Optional.of(new Name(name)), inputs(fields));
  }

  private static Map<String, Input> inputs(Object... fields) {
    var result = new LinkedHashMap<String, Input>();
    for (String key :
        List.of(
            "remove",
            "move",
            "widen",
            "widen_by",
            "radius",
            "corner",
            "marks",
            "parts",
            "ring",
            "island",
            "width",
            "fixtures",
            "auxiliary",
            "up",
            "lanes",
            "on",
            "off",
            "walk",
            "splitter",
            "sidewalk",
            "part")) {
      result.put(key, new Input(Source.OMITTED, List.of()));
    }
    for (int i = 0; i < fields.length; i += 2) {
      result.put((String) fields[i], (Input) fields[i + 1]);
    }
    return result;
  }
}
