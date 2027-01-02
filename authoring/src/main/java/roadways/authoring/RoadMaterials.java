package roadways.authoring;

import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import java.util.Set;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Known vanilla materials with different behavior under a lane and in water. Unfamiliar blocks
/// retain their declared use. A block can hold water up without providing a walking surface.
final class RoadMaterials {
  static final String PINK_PETALS = "minecraft:pink_petals";
  static final String SNOW = "minecraft:snow";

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

  /// Earthworks can select a whole column even when the head and stem have different IDs. Only
  /// consider dry foliage for an upward stack. Vines and hanging roots depend on a support above
  /// them. The caller must still find the actual soil beneath the column.
  static boolean upwardFoliage(BlockState state) {
    var id = state.block();
    return VanillaTraits.foliage().contains(id)
        && !id.contains("_vines")
        && !id.endsWith("_roots")
        && RoadCheck.waterLevel(state) == null;
  }

  /// Upward columns taken together by Earthworks. A dripleaf head can have a different ID from the
  /// stem that holds it.
  static boolean sameStem(BlockState upper, BlockState lower) {
    return switch (upper.block()) {
      case "minecraft:bamboo", "minecraft:cactus", "minecraft:sugar_cane" ->
          upper.block().equals(lower.block());
      case "minecraft:big_dripleaf", "minecraft:big_dripleaf_stem" ->
          lower.block().equals("minecraft:big_dripleaf_stem");
      default -> false;
    };
  }

  /// Preserve a plant on a dry standing block even if the road has no permission to take that
  /// block. An assembly can declare a log or leaf as ground. Actual tree removals still belong to
  /// the vegetation pass.
  static boolean plantSupport(NaturalGround ground, BlockState state) {
    var kind = ground.kindOf(state);
    return RoadCheck.waterLevel(state) == null
        && (kind == NaturalGround.Kind.SOIL
            || kind == NaturalGround.Kind.ROCK
            || !VanillaTraits.logs().contains(state.block())
                && !VanillaTraits.leaves().contains(state.block())
                && bearsLane(state));
  }

  /// Replacing only the upper half leaves a lower half that has nowhere to stand.
  static String coversOnlyTop(String kind, Position at, BlockState plant) {
    return "The "
        + kind
        + " covers only the top of "
        + plant.block()
        + " at "
        + RoadDeck.Refusal.coordinates(at)
        + (kind.equals("road")
            ? ". Raise or lower the line."
            : ". Raise or lower the junction and its approaches to keep both halves together.");
  }

  /// A clear without a keeper cannot return the plant. Moving the line avoids taking either cell.
  static String cannotReturnPlant(Position at, BlockState plant) {
    return "Cannot give back the plant "
        + plant.block()
        + " at "
        + RoadDeck.Refusal.coordinates(at)
        + ". Move the line to leave the plant and its support intact.";
  }

  /// A dry single-cell plant has no attached parts, water or saved state to reconcile.
  static boolean simplePlant(BlockState state) {
    return state.properties().isEmpty()
        && VanillaTraits.foliage().contains(state.block())
        && washesAway(state)
        && RoadCheck.waterLevel(state) == null;
  }

  /// A fitted earthwork can yield a dry plant rooted in ordinary soil. A standing plant needs its
  /// own support in the capture, even if the new formation would fill the ground beneath it.
  static boolean rootedPlant(NaturalGround ground, BlockState plant, @Nullable BlockState below) {
    return growsOnSoil(plant) && rootedInSoil(ground, plant, below);
  }

  /// Both halves of a tall plant share the soil beneath the lower half.
  static boolean rootedInSoil(NaturalGround ground, BlockState plant, @Nullable BlockState below) {
    return ground.kindOf(plant) == NaturalGround.Kind.VEGETATION
        && below != null
        && RoadCheck.waterLevel(below) == null
        && switch (below.block()) {
          case "minecraft:grass_block",
              "minecraft:dirt",
              "minecraft:coarse_dirt",
              "minecraft:rooted_dirt",
              "minecraft:podzol",
              "minecraft:mycelium" ->
              true;
          default -> false;
        };
  }

