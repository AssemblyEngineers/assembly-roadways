package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.road;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.SolvedSlotPoint;

/// A named edge can provide a fixture slot without changing the height of its adjacent walk.
final class RoadFixtureRowTest {
  private static final List<Position> LINE =
      List.of(new Position(0, 64, 0), new Position(12, 64, 0));

  private static RecordValue fixture(String name, long width) {
    return strip(
        Map.of(
            "name",
            new Name(name),
            "use",
            1,
            "fixtures",
            1,
            "width",
            width,
            "paint",
            new Name("grass")));
  }

  private static RecordValue walk(String name) {
    return strip(
        Map.of(
            "name",
            new Name(name),
            "use",
            2,
            "width",
            2L,
            "up",
            new Rational(1, 2),
            "paint",
            new Name("brick")));
  }

  private static Element street(long width) {
    return type(
        walk("walk_left"),
        fixture("fixtures_left", width),
        strip("curb_left", 1, 1),
        remainder("lanes", 0),
        strip("curb_right", 1, 1),
        fixture("fixtures_right", width),
        walk("walk_right"));
  }

  @Test
  void everyFixturePlaceOnAClimbStandsDirectlyOnTheFullRoadBlock() throws LoweringRefusal {
    var site = new FollowerSite(type(remainder("lanes", 0), fixture("posts", 1)));
    var line = List.of(new Position(-12, 65, 0), new Position(12, 67, 0));
    var road = site.road("street", line, null);
    road.follows = false;
    road.width = 3;
    road.step =
        new BlockState("minecraft:brick_slab", Map.of("type", "bottom", "waterlogged", "false"));
    var detail = RoadDetail.read(site.solve(road).data());
    var posts = detail.slots().getFirst();
    assertEquals(new Name("posts"), posts.name());
    assertEquals(detail.stations().size(), posts.points().size());
    assertEquals(2, detail.steps().size());
    assertEquals(4, detail.cells().stream().filter(c -> c.target().equals(road.step)).count());
    for (int i = 0; i < posts.points().size(); i++) {
      var station = detail.stations().get(i).at();
      var point = posts.points().get(i);
      assertEquals(i, point.station());
      assertEquals(station.y() + 1, point.at().y());
      var base = new Position(point.at().x(), station.y(), point.at().z());
      var footing =
          detail.cells().stream().filter(c -> c.at().equals(base)).findFirst().orElseThrow();
      assertEquals(FollowerSite.PAVING, footing.target());
      assertTrue(detail.cells().stream().noneMatch(c -> c.at().equals(point.at())));
    }
  }

  @Test
  void theSlotMovesWithTheWidthOfTheStreet() {
    var section = street(1);
    for (long width : List.of(15L, 19L)) {
      var deck = RoadDeck.lay(road(width, LINE), section, Long.MAX_VALUE, null);
      var offsets = RoadSlots.placeOffsets(deck.strips());
      assertEquals(-width / 2 + 2, offsets.get(new Name("fixtures_left")));
      assertEquals(width / 2 - 2, offsets.get(new Name("fixtures_right")));
      assertEquals(new Name("grass"), deck.strips().get(1).paint());
    }
  }

  @Test
  void disabledRowsLeaveTheWholeRemainderAndTheSameFootprintAsAnOmittedRow() {
    var brick = new Name("brick");
    var road = RoadSurfaceTest.road(Set.of(brick), road(13, LINE), Set.of(brick));
    var absent =
        type(
            walk("walk_left"),
            strip("curb_left", 1, 1),
            remainder("lanes", 0),
            strip("curb_right", 1, 1),
            walk("walk_right"));
    var deck = RoadDeck.lay(road, street(0), Long.MAX_VALUE, null);
    assertEquals(RoadDeck.lay(road, absent, Long.MAX_VALUE, null).strips(), deck.strips());
    assertFalse(RoadSlots.placeOffsets(deck.strips()).containsKey(new Name("fixtures_right")));
    assertEquals(new RoadBand(road, absent).footprint(), new RoadBand(road, street(0)).footprint());
  }

