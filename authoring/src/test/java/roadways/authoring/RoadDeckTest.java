package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.road;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import earthworks.authoring.Line;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.SteppedHeights;

/// Check the finished deck independently of the station lookup and step placement.
final class RoadDeckTest {
  private static final List<Position> SIDES =
      List.of(
          new Position(1, 0, 0),
          new Position(-1, 0, 0),
          new Position(0, 0, 1),
          new Position(0, 0, -1));

  @Test
  void widthAdviceFitsAllFixedStripsAndAnOddRoad() {
    var line = List.of(new Position(0, 64, 0), new Position(12, 64, 0));
    var section = type(strip("first", 0, 4), remainder("middle", 0), strip("last", 2, 1));
    var refusal = assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road(5, line), section));
    assertTrue(refusal.getMessage().contains("odd number of at least 7"));
    assertEquals(
        List.of(4L, 2L, 1L),
        RoadDeck.lay(road(7, line), section).strips().stream().map(RoadDeck.Strip::width).toList());
  }

  @Test
  void widthAdviceHandlesImpossibleFixedTotalsWithoutOverflow() {
    var start = new Position(0, 64, 0);
    var section = type(strip("first", 0, Long.MAX_VALUE), strip("last", 2, 1));
    var refusal =
        assertThrows(
            RoadDeck.Refusal.class, () -> RoadStrips.read(new Name("street"), 5, section, start));
    assertTrue(refusal.getMessage().contains("9223372036854775808"));
    assertTrue(refusal.getMessage().contains("adjust the fixed widths"));
  }

  @Test
  void widthAdviceRespectsTheWalkedLinesHostBudget() {
    var line = List.of(new Position(0, 64, 0), new Position(12, 64, 0));
    for (long fixed : List.of(1_000_001L, 100_001L)) {
      var exact = type(strip("first", 0, fixed));
      var flexible = type(strip("first", 0, fixed - 1), remainder("last", 0));
      for (var section : List.of(exact, flexible)) {
        var refusal =
            assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road(5, line), section));
        assertTrue(refusal.getMessage().contains("reduce the fixed widths"));
        assertFalse(refusal.getMessage().contains("Set width"));
      }
    }
  }

  @Test
  void widthAdviceRespectsTheSiteSpanAndUnknownWalks() {
    var start = new Position(0, 64, 0);
    var line = List.of(start, new Position(5, 64, 0));
    var section = type(strip("first", 0, 7), remainder("last", 0));
    var narrow =
        assertThrows(RoadDeck.Refusal.class, () -> RoadDeck.lay(road(5, line), section, 6));
    var unknown =
        assertThrows(
            RoadDeck.Refusal.class, () -> RoadStrips.read(new Name("street"), 5, section, start));
    assertFalse(narrow.getMessage().contains("Set width"));
    assertFalse(unknown.getMessage().contains("Set width"));
  }

  @ParameterizedTest
  @ValueSource(ints = {3, 5, 7, 9, 11, 13, 15, 17, 19, 21})
  void coversEveryOffsetOnStraightSlantedAndTurningRoads(int width) {
    for (int rise : List.of(0, 5)) {
      var type = type(strip("bank", 1, 1), remainder("through", 0), strip("path", 2, 1));
      Position start = new Position(-36, 64, 0);
      Position corner = new Position(0, 64 + rise, 0);
      Position end = new Position(0, 64 + 2 * rise, 36);
      var straight = road(width, List.of(start, corner));
      var slant = road(width, List.of(start, new Position(-18, 64 + rise, 18)));
      var sharp = road(width, List.of(start, corner, end));
      var round = road(width, List.of(start, corner, end), 12L);

      for (var members : List.of(straight, slant, sharp, round)) {
        var deck = RoadDeck.lay(members, type);
        checkDeck(deck);
        assertEquals(rise == 0, deck.columns().stream().noneMatch(c -> c.step().isPresent()));
        for (Column column : deck.columns()) {
          Use expected = Use.DRIVE;
          if (column.offset() == -width / 2) {
            expected = Use.EDGE;
          } else if (column.offset() == width / 2) {
            expected = Use.WALK;
          }
          assertEquals(expected, column.strip().use(), column.at().toString());
        }
      }
    }
  }

  @Test
  void climbsOnASlantAroundABendNineWideWithTheCarriersSteps() {
    var corners =
        List.of(new Position(-24, 64, -24), new Position(0, 79, 0), new Position(-24, 94, 24));
    var road = road(9, corners, 8L);
    var type =
        type(Map.of("strips", List.of(remainder("way", 0)), "max_grade", new Rational(1, 3)));

    RoadDeck deck = RoadDeck.lay(road, type);
    var line = new Line(corners, List.of(0L, 8L, 0L));
    List<Position> walk = line.stations().stream().map(Path.Cell::at).toList();
    int corner = SteppedHeights.cornerStation(walk, corners, deck.radii(), 1, 0);
    int[] at = {0, corner, walk.size() - 1};
    long[] expected =
        SteppedHeights.place(
            walk, corners, at, List.of(SteppedHeights.Deck.nearest(walk, line.cells(9))), 1);

    assertEquals(List.of(0, corner, walk.size() - 1), deck.cornerStations());
    for (int i = 0; i < expected.length; i++) {
      assertEquals(expected[i], deck.stations().get(i).y(), "Station " + i);
    }
    checkDeck(deck);
    assertEquals(64, deck.stations().getFirst().y());
    assertEquals(94, deck.stations().getLast().y());
    assertTrue(deck.columns().stream().anyMatch(c -> tied(deck.stations(), c)));
  }

  @Test
  void placesTheExtraBlockAtBothEdgesOnARiseAndAFall() {
    var walk =
        strip(
            Map.of(
                "name",
                new Name("walk"),
                "use",
                2,
                "width",
                1L,
                "up",
                1L,
                "paint",
                new Name("brick")));
    var type =
        type(
            Map.of(
                "strips",
                List.of(walk, remainder("lanes", 0), strip("bank", 1, 1)),
                "step",
                new Name("half"),
                "rank",
                -4L));
    var road =
        road(5, List.of(new Position(0, 64, 0), new Position(6, 65, 0), new Position(12, 64, 0)));

    var deck = RoadDeck.lay(road, type);

    assertEquals(new Name("half"), deck.stepRole());
    assertEquals(-4, deck.rank());
    assertEquals(List.of(0, 6, 12), deck.cornerStations());
    assertEquals(List.of(1L, 3L, 1L), deck.strips().stream().map(RoadDeck.Strip::width).toList());
    assertEquals(10, deck.columns().stream().filter(c -> c.step().isPresent()).count());
    for (Column column : deck.columns()) {
      long x = column.at().x();
      long z = column.at().z();
      assertEquals(z, column.offset());
      assertEquals(x < 3 || x > 9 ? 64 : 65, column.at().y());
      Optional<Position> expected = Optional.empty();
      if (x == 2 || x == 10) {
        expected = Optional.of(new Position(x, z == -2 ? 66 : 65, z));
      }
      assertEquals(expected, column.step());
    }
  }

  @Test
  void usesTheEarlierOfEquallyNearStationsAcrossAHeightChange() {
    var road = road(3, List.of(new Position(2, 64, 2), new Position(7, 65, 7)));
    var type = type(remainder("footway", 2));

    RoadDeck deck = RoadDeck.lay(road, type);

    assertEquals(11, deck.stations().size());
    assertEquals(64, deck.stations().get(4).y());
    assertEquals(65, deck.stations().get(5).y());
    assertEquals(new Name("step"), deck.stepRole());
    assertEquals(0, deck.rank());
    checkDeck(deck);
    assertTrue(deck.columns().stream().anyMatch(c -> tied(deck.stations(), c)));
  }

  @Test
  void aPeerAndTheRoadGiveTheSameColumnsForTheSameMembers() {
    var line = List.of(new Position(-30, 64, 0), new Position(0, 69, 0), new Position(12, 72, 12));
    var first = RoadDeck.lay(road(7, line, 5L), type(strip("edge", 1, 2), remainder("path", 2)));
    var second = RoadDeck.lay(road(7, line, 5L), type(strip("edge", 1, 2), remainder("path", 2)));

    assertEquals(first.corners(), second.corners());
    assertEquals(first.radii(), second.radii());
    assertEquals(first.cornerStations(), second.cornerStations());
    assertEquals(first.stations(), second.stations());
    assertEquals(first.columns(), second.columns());
  }

  /// Compare all columns to the walked band, and every station choice to a full search.
  private static void checkDeck(RoadDeck deck) {
    List<Path.BandCell> band = new Line(deck.corners(), deck.radii()).cells(deck.width());
    assertEquals(band.size(), deck.columns().size());
    var columns = new HashMap<Position, Column>();
    for (int i = 0; i < band.size(); i++) {
      Column column = deck.columns().get(i);
      Position plan = band.get(i).at();
      assertEquals(plan, new Position(column.at().x(), 0, column.at().z()));
      assertEquals(band.get(i).across(), column.offset());
      assertEquals(nearest(deck.stations(), plan), column.station(), plan.toString());
      assertEquals(deck.stations().get(column.station()).y(), column.at().y());
      assertEquals(null, columns.put(plan, column));
    }

    for (Column column : deck.columns()) {
      checkFaces(columns, column);
    }
    checkConnected(columns);
  }

  private static int nearest(List<Position> stations, Position plan) {
    int best = 0;
    for (int i = 1; i < stations.size(); i++) {
      if (distance(stations.get(i), plan) < distance(stations.get(best), plan)) {
        best = i;
      }
    }
    return best;
  }

  private static boolean tied(List<Position> stations, Column column) {
    long best = distance(stations.get(column.station()), column.at());
    for (int i = column.station() + 1; i < stations.size(); i++) {
      if (stations.get(i).y() != column.at().y()
          && distance(stations.get(i), column.at()) == best) {
        return true;
      }
    }
    return false;
  }

  private static long distance(Position a, Position b) {
    long dx = a.x() - b.x();
    long dz = a.z() - b.z();
    return dx * dx + dz * dz;
  }

  /// Check both sides of each step, including the outermost columns. A low column has exactly one
  /// step even when it faces two higher columns.
  private static void checkFaces(Map<Position, Column> columns, Column column) {
    Position at = column.at();
    boolean low = false;
    for (Position side : SIDES) {
      Column other = columns.get(new Position(at.x() + side.x(), 0, at.z() + side.z()));
      if (other != null) {
        long rise = other.at().y() - at.y();
        assertTrue(Math.abs(rise) <= 1, at + " beside " + other.at());
        low |= rise == 1;
      }
    }
    assertEquals(low, column.step().isPresent(), at.toString());
    if (low) {
      assertEquals(
          new Position(at.x(), at.y() + column.strip().up() + 1, at.z()), column.step().get());
    }
  }

  /// A deck is one continuous walk of shared sides, including all its edges.
  private static void checkConnected(Map<Position, Column> columns) {
    var unvisited = new HashMap<>(columns);
    var queue = new ArrayDeque<Position>();
    queue.add(columns.keySet().iterator().next());
    while (!queue.isEmpty()) {
      Position at = queue.remove();
      if (unvisited.remove(at) != null) {
        for (Position side : SIDES) {
          queue.add(new Position(at.x() + side.x(), 0, at.z() + side.z()));
        }
      }
    }
    assertTrue(unvisited.isEmpty(), unvisited.keySet().toString());
  }
}
