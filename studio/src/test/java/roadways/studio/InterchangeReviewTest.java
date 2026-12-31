package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.studio.api.Viewport;
import org.junit.jupiter.api.Test;

/// Read both published formats and keep historical arm identities separate from the fitted lines.
class InterchangeReviewTest {
  @Test
  void readsTheSameLinesAndProposalsWithOrWithoutNearSideHistory() {
    var first = InterchangePlan.fromFile(InterchangeStudioTest.plan(1), "valley");
    var second = InterchangePlan.fromFile(InterchangeStudioTest.plan(2), "valley");
    assertEquals(first, second);
    assertEquals(4, second.history().size());
    assertEquals(2, second.lines().size());
    assertEquals("Tightest curve 24 blocks", second.lines().getFirst().curve());
    assertEquals("Largest height change 10 blocks", second.lines().getFirst().rise());
    assertThrows(
        IllegalArgumentException.class,
        () -> InterchangePlan.fromFile(InterchangeStudioTest.plan(2), "another"));
    var side = InterchangeReview.side(second, "Proposed", "cad-role-4", new StringBuilder());
    assertEquals(10, side.primitives().size());
    assertTrue(side.primitives().stream().allMatch(Viewport.Line.class::isInstance));
  }

  @Test
  void refusesDamagedArmsEvenWithAValidChecksum() {
    for (int offset : List.of(656, 661, 671, 676)) {
      var file = InterchangeStudioTest.plan(2);
      var data = RoadDetail.payload(file);
      data.put(offset, (byte) 2);
      var checksum = new CRC32();
      checksum.update(data.duplicate().limit(data.limit() - 4));
      data.putInt(data.limit() - 4, (int) checksum.getValue());
      assertThrows(IllegalArgumentException.class, () -> InterchangePlan.fromFile(file, "valley"));
    }
  }
}
