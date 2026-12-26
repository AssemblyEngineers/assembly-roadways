package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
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
    var members = RoadMembers.road(3, line);
    var kit =
        (Kit)
            Proxy.newProxyInstance(
                Kit.class.getClassLoader(),
                new Class<?>[] {Kit.class},
                (_, method, args) ->
                    switch (method.getName()) {
                      case "name" -> new Name("sample");
                      case "hasRole" -> roles.contains(args[0]);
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
