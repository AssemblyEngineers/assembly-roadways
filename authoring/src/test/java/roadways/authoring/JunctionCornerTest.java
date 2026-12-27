package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Check the disk's open interior and its exact boundary independently of arm selection.
final class JunctionCornerTest {
  private static Position at(int x, int z) {
    return new Position(x, 64, z);
  }

  @Test
  void anAxisCrossingMatchesTheAnalyticTangentDiskInEveryQuadrant() {
    var cross = new LinkedHashSet<Position>();
    for (int i = -40; i <= 40; i++) {
      cross.add(at(0, i));
      cross.add(at(i, 0));
    }
    for (int radius = 1; radius <= 10; radius++) {
      var disk = new JunctionCornerDisk(cross, radius);
      for (int x = -12; x <= 12; x++) {
        for (int z = -12; z <= 12; z++) {
          int dx = Math.max(0, 2 * radius + 1 - 2 * Math.abs(x));
          int dz = Math.max(0, 2 * radius + 1 - 2 * Math.abs(z));
          boolean added = x != 0 && z != 0 && dx * dx + dz * dz >= 4 * radius * radius;
          assertEquals(added, disk.adds(at(x, z)), "Corner " + radius + " at " + at(x, z));
        }
      }
    }
  }

  @Test
  void aDiskFitsExactlyBetweenParallelEdgesButNotInANarrowerGap() {
    var wide = new LinkedHashSet<Position>();
    var narrow = new LinkedHashSet<Position>();
    for (int i = -20; i <= 20; i++) {
      wide.add(at(i, 0));
      wide.add(at(i, 9));
      narrow.add(at(i, 0));
      narrow.add(at(i, 8));
    }

    assertFalse(new JunctionCornerDisk(wide, 4).adds(at(0, 1)));
    assertFalse(new JunctionCornerDisk(wide, 4).adds(at(0, 8)));
    assertTrue(new JunctionCornerDisk(narrow, 4).adds(at(0, 1)));
    assertTrue(new JunctionCornerDisk(narrow, 4).adds(at(0, 7)));
  }

  @Test
  void theDiskCanPassAroundAnIsolatedCornerEvenWithTheLargestAllowedRadius() {
    var disk = new JunctionCornerDisk(Set.of(at(0, 0)), 33_554_432);
    assertFalse(disk.adds(at(1, 1)));
    assertFalse(disk.adds(at(1, 0)));
    assertFalse(disk.adds(at(-3, 4)));
  }

  @Test
  void intersectionsCompareIrrationalDistancesWithoutRounding() {
    var line = JunctionCornerPoint.cross(true, 2, 1, 15, 1);
    assertFalse(line.within(1, 1, 1, 1, 4));
    assertTrue(line.within(2, 2, 2, 2, 4));
    assertFalse(line.within(2, 2, 0, 0, 4));

    var pair = JunctionCornerPoint.cross(0, 0, 6, 0, 4, -1);
    assertFalse(pair.within(0, 0, 0, 0, 4));
    assertFalse(pair.within(6, 6, 0, 0, 4));
    assertFalse(pair.within(0, 0, 1, 1, 4));
    assertTrue(pair.within(0, 0, -1, -1, 4));
    assertTrue(pair.within(2, 2, -2, -2, 4));
    assertFalse(pair.within(2, 2, 2, 2, 4));
  }

  @Test
  void exteriorDistanceIsMeasuredToTheClosedSquare() {
    var field = new JunctionCornerField();
    field.add(at(0, 0), 3);
    assertEquals(1, field.nearest(at(1, 0)).distance());
    assertEquals(2, field.nearest(at(1, 1)).distance());
    assertEquals(34, field.nearest(at(-3, 2)).distance());
    field.add(at(0, 2), 1);
    assertEquals(1, field.nearest(at(1, 1)).station());
    field.add(at(2, 1), 5);
    assertEquals(5, field.nearest(at(1, 1)).station());
  }
}