  @Test
  void onlyAnExplicitFixtureEdgeCanHaveZeroWidth() {
    var road = road(3, LINE);
    for (int use : List.of(0, 1, 2)) {
      var section = type(strip("other", use, 0), remainder("lanes", 0));
      assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road, section));
      assertThrows(IllegalArgumentException.class, () -> CheckedStrips.read(section, 3));
    }
    for (var row :
        List.of(
            strip(
                Map.of(
                    "name",
                    new Name("posts"),
                    "use",
                    0,
                    "fixtures",
                    1,
                    "width",
                    1L,
                    "paint",
                    new Name("stone"))),
            strip(
                Map.of(
                    "name",
                    new Name("posts"),
                    "use",
                    1,
                    "fixtures",
                    1,
                    "paint",
                    new Name("stone"))),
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
                    "up",
                    1L,
                    "paint",
                    new Name("stone"))))) {
      assertThrows(
          RoadDeck.Refusal.class, () -> RoadDeck.lay(road, type(row, strip("lanes", 0, 2))));
    }
  }

  @Test
  void adviceNamesTheFixtureAndSettingOnlyForARequestedPartialWalk() {
    var road = road(13, LINE);
    var deck = RoadDeck.lay(road, street(0), Long.MAX_VALUE, null);
    var writes = new HashMap<Position, Write>();
    var slots = new HashMap<Name, List<SolvedSlotPoint>>();
    for (var column : deck.ownedColumns()) {
      if (column.station() != 0 || column.offset() != 5) {
        continue;
      }
      var at = column.at();
      var slab = new BlockState("sample:half_brick", Map.of());
      writes.put(new Position(at.x(), column.top(), at.z()), new Write(0, "walk", slab, slab));
      slots.put(
          new Name("walk_right"),
          List.of(
              new SolvedSlotPoint(
                  0,
                  new Position(at.x(), column.top() + 1, at.z()),
                  deck.path().cells(0).getFirst().facing())));
    }
    for (var fields :
        List.of(
            Map.of(new Name("slot"), word("walk")),
            Map.of(
                new Name("side"),
                word("both"),
                new Name("offset"),
                new DesignValue.IntegerValue(5)))) {
      var notice =
          RoadFixtureAdvice.notice(problem(road, fields), deck, slots, writes, List.of(street(1)));
      assertTrue(notice.contains("street") && notice.contains("posts"));
      assertTrue(notice.contains("width = 15"));
      assertTrue(
          notice.contains("slot = fixtures_left") && notice.contains("slot = fixtures_right"));
      assertTrue(
          notice.contains("fixtures = yes")
              && notice.contains("width = 1")
              && notice.contains("paint"));
    }
    var curb =
        Map.of(
            new Name("side"), word("right"), new Name("offset"), new DesignValue.IntegerValue(4));
    assertEquals(
        "", RoadFixtureAdvice.notice(problem(road, curb), deck, slots, writes, List.of(street(1))));
    assertEquals(
        "",
        RoadFixtureAdvice.notice(
            problem(road, Map.of(new Name("slot"), word("walk_left"))),
            deck,
            slots,
            writes,
            List.of(street(1))));
  }

  @Test
  void adviceRequiresAFullFootingOnEachSideWithoutMovingTheDrive() {
    var deck = RoadDeck.lay(road(13, LINE), street(0), Long.MAX_VALUE, null);
    var edged =
        type(
            strip("edge", 1, 1),
            walk("walk_left"),
            strip("curb_left", 1, 1),
            remainder("lanes", 0),
            strip("curb_right", 1, 1),
            walk("walk_right"),
            strip("outer", 1, 1));
    var oneSide =
        type(
            strip("edge", 1, 1),
            fixture("first", 1),
            walk("walk_left"),
            fixture("second", 1),
            strip("curb_left", 1, 1),
            remainder("lanes", 0),
            strip("curb_right", 1, 1),
            walk("walk_right"),
            strip("outer", 1, 1));
    var full = new BlockState("minecraft:stone", Map.of());
    var partial = new BlockState("minecraft:stone_slab", Map.of("type", "bottom"));
    var edgedDeck = RoadDeck.lay(road(15, LINE), edged, Long.MAX_VALUE, null);
    assertTrue(RoadFixtureAdvice.match(edgedDeck, oneSide, kit(Map.of("grass", full))).isEmpty());
    assertTrue(RoadFixtureAdvice.match(deck, street(1), kit(Map.of())).isEmpty());
    assertTrue(RoadFixtureAdvice.match(deck, street(1), kit(Map.of("grass", partial))).isEmpty());
    assertEquals(
        List.of(new Name("fixtures_left"), new Name("fixtures_right")),
        RoadFixtureAdvice.match(deck, street(1), kit(Map.of("grass", full))));
  }

  private static Kit kit(Map<String, BlockState> roles) {
    return (Kit)
        Proxy.newProxyInstance(
            Kit.class.getClassLoader(),
            new Class<?>[] {Kit.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "hasRole" -> roles.containsKey(((Name) args[0]).text());
                  case "role" -> roles.get(((Name) args[0]).text());
                  default -> throw new AssertionError(method);
                });
  }

  @Test
  void plainRoadsDoNotReadFixtureLinks() {
    var road = road(3, LINE);
    var deck = RoadDeck.lay(road, type(remainder("lanes", 0)));
    var problem =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (_, method, args) -> {
                  throw new AssertionError(method);
                });
    assertEquals("", RoadFixtureAdvice.notice(problem, deck, Map.of(), Map.of(), List.of()));
  }

  private static DesignValue word(String text) {
    return new DesignValue.Word(new Name(text));
  }

  private static Problem problem(Element road, Map<Name, DesignValue> fields) {
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" ->
                      Proxy.newProxyInstance(
                          Element.class.getClassLoader(),
                          new Class<?>[] {Element.class},
                          (_, read, _) -> {
                            if (!read.getName().equals("kitOrDefault")) {
                              throw new AssertionError(read);
                            }
                            return kit(
                                Map.of("grass", new BlockState("minecraft:grass_block", Map.of())));
                          });
                  case "incoming" -> {
                    var link = (DesignLink) args[0];
                    assertEquals(new Name("fixtures"), link.kind());
                    assertEquals(new Name("carries"), link.reference());
                    yield List.of(
                        new DesignRow(
                            link.component(),
                            link.kind(),
                            new Name("posts"),
                            link.reference(),
                            List.of(road.name()),
                            false,
                            fields));
                  }
                  default -> throw new AssertionError(method);
                });
  }
}
