package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Pointwise selection and merge over a shared column with mixed AEGS versions.
final class GroundFileTest {
  private static final Position LOW = new Position(-1, -1, 2);
  private static final Position HIGH = new Position(-1, 1, 2);
  private static final Position MIDDLE = new Position(-1, 0, 2);
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState WATER = new BlockState("minecraft:water", Map.of("level", "0"));
  private static final BlockState LEAF =
      new BlockState("minecraft:oak_leaves", Map.of("distance", "7"));
  private final ByteBuffer anchor = ByteBuffer.wrap(new byte[] {1});

  @Test
  void preservesLegacyWaterAndAnAppliedDebtWhenReplacingTheMiddleOfAColumn() {
    var original = debtAndWater();
    var history = GroundFile.read(original, anchor);
    assertEquals(original, history.encode(anchor));
    assertEquals(new GroundFile.Write(WATER, DIRT, null), history.write(LOW));
    assertEquals(new GroundFile.Write(AIR, STONE, AIR), history.write(HIGH));

    var low = history.subset(Set.of(LOW), true).encode(anchor);
    assertEquals(4, low.get(4));
    assertEquals(history.write(LOW), GroundFile.read(low, anchor).write(LOW));

    var added = GroundFile.read(middle(), anchor);
    var merged = history.merge(Set.of(MIDDLE), added);
    var next = ByteBuffer.wrap(new byte[] {2});
    var bytes = merged.encode(next);
    assertEquals(6, bytes.get(4));
    assertThrows(IllegalArgumentException.class, () -> GroundFile.read(bytes, anchor));
    var reopened = GroundFile.read(bytes, next);
    assertEquals(DIRT, reopened.original(LOW));
    assertEquals(AIR, reopened.original(MIDDLE));
    assertEquals(LEAF, reopened.original(HIGH));
    assertEquals(history.write(LOW), reopened.write(LOW));
    assertEquals(added.write(MIDDLE), reopened.write(MIDDLE));
    assertEquals(history.write(HIGH), reopened.write(HIGH));

    var withoutDebt = reopened.subset(Set.of(HIGH), false);
    assertNull(withoutDebt.write(HIGH));
    assertEquals(5, withoutDebt.encode(next).get(4));
  }

  @Test
  void rejectsAStateIndexOutsideThePaletteAndAnUnrelatedAppliedBlock() {
    var bytes = debtAndWater();
    assertThrows(
        IllegalArgumentException.class, () -> GroundFile.read(bytes, ByteBuffer.allocate(0)));
    var bad = header(6, DIRT, STONE);
    bad.word(1);
    bad.column(LOW);
    bad.word(1);
    bad.word(3);
    bad.word(0);
    bad.word(1);
    bad.word(-1);
    bad.word(1);
    bad.word(0);
    bad.word(2);
    assertThrows(IllegalArgumentException.class, () -> GroundFile.read(bad.finish(), anchor));
    assertThrows(IllegalArgumentException.class, () -> new GroundFile.Write(STONE, DIRT, AIR));
  }

  /// AEGS 6 with a source at the first elevation and an owed leaf at the last.
  private ByteBuffer debtAndWater() {
    var out = header(6, DIRT, LEAF, WATER, AIR, STONE);
    out.word(1);
    out.column(LOW);
    out.word(2);
    out.word(2);
    out.word(0);
    out.word(1);
    out.word(1);
    out.word(2);
    out.word(-1);
    out.word(2);
    out.word(0);
    out.word(-1);
    out.word(1);
    out.word(3);
    out.word(4);
    out.word(3);
    return out.finish();
  }

  /// A different capture of this column supplies only the middle cell's original.
  private ByteBuffer middle() {
    var out = header(5, AIR, STONE, DIRT);
    out.word(1);
    out.column(MIDDLE);
    out.word(1);
    out.word(3);
    out.word(0);
    out.word(1);
    out.word(0);
    out.word(1);
    out.word(2);
    return out.finish();
  }

  private GroundWire.Writer header(int version, BlockState... states) {
    var out = new GroundWire.Writer(0x41454753, version);
    out.bytes(RoadFiles.digest(anchor));
    out.word(-1);
    out.word(1);
    out.word(0);
    out.word(states.length);
    for (var state : states) {
      out.state(state);
    }
    return out;
  }
}
