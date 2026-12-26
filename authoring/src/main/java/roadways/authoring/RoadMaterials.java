package roadways.authoring;

import earthworks.authoring.VanillaTraits;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;

/// Known vanilla materials with different behavior under a lane and in water. Unfamiliar blocks
/// retain their declared use. A block can hold water up without providing a walking surface.
final class RoadMaterials {
  private static final Set<String> CROPS =
      Set.of(
          "wheat",
          "carrots",
          "potatoes",
          "beetroots",
          "nether_wart",
          "pitcher_crop",
          "torchflower_crop",
          "melon_stem",
          "pumpkin_stem",
          "attached_melon_stem",
          "attached_pumpkin_stem",
          "wither_rose",
          "crimson_fungus",
          "warped_fungus",
          "crimson_roots",
          "warped_roots",
          "nether_sprouts",
          "twisting_vines",
          "twisting_vines_plant",
          "weeping_vines",
          "weeping_vines_plant",
          "chorus_flower",
          "chorus_plant");

  private static final Set<String> EXTRA_PLANTS = Set.of("bamboo_sapling", "mangrove_propagule");

  private static final Set<String> WASHED =
      Set.of(
          "vine",
          "fire",
          "soul_fire",
          "lava",
          "powder_snow",
          "frogspawn",
          "cobweb",
          "cocoa",
          "tripwire",
          "tripwire_hook",
          "lever",
          "redstone_wire",
          "repeater",
          "comparator",
          "flower_pot",
          "end_rod",
          "torch");

  private static final Set<String> NON_BEARING =
      Set.of(
          "light",
          "structure_void",
          "sculk_vein",
          "end_gateway",
          "nether_portal",
          "end_portal",
          "rail",
          "moving_piston");

  private RoadMaterials() {}

  /// A new clear or replaceable block can admit ordinary flow even without a second source.
  static boolean washesAway(BlockState state) {
    if (RoadCheck.air(state)) {
      return true;
    }
    var id = state.block();
    if (!id.startsWith("minecraft:")) {
      return false;
    }
    var name = id.substring("minecraft:".length());
    return WASHED.contains(name)
        || CROPS.contains(name)
        || washableFoliage(id)
        || name.endsWith("_torch")
        || name.endsWith("_button")
        || name.endsWith("_carpet")
        || name.endsWith("_head") && !name.equals("piston_head")
        || name.endsWith("_skull")
        || name.startsWith("potted_");
  }

  /// Some plants are solid or can keep water in their own cell. Their presence alone does not let
  /// an ordinary stream take the cell.
  private static boolean washableFoliage(String id) {
    return VanillaTraits.foliage().contains(id)
        && !id.equals("minecraft:bamboo")
        && !id.equals("minecraft:cactus")
        && !id.equals("minecraft:sugar_cane")
        && !id.equals("minecraft:hanging_roots")
        && !id.equals("minecraft:glow_lichen")
        && !id.equals("minecraft:big_dripleaf")
        && !id.equals("minecraft:big_dripleaf_stem")
        && !id.equals("minecraft:small_dripleaf");
  }

  static boolean slenderSupport(String id) {
    return id.equals("minecraft:bamboo")
        || id.equals("minecraft:bamboo_sapling")
        || id.equals("minecraft:cactus");
  }

  /// Reject known non-bearing blocks, including crops omitted from Earthworks' foliage table. Slab
  /// steps and other usable partial surfaces do not need the full top of a fixture footing.
  static boolean bearsLane(BlockState state) {
    var id = state.block();
    if (RoadCheck.air(state) || RoadCheck.openWater(state)) {
      return false;
    }
    if (!id.startsWith("minecraft:")) {
      return true;
    }
    if (id.equals("minecraft:snow")) {
      return !state.property("layers", "1").equals("1");
    }
    if (id.endsWith("_carpet")) {
      return true;
    }
    var name = id.substring("minecraft:".length());
    if (name.endsWith("_fence_gate") || name.endsWith("_trapdoor")) {
      return !state.property("open", "false").equals("true");
    }
    return !washesAway(state)
        && !VanillaTraits.foliage().contains(id)
        && !EXTRA_PLANTS.contains(name)
        && !NON_BEARING.contains(name)
        && !decoration(name);
  }

  /// Height of the walking surface above the bottom of the cell in sixteenths. A bottom slab
  /// reaches halfway up its cell. Top and double slabs meet the full block above them.
  static int walkingHeight(BlockState state) {
    var id = state.block();
    if (!id.startsWith("minecraft:")) {
      return 16;
    }
    if (id.endsWith("_slab")) {
      return state.property("type", "bottom").equals("bottom") ? 8 : 16;
    }
    if (id.endsWith("_carpet")) {
      return 1;
    }
    if (id.endsWith("_trapdoor")) {
      return state.property("half", "bottom").equals("bottom") ? 3 : 16;
    }
    return switch (id) {
      case "minecraft:snow" -> 2 * (Integer.parseInt(state.property("layers", "1")) - 1);
      case "minecraft:dirt_path", "minecraft:farmland" -> 15;
      case "minecraft:mud", "minecraft:soul_sand" -> 14;
      default -> 16;
    };
  }

  private static boolean decoration(String name) {
    return name.endsWith("_rail")
        || name.endsWith("_pressure_plate")
        || name.endsWith("_sign")
        || name.endsWith("_banner")
        || name.endsWith("_coral")
        || name.endsWith("_coral_fan")
        || name.endsWith("_coral_wall_fan");
  }
}
