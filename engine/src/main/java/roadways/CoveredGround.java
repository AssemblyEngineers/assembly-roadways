package roadways;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;

/// A yielding restoration may temporarily leave dirt directly beneath a held placement. The
/// keeper's claim retains the full original for the first solve that opens the cell.
public final class CoveredGround {
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());

  private CoveredGround() {}

  /// Only these originals can turn into plain dirt under a deck.
  public static boolean changesUnderCover(BlockState original) {
    return original.block().equals("minecraft:grass_block")
        || original.block().equals("minecraft:mycelium");
  }

  /// Match the exact substitute, including its empty property list.
  public static boolean temporary(BlockState original, BlockState target) {
    return changesUnderCover(original) && DIRT.equals(target);
  }

  /// A covered return requires a placement in the same column, one block higher.
  public static Position above(Position at) {
    return new Position(at.x(), at.y() + 1, at.z());
  }

  /// Claims are ordered by x, z and then y, so the cover must be the very next claim.
  static void verifyClaims(List<Claim> claims, TreeMap<Position, Cell> cells, RoadWire wire)
      throws LoweringRefusal {
    for (int index = 0; index < claims.size(); index++) {
      var claim = claims.get(index);
      var cell = cells.get(claim.at());
      if (cell != null && claim.holding() == 1 && !claim.original().equals(cell.target())) {
        var next = index + 1 < claims.size() ? claims.get(index + 1) : null;
        var above = above(cell.at());
        if (next == null
            || next.holding() != 0
            || !above.equals(next.at())
            || !valid(claim.original(), cell, cells.get(above))) {
          throw wire.invalid("restored original");
        }
      }
    }
  }

  /// Verify the alternate target against the actual placement, never a clearance or restoration.
  static boolean valid(BlockState original, Cell cell, @Nullable Cell cover) {
    return temporary(original, cell.target())
        && cover != null
        && cover.action() == 0
        && !cover.target().block().equals("minecraft:air")
        && cover.at().equals(above(cell.at()));
  }
}
