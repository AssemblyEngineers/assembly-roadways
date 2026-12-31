package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

final class RoadSlotsTest {
  @Test
  void theThirteenWideGridKeepsBothWalksAndCurbs() {
    var offsets =
        RoadSlots.placeOffsets(
            List.of(
                strip("walk_left", Use.WALK, -6, 2),
                strip("curb_left", Use.EDGE, -4, 1),
                strip("lanes", Use.DRIVE, -3, 7),
                strip("curb_right", Use.EDGE, 4, 1),
                strip("walk_right", Use.WALK, 5, 2)));
    assertEquals(-5, offsets.get(new Name("walk_left")));
    assertEquals(5, offsets.get(new Name("walk_right")));
    assertEquals(-4, offsets.get(new Name("curb_left")));
    assertEquals(4, offsets.get(new Name("curb_right")));
  }

  @Test
  void bothWalksCanLieOnTheSameSideOfZero() {
    var offsets =
        RoadSlots.placeOffsets(
            List.of(
                strip("first", Use.WALK, -9, 2),
                strip("near", Use.EDGE, -7, 1),
                strip("lane", Use.DRIVE, -6, 3),
                strip("far", Use.EDGE, -3, 1),
                strip("second", Use.WALK, -2, 2),
                strip("verge", Use.EDGE, 0, 10)));
    assertEquals(-8, offsets.get(new Name("first")));
    assertEquals(-2, offsets.get(new Name("second")));
  }

  @Test
  void anInteriorWalkFacesTheCloserDriveOnEitherSide() {
    var first = strip("first", Use.DRIVE, -6, 1);
    var walk = strip("walk", Use.WALK, 1, 4);
    var last = strip("last", Use.DRIVE, 5, 2);
    assertEquals(3, RoadSlots.placeOffsets(List.of(first, walk, last)).get(walk.name()));
    var nearer = strip("nearer", Use.DRIVE, 0, 1);
    var farther = strip("farther", Use.DRIVE, 6, 1);
    assertEquals(2, RoadSlots.placeOffsets(List.of(nearer, walk, farther)).get(walk.name()));
  }

  @Test
  void equalDistancesKeepTheMiddleNearestTheLine() {
    var left = strip("left", Use.DRIVE, -2, 3);
    var walk = strip("walk", Use.WALK, 1, 4);
    var right = strip("right", Use.DRIVE, 5, 2);
    assertEquals(2, RoadSlots.placeOffsets(List.of(left, walk, right)).get(walk.name()));
    assertEquals(0, offset(Use.WALK, -2, 4));
    assertEquals(0, offset(Use.WALK, -1, 4));
  }

  @Test
  void oddWalksAndEdgesKeepTheirMiddle() {
    assertEquals(-4, offset(Use.WALK, -5, 3));
    assertEquals(4, offset(Use.WALK, 3, 3));
    assertEquals(0, offset(Use.EDGE, -1, 3));
    assertEquals(4, offset(Use.EDGE, 3, 2));
  }

  private static long offset(Use use, long start, long width) {
    var strip = strip("strip", use, start, width);
    return RoadSlots.placeOffsets(List.of(strip)).get(strip.name());
  }

  private static Strip strip(String name, Use use, long start, long width) {
    return new Strip(new Name(name), use, start, width, 1, new Name("stone"));
  }
}