  /// Keep the exception to established grasses and flowers. Other foliage can need water, a
  /// different substrate or another part of the plant.
  static boolean growsOnSoil(BlockState plant) {
    return switch (plant.block()) {
      case "minecraft:grass",
          "minecraft:short_grass",
          "minecraft:fern",
          "minecraft:dandelion",
          "minecraft:poppy",
          "minecraft:blue_orchid",
          "minecraft:allium",
          "minecraft:azure_bluet",
          "minecraft:red_tulip",
          "minecraft:orange_tulip",
          "minecraft:white_tulip",
          "minecraft:pink_tulip",
          "minecraft:oxeye_daisy",
          "minecraft:cornflower",
          "minecraft:lily_of_the_valley",
          "minecraft:torchflower" ->
          simplePlant(plant);
      case PINK_PETALS -> petals(plant);
      default -> false;
    };
  }

  /// Only the dry, two-block plants that grow on ordinary soil can share a follower's return.
  static boolean soilPlantHalf(BlockState state) {
    return state.properties().size() == 1
        && Set.of("lower", "upper").contains(state.property("half", ""))
        && switch (state.block()) {
          case "minecraft:tall_grass",
              "minecraft:large_fern",
              "minecraft:sunflower",
              "minecraft:lilac",
              "minecraft:rose_bush",
              "minecraft:peony" ->
              true;
          default -> false;
        };
  }

  /// Both halves refer to the same supporting column.
  static Position lowerHalf(Position at, BlockState plant) {
    return plant.property("half", "").equals("lower")
        ? at
        : new Position(at.x(), at.y() - 1, at.z());
  }

  /// Snow needs a full top face, with special support from leaves, honey and soul sand. Use known
  /// vanilla ground here since an assembly can list a partial block as extra natural ground.
  static boolean supportsSnow(BlockState below) {
    var id = below.block();
    return switch (id) {
      case SNOW -> below.property("layers", "").equals("8");
      case "minecraft:mud" -> false;
      case "minecraft:snow_block", "minecraft:honey_block", "minecraft:soul_sand" -> true;
      default ->
          NaturalGround.rock().contains(id)
              || NaturalGround.soil().contains(id)
              || VanillaTraits.logs().contains(id)
              || VanillaTraits.leaves().contains(id);
    };
  }

  /// A complete layer of natural snow. Its thickness is its whole state.
  static boolean snowLayer(NaturalGround ground, BlockState snow) {
    return snow.block().equals(SNOW)
        && snow.properties().size() == 1
        && switch (snow.property("layers", "")) {
          case "1", "2", "3", "4", "5", "6", "7", "8" -> true;
          default -> false;
        }
        && ground.kindOf(snow) == NaturalGround.Kind.VEGETATION;
  }

  /// A snow layer can be held with the soil or rock beneath it. Keep the exact thickness in the
  /// guard and the claim, even when the layer fills the cell. Ground with a snow mark must carry
  /// it, since the game sets that mark again when the snow returns.
  static boolean snowOnGround(NaturalGround ground, BlockState snow, @Nullable BlockState below) {
    if (!snowLayer(ground, snow) || below == null || !supportsSnow(below)) {
      return false;
    }
    var kind = ground.kindOf(below);
    return (kind == NaturalGround.Kind.SOIL || kind == NaturalGround.Kind.ROCK)
        && below.property("snowy", "true").equals("true");
  }

