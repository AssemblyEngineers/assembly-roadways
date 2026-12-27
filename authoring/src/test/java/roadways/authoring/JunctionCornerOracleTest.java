package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Use;

/// Exercise the same query across tile boundaries and compare it with unmerged square geometry.
final class JunctionCornerOracleTest {
  private static Position at(int x, int z) {
    return new Position(x, 64, z);
  }

  private static RoadDeck arm(String name, int x, int z, int travel) {
    return RoadDeck.lay(
        RoadMembers.element(name, Map.of("line", List.of(at(0, 0), at(x, z)), "width", 3L)),
        RoadMembers.type(
            RoadMembers.strip("left", 1, 1),
            RoadMembers.remainder("travel", travel),
            RoadMembers.strip("right", 1, 1)));
  }

  private static Set<Position> envelope(Use travel, RoadDeck... arms) {
    var result = new LinkedHashSet<Position>();
    for (var road : arms) {
      for (var column : road.columns()) {
        if (column.strip().use() == travel) {
          result.add(column.at());
        }
      }
    }
    return result;
  }

  private static void compare(Set<Position> cells, int radius, int x, int z) {
    var reference = new JunctionCornerOracle(cells, radius);
    var disk = new JunctionCornerDisk(cells, radius);
    for (int dz = -5; dz <= 5; dz++) {
      for (int dx = -5; dx <= 5; dx++) {
        var query = at(x + dx, z + dz);
        assertEquals(reference.adds(query), disk.adds(query), "Radius " + radius + " at " + query);
      }
    }
  }

  @Test
  void aNarrowSlantAgreesAcrossNegativeTileSeams() {
    var cells = envelope(Use.DRIVE, arm("east", 7, 0, 0), arm("slant", 7, 2, 0));
    for (int radius : List.of(1, 2, 3, 4)) {
      compare(cells, radius, 0, 0);
      var shifted = new LinkedHashSet<Position>();
      for (var cell : cells) {
        shifted.add(new Position(cell.x() - 7, 64, cell.z() - 8));
      }
      compare(shifted, radius, -7, -8);
    }
  }

  @Test
  void fiveWalkOnlyArmsKeepTheirEdgesOutsideTheTravelEnvelope() {
    var cells =
        envelope(
            Use.WALK,
            arm("east", 5, 0, 2),
            arm("north", 0, -5, 2),
            arm("west", -5, 0, 2),
            arm("southwest", -3, 4, 2),
            arm("southeast", 3, 4, 2));
    compare(cells, 2, 0, 0);
    compare(cells, 3, 0, 0);
  }

  @Test
  void aWalkOnlyCrossingRoundsTheWalkBandInTheActualOutline() {
    var path = RoadMembers.type(RoadMembers.remainder("walk", 2));
    var east =
        RoadDeck.lay(
            RoadMembers.element(
                "east", Map.of("line", List.of(at(-16, 0), at(16, 0)), "width", 3L)),
            path);
    var slant =
        RoadDeck.lay(
            RoadMembers.element(
                "slant", Map.of("line", List.of(at(-16, -16), at(16, 16)), "width", 3L)),
            path);
    var cells = envelope(Use.WALK, east, slant);
    var reference = new JunctionCornerOracle(cells, 4);
    var site = new Box(new Position(-40, 0, -40), new Position(40, 100, 40));
    var outline =
        JunctionOutline.lay(
            new Name("crossing"),
            at(0, 0),
            List.of(east.name(), slant.name()),
            4,
            List.of(east, slant),
            site,
            4);
    var walks = new LinkedHashSet<Position>();
    for (var column : outline.columns()) {
      if (column.strip().use() == Use.WALK) {
        walks.add(column.at());
      }
    }
    int added = 0;
    for (int x = -4; x <= 4; x++) {
      for (int z = -4; z <= 4; z++) {
        var query = at(x, z);
        if (!cells.contains(query)) {
          boolean expected = reference.adds(query);
          assertEquals(expected, walks.contains(query), query.toString());
          if (expected) {
            added++;
          }
        }
      }
    }
    assertTrue(added > 0);
  }

  @Test
  void anIncompleteTileFallsBackToTheExactSingleColumnSearch() {
    var cells = new LinkedHashSet<Position>();
    for (int i = -20; i <= 20; i++) {
      cells.add(at(i, 0));
      cells.add(at(0, i));
    }
    var polls = new AtomicInteger();
    var bounded = new JunctionCornerDisk(cells, 4, polls::incrementAndGet, 0);
    var cached = new JunctionCornerDisk(cells, 4, polls::incrementAndGet);
    var query = at(2, 2);
    assertFalse(cached.adds(query));
    polls.set(0);
    assertFalse(cached.adds(query));
    int warm = polls.get();
    polls.set(0);
    assertFalse(bounded.adds(query));
    assertTrue(polls.get() > warm);
    for (int x = -4; x <= 4; x++) {
      for (int z = -4; z <= 4; z++) {
        assertEquals(cached.adds(at(x, z)), bounded.adds(at(x, z)));
      }
    }
  }
}
