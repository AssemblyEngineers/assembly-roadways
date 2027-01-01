package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionStyle.Fitting;

/// An incomplete walked station with several possible exterior cells and an inner median.
final class JunctionFittingsTest {
  private static final Name MEETING = new Name("meeting");
  private static final Position CENTER = new Position(0, 64, 0);

  private static Kit kit() {
    return (Kit)
        Proxy.newProxyInstance(
            Kit.class.getClassLoader(),
            new Class<?>[] {Kit.class},
            (proxy, method, args) -> {
              if (method.getName().equals("role")) {
                return new BlockState("minecraft:stone", Map.of());
              }
              if (!method.getName().equals("part")) {
                throw new AssertionError(method);
              }
              var painter = (KitPainter) args[1];
              var part =
                  painter.paint(new Name("post"), new BlockState("minecraft:stone", Map.of()));
              return Map.of(new Position(0, 0, 0), part.orElseThrow());
            });
  }

  /// Give a single approach its walked columns. The edge at offset 3 belongs to another station.
  private static RoadPlacement place(boolean exterior) {
    var road =
        RoadDeck.lay(
            RoadMembers.road(11, List.of(new Position(-10, 64, 0), new Position(10, 64, 0))),
            type(
                strip("left", 2, 3),
                strip("first", 0, 2),
                strip("median", 1, 1),
                strip("second", 0, 2),
                strip("curb", 1, 1),
                remainder("walk", 2)));
    var style = new JunctionStyle(List.of(), List.of(new Fitting(new Name("post"), 1, 1)), 0);
    var arm = new Arm(road, 10, 1, 1);
    var surface = new HashMap<Position, Column>();
    for (var column : road.columns()) {
      if (column.station() == 11 && (column.offset() <= 2 || exterior && column.offset() > 3)) {
        surface.put(column.at(), Column.from(road, column));
      }
    }
    var outline = new JunctionOutline(MEETING, CENTER, 0, List.of(arm), surface, style);
    var limit = new JunctionLimit(MEETING, CENTER, () -> false);
    return new JunctionFittings(outline, kit(), limit, new HashMap<>()).place();
  }

  @Test
  void takesTheFirstAvailableExteriorOffsetAtTheRequestedStation() {
    assertEquals(List.of(new Position(1, 65, 4)), List.copyOf(place(true).fittings().keySet()));
  }

  @Test
  void doesNotMoveThePartOntoTheMedianOrTheOppositeSide() {
    var refused = assertThrows(RoadDeck.Refusal.class, () -> place(false));
    assertTrue(refused.getMessage().contains("Part post has no supporting column on road street"));
    assertTrue(refused.getMessage().contains("(1, 64, 0)"));
  }

  @Test
  void aPostOnAHalfWalkNeedsRoomBesideItsFullFooting() {
    for (long width : List.of(1L, 2L)) {
      var walk =
          strip(
              Map.of(
                  "name",
                  new Name("walk"),
                  "use",
                  2,
                  "width",
                  width,
                  "paint",
                  new Name("stone"),
                  "up",
                  new Rational(1, 2)));
      var road =
          RoadDeck.lay(
              RoadMembers.road(7, List.of(new Position(-10, 64, 0), new Position(10, 64, 0))),
              type(remainder("lane", 0), walk),
              Long.MAX_VALUE,
              null);
      var style = new JunctionStyle(List.of(), List.of(new Fitting(new Name("post"), 1, 1)), 0);
      var surface = new HashMap<Position, Column>();
      for (var column : road.columns()) {
        if (column.station() == 11) {
          surface.put(column.at(), Column.from(road, column));
        }
      }
      var outline =
          new JunctionOutline(MEETING, CENTER, 0, List.of(new Arm(road, 10, 1, 1)), surface, style);
      var placed =
          new JunctionFittings(
                  outline, kit(), new JunctionLimit(MEETING, CENTER, () -> false), new HashMap<>())
              .place();
      if (width == 1) {
        assertTrue(placed.fittings().isEmpty());
        assertTrue(placed.notices().getFirst().contains("to keep the walk"));
      } else {
        assertEquals(1, placed.fittings().size());
        var at = new Position(1, 65, 2);
        assertEquals("minecraft:stone", placed.parts().get(at).content().block());
        assertEquals(2, placed.parts().size());
      }
    }
  }
}
