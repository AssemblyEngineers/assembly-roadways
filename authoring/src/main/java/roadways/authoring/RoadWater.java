package roadways.authoring;

import earthworks.authoring.VanillaTraits;
import org.assemblyengine.extension.api.space.BlockState;

/// Water contact in the finished road. The authoring API exposes block states, so use their
/// waterlogging and shape properties for the faces that can close a horizontal passage.
final class RoadWater {
  private RoadWater() {}

  static boolean canReceive(BlockState state) {
    return !state.property("type", "").equals("double")
        && (state.property("waterlogged", "").equals("false")
            || VanillaTraits.waterloggable().contains(state.block()));
  }

  /// A source can form over another source or over solid material. Flowing water, other fluids,
  /// vegetation that washes away and open space cannot support it.
  static boolean supportsSource(BlockState below) {
    var level = RoadCheck.waterLevel(below);
    if (level != null) {
      return level.equals("0");
    }

    var id = below.block();
    if (RoadMaterials.slenderSupport(id)) {
      return true;
    }
    return !RoadMaterials.washesAway(below)
        && !VanillaTraits.foliage().contains(id)
        && !id.endsWith("_rail")
        && !id.equals("minecraft:rail");
  }

  /// A level-seven stream is spent sideways. Falling water has the strength of a full cell, and a
  /// waterlogged block supplies a source only through an opening on that side.
  static boolean feedsSide(BlockState state, String towardSource) {
    var level = RoadCheck.waterLevel(state);
    return level != null && !level.equals("7") && openFace(state, opposite(towardSource));
  }

  /// A hole below a stream can already hold water or admit the next fall. A slab or a closed
  /// trapdoor across the top of that cell keeps the water from entering from above.
  static boolean openFromAbove(BlockState state) {
    var id = state.block();
    if (id.endsWith("_slab")) {
      return state.property("type", "bottom").equals("bottom");
    }
    if (id.endsWith("_stairs")) {
      return state.property("half", "bottom").equals("bottom");
    }
    if (id.endsWith("_trapdoor")) {
      return state.property("open", "false").equals("true")
          || state.property("half", "bottom").equals("bottom");
    }
    return !VanillaTraits.leaves().contains(id) && !id.equals("minecraft:mangrove_roots");
  }

  /// Water can fall from any level. A waterlogged part can hold it back with a closed underside.
  static boolean feedsBelow(BlockState state) {
    return RoadCheck.waterLevel(state) != null && openFromBelow(state);
  }

  /// A candidate for a new stream still needs a clear underside before water can fall through it.
  static boolean openFromBelow(BlockState state) {
    var id = state.block();
    if (id.endsWith("_slab")) {
      return state.property("type", "bottom").equals("top");
    }
    if (id.endsWith("_stairs")) {
      return state.property("half", "bottom").equals("top");
    }
    if (id.endsWith("_trapdoor")) {
      return state.property("open", "false").equals("true")
          || state.property("half", "bottom").equals("top");
    }
    return !VanillaTraits.leaves().contains(id)
        && !id.equals("minecraft:mangrove_roots")
        && !id.endsWith("sculk_sensor")
        && !id.equals("minecraft:sculk_shrieker")
        && !id.endsWith("campfire");
  }

  /// The two blocks must share an open quarter of the face. Bits 0 and 1 are the lower pair, bits 2
  /// and 3 the upper pair, both in increasing world coordinate order.
  static boolean letsWaterIn(BlockState target, BlockState source, String towardSource) {
    return (openQuarters(target, towardSource) & openQuarters(source, opposite(towardSource))) != 0;
  }

  static boolean openFace(BlockState state, String direction) {
    return openQuarters(state, direction) != 0;
  }

  /// A changed shape can expose a new quarter even when both blocks are still waterlogged.
  static boolean opensSide(BlockState before, BlockState after, String direction) {
    return (openQuarters(after, direction) & ~openQuarters(before, direction)) != 0;
  }

  static boolean opensInto(
      BlockState before, BlockState after, String direction, BlockState neighbor) {
    int open = openQuarters(neighbor, opposite(direction));
    return (openQuarters(before, direction) & open) == 0
        && (openQuarters(after, direction) & open) != 0;
  }

  private static int openQuarters(BlockState state, String face) {
    var id = state.block();
    if (VanillaTraits.leaves().contains(id) || id.equals("minecraft:mangrove_roots")) {
      return 0;
    }
    if (id.endsWith("sculk_sensor") || id.equals("minecraft:sculk_shrieker")) {
      return 12;
    }
    if (id.equals("minecraft:ladder")
        || id.endsWith("_trapdoor") && state.property("open", "false").equals("true")) {
      return face.equals(opposite(state.property("facing", "north"))) ? 0 : 15;
    }
    if (id.endsWith("_slab")) {
      return switch (state.property("type", "bottom")) {
        case "bottom" -> 12;
        case "top" -> 3;
        default -> 0;
      };
    }
    if (id.endsWith("_stairs")) {
      int open = 3 ^ edge(stepFootprint(state), face);
      return state.property("half", "bottom").equals("bottom") ? open << 2 : open;
    }
    return 15;
  }

  /// A stair's step occupies a two-by-two plan grid, numbered northwest, northeast, southwest,
  /// southeast. An inside turn adds a half to the straight step and an outside turn keeps only the
  /// corner shared by the two halves.
  private static int stepFootprint(BlockState state) {
    var facing = state.property("facing", "north");
    var shape = state.property("shape", "straight");
    var left =
        switch (facing) {
          case "north" -> "west";
          case "west" -> "south";
          case "south" -> "east";
          default -> "north";
        };
    int straight = half(facing);
    int side = half(shape.endsWith("_left") ? left : opposite(left));
    return switch (shape) {
      case "inner_left", "inner_right" -> straight | side;
      case "outer_left", "outer_right" -> straight & side;
      default -> straight;
    };
  }

  private static int half(String direction) {
    return switch (direction) {
      case "north" -> 0b0011;
      case "east" -> 0b1010;
      case "south" -> 0b1100;
      case "west" -> 0b0101;
      default -> throw new IllegalArgumentException(direction);
    };
  }

  /// Project the two quarters along a grid edge into the low two bits.
  private static int edge(int grid, String direction) {
    return switch (direction) {
      case "north" -> grid & 3;
      case "east" -> (grid >> 1 & 1) | (grid >> 2 & 2);
      case "south" -> grid >> 2;
      case "west" -> (grid & 1) | (grid >> 1 & 2);
      default -> throw new IllegalArgumentException(direction);
    };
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
