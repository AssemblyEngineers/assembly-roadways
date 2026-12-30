package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.JunctionDetail;

/// Hand-built evidence for the published single-road junction. No solver, painter or history writer
/// participates. Each fault changes one input to the independent check.
final class JunctionCheckTest {
  private static final Name WEST = new Name("west");
  private static final Name MEETING = new Name("meeting");
  private static final Name TYPE = new Name("crossing");
  private static final Position CENTER = new Position(0, 0, 0);
  private static final Position SHARED = new Position(-1, 0, 0);
  private static final Position ENTRY = new Position(-2, 0, 0);
  private static final Position RETURN = new Position(3, 0, 0);
  private static final Position CLEAR = new Position(0, 2, -1);
  private static final Position ABOVE = new Position(0, 1, 0);
  private static final BlockState STONE = block("stone");
  private static final BlockState AIR = block("air");
  private static final BlockState DIRT = block("dirt");
  private static final BlockState LEAVES =
      new BlockState("minecraft:oak_leaves", Map.of("distance", "1"));
  private final JunctionDetail detail = JunctionDetail.read(fixture("solved"));
  private Formation.Decoded formation = Formation.decode(fixture("formation"));
  private final List<RoadMeeting.Column> columns = new ArrayList<>();
  private final Map<Position, BlockState> capture = new HashMap<>();
  private final Map<Position, RoadMeeting.Witness> witnesses = new HashMap<>();
  private final Map<Position, BlockState> surface = new HashMap<>();
  private final Map<Position, BlockState> guards = new HashMap<>();
  private final List<Position> peers = new ArrayList<>();
  private Position gap;
  private Position wrongBlock;
  private boolean roadTarget;
  private boolean hasSurface;

  JunctionCheckTest() throws IOException, LoweringRefusal {
    for (int x = -2; x <= 2; x++) {
      for (int z = -1; z <= 1; z++) {
        var at = new Position(x, 0, z);
        peers.add(at);
        if (Math.abs(x) < 2) {
          columns.add(new RoadMeeting.Column(at, MEETING));
          capture.put(at, DIRT);
        }
      }
    }
    capture.put(SHARED, STONE);
    capture.put(RETURN, STONE);
    capture.put(CLEAR, LEAVES);
    guards.put(CLEAR, LEAVES);
    witnesses.put(SHARED, prior(WEST, false));
    witnesses.put(RETURN, prior(MEETING, true));
  }

  private static RoadMeeting.Witness prior(Name owner, boolean retired) {
    return new RoadMeeting.Witness(
        owner, owner, DIRT, STONE, DIRT, STONE, null, null, null, retired);
  }

  @Test
  void acceptsAnUnsolvedApproachAndRetainsTheEarlierRoadClaim() {
    assertEquals(List.of(), check().stops());
    assertFalse(check().requiresCut());
  }

  @Test
  void refusesAnOmittedDuplicateOrMistakenWinner() {
    var record = columns.removeFirst();
    stopped("omits");
    columns.add(record);
    columns.add(record);
    stopped("duplicate");
    columns.removeLast();
    columns.set(0, new RoadMeeting.Column(columns.getFirst().at(), WEST));
    stopped("owned");
  }

  @Test
  void checksTheLoweredLayersAndExactClaimRuns() {
    gap = new Position(-1, 1, -1);
    stopped("lowered");
    gap = null;
    wrongBlock = CENTER;
    stopped("material");
    wrongBlock = null;
    var claims = new ArrayList<>(formation.claims());
    claims.removeFirst();
    formation = new Formation.Decoded(formation.rows(), List.of(), claims);
    stopped("claim");
  }

  @Test
  void refusesAnUnclaimedNewLayerAndAChangedKeeper() {
    witnesses.remove(SHARED);
    stopped("ground claim");
    witnesses.put(SHARED, prior(MEETING, false));
    stopped("lost its claim");
  }

  @Test
  void doesNotUseAnOldStepToHideAnImpassableOrMissingApproach() {
    hasSurface = true;
    surface.put(ENTRY, block("torch"));
    surface.put(new Position(-2, 1, 0), STONE);
    surface.put(new Position(2, 0, 0), STONE);
    stopped("impassable");
    surface.remove(ENTRY);
    stopped("missing");
    var torch = block("torch");
    witnesses.put(
        ENTRY,
        new RoadMeeting.Witness(WEST, MEETING, DIRT, torch, DIRT, torch, null, null, null, false));
    stopped("missing or impassable");
    witnesses.put(
        ENTRY, new RoadMeeting.Witness(WEST, null, AIR, AIR, STONE, STONE, null, null, null, true));
    stopped("missing or impassable");
    witnesses.put(
        ENTRY,
        new RoadMeeting.Witness(WEST, MEETING, DIRT, STONE, DIRT, STONE, null, null, null, false));
    assertEquals(List.of(), check().stops());
  }