  /// A patch of petals occupies one cell. Its direction and flower count are both part of the guard
  /// and must describe a complete state.
  static boolean petals(BlockState plant) {
    return plant.block().equals(PINK_PETALS)
        && plant.properties().size() == 2
        && switch (plant.property("facing", "")) {
          case "north", "east", "south", "west" -> true;
          default -> false;
        }
        && switch (plant.property("flower_amount", "")) {
          case "1", "2", "3", "4" -> true;
          default -> false;
        };
  }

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
    if (id.equals("minecraft:repeater") || id.equals("minecraft:comparator")) {
      return true;
    }
    if (id.endsWith("_wall")) {
      return hasWallShape(state);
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

  /// A wall with a post or a connected arm has a collision shape, even when its visible arm is low.
  /// An empty wall state has no walking surface.
  private static boolean hasWallShape(BlockState state) {
    return state.property("up", "true").equals("true")
        || !state.property("north", "none").equals("none")
        || !state.property("east", "none").equals("none")
        || !state.property("south", "none").equals("none")
        || !state.property("west", "none").equals("none");
  }

  /// Height of the walking surface above the bottom of the cell in sixteenths. A bottom slab
  /// reaches halfway up its cell. Top and double slabs meet the full block above them.
  static double walkingHeight(BlockState state) {
    var id = state.block();
    if (!id.startsWith("minecraft:")) {
      return 16;
    }
    if (id.endsWith("_slab")) {
      return state.property("type", "bottom").equals("bottom") ? 8 : 16;
    }
    if (id.endsWith("_wall") || id.endsWith("_fence") || id.endsWith("_fence_gate")) {
      return 24;
    }
    if (id.endsWith("_carpet")) {
      return 1;
    }
    if (id.endsWith("_trapdoor")) {
      return state.property("half", "bottom").equals("bottom") ? 3 : 16;
    }
    if (id.endsWith("_candle") || id.equals("minecraft:candle")) {
      return 6;
    }
    if (id.endsWith("_candle_cake") || id.equals("minecraft:candle_cake")) {
      return 14;
    }
    return partialHeight(state);
  }

  /// Collision heights for registered vanilla blocks that do not fill their cell.
  private static double partialHeight(BlockState state) {
    var id = state.block();
    return switch (id) {
      case "minecraft:snow" -> 2 * (Integer.parseInt(state.property("layers", "1")) - 1);
      case "minecraft:dirt_path", "minecraft:farmland", "minecraft:honey_block" -> 15;
      case "minecraft:mud", "minecraft:soul_sand" -> 14;
      case "minecraft:stonecutter" -> 9;
      case "minecraft:cake" -> 8;
      case "minecraft:daylight_detector" -> 6;
      case "minecraft:repeater", "minecraft:comparator" -> 2;
      case "minecraft:end_portal_frame" -> state.property("eye", "false").equals("true") ? 16 : 13;
      case "minecraft:grindstone" -> state.property("face", "wall").equals("wall") ? 14 : 16;
      case "minecraft:chain" -> state.property("axis", "y").equals("y") ? 16 : 9.5;
      case "minecraft:lantern", "minecraft:soul_lantern" ->
          state.property("hanging", "false").equals("true") ? 10 : 9;
      case "minecraft:lightning_rod" -> horizontal(state) ? 10 : 16;
      case "minecraft:turtle_egg" -> 7;
      case "minecraft:sea_pickle" -> state.property("pickles", "1").equals("4") ? 7 : 6;
      case "minecraft:pointed_dripstone" ->
          state.property("thickness", "tip").equals("tip")
                  && state.property("vertical_direction", "up").equals("up")
              ? 11
              : 16;
      case "minecraft:piston", "minecraft:sticky_piston" ->
          state.property("extended", "false").equals("true")
                  && state.property("facing", "").equals("up")
              ? 12
              : 16;
      case "minecraft:piston_head" ->
          state.property("facing", "").equals("down")
                  && state.property("short", "false").equals("false")
              ? 20
              : 16;
      case "minecraft:small_amethyst_bud" -> crystalHeight(state, 3, 12);
      case "minecraft:medium_amethyst_bud" -> crystalHeight(state, 4, 13);
      case "minecraft:large_amethyst_bud" -> crystalHeight(state, 5, 13);
      case "minecraft:amethyst_cluster" -> crystalHeight(state, 7, 13);
      default -> 16;
    };
  }

  private static int crystalHeight(BlockState state, int upward, int sideways) {
    if (horizontal(state)) {
      return sideways;
    }
    return state.property("facing", "up").equals("up") ? upward : 16;
  }

  private static boolean horizontal(BlockState state) {
    var facing = state.property("facing", "up");
    return !facing.equals("up") && !facing.equals("down");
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
