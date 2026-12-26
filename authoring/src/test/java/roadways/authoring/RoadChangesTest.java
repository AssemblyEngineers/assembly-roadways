package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadMeeting.Witness;
import roadways.authoring.RoadWriter.Write;

/// A previous upper clear can be considered only with the exact earlier pair and its new base.
final class RoadChangesTest {
  private static final Name KEEPER = new Name("lane");
  private static final Name WRITER = new Name("meeting");
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState LOWER = plant("lower");
  private static final BlockState UPPER = plant("upper");
  private static final Write BASE = new Write(0, "walk", STONE, STONE);

  private static BlockState plant(String half) {
    return new BlockState("minecraft:tall_grass", Map.of("half", half));
  }

  private static Witness upper(BlockState guard) {
    return new Witness(KEEPER, WRITER, UPPER, AIR, guard, null, null, null, null, false);
  }

  private static Witness lower(BlockState original) {
    return new Witness(KEEPER, WRITER, original, STONE, STONE, null, null, null, null, false);
  }

  @Test
  void recognizesOnlyTheOriginalClearOrItsRepeatedAirGuard() {
    assertTrue(RoadHandover.pairedClear(upper(UPPER), lower(LOWER), BASE));
    assertTrue(RoadHandover.pairedClear(upper(AIR), lower(LOWER), BASE));
    assertFalse(RoadHandover.pairedClear(upper(STONE), lower(LOWER), BASE));
    assertFalse(RoadHandover.pairedClear(upper(AIR), lower(LOWER), null));
    assertFalse(
        RoadHandover.pairedClear(upper(AIR), lower(LOWER), new Write(1, "clear", STONE, AIR)));
    assertFalse(
        RoadHandover.pairedClear(upper(AIR), lower(LOWER), new Write(0, "walk", AIR, STONE)));
  }

  @Test
  void refusesMismatchedWetOrUnpairedGround() {
    var upper = upper(AIR);
    assertFalse(RoadHandover.pairedClear(upper, lower(UPPER), BASE));
    assertFalse(RoadHandover.pairedClear(upper, lower(STONE), BASE));
    var fern = new BlockState("minecraft:large_fern", Map.of("half", "lower"));
    assertFalse(RoadHandover.pairedClear(upper, lower(fern), BASE));
    var wet =
        new BlockState("minecraft:tall_grass", Map.of("half", "lower", "waterlogged", "true"));
    assertFalse(RoadHandover.pairedClear(upper, lower(wet), BASE));
    var foreign =
        new Witness(KEEPER, new Name("west"), LOWER, STONE, STONE, null, null, null, null, false);
    assertFalse(RoadHandover.pairedClear(upper, foreign, BASE));
  }

  @Test
  void refusesCompetingEvidenceOrRetirement() {
    var observed =
        new Witness(KEEPER, WRITER, UPPER, AIR, AIR, null, null, null, null, false, KEEPER);
    var transferred =
        new Witness(KEEPER, WRITER, UPPER, AIR, AIR, null, KEEPER, WRITER, AIR, false);
    var retired = new Witness(KEEPER, WRITER, UPPER, AIR, AIR, null, null, null, null, true);
    for (var upper : java.util.List.of(observed, transferred, retired)) {
      assertFalse(RoadHandover.pairedClear(upper, lower(LOWER), BASE));
    }
  }
}
