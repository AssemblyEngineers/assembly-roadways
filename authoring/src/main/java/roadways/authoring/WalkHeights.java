package roadways.authoring;

import java.math.BigDecimal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadCheck.WalkingSurface;

/// Measure lips at a shared face in half-sixteenths. A bottom stair has a half-height tread and a
/// full-height tread. The high side is the direction it faces.
final class WalkHeights {
  private WalkHeights() {}

  /// A meeting step needs a full supporting top and a half-block entry. An unknown peer keeps the
  /// nominal reservation until it has supplied a surface.
  static boolean canStep(Position base, Position toward, BlockState below, BlockState step) {
    if (below == null) {
      return true;
    }
    if (step == null
        || !RoadConnections.walkableBlock(below)
        || RoadMaterials.walkingHeight(below) != 16
        || below.block().endsWith("_stairs") && !below.property("half", "bottom").equals("top")) {
      return false;
    }
    if (RoadMaterials.walkingHeight(step) == 8) {
      return RoadConnections.walkableBlock(step);
    }
    if (!step.block().endsWith("_stairs") || step.property("half", "bottom").equals("top")) {
      return false;
    }
    var top = new Position(base.x(), base.y() + 1, base.z());
    var stair = RoadCheck.walkingSurface(top, step, below);
    var from = new Position(2 * base.x() - toward.x(), base.y(), 2 * base.z() - toward.z());
    return lip(stair, from, -1) == top.y() * 32 + 16 && lip(stair, toward, -1) == top.y() * 32 + 32;
  }

  /// A player can step half a block. Keep the one-block tolerance used by the separate drive and
  /// hanging-route checks out of this comparison.
  static boolean passable(long first, long second) {
    return Math.abs(first - second) <= 16;
  }

  static String blocks(long height) {
    return BigDecimal.valueOf(height)
        .divide(BigDecimal.valueOf(32))
        .stripTrailingZeros()
        .toPlainString();
  }

  /// For stairs, sample the tread on the approach side. Across a side face the player can reach
  /// either tread. The caller compares the two halves of that face separately.
  static long lip(WalkingSurface surface, Position toward, int half) {
    var state = surface.state();
    if (state == null
        || !state.block().endsWith("_stairs")
        || state.property("half", "bottom").equals("top")) {
      return surface.height();
    }

    var at = surface.at();
    long dx = toward.x() - at.x();
    long dz = toward.z() - at.z();
    int x = dx == 0 ? half : (int) dx;
    int z = dz == 0 ? half : (int) dz;
    String facing = state.property("facing", "north");
    boolean front = faces(facing, x, z);
    boolean left =
        switch (facing) {
          case "north" -> x < 0;
          case "south" -> x > 0;
          case "east" -> z < 0;
          default -> z > 0;
        };
    boolean high =
        switch (state.property("shape", "straight")) {
          case "inner_left" -> front || left;
          case "inner_right" -> front || !left;
          case "outer_left" -> front && left;
          case "outer_right" -> front && !left;
          default -> front;
        };
    return at.y() * 32 + (high ? 32 : 16);
  }

  private static boolean faces(String facing, int x, int z) {
    return switch (facing) {
      case "north" -> z < 0;
      case "south" -> z > 0;
      case "east" -> x > 0;
      default -> x < 0;
    };
  }
}
