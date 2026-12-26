package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiFunction;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import roadways.RoadDetail;
import roadways.RoadForms;
import roadways.authoring.RoadHistory.Survey;
import urban_infrastructure.authoring.SolvedWriter;

/// Version 1 and 2 fixtures through Earthworks' public history and the private store protocol.
final class RoadHistoryTest {
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final Position FIRST = new Position(0, 0, 0);
  private static final Position SECOND = new Position(1, 0, 0);
  private static final Survey DRY = new Survey(0, false);
  private static final List<Position> CELLS =
      List.of(
          new Position(0, 0, -1),
          FIRST,
          new Position(0, 0, 1),
          new Position(1, 0, -1),
          SECOND,
          new Position(1, 0, 1));

  private final Map<String, ByteBuffer> files = new HashMap<>();
  private final Map<Position, BlockState> capture = new HashMap<>();
  private Name road = new Name("lane");
  private List<Name> peers = List.of();
  private byte namedType = 2;
  private byte ownType = 4;
  private byte peerDigest = 1;

  @Test
  void reproducesBothStoresAndReopensThem() throws IOException {
    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    assertTrue(selected.finish().restorations().isEmpty());
    assertEquals(6, history.claims().size());
    var saved = history.save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY));
    assertEquals(2, saved.size());
    for (StoreFile file : saved) {
      var expected =
          file.name().path().equals("ground.aer")
              ? fixture("v2/ground", "ground.aer")
              : fixture(file.name().path());
      assertEquals(expected, file.data());
    }

    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    var built = open();
    assertEquals(Optional.of(DRY), built.survey(new Position(0, 1, 0)));
    for (var at : CELLS) {
      assertEquals(DIRT.block(), built.full().originalBlock(at));
    }
    var moved = built.select(List.of());
    assertEquals(6, moved.finish().restorations().size());
    for (var claim : built.claims()) {
      assertEquals(Formation.Holding.GIVING_BACK, claim.holding());
      assertEquals(DIRT, claim.original());
    }
  }

  @Test
  void validatesBothMembersOfAnUnchangedHandover() throws Exception {
    var index = fixture("v3/ground", "ground.aer");
    var bytes = fixture("v3/ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    catalog.verify(ground);
    assertEquals(index, catalog.encode(bytes));
    assertEquals(fixture("v3/ground", "detail"), catalog.anchor);
    var lane = fixture("detail");
    catalog.verifyDetail(RoadDetail.read(lane), lane, ground);
    var west = new Name("west");
    for (var at : CELLS) {
      var entry = catalog.entries.get(at);
      assertEquals(west, entry.keeper());
      assertEquals(west, entry.writer());
      assertEquals(road, entry.transfer().builder());
      assertEquals(west, entry.transfer().successor());
      assertEquals(road, catalog.observed.get(at));
      assertEquals(STONE, entry.transfer().state());
      assertEquals(STONE, ground.write(at).witness());
      assertEquals(DIRT, ground.original(at));
    }
  }

  @Test
  void refusesAReorderedSupersessionAndAChangedOriginalWithARepairedChecksum() throws Exception {
    var bytes = fixture("v3/ground", "ground.aeground");
    var index = fixture("v3/ground", "ground.aer");
    // The first supersession starts at 1306. Its signed z is -1, followed by z = 0.
    index.putInt(1310, 0);
    repairChecksum(index);
    assertThrows(IllegalArgumentException.class, () -> GroundCatalog.read(index, bytes));

    var changed = fixture("v3/ground", "ground.aer");
    // The first superseded original is minecraft:dirt. Change the last letter of dirt.
    changed.put(1364, (byte) 'x');
    repairChecksum(changed);
    var catalog = GroundCatalog.read(changed, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
  }

  private static void repairChecksum(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.duplicate().limit(bytes.limit() - 4));
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
  }

  @Test
  void refusesAnAdoptionWithABrokenDigestOrState() throws Exception {
    var index = fixture("v3/ground", "ground.aer");
    var bytes = fixture("v3/ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    var entry = catalog.entries.get(FIRST);
    var west = new Name("west");
    var wrongDigest = new GroundCatalog.Transfer(road, west, new byte[32], STONE);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(west, west, STONE, 0, wrongDigest));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));

    var wrongState = new GroundCatalog.Transfer(road, west, RoadFiles.digest(catalog.anchor), AIR);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(west, west, STONE, 0, wrongState));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
  }

  @Test
  void upgradesACatalogWithoutInventingStationsForLegacyMembers() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var legacy = GroundCatalog.read(files.get("ground.aer"), ground);
    assertNull(legacy.members.get("lane").stations());
    files.put("ground.aer", legacy.encode(ground));
    var upgraded = GroundCatalog.read(files.get("ground.aer"), ground);
    assertNull(upgraded.members.get("lane").stations());
    assertEquals(legacy.surveys, upgraded.surveys);

    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    selected.finish();
    history.claims();
    history
        .save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));
    assertEquals(fixture("v2/ground", "ground.aer"), files.get("ground.aer"));
    assertEquals(Optional.of(DRY), open().survey(FIRST));
  }

  @Test
  void refusesMissingOrInconsistentStationEvidence() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(fixture("v2/ground", "ground.aer"), ground);
    var member = catalog.members.get("lane");
    assertEquals(List.of(FIRST, SECOND), member.stations());

    catalog.surveys.remove(FIRST);
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);

    catalog.surveys.put(FIRST, DRY);
    var wrong = new Position(0, 0, 1);
    catalog.surveys.put(wrong, DRY);
    catalog.members.put(
        "lane",
        new GroundCatalog.Member(
            member.detail(),
            member.road(),
            member.type(),
            false,
            CELLS,
            List.of(FIRST, wrong, SECOND)));
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void anUnappliedSolveDoesNotRestoreOrClaimItsOriginalTwice() throws IOException {
    load();
    var history = open();
    var selected = history.select(List.of());
    assertTrue(selected.finish().restorations().isEmpty());
    assertTrue(history.claims().isEmpty());
    assertEquals(DIRT.block(), open().select(CELLS).originalBlock(FIRST));
  }

  @Test
  void pendingRestorationsSurviveUntilTheCaptureShowsTheRestoredGround() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    assertTrue(open().survey(FIRST).isEmpty());
    var pending = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(6, pending.entries.size());
    assertEquals(1, pending.entries.get(FIRST).holding());
    assertEquals(6, open().select(List.of()).finish().restorations().size());

    capture.clear();
    withdraw();
    var released = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertTrue(released.entries.isEmpty());
    assertTrue(open().select(List.of()).finish().restorations().isEmpty());
  }

  @Test
  void renewsReleasedGroundButKeepsPendingOriginals() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    capture.put(FIRST, new BlockState("minecraft:oak_planks", Map.of()));
    withdraw();
    var dormant = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(4, dormant.entries.get(FIRST).holding());
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    capture.put(FIRST, grass);
    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    selected.finish();

    var claims = history.claims();
    assertEquals(grass, claims.get(1).original());
    assertEquals(DIRT, claims.get(4).original());
  }

  /// Use the actual detail and host writers, then stage the entire answer for the next solve.
  private void withdraw() throws Exception {
    var history = open();
    var changes = history.select(List.of()).finish();
    var writes = new TreeMap<Position, RoadWriter.Write>(GroundWire.ORDER);
    changes
        .restorations()
        .forEach(change ->
            writes.put(
                change.cell(),
                new RoadWriter.Write(2, "restore", change.predecessor(), change.original())));
    var claims = history.claims();
    var formation = Formation.builder();
    claims.forEach(claim ->
        formation.giveBack(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original()));
    var bytes = new ByteArrayOutputStream();
    formation.writeTo(bytes);
    var pins = ByteBuffer.wrap(bytes.toByteArray());
    var host = SolvedWriter.write(1, RoadForms.inputs(element()), pins, null, List.of());
    var detail =
        RoadWriter.write(
            element(),
            null,
            RoadFiles.settings(0, 6, 8, 4),
            host,
            pins,
            Map.of(),
            writes,
            claims,
            List.of());
    assertEquals(2, detail.get(4));
    var removed = RoadDetail.read(detail);
    assertTrue(removed.removed());
    assertTrue(removed.stations().isEmpty());
    assertEquals(0, removed.cornerStations().length);
    history.save(detail, Map.of()).forEach(file -> files.put(file.name().path(), file.data()));
    files.put("detail", detail);
    files.put("formation", pins);
    files.put("solved", host);
  }

  @Test
  void readsAcceptedLayersOnlyForCurrentPeerDesigns() throws IOException {
    load();
    var lane = road;
    road = new Name("west");
    peers = List.of(lane);
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    var type =
        view(
            Element.class,
            (method, args) ->
                switch (method) {
                  case "name" -> new Name("street");
                  case "digest" -> digest(ownType);
                  default -> throw new AssertionError(method);
                });

    var history = open();
    var surfaces = history.surfaces(Set.of(lane), List.of(type));
    assertEquals(6, surfaces.get(lane).size());
    assertEquals(STONE, surfaces.get(lane).get(FIRST));
    assertTrue(history.surfaces(Set.of(), List.of(type)).isEmpty());
    assertTrue(history.surfaces(Set.of(lane), List.of()).isEmpty());
    ownType++;
    assertTrue(history.surfaces(Set.of(lane), List.of(type)).isEmpty());
    ownType--;
    peerDigest++;
    assertTrue(history.surfaces(Set.of(lane), List.of(type)).isEmpty());
  }

  @Test
  void aDifferentRoadCannotRetireOrTakeLane() throws IOException {
    load();
    road = new Name("west");
    peers = List.of(new Name("lane"));
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    CELLS.forEach(at -> capture.put(at, STONE));
    var history = open();
    assertEquals(DIRT.block(), history.full().originalBlock(FIRST));
    var refused =
        assertThrows(
            IllegalArgumentException.class, () -> history.select(List.of(CELLS.getFirst())));
    assertEquals(
        "The block at (0, 0, -1) is recorded by road lane. "
            + "Move or narrow road west to leave the block in place.",
        refused.getMessage());

    var separate = new Position(5, 0, 0);
    var selected = open().select(List.of(separate));
    selected.write(separate, STONE);
    assertTrue(selected.finish().restorations().isEmpty());
    var ground = GroundFile.read(selected.encode(fixture("detail")).data(), fixture("detail"));
    assertEquals(STONE, ground.write(separate).target());
    assertNull(ground.write(FIRST));
  }

  @Test
  void acceptsStaleNamedTypesButChecksTheMatchingOwnDigest() throws IOException {
    load();
    ownType = 9;
    assertThrows(IllegalArgumentException.class, this::open);
    namedType = 8;
    assertEquals(Optional.of(DRY), open().survey(FIRST));
  }

  @Test
  void refusesAnActiveRoadThatDisappearedFromTheDesign() throws IOException {
    load();
    road = new Name("west");
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    var refusal = assertThrows(IllegalArgumentException.class, this::open);
    assertTrue(refusal.getMessage().contains("lane is missing"));
  }

  @Test
  void replacingTheAnchorPreservesAnUnrelatedRoadAndItsExactEvidence() throws IOException {
    load();
    var index = files.get("ground.aer");
    var bytes = files.get("ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var accepted = GroundFile.read(bytes, catalog.anchor);
    var other = new Name("west");
    peers = List.of(other);
    var at = new Position(5, 0, 0);
    var bricks = new BlockState("minecraft:bricks", Map.of());
    var original = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    capture.put(at, original);
    var west = open().select(List.of(at));
    west.write(at, bricks);
    west.finish();
    var added = GroundFile.read(west.encode(catalog.anchor).data(), catalog.anchor);
    var merged = accepted.merge(Set.of(at), added).encode(catalog.anchor);
    var member =
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], false, List.of(at), null);
    catalog.members.put(other.text(), member);
    catalog.entries.put(at, new GroundCatalog.Entry(other, other, bricks, 0));
    catalog.surveys.put(at, new Survey(0, true));
    files.put("ground.aer", catalog.encode(merged));
    files.put("ground.aeground", merged);

    capture.put(at, bricks);
    CELLS.forEach(cell -> capture.put(cell, STONE));
    var lane = open();
    var selected = lane.select(CELLS);
    CELLS.forEach(cell -> selected.write(cell, STONE));
    assertTrue(selected.finish().restorations().isEmpty());
    assertEquals(6, lane.claims().size());
    lane.save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));
    var reopened = open();
    assertEquals(Optional.of(new Survey(0, true)), reopened.survey(at));
    assertEquals(original.block(), reopened.full().originalBlock(at));
    var saved = GroundFile.read(files.get("ground.aeground"), catalog.anchor);
    assertEquals(added.write(at), saved.write(at));
    assertEquals(original, saved.original(at));
    assertEquals(5, files.get("ground.aeground").get(4));
  }

  @ParameterizedTest
  @ValueSource(strings = {"detail", "solved", "formation", "ground.aer", "ground.aeground"})
  void refusesEveryMissingTruncatedOrDamagedFile(String name) throws IOException {
    load();
    var good = files.remove(name);
    assertThrows(IllegalArgumentException.class, this::open);
    files.put(name, good.duplicate().limit(good.limit() - 1));
    assertThrows(IllegalArgumentException.class, this::open);
    good.put(good.limit() - 1, (byte) (good.get(good.limit() - 1) ^ 1));
    files.put(name, good);
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void refusesSwappedCompanionsAndABrokenRecordIndex() throws IOException {
    load();
    files.put("solved", fixture("formation"));
    files.put("formation", fixture("solved"));
    assertThrows(IllegalArgumentException.class, this::open);

    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), ground);
    catalog.entries.remove(FIRST);
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void refusesReorderedColumnsEvenWithValidChecksumsAndBinding() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), ground);
    // The first two AEGS 4 columns in the fixture start at 94 and 146, each 52 bytes.
    int first = 94;
    int length = 52;
    var copy = ground.slice(first, length);
    var saved = new byte[length];
    copy.get(saved);
    ground.put(first, ground.slice(first + length, length), 0, length);
    ground.put(first + length, saved);
    repairChecksum(ground);
    files.put("ground.aer", catalog.encode(ground));
    assertTrue(
        assertThrows(IllegalArgumentException.class, this::open)
            .getMessage()
            .contains("column order"));
  }

  private void load() throws IOException {
    for (var name : List.of("detail", "solved", "formation", "ground.aer", "ground.aeground")) {
      files.put(name, fixture(name));
    }
  }

  private static ByteBuffer fixture(String name) throws IOException {
    return fixture("v1", name);
  }

  private static ByteBuffer fixture(String version, String name) throws IOException {
    var path = Path.of("..", "docs", "fixtures", version, name + ".hex");
    return ByteBuffer.wrap(HexFormat.of().parseHex(Files.readString(path).replaceAll("\\s", "")));
  }

  private RoadHistory open() {
    var type =
        view(
            Element.class,
            (method, args) ->
                switch (method) {
                  case "name" -> new Name("street");
                  case "digest" -> digest(ownType);
                  default -> throw new AssertionError(method);
                });
    var element = element();
    var problem =
        view(
            Problem.class,
            (method, args) ->
                switch (method) {
                  case "element" -> element;
                  case "named" -> type;
                  case "peers" ->
                      peers.stream()
                          .map(name ->
                              view(
                                  Element.class,
                                  (key, values) ->
                                      switch (key) {
                                        case "name" -> name;
                                        case "element" -> new Name("street");
                                        case "digest" -> digest(peerDigest);
                                        default -> throw new AssertionError(key);
                                      }))
                          .toList();
                  case "bounds" -> new Box(new Position(0, -1, -1), new Position(6, 1, 1));
                  case "protections" -> List.of();
                  case "world" -> view(SnapshotWorld.class, this::world);
                  case "setting" -> view(Setting.class, (key, values) -> false);
                  case "defaultBlockState" ->
                      Optional.of(new BlockState((String) args[0], Map.of()));
                  case "storeFile" -> Optional.ofNullable(files.get(((StoreName) args[0]).path()));
                  default -> throw new AssertionError(method);
                });
    return RoadHistory.open(problem, type, List.of());
  }

  private Element element() {
    return view(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> road;
              case "has" -> files.containsKey(((Name) args[0]).text());
              case "dataFile" -> files.get(((Name) args[0]).text()).duplicate();
              case "digest" -> digest((byte) 1);
              case "digestOf" -> {
                assertEquals(new Name("type"), args[0]);
                yield digest(namedType);
              }
              case "dataFileDigest" -> {
                String name = ((Name) args[0]).text();
                yield name.equals("kit")
                    ? digest((byte) 3)
                    : ByteBuffer.wrap(RoadFiles.digest(files.get(name)));
              }
              case "element" -> {
                assertEquals(new Name("type"), args[0]);
                yield new Name("street");
              }
              default -> throw new AssertionError(method);
            });
  }

  private Object world(String method, Object[] args) {
    var at = new Position((int) args[0], (int) args[1], (int) args[2]);
    var block = capture.getOrDefault(at, at.y() <= 0 ? DIRT : AIR);
    return switch (method) {
      case "blockState" -> block;
      case "block" -> block.block();
      case "hasBlockEntity" -> false;
      default -> throw new AssertionError(method);
    };
  }

  private static ByteBuffer digest(byte value) {
    var bytes = new byte[32];
    Arrays.fill(bytes, value);
    return ByteBuffer.wrap(bytes);
  }

  private static <T> T view(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (proxy, method, args) -> read.apply(method.getName(), args)));
  }
}
