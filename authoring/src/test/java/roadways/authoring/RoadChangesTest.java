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

  @Test
  void repeatsOnlyTheExactGuardedReturnOfTheOriginalByItsKeeper() {
    var grass = new BlockState("minecraft:grass", Map.of());
    var prior = new RoadEvidence.Restoration(grass, AIR);
    var repeat = new Write(2, "restore", AIR, grass);
    var saved = new Witness(KEEPER, null, grass, grass, AIR, null, null, null, null, true);
    assertTrue(prior.repeats(KEEPER, saved, repeat));
    assertFalse(prior.repeats(WRITER, saved, repeat));
    assertFalse(prior.repeats(KEEPER, saved, null));
    assertFalse(prior.repeats(KEEPER, saved, new Write(2, "restore", STONE, grass)));
    assertFalse(prior.repeats(KEEPER, saved, new Write(2, "restore", AIR, STONE)));
    assertFalse(prior.repeats(KEEPER, saved, new Write(0, "walk", AIR, grass)));
    var foreign = new Witness(KEEPER, WRITER, grass, grass, AIR, null, null, null, null, true);
    assertFalse(prior.repeats(KEEPER, foreign, repeat));
    var changed = new Witness(KEEPER, null, grass, grass, STONE, null, null, null, null, true);
    assertFalse(prior.repeats(KEEPER, changed, repeat));
  }

  @Test
  void repeatsTurnedSoilOnlyUnderTheTransferredPredecessor() {
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = new BlockState("minecraft:dirt", Map.of());
    var soil = new Witness(KEEPER, null, grass, grass, dirt, null, null, null, null, true);
    var cover = new Witness(WRITER, null, AIR, AIR, STONE, null, KEEPER, WRITER, STONE, true);

    assertTrue(soil.coveredSoilBy(KEEPER, dirt, cover, STONE, KEEPER));
    assertFalse(soil.coveredSoilBy(KEEPER, dirt, cover, STONE, null));
    assertFalse(soil.coveredSoilBy(KEEPER, dirt, cover, STONE, WRITER));
    assertFalse(soil.coveredSoilBy(KEEPER, dirt, cover, AIR, KEEPER));
    assertFalse(soil.coveredSoilBy(KEEPER, dirt, cover, dirt, KEEPER));
    assertFalse(soil.coveredSoilBy(WRITER, dirt, cover, STONE, KEEPER));
    var missing = new Witness(WRITER, null, AIR, AIR, STONE, null, null, null, null, true);
    assertFalse(soil.coveredSoilBy(KEEPER, dirt, missing, STONE, KEEPER));
    var changed = new Witness(KEEPER, null, grass, grass, STONE, null, null, null, null, true);
    assertFalse(changed.coveredSoilBy(KEEPER, dirt, cover, STONE, KEEPER));
  }

  @Test
  void returningAirNeedsTheKeepersExactFormerPavingWithoutADebtOrTransfer() {
    var restored = new Witness(KEEPER, null, AIR, AIR, STONE, null, null, null, null, false);
    assertTrue(restored.returnedAirBy(KEEPER, STONE));
    assertFalse(restored.returnedAirBy(WRITER, STONE));
    assertFalse(restored.returnedAirBy(KEEPER, null));
    assertFalse(restored.returnedAirBy(KEEPER, AIR));
    var transfer = new Witness(KEEPER, null, AIR, AIR, STONE, null, WRITER, KEEPER, STONE, false);
    assertFalse(transfer.returnedAirBy(KEEPER, STONE));
    var ongoing = new Witness(KEEPER, KEEPER, AIR, AIR, STONE, null, null, null, null, false);
    assertFalse(ongoing.returnedAirBy(KEEPER, STONE));
  }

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
  void onlyTheKeepersClearCanReceiveARaisedLayerAboveADifferentWriter() {
    var grass = new BlockState("minecraft:grass", Map.of());
    var clear = new Witness(KEEPER, KEEPER, grass, AIR, AIR, null, null, null, null, false);
    assertTrue(RoadHandover.pairedClear(clear, lower(STONE), BASE));
    assertFalse(RoadHandover.pairedClear(clear, lower(STONE), null));
    var unrelated = new Witness(KEEPER, WRITER, grass, AIR, AIR, null, null, null, null, false);
    assertFalse(RoadHandover.pairedClear(unrelated, lower(STONE), BASE));
    var top = new Witness(KEEPER, KEEPER, UPPER, AIR, AIR, null, null, null, null, false);
    assertTrue(RoadHandover.pairedClear(top, lower(LOWER), BASE));
    assertFalse(RoadHandover.pairedClear(top, lower(STONE), BASE));
  }

  @Test
  void aKeeperCanRaiseItsClearedWalkBeforeTheAirGuardIsRecorded() {
    var grass = new BlockState("minecraft:grass", Map.of());
    var clear = new Witness(KEEPER, KEEPER, grass, AIR, STONE, null, null, null, null, false);
    assertTrue(RoadHandover.pairedClear(clear, lower(STONE), BASE));
    assertFalse(RoadHandover.pairedClear(clear, lower(STONE), null));
    var wet = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true"));
    var flooded = new Witness(KEEPER, KEEPER, grass, AIR, wet, null, null, null, null, false);
    assertFalse(RoadHandover.pairedClear(flooded, lower(STONE), BASE));
    var foreign = new Witness(KEEPER, WRITER, grass, AIR, STONE, null, null, null, null, false);
    assertFalse(RoadHandover.pairedClear(foreign, lower(STONE), BASE));
  }

  @Test
  void onlyDrySinglePlantsOrMatchingPairsCanStayUnderClearance() {
    var base = lower(STONE);
    assertTrue(RoadHandover.clearancePlant(new BlockState("minecraft:grass", Map.of()), base));
    assertFalse(RoadHandover.clearancePlant(UPPER, base));
    assertFalse(RoadHandover.clearancePlant(UPPER, null));
    for (var id : java.util.List.of("oak_leaves", "oak_log", "stone", "tall_seagrass")) {
      assertFalse(RoadHandover.clearancePlant(new BlockState("minecraft:" + id, Map.of()), base));
    }
    var wet = new BlockState("minecraft:grass", Map.of("waterlogged", "true"));
    assertFalse(RoadHandover.clearancePlant(wet, base));
  }

  @Test
  void originalPairAboveTheDeckNeedsBothMatchingDryHeldHalves() {
    var bottom = new Witness(KEEPER, WRITER, LOWER, AIR, AIR, null, null, null, null, true);
    assertTrue(RoadHandover.heldPair(bottom, upper(AIR)));
    assertTrue(RoadHandover.heldPair(lower(LOWER), upper(UPPER)));
    assertFalse(RoadHandover.heldPair(bottom, null));
    assertFalse(RoadHandover.heldPair(null, upper(AIR)));
    assertFalse(RoadHandover.heldPair(bottom, upper(STONE)));
    var changed = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    var unmatched = new Witness(KEEPER, WRITER, changed, AIR, AIR, null, null, null, null, true);
    assertFalse(RoadHandover.heldPair(bottom, unmatched));
    var foreign = new Witness(KEEPER, KEEPER, UPPER, AIR, AIR, null, null, null, null, true);
    assertFalse(RoadHandover.heldPair(bottom, foreign));
    var wet = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true"));
    var flooded = new Witness(KEEPER, WRITER, LOWER, wet, LOWER, null, null, null, null, true);
    assertFalse(RoadHandover.heldPair(flooded, upper(AIR)));
  }

  @Test
  void aFormerWalkBuilderCanExplainOnlyTheKeepersLowerClearOfAMatchingPair() {
    var lower =
        new Witness(KEEPER, KEEPER, LOWER, AIR, STONE, null, null, null, null, true, WRITER);
    var upper = new Witness(KEEPER, KEEPER, UPPER, AIR, AIR, null, null, null, null, true);
    assertTrue(RoadHandover.heldPair(lower, upper));
    assertFalse(RoadHandover.heldPair(lower, upper(AIR)));
    var wet = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true"));
    var flooded =
        new Witness(KEEPER, KEEPER, LOWER, AIR, wet, null, null, null, null, true, WRITER);
    assertFalse(RoadHandover.heldPair(flooded, upper));
    var debt = new Witness(KEEPER, KEEPER, LOWER, AIR, STONE, AIR, null, null, null, true, WRITER);
    assertFalse(RoadHandover.heldPair(debt, upper));
    var observed =
        new Witness(KEEPER, KEEPER, UPPER, AIR, STONE, null, null, null, null, true, WRITER);
    assertFalse(RoadHandover.heldPair(lower, observed));
    var unrelated =
        new Witness(KEEPER, KEEPER, LOWER, AIR, AIR, null, null, null, null, true, WRITER);
    assertFalse(RoadHandover.heldPair(unrelated, upper));
  }

  @Test
  void departingWalkCanPassItsGuardOnlyWithBothOriginalAirClears() {
    var bottom = new Witness(KEEPER, WRITER, LOWER, AIR, STONE, null, null, null, null, false);
    var top = upper(AIR);
    assertFalse(RoadHandover.heldPair(bottom, top));
    assertTrue(RoadHandover.heldPair(bottom, top, true));
    assertFalse(RoadHandover.heldPair(bottom, upper(STONE), true));

    var changed = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    var unmatched = new Witness(KEEPER, WRITER, changed, AIR, AIR, null, null, null, null, false);
    assertFalse(RoadHandover.heldPair(bottom, unmatched, true));
    var wet = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true"));
    var flooded = new Witness(KEEPER, WRITER, LOWER, AIR, wet, null, null, null, null, false);
    assertFalse(RoadHandover.heldPair(flooded, top, true));
    var indexed =
        new Witness(KEEPER, WRITER, LOWER, AIR, STONE, null, null, null, null, false, WRITER);
    assertFalse(RoadHandover.heldPair(indexed, top, true));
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