  @Test
  void checksThePeerHeightEvenWhenItsSurfaceLooksComplete() {
    peers.set(peers.indexOf(ENTRY), new Position(-2, 1, 0));
    stopped("does not match its line");
  }

  @Test
  void checksLaneHeadroomWaterAndRestorations() {
    capture.put(ABOVE, STONE);
    stopped("clear_over_road");
    capture.remove(ABOVE);
    capture.put(CENTER, block("water"));
    stopped("guard");
    capture.put(CENTER, DIRT);
    var neighbor = new Position(0, 3, -1);
    capture.put(neighbor, block("water"));
    stopped("Water would flow");
    capture.remove(neighbor);
    witnesses.remove(RETURN);
    stopped("claim");
  }

  @Test
  void refusesDuplicateWritesBeforeTheyCanCollapseInLowering() {
    detail.cells().add(detail.cells().getLast());
    stopped("Duplicate");
  }

  @Test
  void aRoadMustLeaveTheOutlineOpenEvenBeforeTheJunctionHasSolved() {
    roadTarget = true;
    columns.clear();
    for (var at : peers) {
      columns.add(new RoadMeeting.Column(at, Math.abs(at.x()) == 2 ? WEST : MEETING));
    }
    var forms = new ArrayList<Form>();
    var rows = new ArrayList<Formation.Row>();
    var claims = new ArrayList<Formation.Claim>();
    for (int x : List.of(-2, 2)) {
      for (int z = -1; z <= 1; z++) {
        int top = z == -1 ? 1 : 0;
        rows.add(new Formation.Row(x, z, -1, 5 + top, 0));
        claims.add(new Formation.Claim(x, z, 0, top, AIR, Formation.Holding.HELD));
      }
      place(forms, new Position(x, 0, 0), 0, "paving");
      place(forms, new Position(x, 0, 1), 1, "curb");
      place(forms, new Position(x, 0, -1), 2, "walk");
      place(forms, new Position(x, 1, -1), 2, "walk");
    }
    var meeting = new RoadMeeting(columns, Map.of());
    var roadFormation = new Formation.Decoded(rows, List.of(), claims);
    assertEquals(
        List.of(), RoadCheck.check(problem(), forms, Map.of(), roadFormation, meeting).stops());
    var missing = RoadCheck.check(problem(), forms, Map.of(), empty(), meeting);
    assertTrue(missing.stops().getFirst().reason().contains("pin"));
    place(forms, CENTER, 0, "paving");
    var failed = RoadCheck.check(problem(), forms, Map.of(), roadFormation, meeting);
    assertTrue(failed.stops().getFirst().reason().contains("owned by meeting"));
  }

  private static Formation.Decoded empty() {
    return new Formation.Decoded(List.of(), List.of(), List.of());
  }

  private static void place(List<Form> forms, Position at, int use, String paint) {
    var part =
        org.assemblyengine.extension.api.lowering.Part.of(
            roadways.RoadForms.role(use), paint, STONE);
    forms.add(new Form.Solid(new Box(at, at), part));
  }

  private RoadCheck.Result check() {
    var meeting =
        new RoadMeeting(
            columns,
            Map.of(WEST, peers),
            hasSurface ? Map.of(WEST, surface) : Map.of(),
            guards,
            witnesses,
            Map.of());
    return JunctionCheck.check(problem(), detail, formation, meeting);
  }

  private void stopped(String reason) {
    var stops = check().stops();
    assertFalse(stops.isEmpty(), reason);
    assertTrue(stops.getFirst().reason().contains(reason), stops.toString());
  }

  @Test
  void checkerKeepsTheNamedRoadsWidthStop() {
    var refusal =
        assertThrows(RoadDeck.Refusal.class, () -> new CheckedJunctions(problem(1L), true));
    var stop = refusal.stop();
    assertEquals(new StopSubject(WEST, new Name("width")), stop.subject().orElseThrow());
    assertEquals(new Box(ENTRY, ENTRY), stop.box());
    assertTrue(stop.reason().contains("Set width to 3"));
  }

  private Problem problem() {
    return problem(3L);
  }

