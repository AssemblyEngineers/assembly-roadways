package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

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

  private final Map<Position, Part> parts = new LinkedHashMap<>();
  private final List<Form> clears = new ArrayList<>();
  private final Map<Position, BlockState> capture = new LinkedHashMap<>();
  private final Map<Position, BlockState> previous = new LinkedHashMap<>();
  private final Map<Position, BlockState> declared = new LinkedHashMap<>();
  private final Map<Position, Builder> builders = new LinkedHashMap<>();
  private List<Name> fitted = List.of();
  private List<Formation.Row> rows = List.of();
  private Set<Position> own = Set.of();
  private List<RecordValue> strips = List.of(strip("lane", 0, 0));
  private List<Position> corners = List.of(START, END);
  private int width = 1;
  private boolean remove;
  private Position missing;
  private Position data;
  private long clearHeight = 4;
  private LoweredCell middleAfterLowering;
  private LoweringRefused refusal;
  private int lowerCalls;

  RoadCheckTest() {
    parts.put(START, PAVING);
    parts.put(MIDDLE, PAVING);
    parts.put(END, PAVING);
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
  void replacingAHouseFailsOnlyOwnership() {
    capture.put(MIDDLE, WALL);

    stopped("outside its own work", MIDDLE, "line");
  }

  @Test
  void aForeignBuilderBeatsNaturalGroundAndAStaleRecord() {
    var stone = block("stone");
    capture.put(START, stone);
    previous.put(START, stone);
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
  void onlyMatchingPreviousTargetsAndOwnBlocksAuthorizeReplacement() {
    capture.put(START, WALL);
    previous.put(START, WALL);
    capture.put(MIDDLE, WALL);
    own = Set.of(MIDDLE);
    capture.put(END, block("oak_log"));

    passes();

    previous.put(START, block("stone_bricks"));
    stopped("outside its own work", START, "line");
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
    capture.put(above(MIDDLE, 1), WALL);

    passes();

    capture.put(START, WALL);
    stopped("outside its own work", START, "line");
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
    parts.put(END, part(SpatialClass.SURFACE, "step", block("stone_slab")));
    parts.put(turn, PAVING);

    passes();
  }

  @Test
  void removalNeedsNoLaneButStillChecksTheRestoration() {
    remove = true;
    parts.clear();
    capture.put(MIDDLE, WALL);
    clears.add(new Form.Clear(new Box(MIDDLE, MIDDLE)));
    own = Set.of(MIDDLE);

    passes();
  }

  @Test
  void aMissingCaptureStopsAtTheUnknownCell() {
    missing = above(MIDDLE, 2);

    stopped("capture is missing", missing, "line");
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
    assertEquals(Optional.of(new StopSubject(new Name("road"), new Name(member))), stop.subject());
  }

  private List<Stop> check() {
    var forms = new ArrayList<Form>();
    forms.add(new Form.Cells(parts));
    forms.addAll(clears);
    int before = lowerCalls;
    var stops =
        rows.isEmpty()
            ? RoadCheck.check(problem(forms), forms, previous, declared)
            : RoadCheck.check(problem(forms), forms, previous, declared, rows);
    assertEquals(before + 1, lowerCalls);
    return stops;
  }

  private Problem problem(List<Form> forms) {
    return view(
        Problem.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "element" -> road();
              case "named" -> type();
              case "setting" -> setting(((Name) args[1]).text());
              case "world" -> world();
              case "builders" -> builders;
              case "namedBy" -> {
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
              case "name" -> new Name("road");
              case "element" -> new Name("custom");
              case "positions" -> corners;
              case "integer" -> (long) width;
              case "has" -> args[0].equals(new Name("remove")) && remove;
              case "choice" -> remove ? 1 : 0;
              default -> throw new AssertionError(method);
            });
  }

  private Element type() {
    return view(
        Element.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "has" -> false;
              case "count" -> strips.size();
              case "record" -> strips.get((int) args[1]);
              default -> throw new AssertionError(method);
            });
  }

  private static RecordValue strip(String name, int use, long width) {
    return view(
        RecordValue.class,
        (_, method, args) ->
            switch (method.getName()) {
              case "has" -> args[0].equals(new Name("width")) && width > 0;
              case "integer" -> width;
              case "choice" -> use;
              case "name" -> new Name(args[0].equals(new Name("name")) ? name : "paving");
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
              if (at.equals(missing)) {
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
