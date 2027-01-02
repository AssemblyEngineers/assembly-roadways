package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import earthworks.authoring.Line;
import earthworks.authoring.NaturalGround;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Lowering;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import urban_infrastructure.SteppedHeights;

/// Hand-built roads with one deliberate fault at a time. The fixture only lowers individual cells
/// and clears. It supplies no solver decisions for the checker to trust.
class RoadCheckTest {
  private static final Position START = new Position(1, 64, 7);
  private static final Position MIDDLE = new Position(2, 64, 7);
  private static final Position END = new Position(3, 64, 7);
  private static final BlockState AIR = block("air");
  private static final BlockState WALL = block("bricks");
  private static final BlockState WATER = block("water");
  private static final Part PAVING = part(SpatialClass.SURFACE, "paving", block("stone_bricks"));

  private BlockState stepPaint = block("stone_slab");
  private List<Position> walkEnds = List.of();
  private final Map<Position, Part> parts = new LinkedHashMap<>();
  private final List<Form> clears = new ArrayList<>();
  private final Map<Position, BlockState> capture = new LinkedHashMap<>();
  private final Map<String, BlockState> defaults = new LinkedHashMap<>();
  private static final Box BOUNDS = new Box(new Position(0, -64, 0), new Position(31, 319, 31));
  private final Map<Position, BlockState> declared = new LinkedHashMap<>();
  private final Map<Position, Builder> builders = new LinkedHashMap<>();
  private List<Name> fitted = List.of();
  private List<Name> carriers = List.of();
  private final Map<Position, BlockState> firstBlocks = new LinkedHashMap<>();
  private List<Formation.Row> rows = List.of();
  private List<Formation.Claim> claims = List.of();
  private Set<Position> own = Set.of();
  private List<RecordValue> strips = List.of(strip("lane", 0, 0));
  private List<Position> corners = List.of(START, END);
  private List<Long> radii = List.of();
  private Box bounds = BOUNDS;
  private Name targetName = new Name("road");
  private int width = 1;
  private boolean remove;
  private Position missing;
  private Set<Position> unknown = Set.of();
  private Position data;
  private long clearHeight = 4;
  private LoweredCell middleAfterLowering;
  private LoweringRefused refusal;
  private int lowerCalls;
  private final List<Element> peerRoads = new ArrayList<>();
  private final List<Element> peerTypes = new ArrayList<>();
  private List<Element> junctions = List.of();
  private final Map<Name, List<Position>> peerDecks = new LinkedHashMap<>();
  private final Map<Name, Map<Position, BlockState>> peerSurfaces = new LinkedHashMap<>();
  private final Map<Position, BlockState> guardedClears = new LinkedHashMap<>();
  private final Map<Position, BlockState> acceptedClears = new LinkedHashMap<>();
  private final Map<Position, BlockState> savedSoils = new LinkedHashMap<>();
  private final Map<Position, BlockState> guardedPlants = new LinkedHashMap<>();
  private final Map<Position, RoadEvidence.SoilRelease> soilReleases = new LinkedHashMap<>();
  private RoadEvidence.PlantHistory plants = new RoadEvidence.PlantHistory(false, Map.of());
  private final Set<Name> removedPeers = new HashSet<>();
  private long peerMinRadius;
  private boolean peerOverrides;
  private Long typeRadius;
  private Rational typeGrade;
  private final Map<Name, Name> peerPlans = new LinkedHashMap<>();
  private final Map<Name, Long> peerTapers = new LinkedHashMap<>();
  private List<RecordValue> peerMarks = List.of();
  private final Map<Position, RoadMeeting.Witness> witnesses = new LinkedHashMap<>();
  private final Map<Name, List<Position>> peerSteps = new LinkedHashMap<>();
  private final RoadEvidence.Decks decks =
      new RoadEvidence.Decks(peerDecks, peerSteps, peerSurfaces);
  private List<RoadMeeting.Column> reported;
  private long rank;
  private boolean marking;
  private boolean dashed;
  private long taper;

  RoadCheckTest() {
    parts.put(START, PAVING);
    parts.put(MIDDLE, PAVING);
    parts.put(END, PAVING);
  }