  private Problem problem(long width) {
    var road =
        RoadMembers.element(
            "west",
            Map.of(
                "line",
                List.of(ENTRY, new Position(2, 0, 0)),
                "width",
                width,
                "type",
                new Name("custom")));
    var type =
        RoadMembers.type(
            RoadMembers.strip(
                Map.of(
                    "name",
                    new Name("walk"),
                    "use",
                    2,
                    "width",
                    1L,
                    "up",
                    1L,
                    "paint",
                    new Name("walk"))),
            RoadMembers.strip(
                Map.of(
                    "name", new Name("lane"), "use", 0, "width", 1L, "paint", new Name("paving"))),
            RoadMembers.strip(
                Map.of(
                    "name", new Name("curb"), "use", 1, "width", 1L, "paint", new Name("curb"))));
    return view(
        Problem.class,
        (method, args) ->
            switch (method) {
              case "element" -> roadTarget ? road : junction();
              case "named" -> type;
              case "peersNear" ->
                  RoadMembers.nearby(
                      roadTarget ? List.of() : List.of(road),
                      roadTarget ? List.of(junction()) : List.of(),
                      args);
              case "peersAtEnds" ->
                  RoadMembers.atEnds(
                      List.of(road), roadTarget ? road.name() : junction().name(), args);
              case "peer" ->
                  RoadMembers.named(
                      roadTarget ? List.of() : List.of(road),
                      roadTarget ? List.of(junction()) : List.of(),
                      args);
              case "peers" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> roadTarget ? List.of() : List.of(road);
                    case "road_type" -> List.of(type);
                    case "junction" -> roadTarget ? List.of(junction()) : List.of();
                    case "junction_type" -> List.of(RoadMembers.element("crossing", Map.of()));
                    default -> throw new AssertionError(args[0]);
                  };
              case "bounds" -> new Box(new Position(-8, -4, -8), new Position(8, 8, 8));
              case "setting" -> view(Setting.class, (read, _) -> read.equals("has") ? false : 4L);
              case "world" -> world();
              case "namedBy" -> List.of();
              case "builders" -> Map.of();
              case "ownBlocks" -> Set.of(RETURN);
              case "lower" -> lower((List<?>) args[0]);
              default -> throw new AssertionError(method);
            });
  }

  private static Element junction() {
    return view(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> MEETING;
              case "has" -> false;
              case "setting" -> view(Setting.class, (read, _) -> 0);
              case "element" -> args.length == 1 ? TYPE : WEST;
              case "count" -> 1;
              case "integers" -> List.of(0L, 0L, 0L);
              case "kitOrDefault" ->
                  view(
                      Kit.class,
                      (read, role) ->
                          read.equals("hasRole")
                              ? true
                              : switch (((Name) role[0]).text()) {
                                case "walk" -> block("bricks");
                                case "curb" -> block("smooth_stone");
                                case "paving" -> STONE;
                                default -> throw new AssertionError(read);
                              });
              default -> throw new AssertionError(method);
            });
  }

  private SnapshotWorld world() {
    return view(
        SnapshotWorld.class,
        (method, args) ->
            switch (method) {
              case "blockState" ->
                  capture.getOrDefault(
                      new Position((int) args[0], (int) args[1], (int) args[2]), AIR);
              case "hasBlockEntity" -> false;
              default -> throw new AssertionError(method);
            });
  }

  /// Lower the unguarded writes and the independent reference deck.
  private Lowered lower(List<?> forms) {
    var cells = new LinkedHashMap<Position, LoweredCell>();
    for (var form : forms) {
      switch (form) {
        case Form.Solid solid -> {
          var at = solid.box().min();
          var material = at.equals(wrongBlock) ? AIR : solid.part().content();
          cells.put(at, new LoweredCell(material, Optional.of(solid.part())));
        }
        case Form.Cells expected ->
            expected
                .parts()
                .forEach((at, part) ->
                    cells.put(at, new LoweredCell(part.content(), Optional.of(part))));
        case Form.Clear clear ->
            cells.put(clear.box().min(), new LoweredCell(AIR, Optional.empty()));
        default -> throw new AssertionError(form);
      }
    }
    cells.remove(gap);
    return new Lowered(cells, Map.of());
  }

  private static <T> T view(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (_, method, args) -> read.apply(method.getName(), args)));
  }

  private static ByteBuffer fixture(String name) throws IOException {
    var text = Files.readString(Path.of("../docs/fixtures/v1/junction", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }

  private static BlockState block(String name) {
    return new BlockState("minecraft:" + name, Map.of());
  }
}
