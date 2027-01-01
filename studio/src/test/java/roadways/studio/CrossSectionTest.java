package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/// Preview the same fixed rows and half-block walk as the road solver.
final class CrossSectionTest {
  private static Design.Block section(int width, String fixtures) {
    return Design.blocks(
            """
            road_type local {
              strips = [
                { name = lane use = drive paint = paving },
                { name = posts use = edge fixtures = %s width = %d paint = grass },
                { name = walk use = walk width = 2 up = 1/2 paint = brick }
              ]
            }
            """
                .formatted(fixtures, width))
        .getFirst();
  }

  @Test
  void disabledRowsLeaveNoStrokeAndTheSlabOccupiesOneCell() {
    var disabled = CrossSection.of(section(0, "yes"), 7).orElseThrow();
    assertEquals(
        List.of(5L, 2L), disabled.strips().stream().map(CrossSection.Strip::width).toList());
    assertEquals(1, disabled.strips().getLast().rise());
    var enabled = CrossSection.of(section(1, "yes"), 7).orElseThrow();
    assertEquals(
        List.of(4L, 1L, 2L), enabled.strips().stream().map(CrossSection.Strip::width).toList());
    assertTrue(CrossSection.of(section(0, "no"), 7).isEmpty());
  }
}
