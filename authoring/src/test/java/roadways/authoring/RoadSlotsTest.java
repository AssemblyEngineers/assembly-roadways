package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.assemblyengine.extension.api.Name;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

final class RoadSlotsTest {
  @Test
  void evenWalksChooseTheMiddleNearestTheLine() {
    assertEquals(-5, offset(Use.WALK, -6, 2));
    assertEquals(5, offset(Use.WALK, 5, 2));
    assertEquals(-3, offset(Use.WALK, -5, 4));
    assertEquals(3, offset(Use.WALK, 2, 4));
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
    return RoadSlots.placeOffset(
        new Strip(new Name("strip"), use, start, width, 1, new Name("stone")));
  }
}