  @Test
  void cropsAndOtherNonBearingPlantsCannotFillALane() {
    for (var plant :
        List.of(
            "wither_rose",
            "grass",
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
            "chorus_plant",
            "bamboo_sapling",
            "mangrove_propagule")) {
      parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block(plant)));
      stopped("lane surface breaks", MIDDLE, "type");
    }
  }

  @Test
  void aGateOrSnowLayerMustPresentAWalkingSurface() {
    var gate = new BlockState("minecraft:oak_fence_gate", Map.of("open", "true"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", gate));
    stopped("lane surface breaks", MIDDLE, "type");

    var closed = new BlockState("minecraft:oak_fence_gate", Map.of("open", "false"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", closed));
    passes();

    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block("snow")));
    stopped("lane surface breaks", MIDDLE, "type");

    var packed = new BlockState("minecraft:snow", Map.of("layers", "8"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", packed));
    passes();
  }

  @Test
  void aPaintTagCannotTurnATorchIntoALane() {
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block("torch")));
    stopped("lane surface breaks", MIDDLE, "type");

    parts.put(MIDDLE, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();

    parts.put(
        MIDDLE, part(SpatialClass.SURFACE, "paving", new BlockState("custom:tiles", Map.of())));
    passes();
  }

  @Test
  void missingCellBreaksOnlyTheSurface() {
    parts.remove(MIDDLE);

    stopped("lane surface breaks", MIDDLE, "type");
  }

  @Test
  void aCurbAcrossTheLaneCannotJoinTheTwoEnds() {
    parts.put(MIDDLE, part(SpatialClass.EDGE, "curb", WALL));

    stopped("lane surface breaks", MIDDLE, "type");
  }

  @Test
  void theLoweredWinnerDeterminesTheSurface() {
    var curb = part(SpatialClass.EDGE, "curb", WALL);
    middleAfterLowering = new LoweredCell(curb.content(), Optional.of(curb));

    stopped("lane surface breaks", MIDDLE, "type");
  }

  @Test
  void aWaterBlockCannotServeAsPaving() {
    capture.put(MIDDLE, WATER);
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", WATER));

    stopped("lane surface breaks", MIDDLE, "type");
  }

  @Test
  void aTwoBlockStepFailsOnlyTheHeightRow() {
    parts.remove(END);
    var high = above(END, 2);
    parts.put(high, PAVING);

    stopped("step by more than one", high, "line");
  }

  @Test
  void railingAtTheLastClearBlockFailsOnlyClearance() {
    var railing = above(MIDDLE, 4);
    parts.put(railing, part(SpatialClass.BODY, "rail", block("oak_fence")));

    stopped("blocks the lane", railing, "type");
  }

  @Test
  void theSiteSetsTheClearHeight() {
    var at = above(END, 2);
    capture.put(at, WALL);
    clearHeight = 1;

    passes();

    clearHeight = 2;
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aClearRemovesACapturedObstructionButTheNextBlockCanStand() {
    var at = above(MIDDLE, 3);
    capture.put(at, block("oak_leaves"));
    capture.put(above(MIDDLE, 5), WALL);
    clears.add(new Form.Clear(new Box(at, at)));

    passes();
  }

  @Test
  void aCapturedObstructionOutsideTheWritesStillBlocksTheLane() {
    var at = above(END, 1);
    capture.put(at, WALL);

    stopped("blocks the lane", at, "type");
  }

  @Test
  void aCutIntoNaturalGroundAsksForAnEarthworkThatNamesTheRoad() {
    var at = above(MIDDLE, 2);
    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    for (var ground : List.of("dirt", "grass_block", "sand", "gravel", "stone")) {
      capture.put(at, block(ground));
      stopped(
          "minecraft:"
              + ground
              + " blocks the lane within clear_over_road. Add an earthwork whose areas cover this "
              + "ground, with fits = [road], or adjust the line and strips to leave room.",
          at,
          "type");
    }
  }

  @Test
  void aJunctionMemberAsksForItsJunctionInTheSameFits() {
    var at = above(MIDDLE, 2);
    capture.put(at, block("dirt"));
    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    var members = Map.of("roads", List.of(targetName));
    junctions = List.of(RoadMembers.element("crossing", members));

    stopped("with fits = [road, crossing] (the junction belongs there too), or", at, "type");

    junctions =
        List.of(RoadMembers.element("crossing", members), RoadMembers.element("corner", members));
    stopped(
        "with fits = [road, corner, crossing] (the junctions belong there too), or", at, "type");

    junctions =
        List.of(
            RoadMembers.element("crossing", Map.of("roads", List.of(new Name("other")))),
            RoadMembers.element("corner", Map.of("roads", List.of(targetName), "remove", 1)));
    stopped("with fits = [road], or", at, "type");
  }

  @Test
  void anEarthworkIsNotOfferedForWhatItCannotCut() {
    var at = above(MIDDLE, 2);
    var ordinary = "Move the obstruction or adjust the line and strips to leave room.";
    capture.put(at, block("dirt"));
    stopped(ordinary, at, "type");

    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    stopped(ordinary, at, "type");

    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    data = at;
    stopped(ordinary, at, "type");
    data = null;

    capture.put(at, WALL);
    stopped(ordinary, at, "type");

    capture.put(at, block("dirt"));
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    fitted = List.of(new Name("grade"));
    stopped(ordinary, at, "type");
  }

  @Test
  void buriedGroundNamesTheFitsOnlyWhileNoEarthworkHasThem() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var soil = above(MIDDLE, 1);
    capture.put(soil, block("grass_block"));
    capture.put(MIDDLE, block("dirt"));
    stopped(
        "minecraft:grass_block covers the road at (2, 65, 7). Fit an earthwork to cut the ground: "
            + "add one whose areas cover it, with fits = [road], or adjust the line.",
        soil,
        "type");

    fitted = List.of(new Name("grade"));
    stopped(
        "minecraft:grass_block covers the road at (2, 65, 7). The fitted earthwork cannot cut this "
            + "block. Adjust the line or height to pass clear of it.",
        soil,
        "type");
  }

  @Test
  void replacingAHouseFailsOnlyOwnership() {
    capture.put(MIDDLE, WALL);

    stopped("outside its own work", MIDDLE, "line");
  }

  @Test
  void aForeignBuilderBeatsNaturalGround() {
    var stone = block("stone");
    capture.put(START, stone);
    builders.put(START, new Builder(new Name("house"), false));

    stopped("built by house", START, "line");
  }

  @Test
  void aRoadCanMoveAcrossTheSoilAndRockOfItsFittedEarthwork() {
    var grading = new Name("grading");
    fitted = List.of(grading);
    var builder = new Builder(grading, true);
    capture.put(START, block("dirt"));
    capture.put(MIDDLE, block("stone"));
    builders.put(START, builder);
    builders.put(MIDDLE, builder);

    passes();
  }

  @Test
  void changingNaturalGroundRequiresBothTheFitAndTheDependencyForAForeignBuilder() {
    var grading = new Name("grading");
    capture.put(START, block("dirt"));
    builders.put(START, new Builder(grading, true));

    stopped("built by grading", START, "line");

    fitted = List.of(grading);
    builders.put(START, new Builder(grading, false));
    stopped("built by grading", START, "line");
  }

  @Test
  void aFitDoesNotAuthorizeChangingBuiltBlocksOrVegetation() {
    var grading = new Name("grading");
    fitted = List.of(grading);
    builders.put(START, new Builder(grading, true));
    capture.put(START, WALL);

    stopped("built by grading", START, "line");

    capture.put(START, block("oak_log"));
    stopped("built by grading", START, "line");
  }

  @Test
  void fittedDirtNeedsTheIndexedFillAndExactFirstBlockAboveTheReturn() {
    var grade = new Name("grade");
    var soil = above(MIDDLE, -1);
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var dirt = block("dirt");
    fitted = List.of(grade);
    builders.put(MIDDLE, new Builder(grade, true));
    firstBlocks.put(MIDDLE, AIR);
    assertTrue(fittedCover(soil, grass, AIR, dirt));
    assertFalse(fittedCover(soil, grass, null, dirt));
    assertFalse(fittedCover(soil, grass, AIR, block("stone")));
    assertFalse(fittedCover(soil, grass, AIR, block("coarse_dirt")));
    assertFalse(fittedCover(soil, grass, block("stone"), dirt));
    firstBlocks.clear();
    assertFalse(fittedCover(soil, grass, AIR, dirt));
    firstBlocks.put(MIDDLE, AIR);
    builders.put(soil, new Builder(new Name("other"), true));
    assertFalse(fittedCover(soil, grass, AIR, dirt));
    builders.remove(soil);
    builders.put(MIDDLE, new Builder(new Name("other"), true));
    assertFalse(fittedCover(soil, grass, AIR, dirt));
    builders.put(MIDDLE, new Builder(grade, false));
    assertFalse(fittedCover(soil, grass, AIR, dirt));
  }

  private boolean fittedCover(
      Position soil, BlockState original, BlockState support, BlockState standing) {
    var problem = problem(List.of());
    return RoadEvidence.SoilSupport.inspect(problem, List.of(soil, MIDDLE))
        .fittedCover(soil, original, support, standing, NaturalGround.read(problem));
  }

  @Test
  void anOwedPlantAboveFormerAirNeedsTheFitToHaveReturnedBothBlocks() {
    report("road");
    var grade = new Name("grade");
    var grass = block("grass");
    var soil = above(MIDDLE, -1);
    var debt =
        new RoadMeeting.Witness(targetName, null, grass, AIR, AIR, AIR, null, null, null, false);
    witnesses.put(MIDDLE, debt);
    savedSoils.put(soil, AIR);
    fitted = List.of(grade);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.HELD));
    guardedPlants.put(MIDDLE, grass);
    capture.put(MIDDLE, grass);
    capture.put(soil, block("grass_block"));
    builders.put(MIDDLE, new Builder(grade, true));
    builders.put(soil, new Builder(grade, true));
    passes();

    builders.remove(soil);
    stopped("built by grade", MIDDLE, "line");
    builders.put(soil, new Builder(new Name("other"), true));
    stopped("built by grade", MIDDLE, "line");
    builders.put(soil, new Builder(grade, true));
    builders.put(MIDDLE, new Builder(grade, false));
    stopped("built by grade", MIDDLE, "line");
    builders.put(MIDDLE, new Builder(grade, true));
    fitted = List.of();
    stopped("built by grade", MIDDLE, "line");
    fitted = List.of(grade);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(targetName, null, grass, AIR, AIR, null, null, null, null, false));
    stopped("built by grade", MIDDLE, "line");
  }

  @Test
  void aReturnedFlowerOverFormerAirNeedsTheExactWithdrawalAndLiveFit() {
    report("road");
    var grade = new Name("grade");
    var flower = block("azure_bluet");
    var paving = PAVING.content();
    var prior =
        new RoadMeeting.Witness(targetName, null, AIR, AIR, paving, null, null, null, null, false);
    var restore = new RoadEvidence.Restoration(AIR, paving);
    var release = new RoadEvidence.SoilRelease(restore, prior, flower, paving);
    soilReleases.put(MIDDLE, release);
    fitted = List.of(grade);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    plants = new RoadEvidence.PlantHistory(true, Map.of());
    claims = List.of(claim(MIDDLE, flower, Formation.Holding.HELD));
    guardedPlants.put(MIDDLE, flower);
    capture.put(MIDDLE, flower);
    capture.put(above(MIDDLE, -1), block("grass_block"));
    builders.put(MIDDLE, new Builder(grade, true));
    passes();

    var wrong = new RoadEvidence.Restoration(AIR, WALL);
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(wrong, prior, flower, paving));
    stopped("released soil", MIDDLE, "line");
    var transfer =
        new RoadMeeting.Witness(
            targetName, null, AIR, AIR, paving, null, grade, targetName, paving, false);
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(restore, transfer, flower, paving));
    stopped("released soil", MIDDLE, "line");
    soilReleases.put(MIDDLE, release);
    builders.put(MIDDLE, new Builder(grade, false));
    stopped("released soil", MIDDLE, "line");
    builders.clear();
    stopped("released soil", MIDDLE, "line");
    capture.put(MIDDLE, AIR);
    claims = List.of(claim(MIDDLE, AIR, Formation.Holding.HELD));
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(restore, prior, AIR, paving));
    stopped("released soil", MIDDLE, "line");
  }

  @Test
  void aReleasedSoilClaimOverGrassNeedsAFollowingFitAndExactRootedOriginal() {
    report("road");
    var grade = new Name("grade");
    var soil = block("grass_block");
    var grass = block("grass");
    var paving = PAVING.content();
    var prior =
        new RoadMeeting.Witness(
            targetName, null, soil, soil, paving, null, null, null, null, false);
    var restore = new RoadEvidence.Restoration(soil, paving);
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(restore, prior, grass, paving));
    fitted = List.of(grade);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    plants = new RoadEvidence.PlantHistory(true, Map.of());
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.HELD));
    guardedPlants.put(MIDDLE, grass);
    capture.put(MIDDLE, grass);
    capture.put(above(MIDDLE, -1), soil);
    builders.put(MIDDLE, new Builder(grade, true));
    passes();
    builders.clear();
    stopped("released soil", MIDDLE, "line");
    builders.put(MIDDLE, new Builder(grade, false));
    stopped("released soil", MIDDLE, "line");
    builders.put(MIDDLE, new Builder(new Name("house"), true));
    stopped("released soil", MIDDLE, "line");
    builders.put(MIDDLE, new Builder(grade, true));
    capture.put(above(MIDDLE, -1), AIR);
    stopped("released soil", MIDDLE, "line");
    capture.put(above(MIDDLE, -1), soil);
    guardedPlants.clear();
    stopped("released soil", MIDDLE, "line");
    guardedPlants.put(MIDDLE, grass);
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.GIVING_BACK));
    stopped("released soil", MIDDLE, "line");
  }

  @Test
  void aReleasedSoilClaimNeedsTheExactWithdrawalAndFreshHeldAir() {
    report("road");
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    var soil = block("grass_block");
    var paving = PAVING.content();
    var restore = new RoadEvidence.Restoration(soil, paving);
    var prior =
        new RoadMeeting.Witness(
            targetName, null, soil, soil, paving, null, null, null, null, false);
    var release = new RoadEvidence.SoilRelease(restore, prior, AIR, paving);
    soilReleases.put(MIDDLE, release);
    claims = List.of(claim(MIDDLE, AIR, Formation.Holding.HELD));
    passes();
    claims = List.of(claim(MIDDLE, soil, Formation.Holding.HELD));
    stopped("released soil", MIDDLE, "line");
    claims = List.of(claim(MIDDLE, AIR, Formation.Holding.HELD));
    own = Set.of(MIDDLE);
    stopped("released soil", MIDDLE, "line");
    own = Set.of();
    builders.put(MIDDLE, new Builder(new Name("grade"), true));
    stopped("released soil", MIDDLE, "line");
    builders.clear();
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(restore, prior, soil, paving));
    stopped("released soil", MIDDLE, "line");
    var wrong = new RoadEvidence.Restoration(soil, WALL);
    soilReleases.put(MIDDLE, new RoadEvidence.SoilRelease(wrong, prior, AIR, paving));
    stopped("released soil", MIDDLE, "line");
    soilReleases.put(MIDDLE, release);
    fitted = List.of();
    stopped("released soil", MIDDLE, "line");
  }

  @Test
  void anAdoptedPetalClearNeedsTheMatchingTransferAndVacantGuard() {
    var upper = adoptedPetalClear();
    var soil = block("grass_block");
    var paving = PAVING.content();
    var former = new Name("meeting");
    passes();

    acceptedClears.clear();
    stopped("plant clear", upper, "line");
    acceptedClears.put(upper, AIR);
    own = Set.of(upper);
    stopped("plant clear", upper, "line");
    own = Set.of(MIDDLE);
    builders.put(MIDDLE, new Builder(new Name("other"), false));
    stopped("plant clear", upper, "line");
    own = Set.of();
    builders.clear();
    capture.put(MIDDLE, WALL);
    stopped("plant clear", upper, "line");
    capture.put(MIDDLE, paving);
    capture.put(upper, WALL);
    stopped("plant clear", upper, "line");
    capture.put(upper, AIR);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, paving, paving, null, former, targetName, WALL, false));
    stopped("plant clear", upper, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, paving, paving, null, null, null, null, false));
    stopped("plant clear", upper, "line");
  }

  @Test
  void aLaterKeeperNeedsTheDepartingSuccessorsEvidenceAtThisPosition() {
    var upper = adoptedPetalClear();
    var soil = block("grass_block");
    var paving = PAVING.content();
    var former = new Name("meeting");
    var west = new Name("west");
    crossing("west", 0, 0, 0, 64);
    removedPeers.add(west);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, paving, paving, null, former, west, paving, false));
    stopped("plant clear", upper, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            targetName,
            soil,
            paving,
            paving,
            null,
            former,
            west,
            paving,
            false,
            null,
            null,
            true));
    passes();
    builders.put(MIDDLE, new Builder(west, false));
    stopped("plant clear", upper, "line");
    builders.clear();
    data = upper;
    stopped("plant clear", upper, "line");
  }

  /// The keeper has an exact accepted air guard over dry, unchanged paving.
  private Position adoptedPetalClear() {
    report("road");
    var upper = above(MIDDLE, 1);
    var soil = block("grass_block");
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "3"));
    var paving = PAVING.content();
    var former = new Name("meeting");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, paving, paving, null, former, targetName, paving, false));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, petals, AIR, AIR, null, null, null, null, false));
    capture.put(MIDDLE, paving);
    clears.add(new Form.Clear(new Box(upper, upper)));
    guardedClears.put(upper, AIR);
    acceptedClears.put(upper, AIR);
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD),
            claim(upper, petals, Formation.Holding.HELD));
    return upper;
  }

  @Test
  void reclaimingReturnedPetalsNeedsBothOriginalsTheWithdrawalAndItsLiveKeeper() {
    report("road");
    var at = above(MIDDLE, 1);
    var soil = block("grass_block");
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "3"));
    var upper =
        new RoadMeeting.Witness(
            targetName, null, petals, petals, AIR, null, null, null, null, true);
    var lower =
        new RoadMeeting.Witness(
            targetName, null, soil, soil, PAVING.content(), null, null, null, null, false);
    witnesses.put(at, upper);
    witnesses.put(MIDDLE, lower);
    capture.put(at, petals);
    capture.put(MIDDLE, soil);
    clears.add(new Form.Clear(new Box(at, at)));
    guardedClears.put(at, petals);
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD), claim(at, petals, Formation.Holding.HELD));
    own = Set.of(at, MIDDLE);
    stopped("give back", at, "line");
    plants = new RoadEvidence.PlantHistory(true, Map.of(), Map.of(at, petals));
    passes();
    own = Set.of(MIDDLE);
    stopped("give back", at, "line");
    own = Set.of(at, MIDDLE);
    guardedClears.clear();
    stopped("give back", at, "line");
    guardedClears.put(at, petals);
    capture.put(MIDDLE, block("dirt"));
    stopped("give back", at, "line");
    capture.put(MIDDLE, soil);
    builders.put(at, new Builder(new Name("house"), false));
    stopped("give back", at, "line");
  }

  @Test
  void aFittedBuilderCannotAuthorizeAnUnheldPlantClear() {
    report("road");
    var at = above(MIDDLE, 2);
    var grass = block("grass");
    var grade = new Name("grade");
    capture.put(above(at, -1), block("grass_block"));
    clears.add(new Form.Clear(new Box(above(at, -1), above(at, -1))));
    capture.put(at, grass);
    clears.add(new Form.Clear(new Box(at, at)));
    builders.put(at, new Builder(grade, true));
    guardedClears.put(at, grass);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    stopped("built by grade", at, "line");

    fitted = List.of(grade);
    stopped("built by grade", at, "line");
    builders.put(at, new Builder(grade, false));
    stopped("built by grade", at, "line");
    builders.put(at, new Builder(new Name("house"), true));
    stopped("built by house", at, "line");
    builders.put(at, new Builder(grade, true));
    guardedClears.put(at, block("azure_bluet"));
    stopped("built by grade", at, "line");
    guardedClears.clear();
    stopped("built by grade", at, "line");
    guardedClears.put(at, grass);
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    stopped("built by grade", at, "line");
  }

  @Test
  void aReturnedPlantUnderPavingNeedsAWithdrawalAnExactGuardAndAHeldOriginal() {
    report("road");
    var grade = new Name("grade");
    var grass = block("grass");
    var below = above(MIDDLE, -1);
    fitted = List.of(grade);
    builders.put(MIDDLE, new Builder(grade, true));
    capture.put(MIDDLE, grass);
    capture.put(below, block("grass_block"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.HELD));
    guardedPlants.put(MIDDLE, grass);
    stopped("built by grade", MIDDLE, "line");

    plants = new RoadEvidence.PlantHistory(true, Map.of());
    passes();
    guardedPlants.clear();
    stopped("built by grade", MIDDLE, "line");
    guardedPlants.put(MIDDLE, block("azure_bluet"));
    stopped("built by grade", MIDDLE, "line");
    guardedPlants.put(MIDDLE, grass);
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.GIVING_BACK));
    stopped("built by grade", MIDDLE, "line");
    claims = List.of(claim(MIDDLE, block("fern"), Formation.Holding.HELD));
    stopped("built by grade", MIDDLE, "line");
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.HELD));
    capture.put(below, AIR);
    stopped("built by grade", MIDDLE, "line");
    capture.put(below, block("grass_block"));
    builders.put(MIDDLE, new Builder(grade, false));
    stopped("built by grade", MIDDLE, "line");
    builders.put(MIDDLE, new Builder(new Name("house"), true));
    stopped("built by house", MIDDLE, "line");
  }

  @Test
  void aFollowerCanYieldBothHalvesOnlyWithTheSameBuilderAndExactFirstBlocks() {
    report("road");
    var low = above(MIDDLE, 1);
    var high = above(MIDDLE, 2);
    var lower = new BlockState("minecraft:large_fern", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:large_fern", Map.of("half", "upper"));
    var soil = block("grass_block");
    var lamps = new Name("lamps");
    var builder = new Builder(lamps, true);
    carriers = List.of(lamps, new Name("other"));
    capture.put(MIDDLE, soil);
    capture.put(low, lower);
    capture.put(high, upper);
    builders.put(low, builder);
    builders.put(high, builder);
    firstBlocks.put(low, lower);
    firstBlocks.put(high, upper);
    clears.add(new Form.Clear(new Box(low, low)));
    clears.add(new Form.Clear(new Box(high, high)));
    guardedClears.put(low, lower);
    guardedClears.put(high, upper);
    guardedPlants.put(low, lower);
    guardedPlants.put(high, upper);
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD),
            claim(low, lower, Formation.Holding.HELD),
            claim(high, upper, Formation.Holding.HELD));
    passes();

    builders.put(high, new Builder(new Name("other"), true));
    stopped("built by lamps", low, "line");
    builders.put(high, builder);
    firstBlocks.remove(high);
    stopped("built by lamps", low, "line");
    firstBlocks.put(high, upper);
    capture.put(high, new BlockState("minecraft:tall_grass", Map.of("half", "upper")));
    stopped("built by lamps", low, "line");
    capture.put(high, upper);
    capture.put(MIDDLE, AIR);
    stopped("built by lamps", low, "line");
    capture.put(MIDDLE, soil);
    guardedPlants.remove(high);
    stopped("built by lamps", low, "line");
  }

  @Test
  void aFollowerCanYieldOnlyItsOwnReturnOverAnExactHeldBase() {
    report("road");
    var at = above(MIDDLE, 1);
    var grass = block("grass");
    var soil = block("grass_block");
    var lamps = new Name("lamps");
    carriers = List.of(lamps);
    builders.put(at, new Builder(lamps, true));
    capture.put(at, grass);
    capture.put(MIDDLE, soil);
    clears.add(new Form.Clear(new Box(at, at)));
    guardedClears.put(at, grass);
    guardedPlants.put(at, grass);
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD), claim(at, grass, Formation.Holding.HELD));

    stopped("built by lamps", at, "line");
    firstBlocks.put(at, AIR);
    stopped("built by lamps", at, "line");
    firstBlocks.put(at, grass);
    passes();
    builders.put(at, new Builder(lamps, false));
    stopped("built by lamps", at, "line");
    builders.put(at, new Builder(new Name("house"), true));
    stopped("built by house", at, "line");
    builders.put(at, new Builder(lamps, true));
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD),
            claim(at, grass, Formation.Holding.GIVING_BACK));
    stopped("built by lamps", at, "line");
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD), claim(at, grass, Formation.Holding.HELD));
    guardedClears.clear();
    stopped("built by lamps", at, "line");
  }

  @Test
  void aHeldFittedClearNeedsTheExactSoilUnderTheNewDeck() {
    report("road");
    var at = above(MIDDLE, 1);
    var grass = block("grass");
    var soil = block("grass_block");
    var grade = new Name("grade");
    fitted = List.of(grade);
    builders.put(at, new Builder(grade, true));
    capture.put(at, grass);
    capture.put(MIDDLE, soil);
    clears.add(new Form.Clear(new Box(at, at)));
    guardedClears.put(at, grass);
    guardedPlants.put(at, grass);
    plants = new RoadEvidence.PlantHistory(true, Map.of());
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    var held = claim(at, grass, Formation.Holding.HELD);
    claims = List.of(held);
    stopped("built by grade", at, "line");
    var base = claim(MIDDLE, soil, Formation.Holding.HELD);
    claims = List.of(base);
    stopped("built by grade", at, "line");
    claims = List.of();
    stopped("built by grade", at, "line");
    claims = List.of(base, held);
    passes();
    capture.put(MIDDLE, block("dirt"));
    stopped("built by grade", at, "line");
    capture.put(MIDDLE, soil);
    guardedClears.clear();
    stopped("built by grade", at, "line");
    guardedClears.put(at, grass);
    own = Set.of(at);
    stopped("built by grade", at, "line");
  }

  @Test
  void aPendingPlacementNeedsItsOwnEarlierExactPlantGuard() {
    report("road");
    var grade = new Name("grade");
    var grass = block("grass");
    fitted = List.of(grade);
    capture.put(above(MIDDLE, -1), block("grass_block"));
    capture.put(MIDDLE, grass);
    builders.put(MIDDLE, new Builder(grade, true));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    claims = List.of(claim(MIDDLE, grass, Formation.Holding.HELD));
    guardedPlants.put(MIDDLE, grass);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, grass, PAVING.content(), grass, null, null, null, null, false));
    stopped("built by grade", MIDDLE, "line");
    plants = new RoadEvidence.PlantHistory(false, Map.of(MIDDLE, grass));
    passes();
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            new Name("peer"),
            grass,
            PAVING.content(),
            grass,
            null,
            null,
            null,
            null,
            false));
    stopped("built by grade", MIDDLE, "line");
  }

  @Test
  void aFittedPlantClearCannotTakeAnOrphanOrAnUnverifiedPlant() {
    report("road");
    var at = above(MIDDLE, 2);
    var grade = new Name("grade");
    builders.put(at, new Builder(grade, true));
    fitted = List.of(grade);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    clears.add(new Form.Clear(new Box(at, at)));
    capture.put(at, block("grass"));
    guardedClears.put(at, block("grass"));
    stopped("built by grade", at, "line");

    capture.put(above(at, -1), block("grass_block"));
    declared.put(at, AIR);
    for (var state :
        List.of(
            block("oak_leaves"),
            block("oak_log"),
            block("lily_pad"),
            block("pink_petals"),
            new BlockState("minecraft:tall_grass", Map.of("half", "upper")),
            new BlockState("minecraft:grass", Map.of("waterlogged", "true")))) {
      capture.put(at, state);
      guardedClears.put(at, state);
      stopped("built by grade", at, "line");
    }
  }

  @Test
  void fittedPetalsNeedTheirCompleteStateAndAnExactGuard() {
    report("road");
    var at = above(MIDDLE, 2);
    var grade = new Name("grade");
    builders.put(at, new Builder(grade, true));
    fitted = List.of(grade);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    clears.add(new Form.Clear(new Box(at, at)));
    capture.put(above(at, -1), block("grass_block"));
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "north", "flower_amount", "3"));
    capture.put(at, petals);
    guardedClears.put(at, petals);
    stopped("built by grade", at, "line");

    var edited =
        new BlockState("minecraft:pink_petals", Map.of("facing", "north", "flower_amount", "2"));
    capture.put(at, edited);
    stopped("built by grade", at, "line");
    var incomplete = new BlockState("minecraft:pink_petals", Map.of("facing", "north"));
    capture.put(at, incomplete);
    guardedClears.put(at, incomplete);
    stopped("built by grade", at, "line");
  }

  @Test
  void aFittedEarthworkCanCutItsGroundButTheRoadMustLeaveClearSpace() {
    var grading = new Name("grading");
    fitted = List.of(grading);
    var at = above(MIDDLE, 1);
    builders.put(at, new Builder(grading, true));
    capture.put(at, block("stone"));

    stopped("blocks the lane", at, "type");

    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    passes();

    parts.put(at, part(SpatialClass.BODY, "rail", block("stone")));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aFitCannotClearAnUnrelatedBuilderOrAHouse() {
    var grading = new Name("grading");
    fitted = List.of(grading);
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    var at = above(MIDDLE, 1);
    capture.put(at, block("dirt"));
    builders.put(at, new Builder(new Name("house"), true));

    stopped("blocks the lane", at, "type");

    builders.put(at, new Builder(grading, false));
    stopped("blocks the lane", at, "type");

    builders.put(at, new Builder(grading, true));
    capture.put(at, WALL);
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aFittedCutCanClearTheYieldingOriginalOfAFormerRaisedSidewalk() {
    var at = restoration();
    passes();

    // The claim also covers the next cell, which can be cut at the end of the run.
    parts.put(above(at, 1), parts.get(at));
    passes();

    parts.put(above(at, 2), parts.get(at));
    stopped("blocks the lane", above(at, 2), "type");
  }

  @Test
  void theRestorationNeedsTheFitAndTheReservedHeight() {
    var at = restoration();
    fitted = List.of();
    stopped("blocks the lane", at, "type");

    fitted = List.of(new Name("grading"));
    rows = List.of();
    stopped("blocks the lane", at, "type");

    rows = List.of(new Formation.Row(2, 7, 63, 1, 0));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aClaimMustGiveBackThisCellAndItsExactOriginalState() {
    var at = restoration();
    var original = parts.get(at).content();
    claims = List.of();
    stopped("blocks the lane", at, "type");

    claims = List.of(new Formation.Claim(2, 7, 65, 66, original, Formation.Holding.HELD));
    stopped("blocks the lane", at, "type");

    claims = List.of(new Formation.Claim(2, 6, 65, 66, original, Formation.Holding.GIVING_BACK));
    stopped("blocks the lane", at, "type");

    var snowy = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
    claims = List.of(new Formation.Claim(2, 7, 65, 66, snowy, Formation.Holding.GIVING_BACK));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void onlyAYieldingEarthRestorationCanGiveWayToTheCut() {
    var at = restoration();
    var original = parts.get(at).content();
    var earth = parts.get(at).role();
    parts.put(at, Part.earth(earth, "restore", original, Firmness.FIRM));
    stopped("blocks the lane", at, "type");

    parts.put(at, Part.earth(earth, "fill", original, Firmness.YIELDING));
    stopped("blocks the lane", at, "type");

    parts.put(at, part(SpatialClass.BODY, "restore", original));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void yieldingRestorationsStillCheckWaterAndOwnership() {
    var at = restoration();
    builders.put(at, new Builder(new Name("house"), true));
    stopped("built by house", at, "line");

    builders.clear();
    capture.put(at, WATER);
    stopped("change water", at, "kit");
  }

  @Test
  void aMatchingClaimCannotHideWaterOrABuiltBlock() {
    var at = restoration();
    var earth = parts.get(at).role();
    for (var state : List.of(WATER, WALL)) {
      parts.put(at, Part.earth(earth, "restore", state, Firmness.YIELDING));
      claims = List.of(new Formation.Claim(2, 7, 65, 65, state, Formation.Holding.GIVING_BACK));
      capture.put(at, state);
      stopped("blocks the lane", at, "type");
    }
  }

  /// The new lane is a block below a former sidewalk. Its captured block and original differ.
  private Position restoration() {
    var at = above(MIDDLE, 1);
    var original = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(at, Part.earth(earth, "restore", original, Firmness.YIELDING));
    capture.put(at, block("smooth_stone"));
    own = Set.of(at);
    fitted = List.of(new Name("grading"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    claims = List.of(new Formation.Claim(2, 7, 65, 66, original, Formation.Holding.GIVING_BACK));
    return at;
  }

  @Test
  void reviewKeepsTheFirstClearanceCutAndThePresenceOfAFit() {
    var first = above(MIDDLE, 2);
    capture.put(first, block("dirt"));
    capture.put(above(MIDDLE, 3), block("stone"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    fitted = List.of(new Name("grade"), new Name("bank"));
    var forms = List.<Form>of(new Form.Cells(parts));

    var result =
        RoadCheck.check(
            problem(forms), forms, declared, new Formation.Decoded(rows, List.of()), null);

    assertEquals(List.of(), result.stops());
    assertTrue(result.hasFit());
    assertEquals(first, result.firstCut());
  }

  @Test
  void aStandingCutRequiresTheFitAndAnExactClearanceReservation() {
    var at = above(MIDDLE, 4);
    capture.put(at, block("dirt"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));

    stopped("blocks the lane", at, "type");

    fitted = List.of(new Name("grading"));
    passes();

    rows = List.of(new Formation.Row(2, 7, 63, 4, 0));
    stopped("blocks the lane", at, "type");

    rows = List.of(new Formation.Row(3, 7, 63, 5, 0));
    stopped("blocks the lane", at, "type");

    rows = List.of(new Formation.Row(2, 7, 68, 5, 0));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aStandingCutCannotHideWaterDataOrTheRoadsOwnObstruction() {
    var at = above(MIDDLE, 1);
    fitted = List.of(new Name("grading"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    capture.put(at, WATER);
    stopped("blocks the lane", at, "type");

    capture.put(at, block("stone"));
    data = at;
    stopped("blocks the lane", at, "type");

    data = null;
    own = Set.of(at);
    stopped("blocks the lane", at, "type");
  }

  @Test
  void anIdenticalBlockNeedsNoReplacement() {
    capture.put(END, PAVING.content());
    builders.put(END, new Builder(new Name("house"), false));

    passes();
  }

  @Test
  void aBlockHoldingDataCannotBeAdoptedOrReplaced() {
    data = END;
    capture.put(END, PAVING.content());

    stopped("holding data", END, "line");
  }

  @Test
  void aKitBlockThatCanHoldDataStopsEvenOnAir() {
    parts.put(END, part(SpatialClass.SURFACE, "paving", block("chest")));

    stopped("can hold data", END, "kit");
  }

  @Test
  void anAdoptedBlockCannotBeRepaintedWithoutAnIndexedWrite() {
    capture.put(START, PAVING.content());
    capture.put(END, block("oak_log"));

    passes();

    parts.put(START, part(SpatialClass.SURFACE, "paving", block("stone")));
    stopped("outside its own work", START, "line");

    own = Set.of(START);
    passes();
  }

  @Test
  void drySlabBetweenTwoSourcesOverSolidGroundWouldGainWater() {
    placeSlabBetweenSources();
    stopped("form a source", MIDDLE, "kit");

    parts.put(MIDDLE, PAVING);
    passes();

    var doubleSlab =
        new BlockState("minecraft:stone_slab", Map.of("type", "double", "waterlogged", "false"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", doubleSlab));
    passes();
  }

  @Test
  void aDrySlabNeedsAtLeastOneSourceToChooseItsBank() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 5);
    var south = new Position(2, 64, 9);
    for (var outlet : List.of(north, south)) {
      capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
      capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    }
    passes();

    for (var outlet : List.of(north, south)) {
      var stream = capture.put(outlet, WALL);
      stopped("form a source", MIDDLE, "kit");
      capture.put(outlet, stream);
    }

    // Isolate a waterlogged edge from the separate lane clearance check.
    var dryEdge = parts.get(MIDDLE).content();
    remove = true;
    corners = List.of();
    parts.clear();
    parts.put(MIDDLE, part(SpatialClass.BODY, "edge", dryEdge));
    own = Set.of(MIDDLE);
    var above = above(MIDDLE, 1);
    missing = above;
    stopped("capture is missing", above, "line");
    missing = null;
    capture.put(above, WATER);
    stopped("form a source", MIDDLE, "kit");
    capture.put(above, new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true")));
    passes();
  }

  @Test
  void anOpenUndersideCanFeedAnUnchangedDrySlabBetweenDivertedSources() {
    placeSlabBetweenSources();
    var slab = parts.remove(MIDDLE).content();
    capture.put(MIDDLE, slab);
    for (var outlet : List.of(new Position(2, 64, 5), new Position(2, 64, 9))) {
      capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
      capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    }
    remove = true;
    corners = List.of();
    parts.clear();
    var above = above(MIDDLE, 1);
    // The underside is the only opening in the overhead source.
    capture.put(new Position(1, 65, 7), WALL);
    capture.put(new Position(3, 65, 7), WALL);
    capture.put(new Position(2, 65, 6), WALL);
    capture.put(new Position(2, 65, 8), WALL);
    own = Set.of(above);
    capture.put(above, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var top = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    parts.put(above, part(SpatialClass.BODY, "edge", top));
    stopped("form a source", MIDDLE, "kit");

    capture.put(above(MIDDLE, -1), AIR);
    passes();
  }

  @Test
  void anOpenClearCanFloodEvenWithoutSupportForANewSource() {
    var at = new Position(7, 64, 7);
    capture.put(at, block("dirt"));
    capture.put(new Position(7, 64, 6), WATER);
    capture.put(new Position(7, 64, 8), WATER);
    // Enclose both springs so the cleared cell is their only outlet.
    for (int z : List.of(6, 8)) {
      capture.put(new Position(6, 64, z), WALL);
      capture.put(new Position(8, 64, z), WALL);
      capture.put(new Position(7, 63, z), WALL);
    }
    capture.put(new Position(7, 64, 5), WALL);
    capture.put(new Position(7, 64, 9), WALL);
    clears.add(new Form.Clear(new Box(at, at)));

    stopped("Water would flow", at, "kit");

    capture.put(above(at, -1), block("stone"));
    stopped("Water would flow", at, "kit");

    var below = above(at, -1);
    clears.add(new Form.Clear(new Box(below, below)));
    stopped("Water would flow", at, "kit");
  }

  @Test
  void aNewDrySpongeAbsorbsWaterFromAnyOfItsSixNeighbors() {
    var at = withdrawal();
    clears.clear();
    parts.put(at, part(SpatialClass.BODY, "edge", block("sponge")));
    passes();

    for (var neighbor :
        List.of(
            above(at, 1),
            above(at, -1),
            new Position(6, 64, 7),
            new Position(8, 64, 7),
            new Position(7, 64, 6),
            new Position(7, 64, 8))) {
      capture.put(neighbor, WATER);
      stopped("sponge would absorb water", at, "kit");
      capture.put(neighbor, block("stone"));
    }
    capture.put(above(at, 1), new BlockState("minecraft:water", Map.of("level", "6")));
    stopped("sponge would absorb water", at, "kit");

    parts.put(at, part(SpatialClass.BODY, "edge", block("wet_sponge")));
    passes();
  }

  @Test
  void aSpongeUsesTheFinishedNeighborsIncludingWaterloggedBlocks() {
    var at = withdrawal();
    clears.clear();
    parts.put(at, part(SpatialClass.BODY, "edge", block("sponge")));
    var neighbor = new Position(7, 64, 6);
    capture.put(new Position(7, 64, 5), WATER);
    passes();

    var wet =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(neighbor, part(SpatialClass.BODY, "edge", wet));
    declared.put(neighbor, wet);
    stopped("sponge would absorb water", at, "kit");

    parts.remove(neighbor);
    declared.clear();
    missing = neighbor;
    stopped("capture is missing", neighbor, "line");

    capture.put(at, block("sponge"));
    passes();
  }

  @Test
  void withdrawingAnOwnedBlockCanOpenACellToOneSource() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    capture.put(side, WATER);
    stopped("Water would flow", at, "kit");

    capture.put(side, block("dirt"));
    passes();

    capture.put(above(at, 1), WATER);
    stopped("Water would flow", at, "kit");
  }

  @Test
  void flowingWaterFeedsAnOpeningOnlyWithStrengthLeftOrFromAbove() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    capture.put(above(side, -1), block("stone"));
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "7")));
    passes();

    capture.put(side, new BlockState("minecraft:water", Map.of("level", "6")));
    stopped("Water would flow", at, "kit");

    capture.put(side, block("dirt"));
    capture.put(above(at, 1), new BlockState("minecraft:water", Map.of("level", "7")));
    stopped("Water would flow", at, "kit");

    capture.put(above(at, 1), new BlockState("minecraft:water", Map.of("level", "8")));
    stopped("Water would flow", at, "kit");
  }

  @Test
  void theMiddleOfAContainedFallDoesNotSpreadSideways() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    var falling = new BlockState("minecraft:water", Map.of("level", "8"));
    capture.put(side, falling);
    capture.put(above(side, -1), falling);
    capture.put(above(side, 1), WATER);
    passes();

    capture.put(above(side, -1), block("stone"));
    stopped("Water would flow", at, "kit");

    capture.put(above(side, -1), new BlockState("minecraft:stone_slab", Map.of("type", "top")));
    stopped("Water would flow", at, "kit");

    capture.put(above(side, -1), new BlockState("minecraft:stone_slab", Map.of("type", "bottom")));
    stopped("Water would flow", at, "kit");

    capture.put(
        above(side, -1),
        new BlockState("minecraft:stone_slab", Map.of("type", "bottom", "waterlogged", "true")));
    passes();
  }

  @Test
  void aDrySlabBelowAFallReceivesOnlyANewSource() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    var below = above(side, -1);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "8")));
    capture.put(below, new BlockState("minecraft:stone_slab", Map.of("type", "bottom")));
    capture.put(above(below, -1), WALL);
    capture.put(new Position(6, 63, 6), WATER);
    stopped("Water would flow", at, "kit");

    capture.put(new Position(8, 63, 6), WATER);
    passes();
    capture.put(above(below, -1), AIR);
    stopped("Water would flow", at, "kit");
  }

  @Test
  void aSourceFollowsTheNearestDownwardOutletInsteadOfSpillingIntoTheLane() {
    var at = withdrawal();
    var source = new Position(7, 64, 6);
    var outlet = new Position(7, 64, 5);
    capture.put(source, WATER);
    capture.put(above(source, -1), WALL);
    capture.put(new Position(6, 64, 6), WALL);
    capture.put(new Position(8, 64, 6), WALL);
    capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
    capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    passes();

    capture.put(above(at, -1), AIR);
    stopped("Water would flow", at, "kit");
    capture.put(above(at, -1), WALL);
    capture.put(outlet, WALL);
    stopped("Water would flow", at, "kit");
    capture.put(outlet, AIR);
    capture.put(new Position(6, 64, 5), WALL);
    capture.put(new Position(8, 64, 5), WALL);
    capture.put(new Position(7, 64, 4), WALL);
    missing = above(outlet, -1);
    stopped("Water would flow", at, "kit");
  }

  @Test
  void aDryCompetingSlabCannotProveThatWaterWillStayOutOfTheLane() {
    var at = withdrawal();
    var source = new Position(7, 64, 6);
    var slab = new Position(7, 64, 5);
    var wetTop =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    capture.put(source, wetTop);
    capture.put(above(source, -1), block("dirt"));
    capture.put(above(slab, -1), WATER);
    capture.put(new Position(7, 64, 4), WALL);
    for (int dx : List.of(-1, 1)) {
      capture.put(new Position(7 + dx, 64, 5), WATER);
      var outlet = new Position(7 + 2 * dx, 64, 5);
      capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
      capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    }
    // Opposite slab halves leave no shared opening on the north face.
    capture.put(
        slab,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false", "type", "bottom")));
    stopped("Water would flow", at, "kit");

    // Even with a shared opening and a source below, a dry slab is only a possible outlet.
    capture.put(
        slab,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false", "type", "top")));
    stopped("Water would flow", at, "kit");

    // The game wets the top slab and turns level one into a source before the lane opens.
    capture.put(slab, wetTop);
    stopped("Water would flow", at, "kit");
    capture.put(slab, WATER);
    stopped("Water would flow", at, "kit");
    capture.put(slab, new BlockState("minecraft:water", Map.of("level", "1")));
    stopped("Water would flow", at, "kit");

    // The measured control has a contained fall below and solid banks on both sides.
    capture.put(new Position(6, 64, 5), WALL);
    capture.put(new Position(8, 64, 5), WALL);
    capture.put(above(slab, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    passes();
  }

  @Test
  void aMissingSideCanHideTheSecondSourceAtAnOutlet() {
    var at = withdrawal();
    var outlet = new Position(7, 64, 5);
    capture.put(new Position(7, 64, 6), WATER);
    capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
    capture.put(above(outlet, -1), WATER);
    missing = new Position(6, 64, 5);
    stopped("Water would flow", at, "kit");

    // A falling cell cannot support a new source even with an unknown neighbor.
    capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    passes();
  }

  @Test
  void aStreamFurtherAlongTheCompetingRouteCanBecomeASource() {
    var at = withdrawal();
    var outlet = new Position(7, 64, 4);
    capture.put(new Position(7, 64, 6), WATER);
    capture.put(new Position(7, 64, 5), AIR);
    capture.put(new Position(7, 63, 5), WALL);
    capture.put(new Position(6, 64, 5), WALL);
    capture.put(new Position(8, 64, 5), WALL);
    capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "2")));
    capture.put(above(outlet, -1), WATER);
    capture.put(new Position(6, 64, 4), WATER);
    capture.put(new Position(8, 64, 4), WATER);
    stopped("Water would flow", at, "kit");

    capture.put(new Position(8, 64, 4), WALL);
    passes();
  }

  @Test
  void aDropNeedsAnOpeningOnBothVerticalFaces() {
    var at = withdrawal();
    var source = new Position(7, 64, 6);
    var outlet = new Position(7, 64, 5);
    capture.put(source, WATER);
    capture.put(above(source, -1), WALL);
    capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
    // Isolate the vertical faces by sealing the three horizontal exits from the outlet.
    capture.put(new Position(6, 64, 5), WALL);
    capture.put(new Position(8, 64, 5), WALL);
    capture.put(new Position(7, 64, 4), WALL);
    var below = above(outlet, -1);
    capture.put(
        below,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top")));
    stopped("Water would flow", at, "kit");
    capture.put(
        below,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom")));
    passes();

    var dryBottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false", "type", "bottom"));
    capture.put(above(at, -1), WATER);
    capture.put(new Position(7, 64, 8), WATER);
    capture.put(new Position(7, 64, 9), new BlockState("minecraft:water", Map.of("level", "1")));
    capture.put(new Position(7, 63, 9), WATER);
    clears.clear();
    parts.put(at, part(SpatialClass.BODY, "edge", dryBottom));
    passes();
  }

  @Test
  void aSourceSearchesFourMoreStepsBeyondTheFirstOutlet() {
    var at = withdrawal();
    var source = new Position(7, 64, 6);
    capture.put(source, WATER);
    capture.put(above(source, -1), WALL);
    capture.put(new Position(7, 64, 5), AIR);
    for (int z = 0; z <= 6; z++) {
      capture.put(new Position(6, 64, z), WALL);
      capture.put(new Position(8, 64, z), WALL);
      capture.put(new Position(7, 63, z), WALL);
    }
    capture.put(new Position(7, 63, 0), AIR);
    stopped("Water would flow", at, "kit");
    capture.put(new Position(7, 63, 1), AIR);
    passes();

    capture.put(new Position(7, 64, 3), WALL);
    stopped("Water would flow", at, "kit");
  }

  @Test
  void threeNeighboringSourcesCanFeedAnOpeningWhileWaterFalls() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "8")));
    capture.put(above(side, -1), AIR);
    capture.put(new Position(6, 64, 6), WATER);
    capture.put(new Position(8, 64, 6), WATER);
    passes();

    capture.put(new Position(7, 64, 5), WATER);
    stopped("Water would flow", at, "kit");

    missing = above(side, -1);
    stopped("capture is missing", missing, "line");
  }

  @Test
  void aClosedWaterloggedFaceStopsOrdinaryFlow() {
    var at = withdrawal();
    var side = new Position(7, 64, 6);
    capture.put(side, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    capture.put(
        above(at, 1),
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom")));
    passes();

    capture.put(
        above(at, 1),
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top")));
    stopped("Water would flow", at, "kit");

    capture.put(above(at, 1), AIR);
    capture.put(
        side,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom")));
    stopped("Water would flow", at, "kit");
  }

  @Test
  void aChangedWashableTargetCanFloodButAnUnchangedOneIsOutsideTheEdit() {
    var at = withdrawal();
    clears.clear();
    parts.put(at, part(SpatialClass.BODY, "edge", block("torch")));
    capture.put(new Position(7, 64, 6), WATER);
    stopped("Water would flow", at, "kit");

    capture.put(at, block("torch"));
    passes();

    parts.put(at, part(SpatialClass.BODY, "edge", WALL));
    passes();
  }

  @Test
  void anOpenCellNeedsNeighborEvidenceButAKnownFlowWinsOverUnknowns() {
    var at = withdrawal();
    missing = above(at, 1);
    stopped("capture is missing", missing, "line");

    capture.put(new Position(7, 64, 6), WATER);
    stopped("Water would flow", at, "kit");
  }

  @Test
  void aDrySlabBetweenSourcesCannotGainWaterOverATorch() {
    placeSlabBetweenSources();
    capture.put(above(MIDDLE, -1), block("torch"));
    passes();
  }

  /// A former deck block in a dry cell, boxed in on all four sides and supported from below.
  private Position withdrawal() {
    var at = new Position(7, 64, 7);
    remove = true;
    corners = List.of();
    parts.clear();
    capture.put(at, WALL);
    own = Set.of(at);
    capture.put(above(at, -1), block("stone"));
    // The source immediately north of the lane has no competing downward outlet by default.
    capture.put(new Position(6, 64, 6), WALL);
    capture.put(new Position(8, 64, 6), WALL);
    capture.put(new Position(7, 64, 5), WALL);
    for (var side :
        List.of(
            new Position(6, 64, 7),
            new Position(8, 64, 7),
            new Position(7, 64, 6),
            new Position(7, 64, 8))) {
      capture.put(side, block("dirt"));
    }
    clears.add(new Form.Clear(new Box(at, at)));
    return at;
  }

  @Test
  void onlyFinalSourcesCountAndFlowingWaterDoesNotSupplyOne() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    capture.put(north, new BlockState("minecraft:water", Map.of("level", "2")));
    passes();

    parts.put(north, part(SpatialClass.BODY, "water", WATER));
    declared.put(north, WATER);
    stopped("form a source", MIDDLE, "kit");

    parts.put(north, part(SpatialClass.BODY, "edge", WALL));
    declared.put(north, WALL);
    passes();
  }

  @Test
  void closedRootsAndTheTopHalfOfAnOuterStairBlockTheSlab() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    for (var id : List.of("mangrove_roots", "oak_leaves")) {
      capture.put(north, new BlockState("minecraft:" + id, Map.of("waterlogged", "true")));
      passes();
    }
    capture.put(
        north,
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged", "true", "facing", "south", "half", "top", "shape", "outer_left")));
    passes();

    capture.put(
        north,
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged",
                "true",
                "facing",
                "south",
                "half",
                "bottom",
                "shape",
                "outer_left")));
    stopped("form a source", MIDDLE, "kit");
  }

  @Test
  void twoPartialStairFacesNeedACommonOpenQuarter() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    var target =
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged",
                "false",
                "facing",
                "north",
                "half",
                "bottom",
                "shape",
                "outer_left"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", target));
    capture.put(
        north,
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged",
                "true",
                "facing",
                "south",
                "half",
                "bottom",
                "shape",
                "outer_left")));
    passes();

    capture.put(
        north,
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged",
                "true",
                "facing",
                "south",
                "half",
                "bottom",
                "shape",
                "outer_right")));
    stopped("form a source", MIDDLE, "kit");
  }

  @Test
  void verticalPanelsAndSensorsCanCloseTheWaterPassage() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    capture.put(
        north,
        new BlockState("minecraft:ladder", Map.of("facing", "north", "waterlogged", "true")));
    passes();

    capture.put(
        north,
        new BlockState(
            "minecraft:oak_trapdoor",
            Map.of("facing", "north", "waterlogged", "true", "open", "true")));
    passes();

    capture.put(
        north,
        new BlockState(
            "minecraft:oak_trapdoor",
            Map.of("facing", "north", "waterlogged", "true", "open", "false")));
    stopped("form a source", MIDDLE, "kit");

    capture.put(north, new BlockState("minecraft:sculk_sensor", Map.of("waterlogged", "true")));
    var top = new BlockState("minecraft:stone_slab", Map.of("type", "top", "waterlogged", "false"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", top));
    passes();
  }

  @Test
  void solidPlantsSupportANewSourceButGrassDoesNot() {
    placeSlabBetweenSources();
    var below = above(MIDDLE, -1);
    for (var id : List.of("bamboo", "bamboo_sapling", "cactus")) {
      capture.put(below, block(id));
      stopped("form a source", MIDDLE, "kit");
    }
    capture.put(below, block("grass"));
    passes();
  }

  @Test
  void waterloggedFacesMustShareAnOpening() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    capture.put(
        north,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top")));
    passes();

    capture.put(
        north,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom")));
    stopped("form a source", MIDDLE, "kit");

    capture.put(
        north,
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "waterlogged", "true", "facing", "south", "half", "bottom", "shape", "straight")));
    passes();
  }

  @Test
  void oneUnknownNeighborCannotWetAnOtherwiseDrySlabAtTheCaptureEdge() {
    var at = new Position(2, 64, 0);
    corners = List.of(new Position(1, 64, 0), new Position(3, 64, 0));
    parts.clear();
    parts.put(corners.getFirst(), PAVING);
    parts.put(corners.getLast(), PAVING);
    var slab =
        new BlockState("minecraft:stone_slab", Map.of("type", "bottom", "waterlogged", "false"));
    parts.put(at, part(SpatialClass.SURFACE, "paving", slab));
    capture.put(at, block("dirt"));
    capture.put(above(at, -1), block("stone"));
    missing = new Position(2, 64, -1);
    passes();

    capture.put(new Position(2, 64, 1), WATER);
    stopped("capture is missing", missing, "line");

    capture.put(above(at, -1), AIR);
    passes();
  }

  @Test
  void onlyUnknownSidesThatCanSupplyASecondSourceNeedEvidence() {
    placeSlabBetweenSources();
    var north = new Position(2, 64, 6);
    var south = new Position(2, 64, 8);
    unknown = Set.of(north, south);
    stopped("capture is missing", north, "line");

    capture.put(above(MIDDLE, -1), AIR);
    passes();

    capture.put(above(MIDDLE, -1), block("stone"));
    var stairs =
        new BlockState(
            "minecraft:stone_stairs",
            Map.of(
                "facing", "north", "half", "bottom", "shape", "straight", "waterlogged", "false"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", stairs));
    passes();
  }

  @Test
  void actualSourcesTakePrecedenceOverAnUnknownSide() {
    placeSlabBetweenSources();
    parts.remove(START);
    corners = List.of(MIDDLE, END);
    var north = new Position(2, 64, 6);
    capture.put(north, AIR);
    capture.put(START, WATER);
    capture.put(new Position(0, 64, 7), WALL);
    unknown = Set.of(north);
    stopped("form a source", MIDDLE, "kit");

    unknown = Set.of(above(MIDDLE, -1));
    stopped("capture is missing", above(MIDDLE, -1), "line");
  }

  @Test
  void anUnknownPlacementStillStopsEvenWithoutPossibleSources() {
    missing = MIDDLE;
    stopped("capture is missing", MIDDLE, "line");
  }

  @Test
  void unchangedDrySlabsAreOutsideTheChangesAndMissingNeighborsStopTheCheck() {
    placeSlabBetweenSources();
    capture.put(MIDDLE, parts.get(MIDDLE).content());
    passes();

    capture.put(MIDDLE, block("dirt"));
    missing = new Position(2, 64, 6);
    stopped("capture is missing", missing, "line");
  }

  private void placeSlabBetweenSources() {
    var slab =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false", "type", "bottom"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", slab));
    capture.put(MIDDLE, block("dirt"));
    capture.put(above(MIDDLE, -1), block("stone"));
    for (int z : List.of(6, 8)) {
      capture.put(new Position(2, 64, z), WATER);
      capture.put(new Position(2, 63, z), WALL);
      capture.put(new Position(1, 64, z), WALL);
      capture.put(new Position(3, 64, z), WALL);
    }
    capture.put(new Position(2, 64, 5), WALL);
    capture.put(new Position(2, 64, 9), WALL);
  }

  @Test
  void retainingWaterCanStillOpenANewSideOrUnderside() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    var side = new Position(7, 64, 6);
    capture.put(side, AIR);
    stopped("Water would flow", side, "kit");

    parts.put(side, PAVING);
    passes();
    parts.remove(side);
    capture.put(side, WALL);
    var below = above(at, -1);
    capture.put(below, AIR);
    passes();

    var top = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    parts.put(at, part(SpatialClass.BODY, "edge", top));
    stopped("Water would flow", below, "kit");

    capture.put(below, WATER);
    passes();
  }

  @Test
  void aFlowingCellCanFormASourceOnItsOwnTickEvenWhenBothFeedsHaveShorterOutlets() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    var stream = new Position(7, 64, 6);
    capture.put(stream, new BlockState("minecraft:water", Map.of("level", "1")));
    capture.put(above(stream, -1), WALL);
    capture.put(new Position(7, 64, 5), WATER);
    for (var outlet : List.of(new Position(6, 64, 7), new Position(7, 64, 4))) {
      capture.put(outlet, new BlockState("minecraft:water", Map.of("level", "1")));
      capture.put(above(outlet, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    }
    stopped("form a source", stream, "kit");
  }

  @Test
  void aWetReplacementFollowsTheShortestOutletWhenOpeningADryBank() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    var bank = new Position(7, 64, 6);
    capture.put(bank, AIR);
    capture.put(above(bank, -1), WALL);
    var west = new Position(6, 64, 7);
    capture.put(west, new BlockState("minecraft:water", Map.of("level", "1")));
    capture.put(above(west, -1), new BlockState("minecraft:water", Map.of("level", "8")));
    passes();

    capture.put(above(bank, -1), AIR);
    stopped("Water would flow", bank, "kit");
    capture.put(above(bank, -1), WALL);
    capture.put(west, WALL);
    stopped("Water would flow", bank, "kit");
  }

  @Test
  void anExistingSideStreamCanKeepItsLevelBesideAContinuingFall() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true")));
    var roots = new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true"));
    parts.put(at, part(SpatialClass.BODY, "edge", roots));
    var stream = new Position(7, 64, 6);
    capture.put(stream, new BlockState("minecraft:water", Map.of("level", "1")));
    var supply = new Position(7, 64, 5);
    var falling = new BlockState("minecraft:water", Map.of("level", "8"));
    capture.put(supply, falling);
    capture.put(above(supply, -1), falling);
    passes();

    capture.put(supply, WALL);
    stopped("cut off flowing water", stream, "kit");
    capture.put(supply, roots);
    stopped("cut off flowing water", stream, "kit");
    capture.put(supply, new BlockState("minecraft:water", Map.of("level", "1")));
    stopped("cut off flowing water", stream, "kit");
  }

  @Test
  void closingAWetUndersideCanCutOffAFallButNotAnIndependentSource() {
    var at = withdrawal();
    clears.clear();
    var top = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    capture.put(at, top);
    var below = above(at, -1);
    capture.put(below, new BlockState("minecraft:water", Map.of("level", "8")));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    stopped("cut off flowing water", below, "kit");

    var otherTop =
        new BlockState("minecraft:oak_slab", Map.of("waterlogged", "true", "type", "top"));
    parts.put(at, part(SpatialClass.BODY, "edge", otherTop));
    passes();
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    capture.put(below, WATER);
    passes();
  }

  @Test
  void closingOneSideMattersOnlyWhenItWasTheStreamsSoleFeed() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true")));
    var roots = new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true"));
    parts.put(at, part(SpatialClass.BODY, "edge", roots));
    var side = new Position(7, 64, 6);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "1")));
    stopped("cut off flowing water", side, "kit");

    capture.put(new Position(7, 64, 5), WATER);
    passes();
    capture.put(new Position(7, 64, 5), WALL);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "8")));
    passes();
    capture.put(side, WATER);
    passes();
  }

  @Test
  void aNewSideFeedCanTurnAFallIntoASourceBeforeTheNextDownwardTick() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    var side = new Position(7, 64, 6);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "8")));
    capture.put(above(side, 1), WATER);
    capture.put(above(side, -1), WALL);
    passes();

    capture.put(new Position(7, 64, 5), WATER);
    stopped("form a source", side, "kit");
    capture.put(above(side, -1), AIR);
    passes();
  }

  @Test
  void openingAnUndersideCanTriggerSourceFormationInAnExistingFall() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var top = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    parts.put(at, part(SpatialClass.BODY, "edge", top));
    var below = above(at, -1);
    capture.put(below, new BlockState("minecraft:water", Map.of("level", "8")));
    capture.put(above(below, -1), WALL);
    capture.put(new Position(7, 63, 6), WATER);
    passes();

    capture.put(new Position(7, 63, 8), WATER);
    stopped("form a source", below, "kit");
  }

  @Test
  void aNewlyOpenedSourceStrengthensOnlyWeakerStreams() {
    var at = withdrawal();
    clears.clear();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    var top = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "top"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    var side = new Position(7, 64, 6);
    capture.put(side, new BlockState("minecraft:water", Map.of("level", "7")));
    stopped("strengthen flowing water", side, "kit");

    capture.put(side, new BlockState("minecraft:water", Map.of("level", "1")));
    passes();
    capture.put(new Position(7, 64, 5), WATER);
    capture.put(above(side, -1), WALL);
    stopped("form a source", side, "kit");

    capture.put(side, WATER);
    var below = above(at, -1);
    capture.put(below, new BlockState("minecraft:water", Map.of("level", "1")));
    passes();
    parts.put(at, part(SpatialClass.BODY, "edge", top));
    stopped("strengthen flowing water", below, "kit");
    capture.put(below, new BlockState("minecraft:water", Map.of("level", "8")));
    passes();
  }

  @Test
  void aWetReplacementMayKeepAnAlreadyOpenFace() {
    var at = withdrawal();
    clears.clear();
    var side = new Position(7, 64, 6);
    capture.put(side, AIR);
    capture.put(
        at, new BlockState("minecraft:oak_slab", Map.of("waterlogged", "true", "type", "bottom")));
    var bottom =
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true", "type", "bottom"));
    parts.put(at, part(SpatialClass.BODY, "edge", bottom));
    passes();

    missing = side;
    passes();
    capture.put(at, new BlockState("minecraft:mangrove_roots", Map.of("waterlogged", "true")));
    stopped("capture is missing", side, "line");
    missing = null;
    capture.put(
        side,
        new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false", "type", "bottom")));
    passes();
    capture.put(new Position(7, 64, 5), WATER);
    capture.put(above(side, -1), WALL);
    stopped("form a source", side, "kit");
  }

  @Test
  void drainingWaterFailsOnlyTheWaterRow() {
    var pond = new Position(7, 63, 7);
    capture.put(pond, WATER);
    clears.add(new Form.Clear(new Box(pond, pond)));

    stopped("change water", pond, "kit");
  }

  @Test
  void onlyTheExactDeclaredWaterChangePasses() {
    var pond = new Position(7, 63, 7);
    capture.put(pond, WATER);
    clears.add(new Form.Clear(new Box(pond, pond)));
    declared.put(pond, AIR);

    passes();

    declared.put(pond, block("dirt"));
    stopped("change water", pond, "kit");
  }

  @Test
  void aMissingDeclaredWaterChangeStops() {
    var at = new Position(7, 63, 7);
    declared.put(at, WATER);

    stopped("differ from the declared water change", at, "kit");
  }

  @Test
  void changingOnlyWaterloggingOrFlowLevelIsStillAChange() {
    var wet = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "true"));
    var dry = new BlockState("minecraft:stone_slab", Map.of("waterlogged", "false"));
    var at = new Position(7, 63, 7);
    capture.put(at, wet);
    own = Set.of(at);
    parts.put(at, part(SpatialClass.BODY, "border", dry));

    stopped("change water", at, "kit");

    capture.put(at, new BlockState("minecraft:water", Map.of("level", "3")));
    parts.put(at, part(SpatialClass.BODY, "border", WATER));
    stopped("change water", at, "kit");
  }

  @Test
  void aWalkOnlyTypeStillChecksChanges() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", block("stone_bricks")));
    passes();

    capture.put(START, WALL);
    stopped("outside its own work", START, "line");
  }

  @Test
  void anUnwalkableLoweredCellCannotHideTheMissingWalkSurface() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var torch = part(SpatialClass.EDGE, "paving", block("torch"));
    middleAfterLowering = new LoweredCell(torch.content(), Optional.of(torch));
    capture.put(above(MIDDLE, 1), block("dirt"));
    stopped("walk surface breaks", MIDDLE, "type");
  }

  @Test
  void aWalkNeedsClearanceAboveTheLoweredStepIncludingTheLastBlock() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var step = part(SpatialClass.EDGE, "step", block("stone_slab"));
    parts.put(above(MIDDLE, 1), step);
    capture.put(above(MIDDLE, 6), WALL);
    passes();

    var last = above(MIDDLE, 5);
    capture.put(last, block("dirt"));
    stopped("blocks the walk", last, "type");

    clears.add(new Form.Clear(new Box(last, last)));
    passes();
  }

  @Test
  void unrelatedPaintAboveAWalkCannotMoveTheClearanceUp() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var at = above(MIDDLE, 1);
    parts.put(at, part(SpatialClass.EDGE, "planter", WALL));
    stopped("blocks the walk", at, "type");
  }

  @Test
  void anUnexpectedBodyCannotHideAnObstructionAboveAWalk() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var at = above(MIDDLE, 1);
    parts.put(at, part(SpatialClass.BODY, "railing", WALL));
    stopped("blocks the walk", at, "type");
  }

  @Test
  void aWalkRailingCannotHideAHigherObstructionOrCoverItsInterior() {
    width = 3;
    strips = List.of(strip("trail", 2, 0));
    parts.clear();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        parts.put(new Position(at.x(), at.y(), z), part(SpatialClass.EDGE, "paving", WALL));
      }
    }
    var edge = new Position(MIDDLE.x(), MIDDLE.y(), 6);
    var rail = part(SpatialClass.BODY, "railing", WALL);
    parts.put(above(edge, 1), rail);
    var obstruction = above(edge, 2);
    capture.put(obstruction, WALL);
    checkHangingWalk(edge, obstruction);

    capture.remove(obstruction);
    parts.remove(above(edge, 1));
    parts.put(above(MIDDLE, 1), rail);
    checkHangingWalk(MIDDLE, above(MIDDLE, 1));
  }

  private void checkHangingWalk(Position base, Position obstruction) {
    var forms = List.<Form>of(new Form.Cells(parts));
    var result =
        RoadCheck.check(
            problem(forms),
            forms,
            Map.of(),
            new Formation.Decoded(List.of(), List.of()),
            null,
            null,
            Map.of(base, 1),
            at -> false,
            () -> false);
    var stop = result.stops().getFirst();
    assertTrue(stop.reason().contains("blocks the walk"), stop.reason());
    assertEquals(new Box(obstruction, obstruction), stop.box());
  }

  @Test
  void aDiagonalWalkCannotPassBetweenTwoWallsByTouchingCorners() {
    strips = List.of(strip("trail", 2, 0));
    corners = List.of(new Position(8, 64, 8), new Position(16, 64, 16));
    var line = Line.sharp(corners);
    for (var size : List.of(3, 5)) {
      width = size;
      parts.clear();
      var hanging = new LinkedHashMap<Position, Integer>();
      for (var cell : line.cells(width)) {
        var at = new Position(cell.at().x(), 64, cell.at().z());
        hanging.put(at, 1);
        parts.put(at, part(SpatialClass.EDGE, "paving", WALL));
        if (Math.abs(cell.at().z() - cell.at().x()) >= width / 2) {
          parts.put(above(at, 1), part(SpatialClass.BODY, "railing", WALL));
        }
      }
      var stops = checkHanging(hanging);
      if (width == 3) {
        assertTrue(stops.getFirst().reason().contains("Widen the path"));
      } else {
        assertEquals(List.of(), stops);
      }
    }
  }

  @Test
  void aHangingWalkCanReachBothEndsOutsideTheCenterStrip() {
    width = 5;
    strips = List.of(strip("left", 1, 3), strip("trail", 2, 1), strip("right", 1, 1));
    parts.clear();
    var hanging = new LinkedHashMap<Position, Integer>();
    for (var at : cornersAlongLine()) {
      for (int z = 5; z <= 9; z++) {
        var base = new Position(at.x(), at.y(), z);
        hanging.put(base, 1);
        parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
        if (z == 5 || z == 9) {
          parts.put(above(base, 1), part(SpatialClass.BODY, "railing", WALL));
        }
      }
    }
    assertEquals(List.of(), checkHanging(hanging));
    for (var at : cornersAlongLine()) {
      var travel = new Position(at.x(), at.y(), 8);
      parts.put(above(travel, 1), part(SpatialClass.EDGE, "step", WALL));
      parts.put(above(travel, 2), part(SpatialClass.EDGE, "step", WALL));
      assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
      parts.remove(above(travel, 1));
      parts.remove(above(travel, 2));
    }
  }

  @Test
  void sidewalksBesideDrivesMeasureTheirOwnPaintAndHeadroom() {
    width = 3;
    strips = List.of(strip("lane", 0, 2), fixedWalk(1));
    parts.clear();
    var columns = new ArrayList<RoadMeeting.Column>();
    var peerColumns = new ArrayList<Position>();
    var states = new LinkedHashMap<Position, BlockState>();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var base = new Position(at.x(), 64, z);
        columns.add(new RoadMeeting.Column(base, targetName));
        parts.put(base, z == 8 ? part(SpatialClass.EDGE, "paving", WALL) : PAVING);
        peerColumns.add(new Position(at.x(), 64, z + 3));
      }
      var edge = new Position(at.x(), 64, 9);
      states.put(edge, WALL);
      states.put(above(edge, 1), WALL);
    }
    var side = new Name("side");
    peer(
        "side",
        3,
        List.of(new Position(1, 64, 10), new Position(3, 64, 10)),
        List.of(strip("walk", 2, 1, 1), strip("lane", 0, 2)),
        peerColumns);
    peerSurfaces.put(side, states);
    var meeting =
        new RoadMeeting(
            columns,
            peerDecks,
            peerSurfaces,
            guardedClears,
            witnesses,
            peerSteps,
            Map.of(),
            true,
            Map.of());
    var formation = new Formation.Decoded(rows, List.of(), claims);
    var forms = List.<Form>of(new Form.Cells(parts));
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());

    var edge = new Position(2, 64, 8);
    capture.put(above(edge, 3), WALL);
    var stop =
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops().getFirst();
    assertEquals(new Box(edge, edge), stop.box());
    capture.clear();
    parts.put(edge, part(SpatialClass.EDGE, "paving", block("stone_slab")));
    forms = List.of(new Form.Cells(parts));
    var warning =
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).warnings().stream()
            .filter(item -> item.box().min().equals(edge))
            .findFirst()
            .orElseThrow();
    assertTrue(warning.reason().contains("y = 64.5"));
    assertEquals(new Box(edge, edge), warning.box());
  }

  @Test
  void anOpeningNeedsTheLiveBuilderOfTheExactRailAndClearSpaceAboveIt() {
    strips = List.of(strip("walk", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    report("road");
    var side = new Name("street");
    var line = List.of(new Position(5, 64, 6), new Position(5, 64, 8));
    var band =
        Line.sharp(line).cells(3).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer(
        "street",
        3,
        line,
        List.of(strip("one", 2, 1), strip("lane", 0, 1), strip("two", 2, 1)),
        band);
    var base = new Position(4, 64, 7);
    var rail = above(base, 1);
    var wall = block("stone_brick_wall");
    peerSurfaces.put(side, Map.of(base, WALL, rail, wall));
    var witness =
        new RoadMeeting.Witness(side, side, AIR, wall, wall, wall, null, null, null, true);
    var meeting =
        new RoadMeeting(
            reported,
            decks,
            decks,
            guardedClears,
            witnesses,
            acceptedClears,
            savedSoils::get,
            Map.of(),
            plants,
            guardedPlants,
            soilReleases,
            Map.of(side, Set.of(base)),
            false,
            Map.of(side, Set.of(base)),
            Map.of(rail, witness));
    var forms = List.<Form>of(new Form.Cells(parts));
    var formation = new Formation.Decoded(rows, List.of(), claims);
    capture.put(rail, wall);
    builders.put(rail, new Builder(side, false));
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());

    builders.put(rail, new Builder(new Name("other"), false));
    assertFalse(
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops().isEmpty());
    builders.put(rail, new Builder(side, false));
    capture.put(rail, block("glass"));
    assertFalse(
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops().isEmpty());
    capture.put(rail, wall);
    capture.put(above(rail, 1), WALL);
    assertFalse(
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops().isEmpty());
  }

  @Test
  void aProposedOpeningCannotOverrideTheWorkingRailsContinuingCoverage() {
    strips = List.of(strip("walk", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    parts.remove(END);
    var side = new Name("street");
    reported =
        List.of(
            new RoadMeeting.Column(START, targetName),
            new RoadMeeting.Column(MIDDLE, targetName),
            new RoadMeeting.Column(END, side));
    var line = List.of(new Position(4, 64, 6), new Position(4, 64, 8));
    var band =
        Line.sharp(line).cells(3).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer(
        "street",
        1,
        line,
        3,
        List.of(strip("one", 2, 1), strip("lane", 0, 1), strip("two", 2, 1)),
        band);
    var rail = above(END, 1);
    var wall = block("stone_brick_wall");
    peerSurfaces.put(side, Map.of(END, WALL, rail, wall));
    var opening = new RoadMeeting.Witness(side, side, AIR, wall, AIR, null, null, null, null, true);
    witnesses.put(
        END, new RoadMeeting.Witness(side, side, AIR, WALL, AIR, null, null, null, null, false));
    witnesses.put(rail, opening);
    var meeting =
        new RoadMeeting(
            reported,
            decks,
            decks,
            guardedClears,
            witnesses,
            acceptedClears,
            savedSoils::get,
            Map.of(),
            plants,
            guardedPlants,
            soilReleases,
            Map.of(),
            false,
            Map.of(side, Set.of(END)),
            Map.of(rail, opening));
    var forms = List.<Form>of(new Form.Cells(parts));
    var formation = new Formation.Decoded(rows, List.of(), claims);
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());

    witnesses.put(
        rail, new RoadMeeting.Witness(side, side, AIR, wall, AIR, null, null, null, null, false));
    var stops = RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops();
    assertEquals(1, stops.size(), stops.toString());
    assertTrue(stops.getFirst().reason().contains("The walk cannot meet"), stops.toString());
  }

  @Test
  void aStandingWalkCanMeetAnotherWalkWithAnExactFittedCut() {
    strips = List.of(fixedWalk(0));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var base = new Position(4, 64, 7);
    peer("side", 2, 0, 0, List.of(base, new Position(5, 64, 7)));
    peerSurfaces.put(new Name("side"), Map.of(base, WALL));
    var earth = above(END, 1);
    capture.put(earth, block("dirt"));
    fitted = List.of(new Name("grade"));
    rows = List.of(RoadFiles.pin(END, END.y(), Math.toIntExact(clearHeight)));
    var result = walkCheck();
    assertEquals(List.of(), result.stops());
    assertEquals(earth, result.firstCut());

    fitted = List.of();
    assertFalse(walkCheck().stops().isEmpty());
    fitted = List.of(new Name("grade"));
    rows = List.of();
    assertFalse(walkCheck().stops().isEmpty());
    capture.clear();
    capture.put(above(base, 1), block("dirt"));
    assertEquals(List.of(), walkCheck().stops());
    builders.put(above(base, 1), new Builder(new Name("house"), false));
    assertFalse(walkCheck().stops().isEmpty());
  }

  @Test
  void anOrdinarySidewalkCannotHideKnownPaintOrHeadroomBehindAnEnd() {
    strips = List.of(fixedWalk(0));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var side = new Name("street");
    var line = List.of(new Position(5, 64, 6), new Position(5, 64, 8));
    var band =
        Line.sharp(line).cells(3).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer(
        "street",
        3,
        line,
        List.of(strip("one", 2, 1), strip("lane", 0, 1), strip("two", 2, 1)),
        band);
    var base = new Position(4, 64, 7);
    walkEnds = List.of(END, base);
    assertEquals(List.of(), walkCheck().stops());
    peerSurfaces.put(side, Map.of());
    assertEquals(List.of(), walkCheck().stops());

    peerSurfaces.put(side, Map.of(base, block("stone_brick_wall")));
    assertTrue(walkCheck().stops().getFirst().reason().contains("paint and headroom"));
    peerSurfaces.put(side, Map.of(base, WALL, above(base, 2), WALL));
    assertTrue(walkCheck().stops().getFirst().reason().contains("paint and headroom"));
    peerSurfaces.put(side, Map.of(above(base, 2), WALL));
    assertTrue(walkCheck().stops().getFirst().reason().contains("paint and headroom"));
    peerSurfaces.put(side, Map.of(base, WALL));
    capture.put(above(base, 2), WALL);
    assertTrue(walkCheck().stops().getFirst().reason().contains("paint and headroom"));
    capture.clear();
    assertEquals(List.of(), walkCheck().stops());
  }

  @Test
  void aSharedFaceUsesTheFinishedWalkingHeightEvenWithoutAnOverlap() {
    strips = List.of(fixedWalk(0));
    var side = new Name("side");
    var neighbor = new Position(4, 64, 7);
    peer("side", 2, 0, 1, List.of(neighbor, new Position(5, 64, 7)));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    peerSurfaces.put(side, Map.of(neighbor, WALL, above(neighbor, 1), WALL));
    var meeting =
        new RoadMeeting(
            reported,
            peerDecks,
            peerSurfaces,
            guardedClears,
            witnesses,
            peerSteps,
            Map.of(),
            true,
            Map.of());
    var formation = new Formation.Decoded(rows, List.of(), claims);
    var forms = List.<Form>of(new Form.Cells(parts));
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());

    parts.put(END, part(SpatialClass.EDGE, "paving", block("stone_slab")));
    forms = List.of(new Form.Cells(parts));
    var result = RoadCheck.check(problem(forms), forms, declared, formation, meeting);
    assertEquals(List.of(), result.stops());
    var warning = result.warnings().getFirst();
    assertTrue(warning.reason().contains("y = 64.5"));
    assertTrue(warning.reason().contains("y = 66"));
    assertTrue(warning.reason().contains("up = 1"));
    assertEquals(new Box(END, END), warning.box());
  }

  @Test
  void aDistantOverpassBlocksRaisingTheAdjoiningSidewalk() {
    strips = List.of(fixedWalk(0));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var sidewalk = new ArrayList<Position>();
    for (int x = 4; x <= 24; x++) {
      for (int z = 7; z <= 9; z++) {
        sidewalk.add(new Position(x, 63, z));
      }
    }
    peer(
        "street",
        3,
        List.of(new Position(4, 63, 8), new Position(24, 63, 8)),
        List.of(fixedWalk(1), strip("lane", 0, 2)),
        sidewalk);
    var edge = sidewalk.getFirst();
    peerSurfaces.put(new Name("street"), Map.of(edge, block("stone_slab")));
    peerTypes.add(type());
    var open = walkCheck();
    assertEquals(List.of(), open.stops());
    assertTrue(open.warnings().getFirst().reason().contains("set up = 1 on strip walk"));

    peer("bridge", 0, 0, 0, List.of(new Position(20, 68, 6), new Position(20, 68, 7)));
    var blocked = walkCheck();
    assertEquals(List.of(), blocked.stops());
    var warning = blocked.warnings().getFirst().reason();
    assertTrue(warning.contains("Lower the line of road"), warning);
  }

  @Test
  void anOrdinaryMeetingChecksTheActualStepOnBothSides() {
    strips = List.of(strip("path", 2, 0));
    var neighbor = new Position(4, 64, 7);
    peer("side", 2, 0, 1, List.of(neighbor, new Position(5, 64, 7)));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    peerSurfaces.put(new Name("side"), Map.of(neighbor, WALL, above(neighbor, 1), WALL));
    var step = above(END, 1);
    rows =
        List.of(
            RoadFiles.pin(START, 64, Math.toIntExact(clearHeight)),
            RoadFiles.pin(MIDDLE, 64, Math.toIntExact(clearHeight)),
            RoadFiles.pin(END, 65, Math.toIntExact(clearHeight)));
    claims =
        List.of(
            claim(START, AIR, Formation.Holding.HELD),
            claim(MIDDLE, AIR, Formation.Holding.HELD),
            new Formation.Claim(3, 7, 64, 65, AIR, Formation.Holding.HELD));
    stopped("omits its step", step, "line");
    parts.put(step, part(SpatialClass.EDGE, "paving", block("stone_slab")));
    stopped("omits its step", step, "line");

    var slab = new BlockState("minecraft:stone_slab", Map.of("type", "bottom"));
    parts.put(step, part(SpatialClass.EDGE, "step", slab));
    var check = walkCheck();
    assertEquals(List.of(), check.stops());
    assertEquals(List.of(), check.warnings());
    parts.put(MIDDLE, part(SpatialClass.EDGE, "paving", slab));
    var entrance = walkCheck().warnings().getFirst();
    assertTrue(entrance.reason().contains("leave up out on strip path"));
    assertTrue(entrance.reason().contains("walk_ends = [[2, 64, 7], [3, 64, 7]]"));
    walkEnds = List.of(MIDDLE, END);
    assertEquals(List.of(), walkCheck().warnings());
    walkEnds = List.of();
    parts.put(MIDDLE, part(SpatialClass.EDGE, "paving", WALL));

    var stairs = new BlockState("minecraft:stone_stairs", Map.of("facing", "east"));
    stepPaint = stairs;
    parts.put(step, part(SpatialClass.EDGE, "step", stairs));
    assertEquals(List.of(), walkCheck().warnings());

    var reversed = new BlockState("minecraft:stone_stairs", Map.of("facing", "west"));
    stepPaint = reversed;
    parts.put(step, part(SpatialClass.EDGE, "step", reversed));
    stopped("outside its winning layers", step, "line");
    parts.remove(step);
    rows =
        List.of(
            RoadFiles.pin(START, 64, Math.toIntExact(clearHeight)),
            RoadFiles.pin(MIDDLE, 64, Math.toIntExact(clearHeight)),
            RoadFiles.pin(END, 64, Math.toIntExact(clearHeight)));
    claims =
        List.of(
            claim(START, AIR, Formation.Holding.HELD),
            claim(MIDDLE, AIR, Formation.Holding.HELD),
            claim(END, AIR, Formation.Holding.HELD));
    var warning = walkCheck().warnings().getFirst();
    assertTrue(warning.reason().contains("y = 65"));
    assertTrue(warning.reason().contains("y = 66"));
    assertTrue(warning.reason().contains("up = 1"));
    assertEquals(new Box(END, END), warning.box());
    stepPaint = WALL;
    assertEquals(1, walkCheck().warnings().size());

    stepPaint = slab;
    var roof = above(END, 5);
    capture.put(roof, WALL);
    var underRoof = walkCheck();
    assertEquals(List.of(), underRoof.stops());
    assertTrue(underRoof.warnings().getFirst().reason().contains("for side alone"));
    parts.put(step, part(SpatialClass.EDGE, "step", slab));
    stopped("outside its winning layers", step, "line");
  }

  private RoadCheck.Result walkCheck() {
    var forms = List.<Form>of(new Form.Cells(parts));
    var meeting =
        new RoadMeeting(reported, peerDecks, peerSurfaces, guardedClears, witnesses, peerSteps);
    return RoadCheck.check(
        problem(forms), forms, declared, new Formation.Decoded(rows, List.of(), claims), meeting);
  }

  @Test
  void aStandingWalkChecksTheHeadroomAboveAnAcceptedPeerRail() {
    width = 3;
    strips = List.of(strip("trail", 2, 0));
    var side = new Name("side");
    var peerColumns = new ArrayList<Position>();
    var columns = new ArrayList<RoadMeeting.Column>();
    var states = new LinkedHashMap<Position, BlockState>();
    parts.clear();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var base = new Position(at.x(), 64, z);
        if (!at.equals(END)) {
          parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
          columns.add(new RoadMeeting.Column(base, targetName));
          continue;
        }
        columns.add(new RoadMeeting.Column(base, side));
        peerColumns.add(base);
        peerColumns.add(new Position(4, 64, z));
        states.put(base, WALL);
        if (z != 7) {
          states.put(above(base, 1), block("stone_brick_wall"));
        }
      }
    }
    peer(
        "side",
        3,
        List.of(END, new Position(4, 64, 7)),
        List.of(strip("left", 1, 1), strip("run", 0, 1), strip("right", 1, 1)),
        peerColumns);
    peerSurfaces.put(side, states);
    var edge = new Position(3, 64, 6);
    var meeting =
        new RoadMeeting(
            columns,
            peerDecks,
            peerSurfaces,
            guardedClears,
            witnesses,
            peerSteps,
            Map.of(side, Set.of(edge)),
            false,
            Map.of(side, Set.of(edge, new Position(3, 64, 8))));
    var forms = List.<Form>of(new Form.Cells(parts));
    var formation = new Formation.Decoded(rows, List.of(), claims);
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());
    capture.put(above(edge, 3), WALL);
    var stops = RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops();
    assertTrue(stops.getFirst().reason().contains("blocks the walk"));
    assertEquals(new Box(edge, edge), stops.getFirst().box());
  }

  @Test
  void aWalkThatLostAllHangingBasesStillNeedsAnOpenEnd() {
    strips = List.of(strip("trail", 2, 0));
    peer(
        "side",
        1,
        List.of(END, new Position(4, 64, 7)),
        List.of(openEdge()),
        List.of(END, new Position(4, 64, 7)));
    reported =
        List.of(
            new RoadMeeting.Column(START, targetName),
            new RoadMeeting.Column(MIDDLE, targetName),
            new RoadMeeting.Column(END, new Name("side")));
    parts.remove(END);
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var forms = List.<Form>of(new Form.Cells(parts));
    var side = new Name("side");
    var meeting =
        new RoadMeeting(
            reported,
            peerDecks,
            peerSurfaces,
            guardedClears,
            witnesses,
            peerSteps,
            Map.of(),
            true,
            Map.of());
    peerSurfaces.put(side, Map.of(END, WALL));
    assertEquals(
        List.of(),
        RoadCheck.check(
                problem(forms),
                forms,
                declared,
                new Formation.Decoded(rows, List.of(), claims),
                meeting)
            .stops());
    peerSurfaces.put(side, Map.of(END, WALL, above(END, 1), WALL));
    var stops =
        RoadCheck.check(
                problem(forms),
                forms,
                declared,
                new Formation.Decoded(rows, List.of(), claims),
                meeting)
            .stops();
    assertTrue(stops.getFirst().reason().contains("Widen the path"));
  }

  @Test
  void aHangingWalkUsesOnlyABearingPeerBorderWithClearSpaceAboveIt() {
    strips = List.of(strip("trail", 2, 0));
    var positions = across(64);
    peer(
        "side",
        1,
        List.of(positions.getFirst(), positions.getLast()),
        List.of(openEdge()),
        positions);
    report("side");
    parts.remove(MIDDLE);
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var hanging = Map.of(START, 1, END, 1);
    var side = new Name("side");
    peerSurfaces.put(side, Map.of(MIDDLE, WALL));
    assertEquals(List.of(), checkHanging(hanging));
    for (var paint : List.of(block("torch"), block("stone_brick_wall"))) {
      peerSurfaces.put(side, Map.of(MIDDLE, paint));
      assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
    }
    peerSurfaces.put(side, Map.of(MIDDLE, WALL, above(MIDDLE, 1), WALL));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
    peerSurfaces.put(side, Map.of(MIDDLE, WALL));
    capture.put(above(MIDDLE, 3), WALL);
    assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
  }

  @Test
  void aStandingWinnerChecksTheAcceptedHangingApproach() {
    var side = new Name("side");
    var high = across(65);
    crossing("side", 2, 0, 0, 65);
    report("road");
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block("stone_slab")));
    peerSurfaces.put(side, Map.of(high.getFirst(), WALL, high.getLast(), WALL));
    var forms = List.<Form>of(new Form.Cells(parts));
    for (boolean localSpan : List.of(false, true)) {
      Map<Name, Set<Position>> peerSpans = localSpan ? Map.of() : Map.of(side, Set.of(high.get(1)));
      var meeting =
          new RoadMeeting(
              reported,
              peerDecks,
              peerSurfaces,
              guardedClears,
              witnesses,
              peerSteps,
              peerSpans,
              localSpan,
              Map.of());
      var result =
          RoadCheck.check(
              problem(forms),
              forms,
              declared,
              new Formation.Decoded(rows, List.of(), claims),
              meeting,
              null,
              Map.of(),
              at -> false,
              () -> false);
      assertTrue(result.stops().getFirst().reason().contains("crossing blocks the walk"));
    }
  }

  @Test
  void eachWalkBesideAMedianMustReachBothEnds() {
    width = 7;
    strips = List.of(strip("left", 2, 3), strip("median", 1, 1), strip("right", 2, 3));
    parts.clear();
    var hanging = new LinkedHashMap<Position, Integer>();
    for (var at : cornersAlongLine()) {
      for (int z = 4; z <= 10; z++) {
        var base = new Position(at.x(), at.y(), z);
        hanging.put(base, 1);
        parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
        if (z == 4 || z == 10) {
          parts.put(above(base, 1), part(SpatialClass.BODY, "railing", WALL));
        }
      }
    }
    assertEquals(List.of(), checkHanging(hanging));
    for (int z = 5; z <= 6; z++) {
      var at = new Position(2, 64, z);
      parts.put(above(at, 1), part(SpatialClass.EDGE, "step", WALL));
      parts.put(above(at, 2), part(SpatialClass.EDGE, "step", WALL));
    }
    assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
  }

  @Test
  void aHangingWalkNeedsFaceConnectedTravelBetweenTheWalls() {
    width = 3;
    strips = List.of(strip("trail", 2, 0));
    parts.clear();
    var hanging = new LinkedHashMap<Position, Integer>();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var base = new Position(at.x(), at.y(), z);
        hanging.put(base, 1);
        parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
        if (z != 7) {
          parts.put(above(base, 1), part(SpatialClass.BODY, "railing", WALL));
        }
      }
    }
    assertEquals(List.of(), checkHanging(hanging));
    parts.remove(above(new Position(1, 64, 6), 1));
    parts.remove(above(new Position(3, 64, 8), 1));
    parts.put(above(MIDDLE, 1), part(SpatialClass.EDGE, "step", WALL));
    parts.put(above(MIDDLE, 2), part(SpatialClass.EDGE, "step", WALL));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("Widen the path"));
  }

  @Test
  void aSplitTipDoesNotExposeThePrecedingJoinedShoulder() {
    corners = List.of(new Position(21, 80, 8), new Position(21, 80, 40), new Position(38, 80, 72));
    radii = List.of(16L);
    joinedRamp();

    var tip = new Position(23, 80, 51);
    var joined = new Position(23, 80, 50);
    var hanging = Map.of(tip, 1, joined, 1);
    var rail = part(SpatialClass.BODY, "railing", WALL);
    parts.put(above(tip, 1), rail);
    assertEquals(List.of(), checkHanging(hanging));
    parts.put(above(joined, 1), rail);
    var stop = checkHanging(hanging).getFirst();
    assertTrue(stop.reason().contains("exposed hanging edge"), stop.reason());
    assertEquals(new Box(above(joined, 1), above(joined, 1)), stop.box());
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void anOpenTerminalBeyondAMergeIsNotASplit(boolean reverse) {
    var line =
        List.of(
            new Position(21, 80, 8),
            new Position(21, 80, 32),
            new Position(26, 80, 60),
            new Position(26, 80, 82));
    corners = reverse ? line.reversed() : line;
    radii = List.of(16L, 16L);
    var meetings = joinedRamp();
    var deck = meetings.deck();
    var terminal = new Position(23, 80, 82);
    var wall = above(terminal, 1);
    var rails =
        RoadRailings.exposedRails(
            deck, Collections.nCopies(deck.stations().size(), 1), meetings.winningFaces());
    assertFalse(rails.contains(wall));

    var hanging = Map.of(terminal, 1);
    assertEquals(List.of(), checkHanging(hanging));
    parts.put(wall, part(SpatialClass.BODY, "railing", WALL));
    var stop = checkHanging(hanging).getFirst();
    assertTrue(stop.reason().contains("exposed hanging edge"), stop.reason());
    assertEquals(new Box(wall, wall), stop.box());
  }

  /// Build the elected paving for a ramp that meets the freeway on its right.
  private RoadMeetings joinedRamp() {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    width = 7;
    rank = 3;
    strips = List.of(strip("left", 1, 1), strip("lane", 0, 0), strip("right", 1, 1));
    var line = List.of(new Position(16, 80, 2), new Position(16, 80, 90));
    peer("main", 4, line, 13, strips, List.of());
    var main = RoadDeck.lay(peerRoads.getFirst(), peerTypes.getFirst());
    peerDecks.put(main.name(), main.columns().stream().map(RoadDeck.Column::at).toList());
    var meetings = RoadMeetings.join(RoadDeck.lay(road(), type()), List.of(main), 4);
    var ramp = meetings.deck();
    reported =
        ramp.columns().stream().map(c -> new RoadMeeting.Column(c.at(), ramp.winner(c))).toList();
    parts.clear();
    for (var column : ramp.ownedColumns()) {
      parts.put(
          column.at(),
          column.strip().use() == RoadDeck.Use.DRIVE
              ? PAVING
              : part(SpatialClass.EDGE, "paving", WALL));
    }

    return meetings;
  }

  /// The two roads share the first column of the new road. Only the previous writer's installed
  /// wall and its own supporting layer may pass to the winning strip.
  @Test
  void aRailHandoverUsesTheExposedWinningEdgeAndTheExactPriorBuilder() {
    width = 3;
    strips = List.of(strip("north", 1, 1), strip("lane", 0, 1), strip("south", 1, 1));
    var columns = new ArrayList<RoadMeeting.Column>();
    var peerColumns = new ArrayList<Position>();
    var hanging = new LinkedHashMap<Position, Integer>();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var base = new Position(at.x(), at.y(), z);
        columns.add(new RoadMeeting.Column(base, targetName));
        hanging.put(base, 1);
        if (z != 7) {
          parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
        }
        if (at.equals(START)) {
          peerColumns.add(base);
          peerColumns.add(new Position(0, at.y(), z));
        }
      }
    }
    reported = columns;
    peer("west", 3, List.of(new Position(0, 64, 7), START), strips, peerColumns);
    var base = new Position(1, 64, 6);
    var rail = above(base, 1);
    var west = new Name("west");
    var old = block("stone_brick_wall");
    parts.put(rail, part(SpatialClass.BODY, "railing", WALL));
    capture.put(base, WALL);
    capture.put(rail, old);
    builders.put(base, new Builder(west, false));
    builders.put(rail, new Builder(west, false));
    witnesses.put(rail, held("west", "west", old, false));
    witnesses.put(base, held("west", "west", WALL, false));
    assertEquals(List.of(), checkHanging(hanging));

    // An unchanged adoption still has west in both builder answers. Neither layer alone
    // suffices to authorize repainting the railing.
    var savedBase = witnesses.get(base);
    var savedRail = witnesses.get(rail);
    witnesses.put(rail, adopted(west, old));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    witnesses.put(base, adopted(west, WALL));
    assertEquals(List.of(), checkHanging(hanging));
    witnesses.put(rail, savedRail);
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    witnesses.put(base, savedBase);

    capture.put(rail, block("glass"));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    capture.put(rail, block("dirt"));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    capture.put(rail, old);
    builders.remove(base);
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    builders.put(base, new Builder(west, false));
    witnesses.remove(base);
    assertTrue(checkHanging(hanging).getFirst().reason().contains("built by west"));
    witnesses.put(base, held("west", "west", WALL, false));
    claims = List.of(claim(rail, block("dirt"), Formation.Holding.HELD));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("belongs to west"));
    claims = List.of();
    hanging.remove(base);
    assertTrue(checkHanging(hanging).getFirst().reason().contains("exposed hanging edge"));
    hanging.put(base, 1);
    parts.put(rail, part(SpatialClass.BODY, "other", WALL));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("exposed hanging edge"));
  }

  /// The current road adopted an unchanged block still indexed to the earlier builder.
  private RoadMeeting.Witness adopted(Name builder, BlockState state) {
    return new RoadMeeting.Witness(
        builder, targetName, block("dirt"), state, state, state, builder, targetName, state, false);
  }

  private List<Stop> checkHanging(Map<Position, Integer> hanging) {
    var forms = List.<Form>of(new Form.Cells(parts));
    var meeting =
        reported == null
            ? null
            : new RoadMeeting(
                reported, peerDecks, peerSurfaces, guardedClears, witnesses, peerSteps);
    return RoadCheck.check(
            problem(forms),
            forms,
            declared,
            new Formation.Decoded(rows, List.of(), claims),
            meeting,
            null,
            hanging,
            at -> false,
            () -> false)
        .stops();
  }

  @Test
  void aHangingWalkStopsWhenThinPavingHasNoCapturedSupport() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    parts.put(MIDDLE, part(SpatialClass.EDGE, "paving", block("white_carpet")));
    missing = above(MIDDLE, -1);

    var stops = checkHanging(Map.of(MIDDLE, 1));
    assertEquals(1, stops.size());
    var stop = stops.getFirst();
    assertEquals(new Box(missing, missing), stop.box());
    assertTrue(stop.reason().contains("capture is missing"));
  }

  @Test
  void aCliffHintKeepsTheClearanceStopAndOnlyExplainsUnclaimedDryGround() {
    var at = above(MIDDLE, 1);
    capture.put(at, block("stone"));
    for (int support : List.of(1, 2)) {
      var stop = cliffStop(support);
      assertEquals(new Box(at, at), stop.box());
      assertEquals(new Name("type"), stop.subject().orElseThrow().member());
      assertTrue(stop.reason().contains("clear_over_road"));
      assertTrue(stop.reason().contains("straight section along x or z"));
    }

    own = Set.of(at);
    assertFalse(cliffStop(1).reason().contains("cliff"));
    own = Set.of();
    data = at;
    assertFalse(cliffStop(1).reason().contains("cliff"));
    data = null;
    builders.put(at, new Builder(new Name("house"), false));
    assertTrue(cliffStop(1).reason().contains("house blocks"));
    builders.clear();
    capture.put(at, WATER);
    assertFalse(cliffStop(1).reason().contains("cliff"));
  }

  private Stop cliffStop(int support) {
    var forms = List.<Form>of(new Form.Cells(parts));
    return RoadCheck.check(
            problem(forms),
            forms,
            Map.of(),
            new Formation.Decoded(List.of(), List.of()),
            null,
            null,
            Map.of(MIDDLE, support),
            at -> true,
            () -> false)
        .stops()
        .getFirst();
  }

  @Test
  void onlyAVerifiedRailCanOccupyTheGroundAboveAHangingEdge() {
    width = 3;
    strips = List.of(strip("north", 1, 1), strip("lane", 0, 1), strip("south", 1, 1));
    reported = new ArrayList<>();
    var hanging = new LinkedHashMap<Position, Integer>();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var base = new Position(at.x(), at.y(), z);
        reported.add(new RoadMeeting.Column(base, targetName));
        hanging.put(base, 1);
        if (z != 7) {
          parts.put(base, part(SpatialClass.EDGE, "paving", WALL));
        }
      }
    }
    var edge = new Position(2, 64, 6);
    var rail = above(edge, 1);
    capture.put(edge, block("dirt"));
    parts.put(rail, part(SpatialClass.BODY, "railing", block("stone")));
    assertEquals(List.of(), checkHanging(hanging));
    parts.put(rail, part(SpatialClass.BODY, "other", block("stone")));
    assertTrue(checkHanging(hanging).getFirst().reason().contains("exposed hanging edge"));
  }

  @Test
  void aWalkAllowsOnlyTheCutReservedForItsFittedEarthwork() {
    strips = List.of(strip("trail", 2, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var at = above(MIDDLE, 1);
    capture.put(at, block("stone"));
    fitted = List.of(new Name("grade"));
    stopped("blocks the walk", at, "type");

    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    passes();
    builders.put(at, new Builder(new Name("house"), true));
    stopped("blocks the walk", at, "type");
  }

  @Test
  void aWalkBesideADriveAndAnEdgeAloneDoNotBecomeLanes() {
    width = 3;
    strips = List.of(strip("side", 2, 1), strip("lane", 0, 1), strip("bank", 1, 1));
    var edge = part(SpatialClass.EDGE, "paving", WALL);
    for (var at : cornersAlongLine()) {
      parts.put(new Position(at.x(), 64, 6), edge);
      parts.put(new Position(at.x(), 64, 8), edge);
    }
    capture.put(new Position(2, 65, 6), WALL);
    capture.put(new Position(2, 65, 8), WALL);
    passes();

    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> edge);
    passes();
  }

  @Test
  void soilAgainstAnEdgeNeedsACutButADetachedOverhangCanStay() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var soil = above(MIDDLE, 1);
    capture.put(soil, block("grass_block"));
    passes();
    capture.put(MIDDLE, block("dirt"));
    stopped("covers the road", soil, "type");

    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 64, 5, 0));
    stopped("covers the road", soil, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    passes();
    builders.put(soil, new Builder(new Name("house"), true));
    stopped("covers the road", soil, "type");
    builders.clear();
    data = soil;
    stopped("covers the road", soil, "type");

    fitted = List.of();
    data = null;
    capture.remove(soil);
    capture.put(above(soil, 1), block("grass_block"));
    capture.put(above(soil, 2), block("azure_bluet"));
    passes();
  }

  @Test
  void onlyAnIndexedStoneBankWithItsOriginalOverhangMayUseHeldAir() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    var stone = block("stone");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", stone));
    var above = above(MIDDLE, 1);
    capture.put(MIDDLE, stone);
    capture.put(above, stone);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, AIR, stone, AIR, null, null, null, null, false));
    claims = List.of(claim(MIDDLE, AIR, Formation.Holding.HELD));
    savedSoils.put(above, stone);
    stopped("covers the road", above, "type");

    own = Set.of(MIDDLE);
    passes();
    savedSoils.put(above, AIR);
    stopped("covers the road", above, "type");
    savedSoils.put(above, stone);
    capture.put(above, block("dirt"));
    stopped("covers the road", above, "type");
  }

  @Test
  void oldPavingCannotHideTheRiseThroughAnIndexedBank() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var above = above(MIDDLE, 1);
    var original = block("dirt");
    capture.put(MIDDLE, WALL);
    capture.put(above, block("grass_block"));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, original, WALL, original, null, null, null, null, false));
    claims = List.of(claim(MIDDLE, original, Formation.Holding.HELD));
    own = Set.of(MIDDLE);
    stopped("covers the road", above, "type");

    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    passes();
    builders.put(above, new Builder(new Name("house"), true));
    stopped("covers the road", above, "type");
  }

  @Test
  void aFreshSinglePlantNeedsItsExactDefaultAndNoPriorKeeperOrBuilder() {
    report("road");
    var at = above(MIDDLE, 2);
    var plant = block("brown_mushroom");
    capture.put(at, plant);
    capture.put(above(MIDDLE, 1), block("grass_block"));
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    stopped("blocks the lane", at, "type");
    defaults.put(plant.block(), plant);
    passes();
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    stopped("blocks the lane", at, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    builders.put(at, new Builder(new Name("grade"), true));
    stopped("blocks the lane", at, "type");
    builders.clear();
    own = Set.of(at);
    stopped("blocks the lane", at, "type");
    own = Set.of();
    claims = List.of(claim(at, plant, Formation.Holding.HELD));
    stopped("blocks the lane", at, "type");
    claims = List.of();
    var sapling = new BlockState("minecraft:oak_sapling", Map.of("stage", "0"));
    defaults.put(sapling.block(), sapling);
    capture.put(at, sapling);
    stopped("blocks the lane", at, "type");
    capture.put(at, block("oak_sapling"));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void aFittedPairNeedsBothDryHalvesAndTheWholePinOnUnclaimedSoil() {
    report("road");
    var lower = above(MIDDLE, 2);
    var upper = above(MIDDLE, 3);
    var grass = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var head = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(above(MIDDLE, 1), block("grass_block"));
    capture.put(lower, grass);
    capture.put(upper, head);
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 4, 0));
    passes();

    rows = List.of(new Formation.Row(2, 7, 63, 3, 0));
    stopped("blocks the lane", lower, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 4, 0));
    capture.put(upper, AIR);
    stopped("blocks the lane", lower, "type");
    capture.put(upper, new BlockState("minecraft:large_fern", Map.of("half", "upper")));
    stopped("blocks the lane", lower, "type");
    capture.put(upper, head);
    builders.put(upper, new Builder(new Name("house"), true));
    stopped("blocks the lane", lower, "type");
    builders.clear();
    own = Set.of(lower);
    stopped("blocks the lane", lower, "type");
    own = Set.of();
    claims = List.of(claim(upper, head, Formation.Holding.HELD));
    stopped("blocks the lane", lower, "type");
    claims = List.of();
    data = upper;
    stopped("blocks the lane", lower, "type");
    data = null;
    capture.put(above(MIDDLE, 1), AIR);
    stopped("blocks the lane", lower, "type");
  }

  @Test
  void aClearAboveFreshPavingNeedsItsOwnClaim() {
    report("road");
    var at = above(MIDDLE, 1);
    var soil = block("grass_block");
    capture.put(MIDDLE, soil);
    clears.add(new Form.Clear(new Box(at, at)));
    claims = List.of(claim(MIDDLE, soil, Formation.Holding.HELD));
    for (var plant :
        List.of(block("grass"), new BlockState("minecraft:oak_sapling", Map.of("stage", "0")))) {
      capture.put(at, plant);
      guardedClears.put(at, plant);
      stopped(
          "Cannot give back the plant "
              + plant.block()
              + " at (2, 65, 7). Move the line to leave the plant and its support intact.",
          at,
          "line");
    }
    capture.put(at, block("grass"));
    guardedClears.put(at, block("grass"));
    claims =
        List.of(
            claim(MIDDLE, soil, Formation.Holding.HELD),
            claim(at, block("grass"), Formation.Holding.HELD));
    passes();
  }

  @Test
  void anUnbuiltPeerMustKeepBothHalvesOfThePairUnderTheWinningDeck() {
    crossing("west", 1, 0, 0, 64);
    report("road");
    var west = new Name("west");
    var at = above(MIDDLE, 1);
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var upper = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(MIDDLE, lower);
    capture.put(at, upper);
    clears.add(new Form.Clear(new Box(at, at)));
    guardedClears.put(at, upper);
    var base =
        new RoadMeeting.Witness(west, west, lower, WALL, lower, null, null, null, null, false);
    var head =
        new RoadMeeting.Witness(west, west, upper, AIR, upper, null, null, null, null, false);
    witnesses.put(at, head);
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(MIDDLE, base);
    passes();

    var repeat =
        new RoadMeeting.Witness(west, targetName, upper, AIR, upper, null, null, null, null, false);
    witnesses.put(at, repeat);
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            west, targetName, lower, WALL, lower, null, null, null, null, false));
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            west, targetName, lower, PAVING.content(), lower, null, null, null, null, false));
    passes();
    witnesses.put(at, head);
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(MIDDLE, base);

    witnesses.put(
        at, new RoadMeeting.Witness(west, west, upper, WALL, upper, null, null, null, null, false));
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(
        at, new RoadMeeting.Witness(west, west, upper, AIR, upper, AIR, null, null, null, false));
    stopped("Cannot give back the plant", at, "line");
    witnesses.put(at, head);
    guardedClears.clear();
    stopped("Cannot give back the plant", at, "line");
    guardedClears.put(at, upper);
    var fern = new BlockState("minecraft:large_fern", Map.of("half", "lower"));
    capture.put(MIDDLE, fern);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(west, west, fern, WALL, fern, null, null, null, null, false));
    stopped("Cannot give back the plant", at, "line");
  }

  @Test
  void aPlantOnDrySupportCannotBeClearedWithoutAKeeper() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var plant = above(MIDDLE, 3);
    var mushroom = block("brown_mushroom");
    capture.put(plant, mushroom);
    guardedClears.put(plant, mushroom);
    clears.add(new Form.Clear(new Box(plant, plant)));
    for (var support : List.of(block("stone"), block("moss_block"), WALL)) {
      capture.put(above(plant, -1), support);
      stopped("Cannot give back the plant", plant, "line");
    }
    guardedClears.clear();
    clears.clear();
    passes();
  }

  @Test
  void aFreshClearAboveUntouchedSoilNeedsAKeeperEvenWithAFitAndPin() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var plant = above(MIDDLE, 2);
    var flower = block("azure_bluet");
    capture.put(MIDDLE, block("dirt"));
    capture.put(above(plant, -1), block("grass_block"));
    capture.put(plant, flower);
    clears.add(new Form.Clear(new Box(plant, plant)));
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    guardedClears.put(plant, flower);
    stopped("Cannot give back the plant", plant, "line");

    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    stopped("Cannot give back the plant", plant, "line");
    clears.clear();
    guardedClears.clear();
    passes();
  }

  @Test
  void anUnclaimedClearCannotRemoveAHeadAboveAStandingStem() {
    report("road");
    strips = List.of(strip("bank", 1, 0));
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    var head = above(MIDDLE, 4);
    var stem =
        new BlockState(
            "minecraft:big_dripleaf_stem", Map.of("facing", "north", "waterlogged", "false"));
    var leaf =
        new BlockState(
            "minecraft:big_dripleaf",
            Map.of("facing", "north", "tilt", "none", "waterlogged", "false"));
    capture.put(above(MIDDLE, 2), block("grass_block"));
    capture.put(above(MIDDLE, 3), stem);
    capture.put(head, leaf);
    clears.add(new Form.Clear(new Box(head, head)));
    guardedClears.put(head, leaf);
    stopped("Cannot give back the plant", head, "line");

    clears.clear();
    guardedClears.clear();
    passes();
  }

  @Test
  void anIntentionalMedianSeparatesTwoContinuousLanes() {
    width = 3;
    strips = List.of(strip("west", 0, 1), strip("median", 1, 1), strip("east", 0, 0));
    for (var at : cornersAlongLine()) {
      parts.put(new Position(at.x(), 64, 6), PAVING);
      parts.put(new Position(at.x(), 64, 8), PAVING);
      parts.put(at, part(SpatialClass.EDGE, "curb", WALL));
      parts.put(above(at, 1), part(SpatialClass.EDGE, "curb", WALL));
    }

    passes();

    var gap = new Position(2, 64, 8);
    parts.remove(gap);
    stopped("lane surface breaks", gap, "type");
  }

  @Test
  void aSharpBendAndOneBlockStepPass() {
    var turn = new Position(3, 65, 8);
    corners = List.of(START, END, turn);
    var top = new BlockState("minecraft:stone_slab", Map.of("type", "top", "waterlogged", "false"));
    parts.put(END, part(SpatialClass.SURFACE, "step", top));
    parts.put(turn, PAVING);

    passes();
  }

  @Test
  void shortTapersWithAnIsolatedSidewalkStopAndCastNoPeerVote() {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    var joint = new Position(40, 65, 40);
    var street = List.of(new Position(37, 65, 41), joint);
    var lane = List.of(joint, new Position(43, 65, 39));
    width = 13;
    corners = street;
    peer("lane", 7, lane, strips, List.of());
    reported = List.of();
    stopped("disconnected column", new Position(35, 65, 35), "line");

    peerRoads.clear();
    peerTypes.clear();
    peerDecks.clear();
    peer("street", 13, street, strips, List.of());
    width = 7;
    corners = lane;
    var bands = RoadBand.read(problem(List.of()));
    assertEquals(new Position(35, 65, 35), bands.get(new Name("street")).invalid());
  }

  @Test
  void everySlantKeepsConnectedEdgesWithoutTrimmableNotches() {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    for (int slope = -24; slope <= 24; slope++) {
      verifySlant(21, 13, slope);
      verifySlant(13, 7, slope);
    }
  }

  /// Inspect the final union independently of the order of the checker's fill and trim passes.
  private void verifySlant(int wide, int narrow, int slope) {
    peerRoads.clear();
    peerTypes.clear();
    peerDecks.clear();
    width = wide;
    var joint = new Position(48, 65, 48);
    corners = List.of(new Position(24, 65, 48 - slope), joint);
    var continuation = List.of(joint, new Position(72, 65, 48 + slope));
    peer("next", narrow, continuation, strips, List.of());
    var band = RoadBand.read(problem(List.of())).get(targetName);
    var kept = band.footprint().keySet();
    var label = wide + " to " + narrow + " at " + slope;
    assertEquals(null, band.invalid(), label);
    var other = new HashSet<Position>();
    for (var cell : Line.sharp(continuation).cells(narrow)) {
      other.add(cell.at());
    }
    var covered = new HashSet<>(other);
    covered.addAll(kept);
    var line = Line.sharp(corners);
    var walk = line.stations().stream().map(cell -> cell.at()).toList();
    var original = line.cells(wide);
    var stations =
        SteppedHeights.stationsOf(walk, original.stream().map(cell -> cell.at()).toList());
    for (int i = 0; i < original.size(); i++) {
      var at = original.get(i).at();
      if (stations[i] < walk.size() - 8) {
        assertTrue(kept.contains(at), label + " full station " + at);
      } else if (kept.contains(at) && !other.contains(at)) {
        for (var side : RoadLanes.neighbors(at)) {
          if (!covered.contains(side)) {
            long touching = RoadLanes.neighbors(side).stream().filter(covered::contains).count();
            assertTrue(touching < 3, label + " notch at " + side);
          }
        }
      }
    }
  }

  @Test
  void aRoadOverrideCannotRescueAnInvalidPeerType() {
    var line = List.of(new Position(7, 64, 7), new Position(8, 64, 7));
    peer("other", 0, 0, 0, line);
    peerDecks.clear();
    report("road");
    peerOverrides = true;
    typeRadius = -1L;
    passes();
    typeRadius = 33_554_433L;
    passes();
    typeRadius = 0L;
    typeGrade = new Rational(-1, 6);
    passes();
    typeGrade = new Rational(1, 6);
    stopped("omits the deck of other", line.getFirst(), "line");
  }

  @Test
  void theTaperNeedsAReachableWalkBeyondTheWinningDrive() {
    laneAndWalk(false);
    passes();

    // The full block above the lane is reachable until the lane ends on a bottom slab.
    parts.put(END, part(SpatialClass.SURFACE, "paving", block("stone_slab")));
    peerSurfaces.put(new Name("path"), Map.of(new Position(4, 65, 7), WALL));
    stopped("The walk cannot meet the lane", new Position(4, 65, 7), "line");
  }

  @Test
  void theWalkChecksTheAcceptedLaneAndItsOwnHeadroomAtTheTaper() {
    laneAndWalk(true);
    passes();
    var lane = new Name("lane");
    peerSurfaces.put(lane, Map.of(END, block("stone_slab")));
    stopped("The walk cannot meet the lane", new Position(4, 65, 7), "line");
    peerSurfaces.put(lane, Map.of(END, WALL));
    passes();
    capture.put(above(END, 1), WALL);
    stopped("The walk cannot meet the lane", new Position(4, 65, 7), "line");
  }

  @Test
  void aTaperCannotUseAPeerRailHeldByAnotherBuilderAsAnOpening() {
    laneAndWalk(false);
    var path = new Name("path");
    var top = new Position(4, 65, 7);
    var rail = above(top, 1);
    var wall = block("stone_brick_wall");
    peerSurfaces.put(path, Map.of(top, WALL, rail, wall));
    capture.put(rail, wall);
    builders.put(rail, new Builder(new Name("other"), false));
    var witness =
        new RoadMeeting.Witness(path, path, AIR, wall, wall, wall, null, null, null, true);
    var meeting =
        new RoadMeeting(
            reported,
            decks,
            decks,
            guardedClears,
            witnesses,
            acceptedClears,
            savedSoils::get,
            Map.of(),
            plants,
            guardedPlants,
            soilReleases,
            Map.of(),
            false,
            Map.of(path, Set.of(new Position(4, 64, 7))),
            Map.of(rail, witness));
    var forms = List.<Form>of(new Form.Cells(parts));
    var formation = new Formation.Decoded(rows, List.of(), claims);
    var stops = RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops();
    assertEquals(1, stops.size(), stops.toString());
    assertTrue(stops.getFirst().reason().contains("The walk cannot meet the lane"));
    assertEquals(new Box(top, top), stops.getFirst().box());
  }

  @Test
  void aWalkCannotOpenAnIsolatedTurnLaneBehindTheMedian() {
    sealedDrive(false);
    peerRoads.clear();
    peerTypes.clear();
    peer(
        "west",
        3,
        List.of(new Position(16, 65, 40), corners.getFirst()),
        List.of(strip("trail", 2, 0)),
        approachDeck(16));
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(44, 65, 42), "line");
    openSideRoad(46, "turn");
    passes();
  }

  /// A three-wide lane narrows to one column at END. The path loses that shared column.
  private void laneAndWalk(boolean pathTarget) {
    var lane = new Name("lane");
    var pathLine = List.of(END, new Position(5, 64, 7));
    var pathDeck = List.of(END, new Position(4, 64, 7), pathLine.getLast());
    var pathStrips = List.of(strip("trail", 2, 0, 1));
    var laneDeck = new ArrayList<Position>();
    for (var base : List.of(START, MIDDLE)) {
      for (int z = 6; z <= 8; z++) {
        laneDeck.add(new Position(base.x(), 64, z));
      }
    }
    laneDeck.add(END);
    parts.clear();
    reported = new ArrayList<>();
    if (pathTarget) {
      corners = pathLine;
      strips = pathStrips;
      peer("lane", 3, List.of(START, END), List.of(strip("run", 0, 0)), laneDeck);
      reported.add(new RoadMeeting.Column(END, lane));
      for (var base : pathDeck.subList(1, pathDeck.size())) {
        reported.add(new RoadMeeting.Column(base, targetName));
        var walk = part(SpatialClass.EDGE, "paving", WALL);
        parts.put(base, walk);
        parts.put(above(base, 1), walk);
      }
    } else {
      width = 3;
      peer("path", 1, pathLine, pathStrips, pathDeck);
      for (var base : laneDeck) {
        reported.add(new RoadMeeting.Column(base, targetName));
        parts.put(base, PAVING);
      }
    }
  }

  @Test
  void theNarrowerRoadCannotEndItsMiddleDriveAgainstBothMedians() {
    dividedRoad(true);
    var enclosed = new Position(40, 65, 39);
    stopped("A drive strip ends inside the taper without an opening", enclosed, "line");

    // A second name over the same strip creates no physical exit.
    var overlay = new ArrayList<Position>();
    for (int x = 42; x <= 46; x++) {
      overlay.add(new Position(x, 65, 39));
    }
    peer("overlay", 0, 0, 0, overlay);
    stopped("A drive strip ends inside the taper without an opening", enclosed, "line");
    openMedian(43, "west_exit");
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(52, 65, 39), "line");
    openMedian(57, "east_exit");
    passes();
  }

  @Test
  void anOverlayOnTheOppositeExitCannotOpenTheFirstEndOfAShortRoad() {
    dividedRoad(true);
    corners = List.of(corners.getFirst(), new Position(43, 65, 40));
    peerRoads.removeLast();
    peerTypes.removeLast();
    var deck = new ArrayList<Position>();
    for (int x = 43; x <= 67; x++) {
      int half = x < 47 ? 6 : 7;
      for (int z = 40 - half; z <= 40 + half; z++) {
        deck.add(new Position(x, 65, z));
      }
    }
    var outer =
        List.of(
            strip("left", 0, 2),
            strip("west", 1, 3, 2),
            strip("center", 0, 2),
            strip("east", 1, 3, 2),
            strip("right", 0, 5));
    peer("east", 15, List.of(corners.getLast(), new Position(67, 65, 40)), outer, deck);
    parts.keySet().removeIf(at -> at.x() > 43);
    reported.removeIf(column -> column.at().x() > 43);

    var sealed = new Position(40, 65, 39);
    stopped("A drive strip ends inside the taper without an opening", sealed, "line");
    peer("overlay", 0, 0, 0, List.of(new Position(44, 65, 39), new Position(45, 65, 39)));
    stopped("A drive strip ends inside the taper without an opening", sealed, "line");
  }

  @Test
  void extendingTheMiddleDriveIntoBothMediansStillLeavesItSealed() {
    dividedRoad(true);
    overlapDividedRoad(39, 61);
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(40, 65, 39), "line");
  }

  @Test
  void aCrossingThroughTheContinuationsMedianCanReachItsActualLanes() {
    dividedRoad(true);
    overlapDividedRoad(37, 63);
    crossContinuation(37, "west_exit");
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(52, 65, 39), "line");
    crossContinuation(63, "east_exit");
    passes();
  }

  /// The overlapping design has the same three drive strips and two raised medians.
  private void overlapDividedRoad(int first, int last) {
    var cells = new ArrayList<Position>();
    for (int x = first; x <= last; x++) {
      for (int z = 34; z <= 46; z++) {
        cells.add(new Position(x, 65, z));
      }
    }
    peer(
        "overlap",
        13,
        List.of(new Position(first, 65, 40), new Position(last, 65, 40)),
        strips,
        cells);
  }

  private void crossContinuation(int x, String name) {
    var cells = new ArrayList<Position>();
    for (int z = 34; z <= 46; z++) {
      cells.add(new Position(x, 65, z));
    }
    peer(name, 0, 0, 0, cells);
  }

  @Test
  void aPeerPavedInsideTheMedianCannotProvideAnExitForASealedDrive() {
    dividedRoad(true);
    openMedianRow(40, "inner");
    var enclosed = new Position(40, 65, 39);
    stopped("A drive strip ends inside the taper without an opening", enclosed, "line");
    openMedianRow(38, "second");
    stopped("A drive strip ends inside the taper without an opening", enclosed, "line");
  }

  /// A peer opens one row of the median but starts and ends behind the same raised borders.
  private void openMedianRow(int z, String name) {
    var deck = new ArrayList<Position>();
    for (int x = 43; x <= 57; x++) {
      deck.add(new Position(x, 65, z));
    }
    peer(name, 0, 0, 0, deck);
    parts.keySet().removeIf(at -> at.z() == z && at.x() >= 43 && at.x() <= 57);
    reported.replaceAll(column ->
        deck.contains(column.at()) ? new RoadMeeting.Column(column.at(), new Name(name)) : column);
  }

  @Test
  void bothCarriagewaysOfADividedRoadCanContinueSeparately() {
    dividedRoad(false);
    passes();
  }

  /// The wider approaches lose one column on each side. Their three-wide medians stay in place.
  private void dividedRoad(boolean enclosed) {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    targetName = new Name("middle");
    corners = List.of(new Position(40, 65, 40), new Position(60, 65, 40));
    width = 13;
    rank = 1;
    var outside =
        List.of(
            painted("left", 0, 5, 0, "asphalt"),
            painted("median", 1, 3, 2, "planter"),
            painted("right", 0, 7, 0, "asphalt"));
    strips =
        enclosed
            ? List.of(
                painted("left", 0, 2, 0, "asphalt"),
                painted("west", 1, 3, 2, "planter"),
                painted("center", 0, 1, 0, "asphalt"),
                painted("east", 1, 3, 2, "planter"),
                painted("right", 0, 4, 0, "asphalt"))
            : List.of(
                painted("left", 0, 4, 0, "asphalt"),
                painted("median", 1, 3, 2, "planter"),
                painted("right", 0, 6, 0, "asphalt"));
    peer(
        "west",
        15,
        List.of(new Position(16, 65, 40), corners.getFirst()),
        outside,
        dividedDeck(16));
    peer(
        "east", 15, List.of(corners.getLast(), new Position(84, 65, 40)), outside, dividedDeck(60));

    parts.clear();
    reported = new ArrayList<>();
    var asphalt = part(SpatialClass.SURFACE, "asphalt", WALL);
    var planter = part(SpatialClass.EDGE, "planter", WALL);
    var medians = enclosed ? Set.of(-4, -3, -2, 0, 1, 2) : Set.of(-2, -1, 0);
    for (int x = 40; x <= 60; x++) {
      for (int offset = -6; offset <= 6; offset++) {
        var cell = new Position(x, 65, 40 + offset);
        boolean median = medians.contains(offset);
        boolean lost = median && (x == 40 || x == 60) && (offset < -2 || offset > 0);
        reported.add(
            new RoadMeeting.Column(cell, lost ? new Name(x == 40 ? "west" : "east") : targetName));
        if (!lost) {
          parts.put(cell, median ? planter : asphalt);
          if (median) {
            parts.put(above(cell, 1), planter);
            parts.put(above(cell, 2), planter);
          }
        }
      }
    }
  }

  private static List<Position> dividedDeck(int first) {
    var cells = new ArrayList<Position>();
    for (int x = first; x <= first + 24; x++) {
      int distance = first == 16 ? 40 - x : x - 60;
      int half = distance < 4 ? 6 : 7;
      for (int z = 40 - half; z <= 40 + half; z++) {
        cells.add(new Position(x, 65, z));
      }
    }
    return cells;
  }

  private void openMedian(int x, String name) {
    peer(name, 0, 0, 0, List.of(new Position(x, 65, 34), new Position(x, 65, 46)));
    var deck = new ArrayList<Position>();
    for (int z = 34; z <= 46; z++) {
      deck.add(new Position(x, 65, z));
    }
    peerDecks.put(new Name(name), deck);
    parts.keySet().removeIf(at -> at.x() == x && at.z() >= 36 && at.z() <= 42 && at.z() != 39);
    reported.replaceAll(column ->
        column.at().x() == x && !parts.containsKey(column.at())
            ? new RoadMeeting.Column(column.at(), new Name(name))
            : column);
  }

  @Test
  void aDriveSealedBehindARaisedMedianAndSidewalkStopsAtTheIsolatedGroup() {
    sealedDrive(true);
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(44, 65, 42), "line");
  }

  @Test
  void anUntaperedFarEndCannotExcuseASealedApproach() {
    sealedDrive(false);
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(44, 65, 42), "line");
    openSideRoad(46, "turn");
    passes();
  }

  @Test
  void theIsolatedDriveCanTurnOffAtAnOpeningOnEachApproach() {
    sealedDrive(true);
    openSideRoad(46, "west_turn");
    stopped(
        "A drive strip ends inside the taper without an opening", new Position(52, 65, 42), "line");
    openSideRoad(54, "east_turn");
    passes();
  }

  /// Each row is a cross section of the middle road. The narrow drive first appears at station
  /// four, beyond the raised median. It has no contact with the three-wide approaches.
  private void sealedDrive(boolean bothEnds) {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    corners = List.of(new Position(40, 65, 40), new Position(60, 65, 40));
    width = 11;
    rank = 1;
    strips =
        List.of(
            strip("main", 0, 5),
            strip("median", 1, 2, 2),
            strip("turn", 0, 1),
            strip("walk", 2, 3, 2));
    var lane = List.of(strip("drive", 0, 0));
    peer("west", 3, List.of(new Position(16, 65, 40), corners.getFirst()), lane, approachDeck(16));
    if (bothEnds) {
      peer("east", 3, List.of(corners.getLast(), new Position(84, 65, 40)), lane, approachDeck(60));
    }
    parts.clear();
    reported = new ArrayList<>();
    var sections =
        List.of(
            "ddd", "ddddw", "ddddw", "ddddmww", "ddddmrw", "dddddmrww", "dddddmrww", "dddddmmrwww");
    for (int x = 40; x <= 60; x++) {
      int distance = bothEnds ? Math.min(x - 40, 60 - x) : x - 40;
      var row = sections.get(Math.min(distance, 7));
      for (int i = 0; i < row.length(); i++) {
        var cell = new Position(x, 65, 40 + i - row.length() / 2);
        reported.add(new RoadMeeting.Column(cell, targetName));
        boolean raised = row.charAt(i) == 'm' || row.charAt(i) == 'w';
        var part = raised ? part(SpatialClass.EDGE, "paving", WALL) : PAVING;
        parts.put(cell, part);
        if (raised) {
          parts.put(above(cell, 1), part);
          parts.put(above(cell, 2), part);
        }
      }
    }
  }

  private static List<Position> approachDeck(int first) {
    var result = new ArrayList<Position>();
    for (int x = first; x <= first + 24; x++) {
      for (int z = 39; z <= 41; z++) {
        result.add(new Position(x, 65, z));
      }
    }
    return result;
  }

  /// A crossing takes the sidewalk but leaves the middle road's higher-ranked drive intact.
  private void openSideRoad(int x, String name) {
    var deck = new ArrayList<Position>();
    for (int z = 42; z <= 48; z++) {
      deck.add(new Position(x, 65, z));
    }
    peer(name, 0, 0, 0, deck);
    parts.keySet().removeIf(at -> at.x() == x && at.z() > 42);
    reported.replaceAll(column ->
        column.at().x() == x && column.at().z() > 42
            ? new RoadMeeting.Column(column.at(), new Name(name))
            : column);
  }

  @Test
  void aRampWithSixtyFiveStepsExceedsTheHostBudget() {
    bounds = new Box(BOUNDS.min(), new Position(127, 319, 127));
    var line = List.of(new Position(3, -30, 56), new Position(91, -29, 56));
    report("road");
    peer("ramp", 65, line, List.of(strip("lane", 0, 0, 144)), List.of());
    peerDecks.clear();
    passes();

    peerRoads.clear();
    peerTypes.clear();
    peer("ramp", 65, line, List.of(strip("lane", 0, 63, 144), strip("edge", 1, 2, 144)), List.of());
    peerDecks.clear();
    passes();
  }

  @Test
  void twoTallerNeighborsNeedOneStepAtTheExactHostLimit() {
    bounds = new Box(BOUNDS.min(), new Position(255, 319, 127));
    var line = List.of(new Position(6, -15, 56), new Position(210, -15, 56));
    report("road");
    peer(
        "east",
        31,
        line,
        List.of(strip("left", 0, 15, 131), strip("low", 0, 1, 130), strip("right", 0, 15, 131)),
        List.of());
    peerDecks.clear();
    stopped("omits the deck of east", line.getFirst(), "line");
  }

  @Test
  void aLowEdgeStepNeedsSpaceAboveItsRaisedPaint() {
    var low = new Position(0, 0, 0);
    var high = new Position(1, 0, 0);
    var band = new LinkedHashMap<Position, RoadLanes.Strip>();
    band.put(low, new RoadLanes.Strip(1, 0, 1, "curb", "step", null));
    band.put(high, new RoadLanes.Strip(0, 1, 0, "lane", "step", null));
    var nearest = new int[] {0, 1};
    assertTrue(RoadLanes.raisedLanesFit(band, BOUNDS, new long[] {317, 318}, nearest));
    assertTrue(!RoadLanes.raisedLanesFit(band, BOUNDS, new long[] {318, 319}, nearest));
  }

  @Test
  void theCenterlineLimitsAreCheckedBeforeWalkingPeerOffsets() {
    var line = new ArrayList<Position>();
    for (int x = 0; x < 1024; x++) {
      line.add(new Position(x, 65, 0));
    }
    assertTrue(RoadBand.validCenterline(line));
    line.add(new Position(1024, 65, 0));
    assertTrue(!RoadBand.validCenterline(line));
    assertTrue(!RoadBand.validCenterline(List.of(START)));
    assertTrue(!RoadBand.validCenterline(List.of(START, above(START, 1))));
    assertTrue(
        RoadBand.validCenterline(
            List.of(
                new Position(-33_554_432, 65, 33_554_432),
                new Position(-33_554_431, 65, 33_554_432))));
    assertTrue(!RoadBand.validCenterline(List.of(START, new Position(Long.MAX_VALUE, 65, 0))));
    assertTrue(!RoadBand.validCenterline(List.of(START, new Position(0, 65, -33_554_433))));
    var origin = new Position(0, 65, 0);
    var bend = new Position(250_000, 65, 750_000);
    assertTrue(RoadBand.validCenterline(List.of(origin, bend, new Position(250_000, 65, 798_575))));
    assertTrue(
        !RoadBand.validCenterline(List.of(origin, bend, new Position(250_000, 65, 798_576))));
  }

  @Test
  void theWalkBudgetIncludesBothEndsBeforeExpandingTheBand() {
    assertTrue(RoadBand.fitsWalk(31, 27_060));
    assertTrue(!RoadBand.fitsWalk(31, 27_061));
    assertTrue(!RoadBand.fitsWalk(Long.MAX_VALUE, 2));
  }

  @Test
  void aPeerAtTheHostLimitParticipatesButAnExtraRaisedStripExcludesIt() {
    bounds = new Box(BOUNDS.min(), new Position(255, 319, 127));
    var line = List.of(new Position(6, -15, 56), new Position(210, -15, 56));
    report("road");
    peer("east", 31, line, List.of(strip("lane", 0, 0, 131)), List.of());
    peerDecks.clear();
    stopped("omits the deck of east", line.getFirst(), "line");

    peerRoads.clear();
    peerTypes.clear();
    peer("east", 31, line, List.of(strip("lane", 0, 30, 131), strip("walk", 2, 1, 132)), List.of());
    peerDecks.clear();
    passes();
  }

  @Test
  void aDistantPeerWith865524LayersCannotStopAnUnrelatedRoad() {
    bounds = new Box(BOUNDS.min(), new Position(127, 319, 127));
    var line = List.of(new Position(6, -15, 56), new Position(88, -15, 56));
    peer("east", 79, line, List.of(strip("lane", 0, 0, 131)), List.of());
    peerDecks.clear();
    report("road");
    passes();
  }

  @Test
  void aPeerCanHaveMoreThan4096OffsetsOnEitherSide() {
    bounds = new Box(BOUNDS.min(), new Position(8194, 319, 31));
    var line = List.of(new Position(4097, 64, 17), new Position(4097, 64, 18));
    peer("wide", 8195, line, strips, List.of());
    // Exercise member validation without walking the large exterior of this band's footprint.
    var band = new RoadBand(peerRoads.getFirst(), peerTypes.getFirst());
    assertEquals(null, band.invalid());
  }

  @Test
  void aDiagonalAvenueClimbContinuesIntoAStreetAcrossAStaggeredJoint() {
    bounds = new Box(BOUNDS.min(), new Position(95, 319, 95));
    targetName = new Name("east");
    width = 13;
    rank = 2;
    marking = true;
    dashed = true;
    strips =
        List.of(
            strip("left", 2, 2, 1),
            strip("curb", 1, 1),
            strip("lane", 0, 0),
            strip("edge", 1, 1),
            strip("right", 2, 2, 1));
    var joint = new Position(40, 65, 40);
    corners = List.of(joint, new Position(64, 67, 64));
    var west = List.of(new Position(16, 63, 16), joint);
    var avenue =
        List.of(
            strip("left", 2, 2, 1),
            strip("west", 0, 7),
            strip("median", 1, 3, 1),
            strip("east", 0, 0),
            strip("right", 2, 2, 1));
    var westernDeck = new ArrayList<Position>();
    peer("west", 3, west, 21, avenue, westernDeck);
    var westDrives = avenueDeck(west, westernDeck);

    parts.clear();
    reported = new ArrayList<>();
    for (var cell : diagonal(corners, 13)) {
      var at = cell.at();
      boolean drive = Math.abs(cell.offset()) <= 3;
      boolean lost = westDrives.contains(at) || !drive && westernDeck.contains(at);
      reported.add(new RoadMeeting.Column(at, lost ? new Name("west") : targetName));
      if (!lost) {
        var part = drive ? PAVING : part(SpatialClass.EDGE, "paving", WALL);
        // Only even stations are on the diagonal. Measure from the joint in plan.
        int distance = (int) (Math.sqrt(2) * (at.x() - joint.x()));
        if (cell.offset() == 0 && at.x() == at.z() && distance % 6 < 3) {
          part = part(SpatialClass.SURFACE, "stripe", WALL);
        }
        parts.put(at, part);
        if (Math.abs(cell.offset()) >= 5) {
          parts.put(above(at, 1), part);
        }
      }
    }
    // The first cell belongs to west alone. Every move to the street shares a face.
    var path =
        List.of(new Position(36, 65, 42), new Position(37, 65, 42), new Position(38, 65, 42));
    assertTrue(westDrives.containsAll(path));
    assertTrue(reported.stream().noneMatch(column -> column.at().equals(path.getFirst())));
    assertEquals(PAVING, parts.get(new Position(38, 65, 43)));
    passes();
  }

  /// Supply the avenue's tapered deck and the drive columns it can carry to the joint.
  private static Set<Position> avenueDeck(List<Position> west, List<Position> westernDeck) {
    var westDrives = new HashSet<Position>();
    // Half-width and half-open drive intervals from the joint to the full avenue.
    int[][] sections = {
      {6, -4, 1, 1, 5}, {7, -5, 1, 1, 6}, {7, -5, 1, 1, 6},
      {8, -6, 0, 1, 7}, {8, -6, 0, 2, 7}, {9, -7, 0, 2, 8},
      {9, -7, 0, 2, 8}, {10, -8, -1, 2, 9}, {10, -8, -1, 2, 9}
    };
    for (var cell : diagonal(west, 21)) {
      var section = sections[Math.min(8, 48 - cell.station())];
      long offset = cell.offset();
      if (Math.abs(offset) <= section[0]) {
        westernDeck.add(cell.at());
        if (offset >= section[1] && offset < section[2]
            || offset >= section[3] && offset < section[4]) {
          westDrives.add(cell.at());
        }
      }
    }
    // The two three-sided notches take the outer sidewalk paint.
    westernDeck.add(new Position(44, 65, 30));
    westernDeck.add(new Position(34, 65, 45));

    return westDrives;
  }

  private record DiagonalCell(Position at, int station, long offset) {}

  /// The two straight legs use the public walk and full-width placed heights.
  private static List<DiagonalCell> diagonal(List<Position> corners, int width) {
    var line = Line.sharp(corners);
    var walk = line.stations().stream().map(cell -> cell.at()).toList();
    var cells = line.cells(width);
    var nearest = SteppedHeights.stationsOf(walk, cells.stream().map(cell -> cell.at()).toList());
    var deck = SteppedHeights.Deck.nearest(walk, cells);
    var heights = SteppedHeights.place(walk, corners, new int[] {0, 48}, List.of(deck), 1);
    var result = new ArrayList<DiagonalCell>();
    for (int i = 0; i < cells.size(); i++) {
      var cell = cells.get(i);
      result.add(
          new DiagonalCell(
              new Position(cell.at().x(), heights[nearest[i]], cell.at().z()),
              nearest[i],
              cell.across()));
    }
    return result;
  }

  @Test
  void aSlantedClimbRestoresTheNotchAtItsNearestStationAndUsesTheSurvivingPaint() {
    width = 13;
    rank = 1;
    strips = List.of(painted("c", 0, 1, 0), strip("lane", 0, 0), painted("right", 0, 1, 0, "c"));
    corners = List.of(at(0, 0), above(at(6, 2), 1));
    var line = List.of(at(-6, -2), at(0, 0));
    var deck = Line.sharp(line).cells(7).stream().map(cell -> above(cell.at(), 64)).toList();
    peer("lane", 7, line, List.of(strip("lane", 0, 0)), deck);

    parts.clear();
    reported = new ArrayList<>();
    slantRow(-4, 1, "....C..C");
    slantRow(-3, 1, "cccDDCCD");
    slantRow(-2, 1, "ddcDDDD");
    slantRow(-1, 0, "dddDDDDD");
    slantRow(0, 0, "dddDDDDD");
    slantRow(1, 0, "dddDDDD");
    slantRow(2, -1, "ddddDDDD");
    slantRow(3, -1, "ddddDDDD");
    slantRow(4, -1, "ccdDDDD");
    slantRow(5, -2, "...cDDDD");
    slantRow(6, -2, "....CCDD");
    slantRow(7, 1, "...C");
    passes();

    // At station 1 the offset -4 would be outside the half-width of 3. Three sides are covered.
    var notch = at(3, -3);
    parts.put(notch, PAVING);
    stopped("gap or the wrong surface", notch, "line");
    parts.remove(notch);
    reported.removeIf(column -> column.at().equals(notch));
    stopped("omits a column", notch, "line");
  }

  /// Rows parallel to x. Uppercase is the high half of the climb. A dot is outside the road.
  private void slantRow(int z, int first, String row) {
    for (int i = 0; i < row.length(); i++) {
      char symbol = row.charAt(i);
      if (symbol == '.') {
        continue;
      }
      var cell = above(at(first + i, z), Character.isUpperCase(symbol) ? 1 : 0);
      reported.add(new RoadMeeting.Column(cell, new Name("road")));
      parts.put(
          cell,
          Character.toLowerCase(symbol) == 'd' ? PAVING : part(SpatialClass.SURFACE, "c", WALL));
    }
  }

  @Test
  void anOverBudgetWidenedPeerCannotWinOrSuppressACrossing() {
    bounds = new Box(BOUNDS.min(), new Position(31, 319, 5000));
    var lines =
        LongStream.rangeClosed(1, 410)
            .mapToObj(gap -> peerMark("lane", new Rational(0, 1), 1, gap))
            .toList();
    var auxiliary =
        RoadMembers.strip(
            Map.of(
                "name",
                new Name("exit"),
                "use",
                0,
                "paint",
                new Name("exit_paint"),
                "auxiliary",
                1));
    var wider =
        RoadMembers.element(
            "wide_type",
            Map.of("strips", List.of(strip("lane", 0, 0), auxiliary), "rank", 2L, "lines", lines));
    var stretch = RoadMembers.strip(Map.of("from", 16L, "to", 64L, "side", 1));
    var target = road();
    var type = type();
    var bare = RoadDeck.lay(target, type);
    peerTypes.addAll(List.of(type, wider));
    var site = problem(List.of(), target, type);
    long last = WidenedMarks.LIMIT / lines.size() - 2;
    for (long end : List.of(last, last + 1)) {
      var peer =
          RoadMembers.element(
              "crossing",
              Map.of(
                  "type",
                  wider.name(),
                  "width",
                  3L,
                  "line",
                  List.of(new Position(2, 64, 0), new Position(2, 64, end)),
                  "widen_by",
                  1L,
                  "widen",
                  List.of(stretch)));
      peerRoads.clear();
      peerRoads.add(peer);
      var joined = RoadMeetings.read(site, bare, peerTypes, 4);
      var checked = RoadBand.read(site);
      boolean admitted = end == last;
      assertEquals(admitted, checked.containsKey(peer.name()));
      assertEquals(admitted, !joined.others().isEmpty());
      assertEquals(admitted, joined.deck().columns().stream().anyMatch(joined.deck()::crossed));
      assertEquals(admitted, joined.deck().ownedColumns().isEmpty());
    }
  }

  @Test
  void aWidenedRoadRequiresItsAuxiliaryAndShiftedEdgeStripesAwayFromMeetings() {
    var stretch = RoadMembers.strip(Map.of("from", 0L, "to", 2L, "side", 1));
    var road =
        RoadMembers.element(
            "road",
            Map.of(
                "line",
                List.of(START, END),
                "width",
                3L,
                "type",
                new Name("custom"),
                "widen_by",
                1L,
                "widen",
                List.of(stretch)));
    var auxiliary =
        RoadMembers.strip(
            Map.of(
                "name",
                new Name("exit"),
                "use",
                0,
                "paint",
                new Name("exit_paint"),
                "auxiliary",
                1));
    var type =
        RoadMembers.type(
            Map.of(
                "strips", List.of(strip("lane", 0, 0), auxiliary, strip("edge", 1, 1)),
                "lines",
                    List.of(
                        peerMark("exit", new Rational(0, 1), 1, 0),
                        peerMark("edge", new Rational(1, 1), 1, 0))));
    var edge = part(SpatialClass.EDGE, "line", WALL);
    var exit = new Position(2, 64, 8);
    var shifted = new Position(2, 64, 9);
    for (var center : List.of(START, MIDDLE, END)) {
      parts.put(new Position(center.x(), 64, 6), PAVING);
      parts.put(new Position(center.x(), 64, 8), edge);
    }
    parts.put(exit, part(SpatialClass.SURFACE, "line", WALL));
    parts.put(shifted, edge);
    reported = parts.keySet().stream().map(at -> new RoadMeeting.Column(at, targetName)).toList();
    assertEquals(List.of(), check(road, type));

    parts.put(exit, part(SpatialClass.SURFACE, "exit_paint", WALL));
    assertWrongSurface(check(road, type), exit);
    parts.put(exit, part(SpatialClass.SURFACE, "line", WALL));
    parts.put(shifted, part(SpatialClass.EDGE, "paving", WALL));
    assertWrongSurface(check(road, type), shifted);
  }

  private static void assertWrongSurface(List<Stop> stops, Position at) {
    assertEquals(1, stops.size(), stops.toString());
    var stop = stops.getFirst();
    assertEquals(new Box(at, at), stop.box());
    assertTrue(stop.reason().contains("gap or the wrong surface"), stop.reason());
  }

  @Test
  void aTaperChecksStripeAndStepSeparatelyWhenAnotherJunctionIsActive() {
    width = 3;
    rank = 1;
    marking = true;
    strips = List.of(strip("lane", 0, 0, 1));
    var joint = above(at(8, 0), 1);
    corners = List.of(at(0, 0), joint);
    peer("narrow", 0, 0, 1, List.of(joint, above(at(9, 0), 1), above(at(10, 0), 1)));
    addDistantJunction();
    supplyRaisedTaper();
    passes();

    var paint = above(at(3, 0), 1);
    var step = above(paint, 1);
    var stripe = parts.remove(paint);
    stopped("gap or the wrong surface", paint, "line");
    parts.put(paint, PAVING);
    stopped("gap or the wrong surface", paint, "line");
    parts.put(paint, stripe);

    var slab = parts.remove(step);
    stopped("omits its step", step, "line");
    parts.put(step, stripe);
    stopped("omits its step", step, "line");
    parts.put(step, slab);
    passes();
  }

  /// A separate junction on a single road activates the full layer and pin checks.
  private void addDistantJunction() {
    var arm = new ArrayList<Position>();
    for (int x = 21; x <= 29; x++) {
      arm.add(new Position(x, 64, 24));
    }
    peer("arm", 0, 0, 0, arm);
    peerTypes.add(type());
    junctions =
        List.of(
            RoadMembers.element(
                "meeting",
                Map.of(
                    "type", new Name("rounded"),
                    "at", List.of(25L, 64L, 24L),
                    "roads", List.of(new Name("arm")))));
  }

  /// The 3-to-1 taper loses its outer columns after station four. The deck rises at four, so
  /// station three holds the raised strip, its stripe and a separate low-side slab.
  private void supplyRaisedTaper() {
    parts.clear();
    reported = new ArrayList<>();
    rows = new ArrayList<>();
    claims = new ArrayList<>();
    var stripe = part(SpatialClass.SURFACE, "stripe", WALL);
    var step = part(SpatialClass.SURFACE, "step", block("stone_slab"));
    for (int x = 0; x <= 8; x++) {
      int radius = x <= 4 ? 1 : 0;
      for (int z = -radius; z <= radius; z++) {
        var base = above(at(x, z), x < 4 ? 0 : 1);
        reported.add(new RoadMeeting.Column(base, targetName));
        parts.put(base, PAVING);
        parts.put(above(base, 1), z == 0 && x != 8 ? stripe : PAVING);
        int layers = x == 3 ? 3 : 2;
        if (x == 3) {
          parts.put(above(base, 2), step);
        }
        rows.add(
            new Formation.Row((int) base.x(), (int) base.z(), (int) base.y() - 1, layers + 4, 0));
        for (int layer = 0; layer < layers; layer++) {
          claims.add(claim(above(base, layer), AIR, Formation.Holding.HELD));
        }
      }
    }
  }

  @Test
  void aStreetClosesItsWalksAndKeepsTheCurbsAndDashedCenter() {
    width = 13;
    rank = 2;
    marking = true;
    dashed = true;
    strips =
        List.of(
            painted("w", 2, 2, 1),
            painted("c", 1, 1, 0),
            strip("lane", 0, 0),
            painted("right", 1, 1, 0, "c"),
            painted("walk", 2, 2, 1, "w"));
    peer(
        "lane",
        7,
        List.of(at(-2, 0), at(0, 0)),
        List.of(strip("left", 1, 1), strip("lane", 0, 0), strip("right", 1, 1)),
        straightDeck(-2, 3, 3, 3));
    rows(
        "cdddddc",
        "cddsddc",
        "wcddsddcw",
        "wcdddddcw",
        "wwcdddddcww",
        "wcdddddddcw",
        "wcdddsdddcw",
        "wwcdddsdddcww",
        "wwcdddsdddcww");
    passes();

    var curb = at(2, -3);
    var previous = parts.remove(curb);
    stopped("gap or the wrong surface", curb, "line");
    parts.put(curb, previous);
    var lane = at(4, 0);
    parts.put(lane, part(SpatialClass.EDGE, "c", WALL));
    stopped("gap or the wrong surface", lane, "line");
    parts.put(lane, PAVING);
    parts.put(at(6, 0), PAVING);
    stopped("gap or the wrong surface", at(6, 0), "line");
  }

  @Test
  void aClosingMedianOpensBothCarriagewaysToTheSameStreet() {
    width = 21;
    rank = 3;
    strips =
        List.of(
            painted("w", 2, 2, 0),
            painted("l", 0, 7, 0),
            painted("m", 1, 3, 1),
            painted("r", 0, 0, 0),
            painted("walk", 2, 2, 0, "w"));
    peer(
        "street",
        13,
        List.of(at(-2, 0), at(0, 0)),
        List.of(
            strip("left", 2, 2),
            strip("curb", 1, 1),
            strip("lane", 0, 0),
            strip("side", 1, 1),
            strip("right", 2, 2)),
        straightDeck(-2, 6, 6, 6));
    rows(
        "wwlllllrrrrww",
        "wwllllllrrrrrww",
        "wwllllllrrrrrww",
        "wwllllllmrrrrrrww",
        "wwllllllmmrrrrrww",
        "wwlllllllmmrrrrrrww",
        "wwlllllllmmrrrrrrww",
        "wwlllllllmmmrrrrrrrww",
        "wwlllllllmmmrrrrrrrww");
    passes();

    parts.put(at(1, 0), part(SpatialClass.EDGE, "m", WALL));
    stopped("gap or the wrong surface", at(1, 0), "line");
  }

  @Test
  void aReversedContinuationPairsExteriorStripsAndKeepsTheTwoDrivePaints() {
    width = 9;
    rank = 1;
    strips =
        List.of(
            painted("c", 1, 1, 0),
            painted("l", 0, 4, 0),
            painted("r", 0, 2, 0),
            painted("w", 2, 2, 0));
    peer(
        "lane",
        5,
        List.of(at(0, 0), at(-2, 0)),
        List.of(strip("walk", 2, 1), strip("lane", 0, 3), strip("curb", 1, 1)),
        straightDeck(-2, 2, 2, 2));
    rows(
        "cllrw",
        "cllrw",
        "clllrww",
        "clllrww",
        "clllrrw",
        "clllrrw",
        "cllllrrww",
        "cllllrrww",
        "cllllrrww");
    passes();

    parts.put(at(4, 1), part(SpatialClass.SURFACE, "l", WALL));
    stopped("gap or the wrong surface", at(4, 1), "line");
  }

  @Test
  void theFirstNamedContinuationPairsRightHandWalksFromTheOutsideIn() {
    width = 11;
    rank = 1;
    strips =
        List.of(
            painted("left", 1, 1, 0, "c"),
            strip("lane", 0, 4),
            painted("m", 2, 1, 1),
            painted("w", 2, 2, 0),
            painted("c", 2, 3, 0));
    var line = List.of(at(-2, 0), at(0, 0));
    var deck = straightDeck(-2, 3, 3, 3);
    peer(
        "zulu",
        7,
        line,
        List.of(
            strip("left", 1, 1), strip("lane", 0, 3), strip("inner", 2, 1), strip("outer", 2, 2)),
        deck);
    peer(
        "alpha",
        7,
        line,
        List.of(
            strip("left", 1, 1), strip("lane", 0, 3), strip("inner", 2, 2), strip("outer", 2, 1)),
        deck);
    rows("cdddwwc", "cddddwwcc", "cddddwwcc", "cddddmwwccc", "cddddmwwccc");
    passes();

    Collections.reverse(peerRoads);
    passes();
  }

  @Test
  void theOddStepGoesToTheFirstEndInWrittenOrder() {
    width = 9;
    rank = 1;
    peer("west", 3, List.of(at(-2, 0), at(0, 0)), strips, straightDeck(-2, 1, 1, 1));
    peer("east", 3, List.of(at(7, 0), at(9, 0)), strips, straightDeck(7, 1, 1, 1));
    rows("ddd", "ddddd", "ddddddd", "ddddddddd", "ddddddd", "ddddddd", "ddddd", "ddd");
    corners = corners.reversed();
    passes();

    corners = corners.reversed();
    stopped("extra or duplicate", at(3, -4), "line");
  }

  @Test
  void aShortTurnLaneGivesTheLargerChangeEnoughStepsAtTheLastEnd() {
    width = 9;
    rank = 1;
    peer("near", 7, List.of(at(-2, 0), at(0, 0)), strips, straightDeck(-2, 3, 3, 3));
    peer("far", 1, List.of(at(5, 0), at(7, 0)), strips, straightDeck(5, 0, 0, 0));
    rows("ddddddd", "ddddddddd", "ddddddd", "ddddd", "ddd", "d");
    passes();

    var bad = at(0, 4);
    parts.put(bad, PAVING);
    stopped("outside its taper", bad, "line");
    parts.remove(bad);
    reported.add(new RoadMeeting.Column(bad, new Name("road")));
    stopped("extra or duplicate", bad, "line");
    reported.removeLast();
    reported.removeIf(column -> column.at().equals(at(3, 2)));
    stopped("omits a column", at(3, 2), "line");
  }

  @Test
  void anAngledOrBacktrackingEndLeavesTheFullWidth() {
    width = 5;
    rank = 1;
    peer("side", 1, 0, 0, List.of(at(0, 0), at(0, 1), at(0, 2)));
    peer("back", 1, 0, 0, straightDeck(0, 0, 0, 0));
    rows("ddddd", "ddddd", "ddddd");
    passes();
  }

  @Test
  void aTaperTooShortForTheWidthChangeStopsAtTheNamedEnd() {
    width = 9;
    taper = 3;
    peer("lane", 0, 0, 0, straightDeck(-2, 0, 0, 0));
    rows("ddddddddd", "ddddddddd", "ddddddddd", "ddddddddd", "ddddddddd");
    stopped("taper is too short", at(0, 0), "type");
  }

  @Test
  void aPeerWithAnImpossibleFarEndStillSetsTheJointButCannotWinIt() {
    width = 11;
    peer("middle", 7, List.of(at(-2, 0), at(0, 0)), strips, straightDeck(-2, 3, 3, 3));
    peer("lane", 0, 0, 0, straightDeck(-4, 0, 0, 0));
    rows(
        "ddddddd",
        "ddddddd",
        "ddddddddd",
        "ddddddddd",
        "ddddddddd",
        "ddddddddd",
        "ddddddddddd",
        "ddddddddddd",
        "ddddddddddd");
    passes();
  }

  @Test
  void aNarrowRoadChecksTheTaperedPeerAndItsApproachIndependently() {
    width = 3;
    rank = 1;
    peer("wide", 7, List.of(at(-2, 0), at(0, 0)), strips, straightDeck(-2, 3, 2, 1));
    rows("ddd", "ddd", "ddd");
    passes();

    var missing = at(-1, 2);
    peerDecks.get(new Name("wide")).remove(missing);
    stopped("deck of wide omits a column", missing, "line");
    peerDecks.remove(new Name("wide"));
    stopped("omits the deck of wide", at(-2, 0), "line");
  }

  @Test
  void aTaperedLossReservesThePeerStepAndOnlyAllowsAGuardedClearAboveIt() {
    width = 5;
    var lane = new Name("lane");
    peer("lane", 1, List.of(at(-2, 0), at(0, 0)), 1, strips, straightDeck(-2, 0, 0, 0));
    rows("d", "ddd", "ddddd");
    var joint = at(0, 0);
    reported.set(0, new RoadMeeting.Column(joint, lane));
    parts.remove(joint);
    var crown = above(joint, 5);
    var leaves = block("oak_leaves");
    capture.put(crown, leaves);
    guardedClears.put(crown, leaves);
    clears.add(new Form.Clear(new Box(crown, crown)));
    passes();

    var step = above(joint, 1);
    peerSteps.put(lane, List.of(step));
    stopped("writes a column owned by lane", crown, "line");
    peerSteps.put(lane, List.of(step, step));
    stopped("does not match its deck", step, "line");
    peerSteps.put(lane, List.of(above(joint, 2)));
    stopped("does not match its deck", above(joint, 2), "line");
    peerSteps.clear();
    guardedClears.clear();
    stopped("writes a column owned by lane", crown, "line");
  }

  /// Each row is a hand-written cross section from the first station eastward.
  private void rows(String... sections) {
    parts.clear();
    reported = new ArrayList<>();
    corners = List.of(at(0, 0), at(sections.length - 1, 0));
    for (int x = 0; x < sections.length; x++) {
      var row = sections[x];
      for (int i = 0; i < row.length(); i++) {
        var cell = at(x, i - row.length() / 2);
        reported.add(new RoadMeeting.Column(cell, new Name("road")));
        var tag = row.substring(i, i + 1);
        boolean edge = "cwm".contains(tag);
        var paint =
            switch (tag) {
              case "d" -> "paving";
              case "s" -> "stripe";
              default -> tag;
            };
        var layer = part(edge ? SpatialClass.EDGE : SpatialClass.SURFACE, paint, WALL);
        parts.put(cell, layer);
        if (tag.equals("m") || tag.equals("w") && width == 13) {
          parts.put(above(cell, 1), layer);
        }
      }
    }
  }

  private static Position at(int x, int offset) {
    return new Position(x + 10, 64, 12 + offset);
  }

  private static List<Position> straightDeck(int first, int... halfWidths) {
    var deck = new ArrayList<Position>();
    for (int i = 0; i < halfWidths.length; i++) {
      for (int offset = -halfWidths[i]; offset <= halfWidths[i]; offset++) {
        deck.add(at(first + i, offset));
      }
    }
    return deck;
  }

  @Test
  void aPeerCanCarryTheLaneAcrossAnOmittedColumn() {
    crossing("avenue", 0, 0, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    passes();
  }

  @Test
  void aLossCannotBeHiddenByAnotherPlacementOrClear() {
    crossing("avenue", 0, 0, 0, 64);
    report("avenue");
    stopped("writes a column owned by avenue", MIDDLE, "line");

    parts.remove(MIDDLE);
    clears.add(new Form.Clear(new Box(MIDDLE, MIDDLE)));
    stopped("writes a column owned by avenue", MIDDLE, "line");
  }

  @Test
  void lostColumnsAllowOnlyGuardedVegetationBeyondTheWinningDeck() {
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    var trunk = above(MIDDLE, -1);
    var crown = above(MIDDLE, 6);
    var log = block("oak_log");
    var leaves = block("oak_leaves");
    capture.put(trunk, log);
    capture.put(crown, leaves);
    clears.add(new Form.Clear(new Box(trunk, trunk)));
    clears.add(new Form.Clear(new Box(crown, crown)));
    guardedClears.put(trunk, log);
    stopped("writes a column owned by avenue", crown, "line");

    guardedClears.put(crown, leaves);
    passes();
    guardedClears.put(trunk, new BlockState("minecraft:oak_log", Map.of("axis", "x")));
    stopped("writes a column owned by avenue", trunk, "line");
    guardedClears.put(trunk, log);
    builders.put(crown, new Builder(new Name("house"), false));
    stopped("built by house", crown, "line");
    builders.clear();
    capture.put(crown, WALL);
    guardedClears.put(crown, WALL);
    stopped("writes a column owned by avenue", crown, "line");
    var wet = new BlockState("minecraft:oak_leaves", Map.of("waterlogged", "true"));
    capture.put(crown, wet);
    guardedClears.put(crown, wet);
    stopped("writes a column owned by avenue", crown, "line");
    capture.put(crown, leaves);
    guardedClears.put(crown, leaves);
    clears.removeLast();
    parts.put(crown, PAVING);
    stopped("writes a column owned by avenue", crown, "line");
  }

  @Test
  void aDisjointCrownMustRespectTheWinningPeerClearance() {
    report("road");
    var low = List.of(new Position(1, 64, 10), new Position(2, 64, 10), new Position(3, 64, 10));
    peer("lower", 0, 0, 0, low);
    var crown = new Position(2, 69, 10);
    var leaves = block("oak_leaves");
    capture.put(crown, leaves);
    guardedClears.put(crown, leaves);
    clears.add(new Form.Clear(new Box(crown, crown)));
    passes();

    peer("higher", 0, 1, 0, low.stream().map(at -> above(at, 1)).toList());
    stopped("writes a column owned by higher", crown, "line");
  }

  @Test
  void aKeeperCanReturnAirAboveADisjointDeckButCannotEraseItsLayers() {
    report("road");
    var deck = new ArrayList<Position>();
    for (int x = 1; x <= 7; x++) {
      deck.add(new Position(x, x <= 3 ? 64 : 65, 10));
    }
    peer("lane", 0, 0, 0, deck);
    var base = deck.get(2);
    var at = above(base, 1);
    var oldPost = block("oak_fence");
    capture.put(at, oldPost);
    own = Set.of(at);
    clears.add(new Form.Clear(new Box(at, at)));
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, AIR, oldPost, oldPost, null, null, null, null, true));
    claims = List.of(claim(at, AIR, Formation.Holding.GIVING_BACK));
    stopped("writes a column owned by lane", at, "line");

    peerSurfaces.put(new Name("lane"), Map.of(base, PAVING.content()));
    passes();

    peerSurfaces.put(new Name("lane"), Map.of(base, PAVING.content(), at, block("stone_slab")));
    stopped("writes a column owned by lane", at, "line");

    peerSurfaces.put(new Name("lane"), Map.of(base, PAVING.content()));
    claims = List.of();
    stopped("writes a column owned by lane", at, "line");
  }

  @Test
  void aDebtCannotAuthorizeAnUnguardedClearAboveADisjointDeck() {
    report("road");
    var deck = List.of(new Position(1, 64, 10), new Position(2, 64, 10), new Position(3, 64, 10));
    peer("lane", 0, 0, 0, deck);
    var at = above(deck.get(1), 1);
    var plant = block("grass");
    capture.put(at, plant);
    clears.add(new Form.Clear(new Box(at, at)));
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, plant, AIR, plant, null, null, null, null, true));
    claims = List.of(claim(at, plant, Formation.Holding.OWED));
    stopped("writes a column owned by lane", at, "line");

    guardedClears.put(at, AIR);
    stopped("writes a column owned by lane", at, "line");
    capture.put(at, AIR);
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, plant, AIR, AIR, null, null, null, null, true));
    passes();
  }

  @Test
  void aDebtOutsideThePeerRoomStillNeedsAnExactGuardForStandingGrass() {
    report("road");
    var deck = List.of(new Position(1, 64, 10), new Position(2, 64, 10), new Position(3, 64, 10));
    peer("lane", 0, 0, 0, deck);
    var at = above(deck.get(1), 5);
    var plant = block("grass");
    capture.put(at, plant);
    clears.add(new Form.Clear(new Box(at, at)));
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, plant, AIR, plant, null, null, null, null, true));
    claims = List.of(claim(at, plant, Formation.Holding.OWED));
    stopped("exact guard", at, "line");
    guardedClears.put(at, AIR);
    stopped("exact guard", at, "line");
    guardedClears.put(at, plant);
    passes();
    missing = at;
    stopped("exact guard", at, "line");
  }

  @Test
  void aReturnedLogDeckNeedsTheExactBuiltBlockToRestoreAir() {
    remove = true;
    corners = List.of();
    reported = List.of();
    parts.clear();
    var log = new BlockState("minecraft:oak_log", Map.of("axis", "y"));
    capture.put(MIDDLE, log);
    clears.add(new Form.Clear(new Box(MIDDLE, MIDDLE)));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(targetName, null, AIR, AIR, log, null, null, null, null, true));
    claims = List.of(claim(MIDDLE, AIR, Formation.Holding.GIVING_BACK));
    stopped("exact guard", MIDDLE, "line");
    own = Set.of(MIDDLE);
    passes();
    capture.put(MIDDLE, new BlockState("minecraft:oak_log", Map.of("axis", "x")));
    stopped("exact guard", MIDDLE, "line");
  }

  @Test
  void aWithdrawnRoadStillChecksTheGuardOfStrandedVegetation() {
    remove = true;
    corners = List.of();
    reported = List.of();
    parts.clear();
    var at = above(MIDDLE, 1);
    var plant = block("grass");
    capture.put(at, plant);
    clears.add(new Form.Clear(new Box(at, at)));
    stopped("exact guard", at, "line");
    guardedClears.put(at, plant);
    passes();
  }

  @Test
  void aCrownClearReservesTheActualStepAndAllPassingDecks() {
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    var crown = above(MIDDLE, 5);
    capture.put(crown, block("oak_leaves"));
    guardedClears.put(crown, block("oak_leaves"));
    clears.add(new Form.Clear(new Box(crown, crown)));
    passes();

    peerRoads.clear();
    peerTypes.clear();
    var rising = new ArrayList<Position>();
    for (int z = 5; z <= 11; z++) {
      rising.add(new Position(2, z < 8 ? 64 : 65, z));
    }
    peer("avenue", 0, 1, 0, rising);
    stopped("writes a column owned by avenue", crown, "line");

    var avenue = new Name("avenue");
    peerSurfaces.clear();
    peerSteps.put(avenue, List.of(above(MIDDLE, 1)));
    stopped("writes a column owned by avenue", crown, "line");
    var higher = above(MIDDLE, 6);
    capture.put(higher, block("oak_log"));
    guardedClears.put(higher, block("oak_log"));
    clears.clear();
    clears.add(new Form.Clear(new Box(higher, higher)));
    passes();
    peerSteps.clear();
    clears.clear();
    clears.add(new Form.Clear(new Box(crown, crown)));

    peerSurfaces.put(avenue, Map.of(MIDDLE, PAVING.content()));
    passes();
    peerSurfaces.put(
        avenue, Map.of(MIDDLE, PAVING.content(), above(MIDDLE, 1), block("stone_slab")));
    stopped("writes a column owned by avenue", crown, "line");

    clears.clear();
    clears.add(new Form.Clear(new Box(higher, higher)));
    passes();
    crossing("upper", 0, 0, 0, 70);
    stopped("writes a column owned by avenue", higher, "line");
  }

  @Test
  void theStrongestUseBeatsRankAndNameAtTheMouth() {
    crossing("avenue", 1, Long.MAX_VALUE, 1, 64);
    report("road");
    passes();

    report("avenue");
    stopped("owner should be road", MIDDLE, "line");
  }

  @Test
  void aRaisedWalkYieldsToAnEnteringLane() {
    strips = List.of(strip("walk", 2, 0, 1));
    var walk = part(SpatialClass.EDGE, "paving", WALL);
    for (var at : List.of(START, END)) {
      parts.put(at, walk);
      parts.put(above(at, 1), walk);
    }
    parts.remove(MIDDLE);
    crossing("side", 0, -100, 0, 64);
    report("side");
    capture.put(above(MIDDLE, 2), WALL);
    passes();

    var curb = above(MIDDLE, 1);
    parts.put(curb, walk);
    stopped("writes a column owned by side", curb, "line");
  }

  @Test
  void rankAndNameSettleThreeRoadsInEitherOrder() {
    crossing("avenue", 0, 2, 0, 64);
    crossing("boulevard", 0, 5, 0, 64);
    rank = 5;
    report("boulevard");
    parts.remove(MIDDLE);
    passes();

    Collections.reverse(peerRoads);
    passes();

    report("avenue");
    stopped("owner should be boulevard", MIDDLE, "line");
  }

  @Test
  void aWinnerMustSupplyItsSurfaceAndLeaveTheLaneOpen() {
    crossing("side", 0, 0, 0, 64);
    report("road");
    parts.remove(MIDDLE);
    stopped("gap or the wrong surface", MIDDLE, "line");

    parts.put(MIDDLE, part(SpatialClass.EDGE, "paving", WALL));
    stopped("gap or the wrong surface", MIDDLE, "line");

    parts.put(MIDDLE, PAVING);
    var planter = above(MIDDLE, 1);
    parts.put(planter, part(SpatialClass.BODY, "planter", WALL));
    stopped("blocks the lane", planter, "type");
  }

  @Test
  void aLineMarkStopsOnACrossingButAWinningStepCanStand() {
    marking = true;
    crossing("side", 0, 0, 0, 64);
    report("road");
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "stripe", WALL));
    stopped("gap or the wrong surface", MIDDLE, "line");

    parts.put(MIDDLE, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();
  }

  @Test
  void aSharedClimbUsesTheExtraStepForClearanceAndRejectsNonBearingPaint() {
    crossing("side", 0, 0, 0, 64);
    report("road");
    parts.put(above(MIDDLE, 1), part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();

    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block("torch")));
    stopped("gap or the wrong surface", MIDDLE, "line");
  }

  @Test
  void aRaisedWinnerMustMeetThePeerApproachesInOneStep() {
    crossing("side", 0, 0, 0, 64);
    report("road");
    strips = List.of(strip("lane", 0, 0, 2));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
      parts.put(above(at, 2), PAVING);
    }
    stopped("cannot meet this surface", above(MIDDLE, 2), "line");

    strips = List.of(strip("lane", 0, 0, 1));
    for (var at : cornersAlongLine()) {
      parts.remove(above(at, 2));
    }
    passes();
  }

  @Test
  void aMissingPeerMayHaveAStepOnTheLowSideOfARise() {
    var side = new Name("side");
    var approach = new Position(2, 64, 6);
    var deck = new ArrayList<Position>();
    for (int z = 4; z <= 10; z++) {
      deck.add(new Position(2, z < 7 ? 64 : 65, z));
    }
    peer("side", 0, 0, 0, deck);
    report("road");
    strips = List.of(strip("lane", 0, 0, 2));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
      parts.put(above(at, 2), PAVING);
    }
    passes();

    peerSurfaces.put(
        side, Map.of(approach, PAVING.content(), above(approach, 1), PAVING.content()));
    passes();
    peerSurfaces.put(
        side, Map.of(approach, PAVING.content(), above(approach, 1), block("stone_slab")));
    stopped("cannot meet this surface", above(MIDDLE, 2), "line");
  }

  @Test
  void theLowerRoadUsesItsOwnStepBeforeTheUpperRoadHasSolved() {
    var side = new Name("side");
    var center = new Position(2, 65, 7);
    var approach = new Position(2, 64, 6);
    peer("side", 0, 1, 1, List.of(above(START, 1), center, above(END, 1)));
    corners = List.of(new Position(2, 64, 4), new Position(2, 65, 10));
    parts.clear();
    var columns = new ArrayList<RoadMeeting.Column>();
    for (int z = 4; z <= 10; z++) {
      var cell = new Position(2, z < 7 ? 64 : 65, z);
      columns.add(new RoadMeeting.Column(cell, z == 7 ? side : new Name("road")));
      if (z != 7) {
        parts.put(cell, PAVING);
      }
    }
    reported = columns;
    var step = above(approach, 1);
    parts.put(step, part(SpatialClass.SURFACE, "step", PAVING.content()));
    passes();

    var upper = above(center, 1);
    peerSurfaces.put(side, Map.of(center, PAVING.content(), upper, PAVING.content()));
    passes();
    parts.put(step, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    stopped("step by more than one", upper, "line");
  }

  @Test
  void aLostLaneStillComparesItsApproachHeightWithTheWinner() {
    crossing("avenue", 0, 0, 1, 65);
    report("avenue");
    parts.remove(MIDDLE);
    stopped("step by more than one", above(MIDDLE, 2), "line");
  }

  @Test
  void aRaisedCurbThatLosesToALaneDoesNotBlockTheRoadAbove() {
    crossing("curb", 1, Long.MAX_VALUE, 1, 59);
    crossing("low", 0, 0, 0, 59);
    report("road");
    passes();

    Collections.reverse(peerRoads);
    passes();
  }

  @Test
  void onlyTheElectedLowerLayerNeedsRoomForItsRaise() {
    crossing("low", 0, 0, 1, 59);
    crossing("curb", 1, Long.MAX_VALUE, 0, 59);
    report("road");
    stopped("at least 1 block farther", MIDDLE, "line");
  }

  @Test
  void theLosingCurbCanCheckTheSameMeetingFromBelow() {
    strips = List.of(strip("curb", 1, 0, 1));
    parts.clear();
    peer("low", 0, 0, 0, cornersAlongLine());
    peer("high", 0, 0, 0, List.of(above(START, 5), above(MIDDLE, 5), above(END, 5)));
    reported =
        cornersAlongLine().stream().map(at -> new RoadMeeting.Column(at, new Name("low"))).toList();
    passes();
  }

  @Test
  void aRealRaisedWinnerStillStopsForAnUpperCrossing() {
    strips = List.of(strip("lane", 0, 0, 1));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
    }
    crossing("upper", 0, 0, 0, 69);
    report("road");
    stopped("at least 1 block farther", MIDDLE, "line");
  }

  @Test
  void aPassOverUsesOnlyAnAcceptedExposedRailAboveTheWinningStrip() {
    var side = new Name("side");
    var line = List.of(new Position(2, 59, 6), new Position(2, 59, 8));
    var band =
        Line.sharp(line).cells(3).stream()
            .map(cell -> new Position(cell.at().x(), 59, cell.at().z()))
            .toList();
    peer(
        "side",
        3,
        line,
        List.of(strip("left", 1, 1), strip("lane", 0, 1), strip("right", 1, 1)),
        band);
    report("road");
    var base = new Position(1, 59, 7);
    var rail = above(base, 1);
    var forms = List.<Form>of(new Form.Cells(parts));
    var meeting =
        new RoadMeeting(
            reported,
            peerDecks,
            peerSurfaces,
            guardedClears,
            witnesses,
            peerSteps,
            Map.of(),
            false,
            Map.of(side, Set.of(base)));
    var formation = new Formation.Decoded(rows, List.of(), claims);
    peerSurfaces.put(side, Map.of(base, WALL));
    assertEquals(
        List.of(), RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops());
    peerSurfaces.put(side, Map.of(base, WALL, rail, block("stone_brick_wall")));
    var stop =
        RoadCheck.check(problem(forms), forms, declared, formation, meeting).stops().getFirst();
    assertEquals(new Box(rail, rail), stop.box());
    assertTrue(stop.reason().contains("Raise road by 1 block"));
  }

  @Test
  void aPassOverKeepsSeparateOwnersAndAThreeBlockGapStops() {
    crossing("avenue", 0, 0, 0, 69);
    report("road");
    passes();

    peerDecks.put(new Name("avenue"), across(67));
    stopped("at least 2 blocks farther", MIDDLE, "line");
  }

  @Test
  void aTAndASlantedApproachCanJoinTheWinningLane() {
    peer("side", 0, 0, 0, List.of(new Position(2, 64, 6), MIDDLE));
    report("road");
    passes();

    var diagonal = Line.sharp(List.of(new Position(1, 64, 6), new Position(3, 64, 8)));
    var positions =
        diagonal.stations().stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer("slant", 0, 0, 0, positions);
    passes();
  }

  @Test
  void anOmittedReadablePeerCannotDisappearFromTheElection() {
    crossing("avenue", 0, 2, 0, 64);
    report("road");
    peerDecks.clear();
    stopped("omits the deck of avenue", across(64).getFirst(), "line");

    removedPeers.add(new Name("avenue"));
    passes();
    removedPeers.clear();
    peerTypes.clear();
    passes();
    peer("bad", 0, 0, 0, List.of(MIDDLE, MIDDLE));
    peerDecks.clear();
    passes();
  }

  @Test
  void planMembersKeepTheWrittenDeckInTheElection() {
    width = 7;
    rank = 1;
    var line = List.of(at(-2, 0), at(0, 0));
    peer("lane", 3, line, strips, straightDeck(-2, 1, 1, 1));
    var other = new Name("other");
    peer("other", 5, line, strips, straightDeck(-2, 2, 2, 2));
    peerDecks.remove(other);
    rows("ddd", "ddddd", "ddddddd");
    for (var plan : List.of("move", "follows")) {
      peerPlans.put(other, new Name(plan));
      rows("ddddd", "ddddddd", "ddddddd");
      stopped("omits the deck of other", line.getFirst(), "line");
    }
    peerPlans.clear();
    rows("ddd", "ddddd", "ddddddd");
    for (long length : List.of(0L, -1L)) {
      peerTapers.put(other, length);
      passes();
    }
    peerTapers.clear();
    rows("ddddd", "ddddddd", "ddddddd");
    stopped("omits the deck of other", line.getFirst(), "line");
  }

  @Test
  void aPeerAtTheSiteFloorHasNoRoomForItsPinButOneBlockHigherItMustParticipate() {
    width = 7;
    rank = 1;
    peer("lane", 3, List.of(at(-2, 0), at(0, 0)), strips, straightDeck(-2, 1, 1, 1));
    var bottom = new Position(2, BOUNDS.min().y(), 7);
    var line = List.of(bottom, new Position(4, bottom.y(), 7));
    peer("floor", 0, 0, 0, line);
    peerDecks.remove(new Name("floor"));
    rows("ddd", "ddddd", "ddddddd");
    passes();

    peerRoads.removeLast();
    peerTypes.removeLast();
    peer("floor", 0, 0, 0, List.of(above(bottom, 1), above(line.getLast(), 1)));
    peerDecks.remove(new Name("floor"));
    stopped("omits the deck of floor", above(bottom, 1), "line");
  }

  @Test
  void invalidPaintedLinesCannotMakeAValidRoadOmitAReadablePeer() {
    report("road");
    peer("east", 2, across(64), 1, List.of(strip("run", 0, 0)), across(64));
    peerDecks.clear();
    var half = new Rational(1, 2);
    for (var invalid :
        List.of(
            peerMark("run", half, 0, 0),
            peerMark("run", half, 1, -1),
            peerMark("run", new Rational(-1, 2), 1, 0),
            peerMark("run", new Rational(3, 2), 1, 0),
            peerMark("unknown", half, 1, 0))) {
      peerMarks = List.of(invalid);
      passes();
    }
    peerMarks = List.of(peerMark("run", half, 1, 0));
    stopped("omits the deck of east", across(64).getFirst(), "line");
    peerTypes.clear();
    passes();
  }

  @Test
  void adjoiningDriveStripsCannotRaiseTwoBlocksButAMedianCanSeparateThem() {
    report("road");
    var line = across(64);
    peer("east", 2, line, 3, List.of(strip("low", 0, 1), strip("high", 0, 2, 2)), line);
    peerDecks.clear();
    passes();

    peerRoads.clear();
    peerTypes.clear();
    peer(
        "east",
        2,
        line,
        3,
        List.of(strip("low", 0, 1), strip("median", 1, 1), strip("high", 0, 1, 2)),
        line);
    peerDecks.clear();
    stopped("omits the deck of east", line.getFirst(), "line");
  }

  @Test
  void aLevelReturnStillParticipatesButAConflictingHeightDoesNot() {
    var line =
        List.of(
            new Position(2, 64, 4),
            new Position(2, 64, 10),
            new Position(8, 64, 10),
            new Position(8, 64, 7),
            new Position(1, 64, 7));
    var band =
        Line.sharp(line).cells(1).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer("east", 2, line, 1, List.of(strip("lane", 0, 0)), band);
    report("road");
    stopped("owner should be east", START, "line");

    peerRoads.clear();
    peerTypes.clear();
    var rising =
        List.of(
            line.getFirst(),
            line.get(1),
            above(line.get(2), 1),
            above(line.get(3), 1),
            above(line.getLast(), 1));
    peer("east", 2, rising, 1, List.of(strip("lane", 0, 0)), band);
    peerDecks.clear();
    passes();
  }

  @Test
  void aFoldedOffsetAtTwoHeightsMakesOnlyThatPeerUnreadable() {
    omittedReturn(7, 66);
    passes();
  }

  @Test
  void aLevelReturnStillRequiresEvidenceEvenWhenItsArmsOverlap() {
    omittedReturn(7, 65);
    stopped("omits the deck of east", new Position(50, 65, 50), "line");
  }

  @Test
  void aNarrowerClimbingReturnWithSeparatedArmsStillRequiresEvidence() {
    omittedReturn(5, 66);
    stopped("omits the deck of east", new Position(50, 65, 50), "line");
  }

  /// Leave out the entire peer deck, including any step, to exercise the independent election.
  private void omittedReturn(int peerWidth, int finishHeight) {
    omittedPeer(
        peerWidth,
        List.of(
            new Position(50, 65, 50),
            new Position(54, 65, 50),
            new Position(54, finishHeight, 56),
            new Position(50, finishHeight, 56)));
  }

  @Test
  void neighboringRunsAtAClimbingBendStillRequireEvidence() {
    omittedPeer(
        7,
        List.of(
            new Position(50, 65, 50),
            new Position(62, 66, 50),
            new Position(62, 68, 62),
            new Position(50, 69, 62)));
    stopped("omits the deck of east", new Position(50, 65, 50), "line");
  }

  @Test
  void separateOffsetWalksCanCrossAtDifferentHeightsWithoutACenterlineCrossing() {
    omittedPeer(
        7,
        List.of(
            new Position(40, 65, 40),
            new Position(64, 65, 40),
            new Position(64, 65, 70),
            new Position(16, 66, 70),
            new Position(16, 66, 46),
            new Position(40, 66, 46)));
    passes();
  }

  private void omittedPeer(int peerWidth, List<Position> line) {
    bounds = new Box(BOUNDS.min(), new Position(95, 120, 95));
    report("road");
    peer("east", peerWidth, line, List.of(strip("run", 0, 0)), List.of());
    peerDecks.clear();
  }

  @Test
  void aPeerWithAnImpossibleGradeOrTurnDoesNotJoin() {
    report("road");
    peer("steep", 0, 0, 0, List.of(new Position(2, 64, 6), new Position(2, 65, 8)));
    peerMinRadius = 2;
    var bend = List.of(new Position(2, 64, 5), new Position(2, 64, 7), new Position(4, 64, 7));
    peer("sharp", 0, bend, 1, List.of(strip("lane", 0, 0)), bend);
    peerDecks.clear();
    passes();

    peerMinRadius = 0;
    stopped("omits the deck of sharp", bend.getFirst(), "line");
  }

  @Test
  void aShortTStopsAtTheWalkUntilTheEnteringLaneReachesTheDrive() {
    width = 7;
    strips = List.of(strip("walk", 2, 2), strip("curb", 1, 1), strip("lane", 0, 0));
    var side = new Name("side");
    var target = new Name("road");
    var mouth = new Position(2, 64, 4);
    var columns = new ArrayList<RoadMeeting.Column>();
    for (var at : cornersAlongLine()) {
      for (int z = 4; z <= 10; z++) {
        var cell = new Position(at.x(), 64, z);
        columns.add(new RoadMeeting.Column(cell, cell.equals(mouth) ? side : target));
        if (z < 7 && !cell.equals(mouth)) {
          parts.put(cell, part(SpatialClass.EDGE, "paving", WALL));
        } else if (z >= 7) {
          parts.put(cell, PAVING);
        }
      }
    }
    reported = columns;
    peer("side", 0, 0, 0, List.of(new Position(2, 64, 2), new Position(2, 64, 3), mouth));
    stopped("Extend the lane south", mouth, "line");

    peerRoads.clear();
    peerTypes.clear();
    var extended = new ArrayList<>(peerDecks.get(side));
    for (int z = 5; z <= 6; z++) {
      var cell = new Position(2, 64, z);
      extended.add(cell);
      parts.remove(cell);
      columns.replaceAll(
          record -> record.at().equals(cell) ? new RoadMeeting.Column(cell, side) : record);
    }
    peer("side", 0, 0, 0, extended);
    passes();

    peerRoads.clear();
    peerTypes.clear();
    var raised = extended.stream().map(at -> above(at, 1)).toList();
    peer("side", 0, 0, 0, raised);
    var end = raised.getLast();
    var slab = block("stone_slab");
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", slab));
    peerSurfaces.put(side, Map.of(end, PAVING.content()));
    stopped("step by more than one", end, "line");
    peerSurfaces.put(side, Map.of(end, slab));
    passes();
  }

  @Test
  void theEnteringRoadAlsoStopsAtAShortT() {
    var line = corners;
    var band =
        Line.sharp(line).cells(7).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer(
        "street",
        2,
        line,
        7,
        List.of(strip("walk", 2, 2), strip("curb", 1, 1), strip("lane", 0, 0)),
        band);
    var end = new Position(2, 64, 4);
    corners = List.of(new Position(2, 64, 2), end);
    parts.clear();
    var columns = new ArrayList<RoadMeeting.Column>();
    for (int z = 2; z <= 4; z++) {
      var cell = new Position(2, 64, z);
      parts.put(cell, PAVING);
      columns.add(new RoadMeeting.Column(cell, new Name("road")));
    }
    reported = columns;
    stopped("Extend the lane south", end, "line");
  }

  @Test
  void aSharedWalkBetweenParallelRoadsDoesNotRequireALaneConnection() {
    width = 3;
    rank = 1;
    strips = List.of(strip("lane", 0, 2), strip("walk", 2, 1));
    var line = List.of(new Position(1, 64, 9), new Position(3, 64, 9));
    var band =
        Line.sharp(line).cells(3).stream()
            .map(cell -> new Position(cell.at().x(), 64, cell.at().z()))
            .toList();
    peer("street", 0, line, 3, List.of(strip("walk", 2, 1), strip("lane", 0, 2)), band);
    var columns = new ArrayList<RoadMeeting.Column>();
    for (var at : cornersAlongLine()) {
      for (int z = 6; z <= 8; z++) {
        var cell = new Position(at.x(), 64, z);
        columns.add(new RoadMeeting.Column(cell, new Name("road")));
        parts.put(cell, z == 8 ? part(SpatialClass.EDGE, "paving", WALL) : PAVING);
      }
    }
    reported = columns;
    passes();
  }

  @Test
  void acceptedPeerPaintCanMakeTheApproachTooSteepInEitherSolveOrder() {
    var slab = block("stone_slab");
    var side = new Name("side");
    var high = across(65);
    rank = 1;
    crossing("side", 0, 0, 0, 65);
    report("road");
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "step", slab));
    passes();

    peerSurfaces.put(
        side, Map.of(high.getFirst(), PAVING.content(), high.getLast(), PAVING.content()));
    stopped("cannot meet this surface", MIDDLE, "line");
    peerSurfaces.put(side, Map.of(high.getFirst(), slab, high.getLast(), slab));
    passes();
    peerSurfaces.clear();
    passes();

    rank = 0;
    peerRoads.clear();
    peerTypes.clear();
    crossing("side", 0, 1, 0, 64);
    corners = List.of(above(START, 1), above(END, 1));
    parts.clear();
    parts.put(corners.getFirst(), PAVING);
    parts.put(corners.getLast(), PAVING);
    reported =
        List.of(
            new RoadMeeting.Column(corners.getFirst(), new Name("road")),
            new RoadMeeting.Column(above(MIDDLE, 1), side),
            new RoadMeeting.Column(corners.getLast(), new Name("road")));
    passes();
    peerSurfaces.put(side, Map.of(MIDDLE, slab));
    stopped("step by more than one", MIDDLE, "line");
    parts.replaceAll((_, _) -> part(SpatialClass.SURFACE, "paving", slab));
    passes();
  }

  @Test
  void anApproachPreviouslyLostToAnotherRoadUsesItsWritersAcceptedLayer() {
    rank = 1;
    crossing("side", 0, 0, 0, 65);
    var north = across(65).getFirst();
    peer("third", 0, 2, 0, List.of(new Position(1, 65, 6), north, new Position(3, 65, 6)));
    report("road");
    var slab = block("stone_slab");
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "step", slab));
    peerSurfaces.put(new Name("side"), Map.of(north, slab));
    peerSurfaces.put(new Name("third"), Map.of(north, PAVING.content()));
    stopped("cannot meet this surface", MIDDLE, "line");
    peerSurfaces.put(new Name("third"), Map.of(north, slab));
    passes();
  }

  @Test
  void aMissingPeerApproachCannotHideABrokenConnection() {
    crossing("side", 0, 0, 0, 64);
    report("road");
    peerDecks.put(new Name("side"), List.of(MIDDLE, new Position(2, 64, 8)));
    stopped("deck of side omits a column", new Position(2, 64, 6), "line");
  }

  @Test
  void aRampCanShareTheLaneBeforeItsDeckParts() {
    peer("ramp", 0, -1, 0, List.of(START, MIDDLE, END, new Position(4, 64, 7)));
    report("road");
    passes();
  }

  @Test
  void aDuplicateOrMissingColumnIsNeverAnOwnershipDecision() {
    report("road");
    reported = List.of(reported.getFirst(), reported.getFirst(), reported.getLast());
    stopped("extra or duplicate column", START, "line");

    reported = List.of(reported.getFirst(), reported.getLast());
    stopped("omits a column", MIDDLE, "line");
  }

  @Test
  void aRemovedRoadOffersNoColumns() {
    remove = true;
    corners = List.of();
    parts.clear();
    reported = List.of();
    passes();
  }

  @Test
  void aWinningRoadCanRepaintTheBuiltBlockWithoutTakingItsClaim() {
    var street = builtStreet();
    passes();

    claims = List.of(claim(MIDDLE, block("dirt"), Formation.Holding.HELD));
    stopped("ground record belongs to street", MIDDLE, "line");

    claims = List.of();
    builders.clear();
    stopped("Cannot verify", MIDDLE, "line");

    builders.put(MIDDLE, new Builder(street, false));
    witnesses.clear();
    stopped("built by street", MIDDLE, "line");
  }

  @Test
  void aRepaintedSlabWithDifferentPropertiesIsNotTheRecordedBlock() {
    builtStreet();
    var state = new BlockState("minecraft:stone_slab", Map.of("type", "bottom"));
    capture.put(MIDDLE, state);
    witnesses.put(MIDDLE, held("street", "street", state, false));
    passes();

    capture.put(MIDDLE, new BlockState("minecraft:stone_slab", Map.of("type", "top")));
    stopped("built by street", MIDDLE, "line");
    builders.clear();
    stopped("Cannot verify", MIDDLE, "line");
  }

  @Test
  void aBuilderMustBeAParticipantOrARecordedEarlierWriter() {
    builtStreet();
    peer("other", 0, 0, 0, List.of(new Position(7, 64, 7), new Position(8, 64, 7)));
    builders.put(MIDDLE, new Builder(new Name("other"), false));
    stopped("built by other", MIDDLE, "line");

    builders.put(MIDDLE, new Builder(new Name("street"), false));
    peerDecks.remove(new Name("street"));
    stopped("omits the deck of street", new Position(2, 64, 6), "line");

    removedPeers.add(new Name("street"));
    passes();

    peerRoads.clear();
    stopped("built by street", MIDDLE, "line");
  }

  @Test
  void theKeeperKeepsTheOriginalAfterLosingToTwoRoads() {
    crossing("avenue", 0, 1, 0, 64);
    crossing("boulevard", 0, 2, 0, 64);
    report("boulevard");
    parts.remove(MIDDLE);
    witnesses.put(MIDDLE, held("road", "avenue", WALL, false));
    claims = List.of(claim(MIDDLE, block("dirt"), Formation.Holding.HELD));
    passes();

    claims = List.of();
    stopped("lost its claim", MIDDLE, "line");

    claims = List.of(claim(MIDDLE, block("grass_block"), Formation.Holding.HELD));
    stopped("different original block", MIDDLE, "line");
  }

  @Test
  void aPreservedTransferRequiresItsExactStateAndParticipatingSuccessor() {
    var street = builtStreet();
    builders.clear();
    var old = new Name("old");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, street, block("dirt"), WALL, block("dirt"), null, old, street, WALL, false));
    passes();

    builders.put(MIDDLE, new Builder(new Name("house"), false));
    stopped("built by house", MIDDLE, "line");

    builders.clear();
    capture.put(MIDDLE, new BlockState("minecraft:bricks", Map.of("changed", "true")));
    stopped("Cannot verify", MIDDLE, "line");

    capture.put(MIDDLE, WALL);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street,
            street,
            block("dirt"),
            WALL,
            block("dirt"),
            null,
            old,
            new Name("absent"),
            WALL,
            false));
    stopped("Cannot verify", MIDDLE, "line");
  }

  @Test
  void anEarlierBuilderNeedsBothTheLiveAnswerAndTheWitnessedState() {
    var street = builtStreet();
    var earlier = new Name("earlier");
    peer("earlier", 0, 0, 0, List.of(new Position(7, 64, 7), new Position(8, 64, 7)));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street,
            street,
            block("dirt"),
            block("stone"),
            WALL,
            null,
            null,
            null,
            null,
            false,
            earlier));
    builders.put(MIDDLE, new Builder(earlier, false));
    passes();

    builders.clear();
    stopped("Cannot verify", MIDDLE, "line");

    builders.put(MIDDLE, new Builder(earlier, false));
    capture.put(MIDDLE, block("stone"));
    stopped("built by earlier", MIDDLE, "line");
  }

  @Test
  void aSettledWallNeedsItsExactPropertiesAndPositiveBuilder() {
    var street = builtStreet();
    var wall = new BlockState("minecraft:stone_brick_wall", Map.of("north", "none"));
    var settled = new BlockState("minecraft:stone_brick_wall", Map.of("north", "low"));
    capture.put(MIDDLE, settled);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street,
            street,
            block("dirt"),
            wall,
            wall,
            wall,
            null,
            null,
            null,
            false,
            street,
            settled));
    passes();

    capture.put(MIDDLE, new BlockState("minecraft:stone_brick_wall", Map.of("north", "tall")));
    stopped("built by street", MIDDLE, "line");
    capture.put(MIDDLE, settled);
    builders.clear();
    stopped("Cannot verify", MIDDLE, "line");

    own = Set.of(MIDDLE);
    stopped("Cannot verify", MIDDLE, "line");
    var road = new Name("road");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street,
            street,
            block("dirt"),
            wall,
            wall,
            wall,
            null,
            null,
            null,
            false,
            road,
            settled));
    stopped("Cannot verify", MIDDLE, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, road, block("dirt"), WALL, WALL, WALL, null, null, null, false, road, settled));
    stopped("Cannot verify", MIDDLE, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, road, block("dirt"), wall, wall, wall, null, null, null, false, road, settled));
    passes();
  }

  @Test
  void aTransferDoesNotExtendToSettledProperties() {
    var street = builtStreet();
    var old = new Name("old");
    peer("old", 0, 0, 0, List.of(new Position(7, 64, 7), new Position(8, 64, 7)));
    var wall = new BlockState("minecraft:stone_brick_wall", Map.of("north", "none"));
    var settled = new BlockState("minecraft:stone_brick_wall", Map.of("north", "low"));
    capture.put(MIDDLE, settled);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street,
            street,
            block("dirt"),
            wall,
            wall,
            wall,
            old,
            street,
            wall,
            false,
            old,
            settled));
    builders.put(MIDDLE, new Builder(old, false));
    stopped("built by old", MIDDLE, "line");
    builders.clear();
    stopped("Cannot verify", MIDDLE, "line");
    capture.put(MIDDLE, wall);
    passes();
  }

  @Test
  void theKeeperCanClearAnOldRailingAboveTheWinningDeck() {
    var rail = above(MIDDLE, 1);
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    capture.put(rail, WALL);
    builders.put(rail, new Builder(new Name("avenue"), false));
    witnesses.put(
        rail,
        new RoadMeeting.Witness(
            new Name("road"), new Name("avenue"), AIR, WALL, AIR, null, null, null, null, true));
    claims = List.of(claim(rail, AIR, Formation.Holding.GIVING_BACK));
    clears.add(new Form.Clear(new Box(rail, rail)));
    passes();

    peerSteps.put(new Name("avenue"), List.of(rail));
    stopped("writes a column owned by avenue", rail, "line");
  }

  @Test
  void aPlantClearCannotReplaceATreeOrAMismatchedHalf() {
    var street = builtStreet();
    var upper = above(MIDDLE, 1);
    capture.put(upper, WALL);
    builders.put(upper, new Builder(street, false));
    var leaf = block("oak_leaves");
    var plant = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    for (var original : List.of(leaf, plant)) {
      witnesses.put(
          upper,
          new RoadMeeting.Witness(
              street, street, original, WALL, original, WALL, null, null, null, true));
      stopped("blocks the lane", upper, "type");
    }
  }

  @Test
  void aStandingPlantNeedsItsKeepersExactGuardAndAnUnclaimedCell() {
    var street = builtStreet();
    var upper = above(MIDDLE, 1);
    var grass = block("grass");
    capture.put(upper, grass);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(street, street, grass, WALL, grass, null, null, null, null, true));
    passes();

    builders.put(upper, new Builder(new Name("house"), false));
    stopped("blocks the lane", upper, "type");
    builders.remove(upper);
    own = Set.of(upper);
    stopped("blocks the lane", upper, "type");
    own = Set.of();
    witnesses.put(
        upper,
        new RoadMeeting.Witness(street, street, grass, WALL, WALL, null, null, null, null, true));
    stopped("blocks the lane", upper, "type");
  }

  @Test
  void onlyTheKeeperCanClearPavingOverGrassInTheWinningLanesHeadroom() {
    var upper = above(MIDDLE, 1);
    var road = new Name("road");
    var grass = block("grass");
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    capture.put(upper, WALL);
    own = Set.of(upper);
    witnesses.put(MIDDLE, held("road", "road", WALL, false));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(road, road, grass, WALL, grass, WALL, null, null, null, true));
    claims =
        List.of(
            claim(MIDDLE, block("dirt"), Formation.Holding.HELD),
            claim(upper, grass, Formation.Holding.HELD));
    clears.add(new Form.Clear(new Box(upper, upper)));
    guardedClears.put(upper, WALL);
    passes();

    guardedClears.put(upper, grass);
    stopped("writes a column owned by avenue", upper, "line");
    guardedClears.put(upper, WALL);
    own = Set.of();
    stopped("Cannot verify", upper, "line");
    own = Set.of(upper);
    capture.put(upper, block("oak_planks"));
    guardedClears.put(upper, block("oak_planks"));
    stopped("Cannot verify", upper, "line");
    capture.put(upper, WALL);
    guardedClears.put(upper, WALL);
    witnesses.remove(MIDDLE);
    stopped("writes a column owned by avenue", upper, "line");
  }

  @Test
  void aDifferentKeeperMustRestoreTheOldObstruction() {
    var rail = above(MIDDLE, 1);
    var street = builtStreet();
    capture.put(rail, WALL);
    builders.put(rail, new Builder(street, false));
    witnesses.put(
        rail,
        new RoadMeeting.Witness(street, street, AIR, WALL, AIR, null, null, null, null, true));
    passes();

    clears.add(new Form.Clear(new Box(rail, rail)));
    stopped("Only street can restore", rail, "line");

    clears.clear();
    builders.remove(rail);
    stopped("blocks the lane", rail, "type");
  }

  @Test
  void aRetiredSidewalkCannotReturnDirtAboveTheIncomingLane() {
    var street = builtStreet();
    var upper = above(MIDDLE, 1);
    witnesses.put(upper, held("street", "street", WALL, true));
    capture.put(upper, WALL);
    builders.put(upper, new Builder(street, false));
    stopped("blocks the lane", upper, "type");

    capture.remove(upper);
    builders.remove(upper);
    stopped("blocks the lane", upper, "type");

    fitted = List.of(new Name("grading"));
    rows = List.of(new Formation.Row(2, 7, 64, 1, 0));
    stopped("blocks the lane", upper, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 1, 0));
    stopped("blocks the lane", upper, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    passes();

    peerRoads.clear();
    stopped("blocks the lane", upper, "type");
    crossing("street", 1, 0, 0, 64);

    capture.put(upper, WALL);
    builders.put(upper, new Builder(street, false));
    passes();
    builders.put(upper, new Builder(new Name("house"), false));
    stopped("blocks the lane", upper, "type");
  }

  @Test
  void aKeeperCanLeaveAnAlreadyCutOriginalOpenAfterApply() {
    var upper = above(MIDDLE, 1);
    var road = new Name("road");
    var original = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            road, road, original, WALL, original, WALL, null, null, null, true));
    stopped("blocks the lane", upper, "type");

    fitted = List.of(new Name("grading"));
    passes();
    capture.put(upper, WALL);
    stopped("blocks the lane", upper, "type");
    capture.remove(upper);

    report("road");
    rank = 2;
    parts.put(MIDDLE, PAVING);
    stopped("blocks the lane", upper, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    passes();
    rows = List.of(new Formation.Row(2, 7, 63, 1, 0));
    stopped("blocks the lane", upper, "type");
  }

  @Test
  void anUnbuiltLayerLeavesTheExactSoilToItsOwnFittedCut() {
    report("road");
    var at = above(MIDDLE, 1);
    var soil = block("dirt");
    capture.put(at, soil);
    witnesses.put(at, held("road", "road", WALL, true));
    stopped("blocks the lane", at, "type");

    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 1, 0));
    stopped("blocks the lane", at, "type");
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    passes();

    capture.put(at, block("grass_block"));
    stopped("blocks the lane", at, "type");
    capture.put(at, soil);
    builders.put(at, new Builder(new Name("house"), false));
    stopped("blocks the lane", at, "type");
    builders.clear();
    own = Set.of(at);
    stopped("blocks the lane", at, "type");
    own = Set.of();
    claims = List.of(claim(at, soil, Formation.Holding.HELD));
    stopped("blocks the lane", at, "type");
    claims = List.of();
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, soil, WALL, soil, WALL, null, null, null, true));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void anIncomingLaneCanLeaveBothStandingHalvesToTheStreet() {
    standingPair();
    passes();
    var lower = above(MIDDLE, 1);
    var bottom = witnesses.get(lower);
    witnesses.put(
        lower,
        new RoadMeeting.Witness(
            bottom.keeper(),
            bottom.writer(),
            bottom.original(),
            AIR,
            bottom.original(),
            null,
            null,
            null,
            null,
            true));
    passes();
  }

  @Test
  void aStandingPairNeedsBothOriginalGuardsAndNoCompetingBuilder() {
    standingPair();
    var lower = above(MIDDLE, 1);
    var upper = above(MIDDLE, 2);
    var street = new Builder(witnesses.get(lower).keeper(), false);
    builders.put(lower, street);
    builders.put(upper, street);
    stopped("blocks the lane", lower, "type");
    builders.clear();
    for (var at : List.of(lower, upper)) {
      var saved = witnesses.remove(at);
      stopped("blocks the lane", at.equals(lower) ? upper : lower, "type");
      witnesses.put(at, saved);
      builders.put(at, new Builder(new Name("house"), false));
      stopped("blocks the lane", lower, "type");
      builders.clear();
      own = Set.of(at);
      stopped("blocks the lane", lower, "type");
      own = Set.of();
      data = at;
      stopped("blocks the lane", lower, "type");
      data = null;
      capture.put(at, block("oak_planks"));
      stopped("blocks the lane", lower, "type");
      capture.put(at, saved.original());
    }
    var top = witnesses.get(upper);
    var different = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    capture.put(upper, different);
    stopped("blocks the lane", lower, "type");
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            top.keeper(), top.writer(), different, AIR, different, null, null, null, null, true));
    stopped("blocks the lane", lower, "type");
    capture.put(upper, top.original());
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            top.keeper(), top.writer(), top.original(), AIR, AIR, null, null, null, null, true));
    stopped("blocks the lane", lower, "type");
  }

  /// The street accepted its raised walk over this pair, but the capture still shows both halves.
  private void standingPair() {
    var street = builtStreet();
    capture.put(MIDDLE, witnesses.get(MIDDLE).original());
    builders.clear();
    var lower = above(MIDDLE, 1);
    var upper = above(MIDDLE, 2);
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(lower, bottom);
    capture.put(upper, top);
    witnesses.put(
        lower,
        new RoadMeeting.Witness(
            street, street, bottom, WALL, bottom, null, null, null, null, true));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(street, street, top, AIR, top, null, null, null, null, true));
  }

  @Test
  void anIncomingLaneNeedsBothSavedHalvesAboveItsDeck() {
    var street = builtStreet();
    var lower = above(MIDDLE, 1);
    var upper = above(MIDDLE, 2);
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(lower, WALL);
    builders.put(lower, new Builder(street, false));
    witnesses.put(
        lower,
        new RoadMeeting.Witness(
            street, street, bottom, WALL, bottom, null, null, null, null, true));
    stopped("blocks the lane", lower, "type");
    var mismatched = new BlockState("minecraft:large_fern", Map.of("half", "upper"));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            street, street, mismatched, AIR, mismatched, null, null, null, null, true));
    stopped("blocks the lane", lower, "type");
    witnesses.put(
        upper,
        new RoadMeeting.Witness(street, street, top, AIR, top, null, null, null, null, true));
    passes();
    capture.put(upper, block("oak_planks"));
    stopped("blocks the lane", upper, "type");
    capture.remove(upper);
    builders.remove(lower);
    stopped("blocks the lane", lower, "type");
  }

  @Test
  void anIncomingLaneKeepsAnUpperPlantOwedOnlyOverItsCoveredLowerHalf() {
    var street = builtStreet();
    var upper = above(MIDDLE, 1);
    var plant = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    capture.put(upper, WALL);
    builders.put(upper, new Builder(street, false));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(street, street, plant, WALL, plant, WALL, null, null, null, true));
    stopped("blocks the lane", upper, "type");

    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(street, street, lower, WALL, lower, WALL, null, null, null, false));
    passes();
    builders.put(upper, new Builder(new Name("house"), false));
    stopped("blocks the lane", upper, "type");
    builders.remove(upper);
    stopped("blocks the lane", upper, "type");
    capture.remove(upper);
    passes();

    witnesses.put(MIDDLE, held("street", "street", WALL, false));
    stopped("blocks the lane", upper, "type");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(street, street, lower, WALL, lower, WALL, null, null, null, false));
    parts.remove(MIDDLE);
    stopped("gap or the wrong surface", MIDDLE, "line");
  }

  @Test
  void theKeeperChecksTheWinningLaneEvenWhenItsOwnStripIsASidewalk() {
    var upper = above(MIDDLE, 1);
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    strips = List.of(strip("walk", 2, 0, 1));
    var walk = part(SpatialClass.EDGE, "paving", WALL);
    for (var at : List.of(START, END)) {
      parts.put(at, walk);
      parts.put(above(at, 1), walk);
    }
    parts.remove(MIDDLE);
    var dirt = block("dirt");
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(upper, Part.earth(earth, "restore", dirt, Firmness.YIELDING));
    capture.put(upper, WALL);
    own = Set.of(upper);
    witnesses.put(upper, held("road", "road", WALL, true));
    claims = List.of(claim(upper, dirt, Formation.Holding.GIVING_BACK));
    stopped("blocks the lane", upper, "type");

    fitted = List.of(new Name("grading"));
    passes();
    fitted = List.of();
    clearHeight = 0;
    passes();
    clearHeight = 4;
    claims = List.of(claim(upper, dirt, Formation.Holding.OWED));
    parts.remove(upper);
    clears.add(new Form.Clear(new Box(upper, upper)));
    passes();
  }

  @Test
  void aRaisedPathCannotReturnDirtAboveAFlatWalkInEitherSolveOrder() {
    var upper = above(MIDDLE, 1);
    var walk = part(SpatialClass.EDGE, "paving", WALL);
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    var dirt = block("dirt");
    strips = List.of(strip("path", 2, 0, 1));
    var line = across(64);
    peer("flat", 1L, List.of(line.getFirst(), line.getLast()), 1, List.of(fixedWalk(0)), line);
    report("flat");
    parts.clear();
    for (var at : List.of(START, END)) {
      parts.put(at, walk);
      parts.put(above(at, 1), walk);
    }
    parts.put(upper, Part.earth(earth, "restore", dirt, Firmness.YIELDING));
    capture.put(upper, WALL);
    own = Set.of(upper);
    witnesses.put(upper, held("road", "road", WALL, true));
    claims = List.of(claim(upper, dirt, Formation.Holding.GIVING_BACK));
    stopped("blocks the lane", upper, "type");

    peerRoads.clear();
    peerTypes.clear();
    strips = List.of(fixedWalk(0));
    rank = 1;
    crossing("raised", 2, 0, 1, 64);
    report("road");
    parts.clear();
    for (var at : cornersAlongLine()) {
      parts.put(at, walk);
    }
    own = Set.of();
    builders.put(upper, new Builder(new Name("raised"), false));
    witnesses.put(upper, held("raised", "raised", WALL, true));
    claims = List.of();
    stopped("blocks the lane", upper, "type");

    fitted = List.of(new Name("grading"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    passes();
  }

  @Test
  void aRestorationUsesTheActualStepAndLastClearCellOfTheWinner() {
    var upper = above(MIDDLE, 5);
    crossing("avenue", 0, 1, 0, 64);
    report("avenue");
    parts.remove(MIDDLE);
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(upper, Part.earth(earth, "restore", block("dirt"), Firmness.YIELDING));
    capture.put(upper, WALL);
    own = Set.of(upper);
    witnesses.put(upper, held("road", "road", WALL, true));
    claims = List.of(claim(upper, block("dirt"), Formation.Holding.GIVING_BACK));
    passes();

    peerSteps.put(new Name("avenue"), List.of(above(MIDDLE, 1)));
    stopped("blocks the lane", upper, "type");
  }

  @Test
  void aHeldUpperPlantClearCanContinueWhileTheRoadStillReplacesItsLowerHalf() {
    report("road");
    var upper = above(MIDDLE, 1);
    var plant = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var lower = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var road = new Name("road");
    capture.put(MIDDLE, lower);
    capture.put(upper, plant);
    clears.add(new Form.Clear(new Box(upper, upper)));
    guardedClears.put(upper, plant);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(road, road, plant, AIR, plant, null, null, null, null, true));
    claims =
        List.of(
            claim(MIDDLE, lower, Formation.Holding.HELD),
            claim(upper, plant, Formation.Holding.HELD));
    passes();
    guardedClears.clear();
    passes();

    var street = new Name("street");
    crossing("street", 1, 0, 0, 64);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, road, lower, PAVING.content(), lower, null, null, null, null, false));
    claims = List.of(claim(upper, plant, Formation.Holding.HELD));
    passes();

    guardedClears.put(upper, lower);
    stopped("recorded original", upper, "line");
    guardedClears.clear();
    capture.put(upper, WALL);
    stopped("recorded original", upper, "line");
    capture.put(upper, plant);
    capture.put(MIDDLE, block("dirt"));
    stopped("recorded original", upper, "line");
    capture.put(MIDDLE, lower);
    claims = List.of(claim(upper, plant, Formation.Holding.GIVING_BACK));
    stopped("recorded original", upper, "line");
    claims = List.of(claim(upper, plant, Formation.Holding.HELD));
    parts.remove(MIDDLE);
    stopped("gap or the wrong surface", MIDDLE, "line");
  }

  @Test
  void anUnbuiltPlantClearCanLeaveTheStandingPlantForTheEarthwork() {
    report("road");
    var at = above(MIDDLE, 2);
    var below = above(at, -1);
    var soil = block("grass_block");
    var grass = block("grass");
    var prior =
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, grass, null, null, null, null, true);
    witnesses.put(at, prior);
    witnesses.put(
        below,
        new RoadMeeting.Witness(
            targetName, targetName, soil, WALL, soil, null, null, null, null, true));
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    capture.put(below, soil);
    capture.put(at, grass);
    clears.add(new Form.Clear(new Box(at, at)));
    guardedClears.put(at, grass);
    stopped("recorded original", at, "line");
    clears.clear();
    guardedClears.clear();
    passes();

    fitted = List.of();
    stopped("Fit an earthwork", at, "line");
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 2, 0));
    stopped("Fit an earthwork", at, "line");
    rows = List.of(new Formation.Row(2, 7, 64, 5, 0));
    stopped("Fit an earthwork", at, "line");
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    builders.put(below, new Builder(new Name("house"), false));
    stopped("Fit an earthwork", at, "line");
    builders.clear();

    capture.put(below, AIR);
    stopped("Fit an earthwork", at, "line");
    capture.put(below, soil);
    capture.put(at, AIR);
    stopped("blocks the lane", at, "type");
    capture.put(at, grass);
    clearHeight = 1;
    passes();
    clearHeight = 2;
    own = Set.of(at);
    stopped("Fit an earthwork", at, "line");
    own = Set.of();
    builders.put(at, new Builder(new Name("house"), false));
    stopped("Fit an earthwork", at, "line");
    builders.clear();
    claims = List.of(claim(at, grass, Formation.Holding.HELD));
    stopped("blocks the lane", at, "type");
  }

  @Test
  void onlyTheUnbuiltKeepersOwnClearCanReleaseTheStandingPlant() {
    report("road");
    fitted = List.of(new Name("grade"));
    rows = List.of(new Formation.Row(2, 7, 63, 5, 0));
    var at = above(MIDDLE, 2);
    var grass = block("grass");
    capture.put(above(at, -1), block("grass_block"));
    capture.put(at, grass);
    var other = new Name("street");
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, other, grass, AIR, grass, null, null, null, null, true));
    stopped("Fit an earthwork", at, "line");
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, AIR, null, null, null, null, true));
    stopped("Fit an earthwork", at, "line");
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, grass, WALL, grass, null, null, null, null, true));
    stopped("blocks the lane", at, "type");
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, grass, null, other, targetName, AIR, true));
    stopped("Fit an earthwork", at, "line");
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, grass, null, null, null, null, true));
    data = at;
    stopped("Fit an earthwork", at, "line");
  }

  @Test
  void aHeldPlantAboveASidewalkNeedsTheActualLowSideStepAndItsGuard() {
    width = 3;
    strips = List.of(strip("walk", 2, 1, 1), strip("lane", 0, 0));
    corners = List.of(START, above(END, 1));
    parts.clear();
    reported = new ArrayList<>();
    var walk = part(SpatialClass.EDGE, "paving", WALL);
    for (int x = 1; x <= 3; x++) {
      for (int z = 6; z <= 8; z++) {
        var at = new Position(x, x == 3 ? 65 : 64, z);
        reported.add(new RoadMeeting.Column(at, targetName));
        parts.put(at, z == 6 ? walk : PAVING);
        if (z == 6) {
          parts.put(above(at, 1), walk);
        } else if (x == 2) {
          parts.put(above(at, 1), part(SpatialClass.SURFACE, "step", block("stone_slab")));
        }
      }
    }
    var step = new Position(2, 66, 6);
    var slab = part(SpatialClass.EDGE, "step", block("stone_slab"));
    parts.put(step, slab);
    capture.put(step, block("dirt"));
    witnesses.put(step, held("road", "road", slab.content(), false));
    var clear = above(step, 1);
    var plant = block("azure_bluet");
    capture.put(clear, plant);
    clears.add(new Form.Clear(new Box(clear, clear)));
    guardedClears.put(clear, plant);
    witnesses.put(
        clear,
        new RoadMeeting.Witness(
            targetName, targetName, plant, AIR, plant, null, null, null, null, true));
    claims =
        List.of(
            claim(step, block("dirt"), Formation.Holding.HELD),
            claim(clear, plant, Formation.Holding.HELD));
    passes();

    guardedClears.put(clear, block("grass"));
    stopped("recorded original", clear, "line");
    guardedClears.put(clear, plant);
    capture.put(clear, WALL);
    stopped("recorded original", clear, "line");
    capture.put(clear, plant);
    parts.put(step, part(SpatialClass.EDGE, "paving", slab.content()));
    stopped("recorded original", clear, "line");
    parts.put(step, part(SpatialClass.SURFACE, "step", slab.content()));
    stopped("recorded original", clear, "line");
    parts.put(step, slab);
    var support = above(step, -1);
    parts.remove(support);
    stopped("recorded original", clear, "line");
    parts.put(support, walk);
    var beside = new Position(3, 65, 6);
    reported.remove(new RoadMeeting.Column(beside, targetName));
    reported.add(new RoadMeeting.Column(above(beside, -1), targetName));
    stopped("recorded original", clear, "line");
  }

  @Test
  void aRetirementCannotCoverAWinnersBaseOrItsActualStep() {
    builtStreet();
    witnesses.put(MIDDLE, held("street", "street", WALL, true));
    stopped("give back a covered cell", MIDDLE, "line");

    witnesses.clear();
    var step = above(MIDDLE, 1);
    parts.put(step, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    witnesses.put(step, held("street", "street", WALL, true));
    stopped("give back a covered cell", step, "line");
  }

  @Test
  void onlyTheKeeperCanRestoreAnExactOriginalOverItsOwnPriorClear() {
    remove = true;
    corners = List.of();
    reported = List.of();
    parts.clear();
    var road = new Name("road");
    var original = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(MIDDLE, Part.earth(earth, "restore", original, Firmness.YIELDING));
    claims = List.of(claim(MIDDLE, original, Formation.Holding.GIVING_BACK));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, road, original, AIR, original, AIR, null, null, null, true));
    passes();

    capture.put(MIDDLE, block("cave_air"));
    stopped("Cannot verify", MIDDLE, "line");
    capture.put(MIDDLE, AIR);
    builders.put(MIDDLE, new Builder(new Name("house"), false));
    stopped("built by house", MIDDLE, "line");
    builders.clear();

    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            road, new Name("street"), original, AIR, original, AIR, null, null, null, true));
    stopped("Cannot verify", MIDDLE, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, null, original, AIR, original, AIR, null, null, null, true));
    passes();
    claims = List.of();
    stopped("recorded original", MIDDLE, "line");
    claims = List.of(claim(MIDDLE, original, Formation.Holding.OWED));
    stopped("recorded original", MIDDLE, "line");
    parts.clear();
    clears.add(new Form.Clear(new Box(MIDDLE, MIDDLE)));
    passes();
  }

  @Test
  void aDepartingKeeperRestoresBothHalvesOverTheLastWritersClear() {
    remove = true;
    corners = List.of();
    reported = List.of();
    parts.clear();
    crossing("lane", 0, 1, 0, 64);
    var lane = new Name("lane");
    removedPeers.add(lane);
    var road = new Name("road");
    var upper = above(MIDDLE, 1);
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(MIDDLE, Part.earth(earth, "restore", bottom, Firmness.YIELDING));
    parts.put(upper, Part.earth(earth, "restore", top, Firmness.YIELDING));
    claims =
        List.of(
            claim(MIDDLE, bottom, Formation.Holding.GIVING_BACK),
            claim(upper, top, Formation.Holding.GIVING_BACK));
    capture.put(MIDDLE, WALL);
    builders.put(MIDDLE, new Builder(lane, false));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, lane, bottom, WALL, bottom, WALL, null, null, null, true));
    witnesses.put(
        upper, new RoadMeeting.Witness(road, lane, top, AIR, top, AIR, null, null, null, true));
    passes();

    capture.put(upper, block("cave_air"));
    stopped("Cannot verify", upper, "line");
    capture.remove(upper);
    builders.put(upper, new Builder(new Name("house"), false));
    stopped("built by house", upper, "line");
    builders.remove(upper);
    var restoration = parts.remove(MIDDLE);
    stopped("Cannot verify", upper, "line");
    parts.put(MIDDLE, restoration);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, road, bottom, WALL, bottom, WALL, null, null, null, true));
    own = Set.of(MIDDLE);
    builders.remove(MIDDLE);
    stopped("Cannot verify", upper, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, lane, bottom, WALL, bottom, WALL, null, null, null, true));
    own = Set.of();
    builders.put(MIDDLE, new Builder(lane, false));
    peerRoads.clear();
    stopped("built by lane", MIDDLE, "line");
  }

  /// A departing street left either its paving over the lower half or two clears above the lane.
  /// The lane still receives every held original, including the unchanged layer at its base.
  private Position passingPlant(Name keeper, boolean bothCleared) {
    var street = builtStreet();
    removedPeers.add(street);
    capture.put(MIDDLE, PAVING.content());
    var low = bothCleared ? above(MIDDLE, 1) : MIDDLE;
    var high = above(low, 1);
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var lowerTarget = bothCleared ? AIR : PAVING.content();
    var lowerGuard = bothCleared ? block("smooth_stone") : bottom;
    witnesses.put(
        low,
        new RoadMeeting.Witness(
            keeper, street, bottom, lowerTarget, lowerGuard, null, null, null, null, false));
    witnesses.put(
        high,
        new RoadMeeting.Witness(
            keeper, street, top, AIR, bothCleared ? AIR : top, null, null, null, null, false));
    clears.add(new Form.Clear(new Box(high, high)));
    guardedClears.put(high, AIR);
    var held = new ArrayList<Formation.Claim>();
    held.add(claim(low, bottom, Formation.Holding.HELD));
    held.add(claim(high, top, Formation.Holding.HELD));
    if (bothCleared) {
      var dirt = block("dirt");
      witnesses.put(
          MIDDLE,
          new RoadMeeting.Witness(
              keeper, targetName, dirt, PAVING.content(), dirt, null, null, null, null, false));
      held.add(claim(MIDDLE, dirt, Formation.Holding.HELD));
      clears.add(new Form.Clear(new Box(low, low)));
      guardedClears.put(low, AIR);
    }
    claims = held;
    return high;
  }

  @Test
  void theWinnerCanClearAStandingPairOnlyOverTheKeepersUnappliedPlacement() {
    var street = new Name("street");
    var high = passingPlant(street, false);
    removedPeers.clear();
    claims = List.of();
    builders.clear();
    var bottom = witnesses.get(MIDDLE).original();
    var top = witnesses.get(high).original();
    capture.put(MIDDLE, bottom);
    capture.put(high, top);
    guardedClears.put(high, top);
    passes();

    for (var at : List.of(MIDDLE, high)) {
      builders.put(at, new Builder(street, false));
      stopped("ground record belongs to street", high, "line");
      builders.clear();
      own = Set.of(at);
      stopped("ground record belongs to street", high, "line");
      own = Set.of();
    }
    guardedClears.put(high, AIR);
    stopped("ground record belongs to street", high, "line");
    guardedClears.put(high, top);
    capture.put(MIDDLE, PAVING.content());
    stopped("ground record belongs to street", high, "line");
    capture.put(MIDDLE, bottom);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, street, bottom, PAVING.content(), WALL, null, null, null, null, false));
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void theWinnerCanReceiveTheUpperClearBeforeTheKeeperDeparts() {
    var high = passingPlant(new Name("street"), false);
    passes();
    builders.clear();
    stopped("ground record belongs to street", high, "line");
    builders.put(MIDDLE, new Builder(new Name("house"), false));
    stopped("ground record belongs to street", high, "line");
    builders.put(MIDDLE, new Builder(new Name("street"), false));
    capture.put(MIDDLE, block("oak_planks"));
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void aWinnerThatRepaintedTheLowerHalfCanReceiveTheFirstKeepersClear() {
    var street = new Name("street");
    var high = passingPlant(street, false);
    var bottom = witnesses.get(MIDDLE).original();
    var prior = block("light_gray_concrete");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, targetName, bottom, PAVING.content(), prior, null, null, null, null, false));
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();

    var other = new Name("other");
    peer("other", 0, 0, 0, List.of(new Position(7, 64, 7), new Position(8, 64, 7)));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, other, bottom, PAVING.content(), prior, null, null, null, null, false));
    builders.put(MIDDLE, new Builder(other, false));
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void aSurvivingWriterCanTakeBothOriginalsOnlyWithItsIndexedPlacement() {
    var street = new Name("street");
    var high = passingPlant(street, false);
    var bottom = witnesses.get(MIDDLE).original();
    var top = witnesses.get(high).original();
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            street, targetName, bottom, PAVING.content(), bottom, null, null, null, null, false));
    witnesses.put(
        high,
        new RoadMeeting.Witness(street, targetName, top, AIR, top, null, null, null, null, false));
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();

    builders.clear();
    stopped("ground record belongs to street", high, "line");
    builders.put(MIDDLE, new Builder(targetName, false));
    guardedClears.put(high, top);
    stopped("ground record belongs to street", high, "line");
    guardedClears.put(high, AIR);
    removedPeers.clear();
    stopped("ground record belongs to street", MIDDLE, "line");
  }

  @Test
  void anAlreadyTransferredUpperClearStillNeedsItsLiveLowerPlacement() {
    var high = passingPlant(targetName, false);
    passes();
    builders.clear();
    stopped("indexed deck", high, "line");
    builders.put(MIDDLE, new Builder(new Name("street"), false));
    guardedClears.clear();
    stopped("indexed deck", high, "line");
    guardedClears.put(high, AIR);
    own = Set.of(high);
    stopped("indexed deck", high, "line");
    own = Set.of();
    capture.put(high, block("cave_air"));
    stopped("indexed deck", high, "line");
  }

  @Test
  void aDepartingClearRequiresAnExactDryPairAndTheSameWriter() {
    var street = new Name("street");
    var high = passingPlant(street, false);
    var top = witnesses.get(high).original();
    var different = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    var wet =
        new BlockState("minecraft:tall_grass", Map.of("half", "upper", "waterlogged", "true"));
    for (var original : List.of(different, wet)) {
      witnesses.put(
          high,
          new RoadMeeting.Witness(
              street, street, original, AIR, original, null, null, null, null, false));
      claims =
          List.of(
              claim(MIDDLE, witnesses.get(MIDDLE).original(), Formation.Holding.HELD),
              claim(high, original, Formation.Holding.HELD));
      stopped("ground record belongs to street", high, "line");
    }
    claims =
        List.of(
            claim(MIDDLE, witnesses.get(MIDDLE).original(), Formation.Holding.HELD),
            claim(high, top, Formation.Holding.HELD));
    witnesses.put(
        high,
        new RoadMeeting.Witness(street, targetName, top, AIR, top, null, null, null, null, false));
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void theWinnerCannotTakeJustOneHalfOrLeaveAnUnclaimedClear() {
    var high = passingPlant(new Name("street"), false);
    var both = claims;
    claims = List.of(both.getLast());
    stopped("ground record belongs to street", high, "line");
    claims = List.of(both.getFirst());
    stopped("ground record belongs to street", high, "line");
    claims = both;
    witnesses.remove(MIDDLE);
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void theWinnerCanReceiveBothAirClearsAboveTheIndexedDeck() {
    var high = passingPlant(new Name("street"), true);
    var low = above(MIDDLE, 1);
    passes();
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();
    builders.put(high, new Builder(new Name("street"), false));
    stopped("ground record belongs to street", low, "line");
    builders.remove(high);
    guardedClears.put(low, block("smooth_stone"));
    stopped("ground record belongs to street", low, "line");
    guardedClears.put(low, AIR);
    capture.put(low, block("smooth_stone"));
    stopped("ground record belongs to street", low, "line");
    capture.remove(low);
    clears.removeFirst();
    stopped("ground record belongs to street", low, "line");
  }

  @Test
  void twoTransferredClearsNeedTheCurrentWinnersSolidBaseAndBothGuards() {
    var high = passingPlant(targetName, true);
    var low = above(MIDDLE, 1);
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();
    guardedClears.remove(high);
    stopped("indexed deck", low, "line");
    guardedClears.put(high, AIR);
    builders.clear();
    stopped("indexed deck", low, "line");
    own = Set.of(MIDDLE);
    passes();
    witnesses.remove(MIDDLE);
    stopped("indexed deck", low, "line");
  }

  /// The lower paint is unchanged. Its builder must still be checked, although the upper layer is
  /// the only changed cell in this column.
  private Position raisedOverPlant() {
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    var base = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    return raisedOverClear(top, base);
  }

  private Position raisedOverClear(BlockState top, BlockState base) {
    report("road");
    strips = List.of(strip("lane", 0, 0, 1));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
    }
    var upper = above(MIDDLE, 1);
    var road = new Name("road");
    capture.put(MIDDLE, PAVING.content());
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            road, road, base, PAVING.content(), base, null, null, null, null, false));
    witnesses.put(
        upper, new RoadMeeting.Witness(road, road, top, AIR, top, null, null, null, null, false));
    claims =
        List.of(
            claim(MIDDLE, base, Formation.Holding.HELD), claim(upper, top, Formation.Holding.HELD));
    return upper;
  }

  @Test
  void aReopenedMouthNeedsBothVacantHalvesAndTheExactIndexedDeck() {
    var street = builtStreet();
    var lower = above(MIDDLE, 1);
    var upper = above(MIDDLE, 2);
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(MIDDLE, PAVING.content());
    builders.put(MIDDLE, new Builder(targetName, false));
    witnesses.put(MIDDLE, held("road", "road", PAVING.content(), false));
    witnesses.put(
        lower,
        new RoadMeeting.Witness(
            targetName, targetName, bottom, AIR, WALL, null, null, null, null, true, street));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, top, AIR, AIR, null, null, null, null, true));
    claims =
        List.of(
            claim(MIDDLE, block("dirt"), Formation.Holding.HELD),
            claim(lower, bottom, Formation.Holding.HELD),
            claim(upper, top, Formation.Holding.HELD));
    for (var at : List.of(lower, upper)) {
      clears.add(new Form.Clear(new Box(at, at)));
      guardedClears.put(at, AIR);
    }
    passes();

    builders.clear();
    stopped("recorded original", lower, "line");
    builders.put(MIDDLE, new Builder(targetName, false));
    builders.put(upper, new Builder(street, false));
    stopped("recorded original", lower, "line");
    builders.remove(upper);
    capture.put(upper, block("cave_air"));
    stopped("recorded original", lower, "line");
    capture.remove(upper);
    capture.put(lower, WALL);
    guardedClears.put(lower, WALL);
    stopped("recorded original", lower, "line");
    builders.put(lower, new Builder(street, false));
    passes();
    capture.remove(lower);
    guardedClears.put(lower, AIR);
    stopped("recorded original", lower, "line");
    builders.remove(lower);
    guardedClears.remove(upper);
    stopped("recorded original", lower, "line");
  }

  @Test
  void aReturningWalkCanWriteTheClearWhileTheLaneKeepsBothOriginals() {
    var lane = new Name("street");
    var high = passingPlant(lane, true);
    var low = above(MIDDLE, 1);
    removedPeers.clear();
    claims = List.of();
    strips = List.of(strip("lane", 0, 0, 1));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
    }
    clears.removeLast();
    guardedClears.remove(low);
    passes();

    builders.clear();
    stopped("ground record belongs to street", high, "line");
    builders.put(MIDDLE, new Builder(lane, false));
    own = Set.of(low);
    stopped("ground record belongs to street", high, "line");
    own = Set.of();
    guardedClears.put(high, WALL);
    stopped("ground record belongs to street", high, "line");
    guardedClears.put(high, AIR);
    var top = witnesses.get(high).original();
    witnesses.put(
        high,
        new RoadMeeting.Witness(lane, targetName, top, AIR, AIR, null, null, null, null, false));
    stopped("ground record belongs to street", high, "line");

    var bottom = witnesses.get(low).original();
    witnesses.put(
        low,
        new RoadMeeting.Witness(
            lane, targetName, bottom, PAVING.content(), AIR, null, null, null, null, false));
    capture.put(low, PAVING.content());
    own = Set.of(low);
    passes();
    own = Set.of();
    stopped("ground record belongs to street", high, "line");
    own = Set.of(low);
    capture.put(high, block("oak_planks"));
    stopped("ground record belongs to street", high, "line");
  }

  @Test
  void aRaisedWalkInheritsTheDepartingLanesPairOnlyWithTheIndexedBase() {
    report("road");
    var lane = new Name("lane");
    crossing("lane", 0, 0, 0, 64);
    removedPeers.add(lane);
    peerDecks.remove(lane);
    strips = List.of(strip("lane", 0, 0, 1));
    for (var at : cornersAlongLine()) {
      parts.put(above(at, 1), PAVING);
    }
    var lower = above(MIDDLE, 1);
    var upper = above(MIDDLE, 2);
    var bottom = new BlockState("minecraft:tall_grass", Map.of("half", "lower"));
    var top = new BlockState("minecraft:tall_grass", Map.of("half", "upper"));
    capture.put(MIDDLE, PAVING.content());
    builders.put(MIDDLE, new Builder(lane, false));
    witnesses.put(MIDDLE, held("lane", "lane", PAVING.content(), false));
    witnesses.put(
        lower,
        new RoadMeeting.Witness(
            lane, lane, bottom, AIR, WALL, null, null, null, null, false, targetName));
    witnesses.put(
        upper, new RoadMeeting.Witness(lane, lane, top, AIR, AIR, null, null, null, null, false));
    claims =
        List.of(
            claim(MIDDLE, block("dirt"), Formation.Holding.HELD),
            claim(lower, bottom, Formation.Holding.HELD),
            claim(upper, top, Formation.Holding.HELD));
    clears.add(new Form.Clear(new Box(upper, upper)));
    guardedClears.put(upper, AIR);
    passes();

    builders.clear();
    stopped("ground record belongs to lane", upper, "line");
    builders.put(MIDDLE, new Builder(lane, false));
    builders.put(lower, new Builder(lane, false));
    stopped("ground record belongs to lane", upper, "line");
    builders.remove(lower);
    capture.put(upper, block("cave_air"));
    stopped("ground record belongs to lane", upper, "line");
    capture.remove(upper);
    guardedClears.clear();
    stopped("ground record belongs to lane", upper, "line");
    guardedClears.put(upper, AIR);
    var other = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    witnesses.put(
        upper, new RoadMeeting.Witness(lane, lane, other, AIR, AIR, null, null, null, null, false));
    claims =
        List.of(
            claim(MIDDLE, block("dirt"), Formation.Holding.HELD),
            claim(lower, bottom, Formation.Holding.HELD),
            claim(upper, other, Formation.Holding.HELD));
    stopped("ground record belongs to lane", upper, "line");
  }

  @Test
  void aPeerRaiseNeedsBothCurrentSurfacesAndTheCorrectLiveOwners() {
    report("road");
    var west = new Name("west");
    var below = new Position(5, 64, 7);
    var upper = above(below, 1);
    peer("west", 2, 0, 1, List.of(new Position(5, 64, 6), below, new Position(5, 64, 8)));
    var plant = block("short_grass");
    var soil = block("grass_block");
    var paint = PAVING.content();
    claims =
        List.of(
            claim(upper, plant, Formation.Holding.HELD),
            claim(below, soil, Formation.Holding.HELD));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, west, plant, paint, AIR, null, null, null, null, false));
    witnesses.put(
        below,
        new RoadMeeting.Witness(
            targetName, west, soil, paint, WALL, null, null, null, null, false));
    capture.put(below, WALL);
    own = Set.of(below);
    stopped("Cannot verify", upper, "line");
    peerSurfaces.put(west, Map.of(upper, paint, below, paint));
    passes();
    own = Set.of();
    stopped("Cannot verify", upper, "line");
    own = Set.of(below);
    capture.put(upper, plant);
    stopped("Cannot verify", upper, "line");
    capture.put(upper, paint);
    capture.put(below, paint);
    own = Set.of();
    builders.put(below, new Builder(west, false));
    stopped("Cannot verify", upper, "line");
    builders.put(upper, new Builder(west, false));
    passes();
    builders.remove(below);
    own = Set.of(below);
    stopped("Cannot verify", upper, "line");
    own = Set.of();
    builders.put(below, new Builder(new Name("other"), false));
    stopped("Cannot verify", upper, "line");
    builders.put(below, new Builder(west, false));
    peerSurfaces.put(west, Map.of(upper, paint, below, WALL));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aFormerLowerBuilderCanOnlyDescribeThePredecessorOfAnInstalledRaise() {
    var upper = pendingRaise();
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            targetName,
            block("grass_block"),
            PAVING.content(),
            WALL,
            null,
            null,
            null,
            null,
            false,
            new Name("lane")));
    stopped("Cannot verify", upper, "line");
    capture.put(upper, PAVING.content());
    capture.put(MIDDLE, PAVING.content());
    own = Set.of(upper, MIDDLE);
    passes();
    own = Set.of(upper);
    builders.put(MIDDLE, new Builder(new Name("lane"), false));
    stopped("Cannot verify", upper, "line");
    builders.clear();
    own = Set.of(upper, MIDDLE);
    plants = new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), Map.of(upper, AIR));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void matchingPaintNeedsBothIndexedPlacementsAfterARaise() {
    var upper = pendingRaise();
    capture.put(upper, PAVING.content());
    capture.put(MIDDLE, PAVING.content());
    stopped("Cannot verify", upper, "line");
    own = Set.of(upper);
    stopped("Cannot verify", upper, "line");
    own = Set.of(MIDDLE, upper);
    passes();
    builders.put(upper, new Builder(new Name("other"), false));
    stopped("Cannot verify", upper, "line");
    builders.clear();
    capture.put(upper, block("short_grass"));
    own = Set.of(MIDDLE);
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void cancelingARaiseNeedsTheVacantClearAndTheExactIndexedBase() {
    var upper = pendingRaise();
    strips = List.of(strip("lane", 0, 0, 0));
    for (var at : cornersAlongLine()) {
      parts.remove(above(at, 1));
    }
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", WALL));
    clears.add(new Form.Clear(new Box(upper, upper)));
    guardedClears.put(upper, AIR);
    passes();
    own = Set.of();
    stopped("Cannot verify", upper, "line");
    own = Set.of(MIDDLE, upper);
    stopped("Cannot verify", upper, "line");
    own = Set.of(MIDDLE);
    guardedClears.clear();
    stopped("Cannot verify", upper, "line");
    guardedClears.put(upper, AIR);
    plants = new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), Map.of(upper, AIR));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aPendingRaiseNeedsBothAcceptedGuardsAndTheExactLowerPaving() {
    var upper = pendingRaise();
    passes();
    for (var partial :
        List.of(Map.of(upper, AIR), Map.of(MIDDLE, WALL), Map.of(upper, AIR, MIDDLE, AIR))) {
      plants = new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), partial);
      stopped("Cannot verify", upper, "line");
    }
    plants =
        new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), Map.of(upper, AIR, MIDDLE, WALL));
    capture.put(MIDDLE, PAVING.content());
    stopped("Cannot verify", upper, "line");
    capture.put(MIDDLE, WALL);
    parts.put(upper, part(SpatialClass.SURFACE, "paving", WALL));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aPendingRaiseNeedsItsOwnLiveBaseAndAnUnclaimedUpperCell() {
    var upper = pendingRaise();
    var base = PAVING.content();
    capture.put(MIDDLE, base);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            targetName,
            block("grass_block"),
            base,
            base,
            null,
            null,
            null,
            null,
            false));
    plants =
        new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), Map.of(upper, AIR, MIDDLE, base));
    own = Set.of();
    stopped("Cannot verify", upper, "line");
    builders.put(MIDDLE, new Builder(new Name("other"), false));
    stopped("Cannot verify", upper, "line");
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();
    builders.put(upper, new Builder(targetName, false));
    stopped("built by road", upper, "line");
    builders.clear();
    own = Set.of(MIDDLE, upper);
    stopped("Cannot verify", upper, "line");
    own = Set.of(MIDDLE);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            new Name("other"),
            block("grass_block"),
            base,
            base,
            null,
            null,
            null,
            null,
            false));
    stopped("Cannot verify", upper, "line");
  }

  /// The pending sidewalk repaints the indexed base and covers a vacant clear in the same edit.
  private Position pendingRaise() {
    var plant = block("short_grass");
    var soil = block("grass_block");
    var upper = raisedOverClear(plant, soil);
    capture.put(MIDDLE, WALL);
    own = Set.of(MIDDLE);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, plant, PAVING.content(), AIR, null, null, null, null, false));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, PAVING.content(), WALL, null, null, null, null, false));
    plants =
        new RoadEvidence.PlantHistory(false, Map.of(), Map.of(), Map.of(upper, AIR, MIDDLE, WALL));
    return upper;
  }

  @Test
  void aRaisedWalkNeedsTheExactPetalClearAndItsIndexedPaving() {
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "3"));
    var upper = raisedOverClear(petals, block("grass_block"));
    own = Set.of(MIDDLE);
    stopped("Cannot verify", upper, "line");
    for (var edited :
        List.of(
            new BlockState("minecraft:pink_petals", Map.of("facing", "east", "flower_amount", "3")),
            new BlockState(
                "minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "2")))) {
      acceptedClears.put(upper, edited);
      stopped("Cannot verify", upper, "line");
    }
    acceptedClears.put(upper, petals);
    passes();

    own = Set.of();
    stopped("Cannot verify", upper, "line");
    builders.put(MIDDLE, new Builder(new Name("house"), false));
    stopped("Cannot verify", upper, "line");
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();
    builders.put(upper, new Builder(targetName, false));
    stopped("built by road", upper, "line");
    builders.clear();
    own = Set.of(MIDDLE);
    capture.put(MIDDLE, WALL);
    stopped("Cannot verify", MIDDLE, "line");
  }

  @Test
  void aPetalClearCannotRelyOnIncompletePropertiesOrAChangedWriter() {
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "3"));
    var soil = block("grass_block");
    var upper = raisedOverClear(petals, soil);
    own = Set.of(MIDDLE);
    acceptedClears.put(upper, AIR);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, petals, AIR, AIR, null, null, null, null, false));
    passes();

    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            new Name("street"),
            soil,
            PAVING.content(),
            soil,
            null,
            null,
            null,
            null,
            false));
    stopped("Cannot verify", upper, "line");
    witnesses.put(MIDDLE, held("road", "road", PAVING.content(), false));
    var incomplete = new BlockState("minecraft:pink_petals", Map.of("facing", "west"));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, incomplete, AIR, AIR, null, null, null, null, false));
    claims =
        List.of(
            claim(MIDDLE, block("dirt"), Formation.Holding.HELD),
            claim(upper, incomplete, Formation.Holding.HELD));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aRaisedDeckCanCoverItsPairedClearWithAnIndexedBase() {
    var upper = raisedOverPlant();
    own = Set.of(MIDDLE);
    passes();
    own = Set.of();
    builders.put(MIDDLE, new Builder(targetName, false));
    passes();
    capture.put(upper, block("cave_air"));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aPairedClearNeedsAnExactLiveBaseEvenIfTheLowerPaintIsUnchanged() {
    var upper = raisedOverPlant();
    stopped("Cannot verify", upper, "line");
    var previous = witnesses.get(MIDDLE);
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName,
            targetName,
            previous.original(),
            PAVING.content(),
            previous.original(),
            null,
            new Name("street"),
            targetName,
            PAVING.content(),
            false));
    stopped("Cannot verify", upper, "line");
    builders.put(MIDDLE, new Builder(new Name("house"), false));
    stopped("Cannot verify", upper, "line");
    builders.clear();
    own = Set.of(MIDDLE);
    capture.put(MIDDLE, previous.original());
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void anUpperClearCannotBeReplacedOverCompetingOwnershipOrDebt() {
    var upper = raisedOverPlant();
    own = Set.of(MIDDLE, upper);
    stopped("Cannot verify", upper, "line");
    own = Set.of(MIDDLE);
    builders.put(upper, new Builder(targetName, false));
    stopped("built by road", upper, "line");
    builders.clear();
    var previous = witnesses.get(upper);
    claims =
        List.of(
            claim(MIDDLE, witnesses.get(MIDDLE).original(), Formation.Holding.HELD),
            claim(upper, previous.original(), Formation.Holding.OWED));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void aPairedClearNeedsTheSameWriterAndMatchingDryPlant() {
    var upper = raisedOverPlant();
    own = Set.of(MIDDLE);
    var previous = witnesses.get(upper);
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName,
            new Name("street"),
            previous.original(),
            AIR,
            previous.original(),
            null,
            null,
            null,
            null,
            false));
    stopped("Cannot verify", upper, "line");
    var other = new BlockState("minecraft:tall_grass", Map.of("half", "upper", "age", "1"));
    claims =
        List.of(
            claim(MIDDLE, witnesses.get(MIDDLE).original(), Formation.Holding.HELD),
            claim(upper, other, Formation.Holding.HELD));
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, other, AIR, other, null, null, null, null, false));
    stopped("Cannot verify", upper, "line");
  }

  @Test
  void raisingIntoAClearNeedsTheExactRestorationAndItsIndexedPredecessor() {
    report("road");
    var below = above(MIDDLE, -1);
    var soil = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var grass = block("grass");
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(below, Part.earth(earth, "restore", soil, Firmness.YIELDING));
    capture.put(below, PAVING.content());
    witnesses.put(
        below,
        new RoadMeeting.Witness(
            targetName, targetName, soil, PAVING.content(), soil, null, null, null, null, true));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, grass, null, null, null, null, false));
    claims =
        List.of(
            claim(MIDDLE, grass, Formation.Holding.HELD),
            claim(below, soil, Formation.Holding.GIVING_BACK));
    own = Set.of(below);
    stopped("Cannot verify", MIDDLE, "line");
    acceptedClears.put(MIDDLE, WALL);
    stopped("Cannot verify", MIDDLE, "line");
    acceptedClears.put(MIDDLE, grass);
    passes();

    own = Set.of();
    stopped("Cannot verify", below, "line");
    own = Set.of(below);
    builders.put(below, new Builder(new Name("house"), false));
    stopped("built by house", below, "line");
    builders.clear();
    capture.put(below, WALL);
    stopped("Cannot verify", below, "line");
    capture.put(below, PAVING.content());
    parts.remove(below);
    stopped("Cannot verify", MIDDLE, "line");
    clears.add(new Form.Clear(new Box(below, below)));
    claims =
        List.of(
            claim(MIDDLE, grass, Formation.Holding.HELD),
            claim(below, soil, Formation.Holding.OWED));
    stopped("Cannot verify", MIDDLE, "line");
    clears.clear();
    claims =
        List.of(
            claim(MIDDLE, grass, Formation.Holding.HELD),
            claim(below, soil, Formation.Holding.GIVING_BACK));
    parts.put(below, Part.earth(earth, "restore", soil, Firmness.YIELDING));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, AIR, null, null, null, null, false));
    acceptedClears.clear();
    stopped("Cannot verify", MIDDLE, "line");
    acceptedClears.put(MIDDLE, WALL);
    stopped("Cannot verify", MIDDLE, "line");
    acceptedClears.put(MIDDLE, AIR);
    passes();
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, WALL, null, null, null, null, false));
    stopped("Cannot verify", MIDDLE, "line");
    acceptedClears.put(MIDDLE, PAVING.content());
    stopped("Cannot verify", MIDDLE, "line");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, grass, AIR, PAVING.content(), null, null, null, null, false));
    passes();
    acceptedClears.clear();
    stopped("Cannot verify", MIDDLE, "line");
  }

  @Test
  void loweringAPetalWalkRequiresBothLiveLayersAndTheExactClearGuard() {
    report("road");
    var upper = above(MIDDLE, 1);
    var petals =
        new BlockState("minecraft:pink_petals", Map.of("facing", "west", "flower_amount", "3"));
    var soil = block("grass_block");
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, petals, WALL, AIR, null, null, null, null, true));
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(
            targetName, targetName, soil, PAVING.content(), soil, null, null, null, null, false));
    capture.put(upper, WALL);
    capture.put(MIDDLE, PAVING.content());
    clears.add(new Form.Clear(new Box(upper, upper)));
    claims =
        List.of(
            claim(upper, petals, Formation.Holding.HELD),
            claim(MIDDLE, soil, Formation.Holding.HELD));
    own = Set.of(upper, MIDDLE);
    stopped("recorded original", upper, "line");
    guardedClears.put(upper, PAVING.content());
    stopped("recorded original", upper, "line");
    guardedClears.put(upper, WALL);
    passes();

    own = Set.of(upper);
    stopped("recorded original", upper, "line");
    own = Set.of(MIDDLE);
    stopped("recorded original", upper, "line");
    own = Set.of(upper, MIDDLE);
    claims =
        List.of(
            claim(upper, petals, Formation.Holding.HELD),
            claim(MIDDLE, soil, Formation.Holding.OWED));
    stopped("recorded original", upper, "line");
  }

  @Test
  void descendingOverReturnedSoilNeedsTheExactSavedColumn() {
    report("road");
    var upper = above(MIDDLE, 1);
    var soil = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var grass = block("grass");
    witnesses.put(
        upper,
        new RoadMeeting.Witness(
            targetName, targetName, grass, PAVING.content(), grass, null, null, null, null, true));
    own = Set.of(upper);
    capture.put(upper, PAVING.content());
    guardedClears.put(upper, PAVING.content());
    clears.add(new Form.Clear(new Box(upper, upper)));
    capture.put(MIDDLE, soil);
    claims =
        List.of(
            claim(upper, grass, Formation.Holding.HELD),
            claim(MIDDLE, soil, Formation.Holding.HELD));
    stopped("recorded original", upper, "line");
    savedSoils.put(MIDDLE, soil);
    passes();

    var dirt = block("dirt");
    capture.put(MIDDLE, dirt);
    claims =
        List.of(
            claim(upper, grass, Formation.Holding.HELD),
            claim(MIDDLE, dirt, Formation.Holding.HELD));
    stopped("recorded original", upper, "line");
  }

  @Test
  void aPriorClearIsNotPermissionToPaveOverTheVacantCell() {
    report("road");
    var road = new Name("road");
    var original = block("dirt");
    witnesses.put(
        MIDDLE,
        new RoadMeeting.Witness(road, road, original, AIR, original, AIR, null, null, null, false));
    claims = List.of(claim(MIDDLE, original, Formation.Holding.HELD));
    stopped("Cannot verify", MIDDLE, "line");
  }

  @Test
  void aRemovedKeeperReturnsTheExactOriginalAsYieldingEarth() {
    remove = true;
    corners = List.of();
    reported = List.of();
    parts.clear();
    capture.put(MIDDLE, WALL);
    own = Set.of(MIDDLE);
    witnesses.put(MIDDLE, held("road", "road", WALL, true));
    var dirt = block("dirt");
    claims = List.of(claim(MIDDLE, dirt, Formation.Holding.GIVING_BACK));
    var earth = new Role(new RoleName("roadways:earth"), SpatialClass.EARTH, Scope.UNSCOPED);
    parts.put(MIDDLE, Part.earth(earth, "restore", dirt, Firmness.YIELDING));
    passes();

    parts.put(MIDDLE, Part.earth(earth, "restore", dirt, Firmness.FIRM));
    stopped("recorded original", MIDDLE, "line");

    parts.put(MIDDLE, Part.earth(earth, "restore", block("stone"), Firmness.YIELDING));
    stopped("recorded original", MIDDLE, "line");
  }

  private Name builtStreet() {
    crossing("street", 1, 0, 0, 64);
    report("road");
    var name = new Name("street");
    capture.put(MIDDLE, WALL);
    builders.put(MIDDLE, new Builder(name, false));
    witnesses.put(MIDDLE, held("street", "street", WALL, false));
    return name;
  }

  private static RoadMeeting.Witness held(
      String keeper, String writer, BlockState target, boolean retired) {
    var original = block("dirt");
    return new RoadMeeting.Witness(
        new Name(keeper),
        new Name(writer),
        original,
        target,
        original,
        null,
        null,
        null,
        null,
        retired);
  }

  private static Formation.Claim claim(
      Position at, BlockState original, Formation.Holding holding) {
    return new Formation.Claim(
        (int) at.x(), (int) at.z(), (int) at.y(), (int) at.y(), original, holding);
  }

  private void report(String owner) {
    var target = new Name("road");
    reported =
        List.of(
            new RoadMeeting.Column(START, target),
            new RoadMeeting.Column(MIDDLE, new Name(owner)),
            new RoadMeeting.Column(END, target));
  }

  private static List<Position> across(int y) {
    return List.of(new Position(2, y, 6), new Position(2, y, 7), new Position(2, y, 8));
  }

  /// The peer publishes only its line and type. The fixture supplies the bare deck separately.
  private void crossing(String name, int use, long rank, long raise, int y) {
    peer(name, use, rank, raise, across(y));
  }

  @Test
  void aClearBesideTheSubjectIncludesItsWalkInTheStepElection() {
    strips = List.of(fixedWalk(0));
    report("road");
    parts.replaceAll((_, _) -> part(SpatialClass.EDGE, "paving", WALL));
    peerTypes.add(type());
    var low = new Position(4, 63, 7);
    peer("low", 2, 0, 0, List.of(low, new Position(5, 63, 7)));
    var crown = above(low, 5);
    capture.put(crown, block("oak_leaves"));
    guardedClears.put(crown, block("oak_leaves"));
    clears.add(new Form.Clear(new Box(crown, crown)));
    stopped("writes a column owned by low", crown, "line");
  }

  @Test
  void aDisjointClearFindsBothContendersBeyondTheInitialBand() {
    report("road");
    peerTypes.add(type());
    var line = List.of(new Position(1, 64, 10), new Position(2, 64, 10), new Position(3, 64, 10));
    peer("lower", 0, 0, 0, line);
    peer("higher", 0, 1, 0, line.stream().map(at -> above(at, 1)).toList());
    var crown = new Position(2, 69, 10);
    capture.put(crown, block("oak_leaves"));
    guardedClears.put(crown, block("oak_leaves"));
    clears.add(new Form.Clear(new Box(crown, crown)));

    var initial = RoadPeers.nearby(problem(List.of()), false);
    assertTrue(initial.roads().isEmpty());
    stopped("writes a column owned by higher", crown, "line");
    Collections.reverse(peerRoads);
    stopped("writes a column owned by higher", crown, "line");
    peerDecks.remove(new Name("higher"));
    stopped("omits the deck of higher", above(line.getFirst(), 1), "line");
  }

  private void peer(String name, int use, long rank, long raise, List<Position> positions) {
    peer(
        name,
        rank,
        List.of(positions.getFirst(), positions.getLast()),
        1,
        List.of(strip("strip", use, 0, raise)),
        positions);
  }

  private void peer(
      String name,
      int width,
      List<Position> corners,
      List<RecordValue> strips,
      List<Position> positions) {
    peer(name, 0, corners, width, strips, positions);
  }

  private void peer(
      String name,
      long rank,
      List<Position> line,
      long width,
      List<RecordValue> strips,
      List<Position> positions) {
    var id = new Name(name);
    var type = new Name(name + "_type");
    peerDecks.put(id, positions);
    peerRoads.add(
        view(
            Element.class,
            (_, method, args) ->
                switch (method.getName()) {
                  case "name" -> id;
                  case "element" -> type;
                  case "positions" -> line;
                  case "integer" -> args[0].equals(new Name("min_radius")) ? peerMinRadius : width;
                  case "number" -> new Rational(1, 6);
                  case "has" ->
                      args[0].equals(new Name("min_radius")) && (peerMinRadius > 0 || peerOverrides)
                          || args[0].equals(new Name("max_grade")) && peerOverrides
                          || args[0].equals(new Name("remove")) && removedPeers.contains(id)
                          || args[0].equals(peerPlans.get(id));
                  case "choice" -> removedPeers.contains(id) ? 1 : 0;
                  default -> throw new AssertionError(method);
                }));
    peerTypes.add(
        view(
            Element.class,
            (_, method, args) ->
                switch (method.getName()) {
                  case "name" -> type;
                  case "has" ->
                      args[0].equals(new Name("rank"))
                          || args[0].equals(new Name("lines")) && !peerMarks.isEmpty()
                          || args[0].equals(new Name("taper")) && peerTapers.containsKey(id)
                          || args[0].equals(new Name("min_radius")) && typeRadius != null
                          || args[0].equals(new Name("max_grade")) && typeGrade != null;
                  case "integer" -> {
                    if (args[0].equals(new Name("min_radius"))) {
                      yield typeRadius;
                    }
                    yield args[0].equals(new Name("taper")) ? peerTapers.get(id) : rank;
                  }
                  case "number" -> typeGrade;
                  case "count" ->
                      args[0].equals(new Name("lines")) ? peerMarks.size() : strips.size();
                  case "record" ->
                      args[0].equals(new Name("lines"))
                          ? peerMarks.get((int) args[1])
                          : strips.get((int) args[1]);
                  default -> throw new AssertionError(method);
                }));
  }

  private static RecordValue peerMark(String strip, Rational at, long on, long off) {
    return view(
        RecordValue.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "name" -> new Name(args[0].equals(new Name("on_strip")) ? strip : "line");
              case "number" -> at;
              case "has" -> true;
              case "integer" -> args[0].equals(new Name("on")) ? on : off;
              default -> throw new AssertionError(method);
            });
  }

  private RecordValue marking() {
    return view(
        RecordValue.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "name" -> new Name(args[0].equals(new Name("on_strip")) ? "lane" : "stripe");
              case "number" -> new Rational(1, 2);
              case "has" -> dashed;
              case "integer" -> 3L;
              default -> throw new AssertionError(method);
            });
  }

  @Test
  void removalNeedsNoLaneButStillChecksTheRestoration() {
    remove = true;
    corners = List.of();
    parts.clear();
    capture.put(MIDDLE, WALL);
    clears.add(new Form.Clear(new Box(MIDDLE, MIDDLE)));
    own = Set.of(MIDDLE);

    passes();

    own = Set.of();
    stopped("outside its own work", MIDDLE, "line");
  }

  @Test
  void wallsFencesAndGatesStandOneAndAHalfBlocksHigh() {
    for (var id : List.of("stone_brick_wall", "oak_fence", "oak_fence_gate")) {
      var barrier = part(SpatialClass.SURFACE, "step", block(id));
      parts.put(MIDDLE, barrier);
      passes();

      parts.remove(MIDDLE);
      parts.put(above(MIDDLE, 1), barrier);
      stopped("step by more than one", above(MIDDLE, 1), "line");
      parts.remove(above(MIDDLE, 1));
    }
  }

  @Test
  void aWallWithoutAPostOrArmsHasNoSurface() {
    var empty = new BlockState("minecraft:stone_brick_wall", Map.of("up", "false"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", empty));
    stopped("lane surface breaks", MIDDLE, "type");

    var arm = new BlockState("minecraft:stone_brick_wall", Map.of("up", "false", "east", "low"));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", arm));
    passes();
  }

  @Test
  void upperAndLowerShapesHaveDifferentWalkingHeights() {
    assertEquals(24, RoadMaterials.walkingHeight(block("oak_fence")));
    assertEquals(24, RoadMaterials.walkingHeight(block("stone_brick_wall")));
    assertEquals(24, RoadMaterials.walkingHeight(block("oak_fence_gate")));
    assertEquals(13, RoadMaterials.walkingHeight(block("end_portal_frame")));
    assertEquals(
        16,
        RoadMaterials.walkingHeight(
            new BlockState("minecraft:end_portal_frame", Map.of("eye", "true"))));
    assertEquals(15, RoadMaterials.walkingHeight(block("honey_block")));
    assertEquals(9, RoadMaterials.walkingHeight(block("stonecutter")));
    assertEquals(1, RoadMaterials.walkingHeight(block("white_carpet")));
    assertEquals(
        14, RoadMaterials.walkingHeight(new BlockState("minecraft:snow", Map.of("layers", "8"))));
    assertEquals(16, RoadMaterials.walkingHeight(new BlockState("other:wall", Map.of())));
  }

  @Test
  void aWallAndACarpetAtTheSameYStillHaveDifferentWalkingHeights() {
    parts.put(START, part(SpatialClass.SURFACE, "paving", block("stone_brick_wall")));
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "paving", block("white_carpet")));
    stopped("step by more than one", START, "line");
  }

  @Test
  void aCarpetStepCannotHideTheWallBelowIt() {
    width = 3;
    strips = List.of(strip("first", 0, 1), strip("second", 0, 1), strip("third", 0, 0));
    var carpet = part(SpatialClass.SURFACE, "step", block("white_carpet"));
    for (var at : cornersAlongLine()) {
      parts.put(new Position(at.x(), 64, 6), carpet);
      parts.put(at, part(SpatialClass.SURFACE, "paving", block("stone_brick_wall")));
      parts.put(above(at, 1), carpet);
      parts.put(new Position(at.x(), 64, 8), PAVING);
      parts.put(new Position(at.x(), 65, 8), PAVING);
    }
    stopped("step by more than one", START, "line");
  }

  @Test
  void aCarpetStepOverAWallKeepsTheOneBlockClimbAndTheHigherClearance() {
    var wall = part(SpatialClass.SURFACE, "paving", block("stone_brick_wall"));
    corners = List.of(START, above(END, 1));
    parts.put(START, wall);
    parts.put(MIDDLE, wall);
    parts.put(above(MIDDLE, 1), part(SpatialClass.SURFACE, "step", block("white_carpet")));
    parts.remove(END);
    parts.put(above(END, 1), wall);
    passes();

    capture.put(above(MIDDLE, 5), WALL);
    stopped("blocks the lane", above(MIDDLE, 5), "type");
  }

  @Test
  void aThinTopUsesTheFinishedBlockBelowItEvenWhenTheRoadLeavesItAlone() {
    var carpet = part(SpatialClass.SURFACE, "step", block("white_carpet"));
    parts.put(START, carpet);
    parts.remove(MIDDLE);
    parts.put(above(MIDDLE, 1), carpet);
    capture.put(MIDDLE, block("oak_fence"));
    stopped("step by more than one", MIDDLE, "line");

    capture.put(MIDDLE, new BlockState("minecraft:oak_fence_gate", Map.of("open", "true")));
    passes();

    capture.put(MIDDLE, block("oak_fence"));
    parts.put(MIDDLE, PAVING);
    own = Set.of(MIDDLE);
    passes();
  }

  @Test
  void horizontalChainsKeepTheirHalfSixteenthAtTheOneBlockLimit() {
    var chain = new BlockState("minecraft:chain", Map.of("axis", "x", "waterlogged", "false"));
    parts.put(START, part(SpatialClass.SURFACE, "paving", chain));
    var upper = above(MIDDLE, 1);
    parts.put(upper, part(SpatialClass.SURFACE, "paving", block("stonecutter")));
    passes();

    var lantern = new BlockState("minecraft:lantern", Map.of("hanging", "true"));
    parts.put(upper, part(SpatialClass.SURFACE, "paving", lantern));
    stopped("step by more than one", upper, "line");

    parts.put(START, part(SpatialClass.SURFACE, "paving", block("stonecutter")));
    parts.put(upper, part(SpatialClass.SURFACE, "paving", chain));
    stopped("step by more than one", upper, "line");
    assertEquals(9.5, RoadMaterials.walkingHeight(chain));
    assertEquals(16, RoadMaterials.walkingHeight(block("chain")));
  }

  @Test
  void aGrindstoneHasALowerTopOnlyWhenMountedOnAWall() {
    for (var face : List.of("wall", "floor", "ceiling")) {
      var state = new BlockState("minecraft:grindstone", Map.of("face", face));
      assertEquals(face.equals("wall") ? 14 : 16, RoadMaterials.walkingHeight(state));
    }
  }

  @Test
  void aKnownThinSurfaceCanBeWalkedOnButItsHeightStillMatters() {
    for (var id : List.of("honey_block", "stonecutter", "cake", "repeater")) {
      parts.put(START, part(SpatialClass.SURFACE, "paving", block(id)));
      passes();
      parts.put(above(MIDDLE, 1), PAVING);
      stopped("step by more than one", above(MIDDLE, 1), "line");
      parts.remove(above(MIDDLE, 1));
    }
  }

  @Test
  void aBottomSlabBesideARaisedFullBlockMakesAOneAndAHalfBlockStep() {
    width = 3;
    strips = List.of(strip("first", 0, 1), strip("second", 0, 1), strip("third", 0, 0));
    for (var at : cornersAlongLine()) {
      parts.put(
          new Position(at.x(), 64, 6), part(SpatialClass.SURFACE, "step", block("stone_slab")));
      parts.put(above(at, 1), PAVING);
      parts.put(new Position(at.x(), 64, 8), PAVING);
      parts.put(new Position(at.x(), 65, 8), PAVING);
    }
    stopped("step by more than one", above(START, 1), "line");

    for (var type : List.of("top", "double")) {
      var slab = new BlockState("minecraft:stone_slab", Map.of("type", type));
      for (var at : cornersAlongLine()) {
        parts.put(new Position(at.x(), 64, 6), part(SpatialClass.SURFACE, "step", slab));
      }
      passes();
    }
  }

  @Test
  void halfStepsAndOneBlockStepsUseTheWalkingSurfaces() {
    parts.put(MIDDLE, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();

    parts.remove(MIDDLE);
    parts.put(above(MIDDLE, 1), part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();

    parts.put(START, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    passes();

    parts.put(above(MIDDLE, 1), PAVING);
    stopped("step by more than one", above(MIDDLE, 1), "line");
  }

  @Test
  void aSupportedCarpetMarkingIsWalkableAndOnlyOneSixteenthHigher() {
    parts.put(above(MIDDLE, 1), part(SpatialClass.SURFACE, "paving", block("white_carpet")));
    passes();

    capture.put(new Position(2, 65, 6), WATER);
    capture.put(new Position(1, 65, 6), WALL);
    capture.put(new Position(3, 65, 6), WALL);
    capture.put(new Position(2, 65, 5), WALL);
    stopped("Water would flow", above(MIDDLE, 1), "kit");
  }

  @Test
  void aLowerPathSurfaceCanMakeAnOtherwiseOneBlockStepTooHigh() {
    parts.put(START, part(SpatialClass.SURFACE, "paving", block("dirt_path")));
    parts.put(above(MIDDLE, 1), PAVING);
    stopped("step by more than one", above(MIDDLE, 1), "line");
  }

  @Test
  void aMissingCaptureStopsAtTheUnknownCell() {
    missing = above(MIDDLE, 2);

    stopped("capture is missing", missing, "line");
  }

  @Test
  void aRefusedRemovalWithNoCornersUsesTheSiteBounds() {
    remove = true;
    corners = List.of();
    refusal = new LoweringRefused(List.of("outside_bounds"));

    stopped("outside_bounds", BOUNDS.min(), "line");
  }

  @Test
  void aLoweringRefusalStopsBeforeReadingTheWorld() {
    refusal = new LoweringRefused(List.of("outside_bounds"));

    stopped("outside_bounds", START, "line");
  }

  private List<Position> cornersAlongLine() {
    return List.of(START, MIDDLE, END);
  }

  private void passes() {
    assertEquals(List.of(), check());
  }

  /// Require just the named row, its precise cell and a member of the target.
  private void stopped(String reason, Position at, String member) {
    var stops = check();
    assertEquals(1, stops.size(), stops.toString());
    var stop = stops.getFirst();
    assertTrue(stop.reason().contains(reason), stop.reason());
    assertEquals(new Box(at, at), stop.box());
    assertEquals(Optional.of(new StopSubject(targetName, new Name(member))), stop.subject());
  }

  private List<Stop> check() {
    return check(road(), type());
  }

  private List<Stop> check(Element road, Element type) {
    var forms = new ArrayList<Form>();
    forms.add(new Form.Cells(parts));
    forms.addAll(clears);
    int before = lowerCalls;
    var problem = problem(forms, road, type);
    var stops =
        reported != null
            ? RoadCheck.check(
                    problem,
                    forms,
                    declared,
                    new Formation.Decoded(rows, List.of(), claims),
                    new RoadMeeting(
                        reported,
                        decks,
                        decks,
                        guardedClears,
                        witnesses,
                        acceptedClears,
                        savedSoils::get,
                        Map.of(),
                        plants,
                        guardedPlants,
                        soilReleases,
                        Map.of(),
                        false,
                        Map.of(),
                        Map.of()))
                .stops()
            : rows.isEmpty() && claims.isEmpty()
                ? RoadCheck.check(problem, forms, declared)
                : RoadCheck.check(
                    problem, forms, declared, new Formation.Decoded(rows, List.of(), claims));
    assertEquals(before + 1, lowerCalls);
    return stops;
  }

  private Problem problem(List<Form> forms) {
    return problem(forms, road(), type());
  }

  private Problem problem(List<Form> forms, Element road, Element type) {
    return view(
        Problem.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "element" -> road;
              case "bounds" -> bounds;
              case "named" -> type;
              case "peersNear" -> RoadMembers.nearby(peerRoads, junctions, args);
              case "peersAtEnds" -> RoadMembers.atEnds(peerRoads, targetName, args);
              case "peer" -> RoadMembers.named(peerRoads, junctions, args);
              case "peers" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> peerRoads;
                    case "road_type" -> peerTypes;
                    case "junction" -> junctions;
                    case "junction_type" -> List.of(RoadMembers.element("rounded", Map.of()));
                    default -> List.of();
                  };
              case "setting" -> setting(((Name) args[1]).text());
              case "world" -> world();
              case "defaultBlockState" -> Optional.ofNullable(defaults.get(args[0]));
              case "builders" -> builders;
              case "firstBlocks" -> firstBlocks;
              case "namedBy" -> {
                if (args[0].equals(new Name("carries"))) {
                  yield carriers;
                }
                if (args[0].equals(new Name("on"))) {
                  yield List.of();
                }
                assertEquals(new Name("fits"), args[0]);
                yield fitted;
              }
              case "ownBlocks" -> own;
              case "lower" -> {
                assertEquals(forms, args[0]);
                lowerCalls++;
                yield refusal == null ? lower(forms) : refusal;
              }
              default -> throw new AssertionError(method);
            });
  }

  /// Expand the two forms used here, including the empty part of an explicit clear.
  private Lowering lower(List<Form> forms) {
    var cells = new LinkedHashMap<Position, LoweredCell>();
    for (var form : forms) {
      switch (form) {
        case Form.Cells placed ->
            placed
                .parts()
                .forEach((at, part) ->
                    cells.put(at, new LoweredCell(part.content(), Optional.of(part))));
        case Form.Clear clear -> {
          assertEquals(clear.box().min(), clear.box().max());
          cells.put(clear.box().min(), new LoweredCell(AIR, Optional.empty()));
        }
        default -> throw new AssertionError(form);
      }
    }
    if (middleAfterLowering != null) {
      cells.put(MIDDLE, middleAfterLowering);
    }
    return new Lowered(cells, Map.of());
  }

  private Element road() {
    return view(
        Element.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "name" -> targetName;
              case "setting" -> RoadMembers.road(1, corners).setting((Name) args[0]);
              case "kitOrDefault" ->
                  view(
                      Kit.class,
                      (_, methodName, values) -> {
                        assertEquals("role", methodName.getName());
                        assertEquals(new Name("step"), values[0]);
                        return stepPaint;
                      });
              case "element" -> new Name("custom");
              case "positions" -> args[0].equals(new Name("walk_ends")) ? walkEnds : corners;
              case "integer" -> (long) width;
              case "integers" -> radii;
              case "has" ->
                  args[0].equals(new Name("remove")) && remove
                      || args[0].equals(new Name("radius")) && !radii.isEmpty()
                      || args[0].equals(new Name("walk_ends")) && !walkEnds.isEmpty();
              case "choice" -> remove ? 1 : 0;
              default -> throw new AssertionError(method);
            });
  }

  private Element type() {
    return view(
        Element.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "name" -> new Name("custom");
              case "has" ->
                  args[0].equals(new Name("rank"))
                      || marking && args[0].equals(new Name("lines"))
                      || taper != 0 && args[0].equals(new Name("taper"));
              case "integer" -> args[0].equals(new Name("taper")) ? taper : rank;
              case "count" -> args[0].equals(new Name("lines")) ? 1 : strips.size();
              case "record" ->
                  args[0].equals(new Name("lines")) ? marking() : strips.get((int) args[1]);
              default -> throw new AssertionError(method);
            });
  }

  private static RecordValue fixedWalk(long width) {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("name", new Name("walk"));
    fields.put("use", 2);
    fields.put("up", 0L);
    fields.put("paint", new Name("paving"));
    if (width > 0) {
      fields.put("width", width);
    }
    return RoadMembers.strip(fields);
  }

  private static RecordValue openEdge() {
    return RoadMembers.strip(
        Map.of("name", new Name("strip"), "use", 1, "opens_walk", 1, "paint", new Name("paving")));
  }

  private static RecordValue strip(String name, int use, long width) {
    return strip(name, use, width, 0);
  }

  private static RecordValue strip(String name, int use, long width, long raise) {
    return painted(name, use, width, raise, "paving");
  }

  private static RecordValue painted(String name, int use, long width, long raise) {
    return painted(name, use, width, raise, name);
  }

  private static RecordValue painted(String name, int use, long width, long raise, String paint) {
    return view(
        RecordValue.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "has" ->
                  args[0].equals(new Name("width")) && width > 0
                      || args[0].equals(new Name("up")) && raise > 0;
              case "integer" -> args[0].equals(new Name("width")) ? width : raise;
              case "number" -> new Rational(raise, 1);
              case "choice" -> use;
              case "name" -> new Name(args[0].equals(new Name("name")) ? name : paint);
              default -> throw new AssertionError(method);
            });
  }

  private Setting setting(String member) {
    return view(
        Setting.class,
        (_, method, _) ->
            switch (method.getName()) {
              case "has" -> false;
              case "integerOrDefault" -> {
                assertEquals("clear_over_road", member);
                yield clearHeight;
              }
              default -> throw new AssertionError(method);
            });
  }

  private SnapshotWorld world() {
    return view(
        SnapshotWorld.class,
        (_, method, args) -> {
          var at = new Position((int) args[0], (int) args[1], (int) args[2]);
          return switch (method.getName()) {
            case "blockState" -> {
              if (at.equals(missing) || unknown.contains(at)) {
                throw new IllegalStateException("Unknown cell");
              }
              yield capture.getOrDefault(at, AIR);
            }
            case "hasBlockEntity" -> at.equals(data);
            default -> throw new AssertionError(method);
          };
        });
  }

  private static <T> T view(Class<T> api, InvocationHandler reads) {
    return api.cast(Proxy.newProxyInstance(api.getClassLoader(), new Class<?>[] {api}, reads));
  }

  private static Position above(Position at, int rise) {
    return new Position(at.x(), at.y() + rise, at.z());
  }

  private static BlockState block(String id) {
    return new BlockState("minecraft:" + id, Map.of());
  }

  private static Part part(SpatialClass spatial, String tag, BlockState state) {
    var role = new Role(new RoleName("roadways:" + spatial.text()), spatial, Scope.UNSCOPED);
    return Part.of(role, tag, state);
  }
}
