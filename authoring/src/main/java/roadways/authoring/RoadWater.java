package roadways.authoring;

import earthworks.authoring.VanillaTraits;
import org.assemblyengine.extension.api.space.BlockState;

/// Water contact in the finished road. The authoring API exposes block states, so use their
/// waterlogging and shape properties for the faces that can close a horizontal passage.
final class RoadWater {
  private RoadWater() {}

  static boolean canReceive(BlockState state) {
    return RoadCheck.air(state)
        || (!state.property("type", "").equals("double")
            && (state.property("waterlogged", "").equals("false")
                || VanillaTraits.waterloggable().contains(state.block())));
  }

  /// A source can form over another source or over solid material. Flowing water, other fluids,
  /// vegetation that washes away and open space cannot support it.
  static boolean supportsSource(BlockState below) {
    var level = RoadCheck.waterLevel(below);
    if (level != null) {
      return level.equals("0");
    }

    var id = below.block();
    return !RoadCheck.air(below)
        && !id.equals("minecraft:lava")
        && !VanillaTraits.foliage().contains(id)
        && !id.equals("minecraft:vine")
        && !id.endsWith("_torch")
        && !id.endsWith("_rail")
        && !id.equals("minecraft:rail");
  }

  /// Each horizontal face has a lower and an upper half. Water needs a common opening on the two
  /// sides. A stair can also close an entire face with its raised side.
  static boolean letsWaterIn(BlockState target, BlockState source, String towardSource) {
    return (openHalves(target, towardSource) & openHalves(source, opposite(towardSource))) != 0;
  }

  static boolean openFace(BlockState state, String direction) {
    return openHalves(state, direction) != 0;
  }

  private static int openHalves(BlockState state, String face) {
    var id = state.block();
    if (id.endsWith("_slab")) {
      return switch (state.property("type", "bottom")) {
        case "bottom" -> 2;
        case "top" -> 1;
        default -> 0;
      };
    }
    if (id.endsWith("_stairs")) {
      var facing = state.property("facing", "north");
      var shape = state.property("shape", "straight");
      if (shape.startsWith("outer_")) {
        return 3;
      }
      if (face.equals(facing) || innerSide(shape, facing, face)) {
        return 0;
      }
      return state.property("half", "bottom").equals("bottom") ? 2 : 1;
    }
    return 3;
  }

  private static boolean innerSide(String shape, String facing, String face) {
    var left =
        switch (facing) {
          case "north" -> "west";
          case "west" -> "south";
          case "south" -> "east";
          default -> "north";
        };
    return shape.equals("inner_left") && face.equals(left)
        || shape.equals("inner_right") && face.equals(opposite(left));
  }

  private static String opposite(String direction) {
    return switch (direction) {
      case "north" -> "south";
      case "south" -> "north";
      case "east" -> "west";
      case "west" -> "east";
      default -> throw new IllegalArgumentException(direction);
    };
  }
}
