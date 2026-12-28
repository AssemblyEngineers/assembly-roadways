package roadways;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;

/// A mismatched restoration target requires its own held placement immediately above.
class CoveredGroundTest {
  @Test
  void refusesDirtWithoutAnAdjacentHeldClaim() throws LoweringRefusal {
    var at = new Position(12, 66, 20);
    var above = CoveredGround.above(at);
    var stone = new BlockState("minecraft:stone", Map.of());
    var dirt = new BlockState("minecraft:dirt", Map.of());
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var returned = new Claim(at, 1, grass);
    var held = new Claim(above, 0, stone);
    var cells = new TreeMap<Position, Cell>();
    cells.put(at, new Cell(at, 2, "restore", stone, dirt));
    cells.put(above, new Cell(above, 0, "surface", stone, stone));

    var bytes = ByteBuffer.allocate(9);
    var crc = new CRC32();
    crc.update(bytes.array(), 0, 5);
    bytes.putInt(5, (int) crc.getValue());
    var wire = new RoadWire(bytes);
    CoveredGround.verifyClaims(List.of(returned, held), cells, wire);
    assertThrows(
        LoweringRefusal.class, () -> CoveredGround.verifyClaims(List.of(returned), cells, wire));
    cells.remove(above);
    assertThrows(
        LoweringRefusal.class,
        () -> CoveredGround.verifyClaims(List.of(returned, held), cells, wire));
  }

  @Test
  void checksTheOriginalAndThePlacement() {
    var at = new Position(12, 66, 20);
    var above = CoveredGround.above(at);
    var stone = new BlockState("minecraft:stone", Map.of());
    var dirt = new BlockState("minecraft:dirt", Map.of());
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var mycelium = new BlockState("minecraft:mycelium", Map.of("snowy", "false"));
    var restore = new Cell(at, 2, "restore", stone, dirt);
    var deck = new Cell(above, 0, "surface", stone, stone);

    assertTrue(CoveredGround.valid(grass, restore, deck));
    assertTrue(CoveredGround.valid(mycelium, restore, deck));
    assertFalse(CoveredGround.valid(stone, restore, deck));
    assertFalse(CoveredGround.valid(grass, restore, null));
    assertFalse(CoveredGround.valid(grass, restore, new Cell(above, 2, "restore", stone, stone)));
    var slab = new BlockState("minecraft:stone_slab", Map.of("type", "bottom"));
    assertTrue(CoveredGround.valid(grass, restore, new Cell(above, 0, "surface", stone, slab)));
    var air = new BlockState("minecraft:air", Map.of());
    assertFalse(CoveredGround.valid(grass, restore, new Cell(above, 1, "clear", stone, air)));
    var wrong =
        new Cell(at, 2, "restore", stone, new BlockState("minecraft:coarse_dirt", Map.of()));
    assertFalse(CoveredGround.valid(grass, wrong, deck));
  }
}
