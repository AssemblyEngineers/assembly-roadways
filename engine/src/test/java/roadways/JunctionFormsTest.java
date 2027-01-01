package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.kit.Surface;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Exercise the actual kind with only its declared inputs and its two implicit members.
final class JunctionFormsTest {
  private static ByteBuffer fixture(String name) throws IOException {
    String hex =
        Files.readString(
            Path.of(
                "../docs/fixtures",
                name.contains("formation") ? "v1" : "v3",
                "junction",
                name + ".hex"));
    var data = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
    if (!name.contains("formation")) {
      data.putInt(5, 4);
      checksum(data);
    }
    return data;
  }

  private static ByteBuffer digest(int value) {
    byte[] bytes = new byte[32];
    Arrays.fill(bytes, (byte) value);
    return ByteBuffer.wrap(bytes);
  }

  private static Setting setting(long value) {
    return (Setting)
        Proxy.newProxyInstance(
            Setting.class.getClassLoader(),
            new Class<?>[] {Setting.class},
            (proxy, method, args) ->
                switch (method.getName()) {
                  case "choiceOrDefault" -> (int) value;
                  case "integerOrDefault" -> value;
                  default -> throw new AssertionError(method);
                });
  }

  private static final class Inputs {
    final Map<String, ByteBuffer> files = new HashMap<>();
    final Map<String, ByteBuffer> digests = new HashMap<>();
    final Map<String, Long> settings = new HashMap<>();
    final Map<String, String> kit = new HashMap<>();
    Map<String, String> walkProperties = Map.of();
    String facing = "west";
    boolean hasPart = true;
    Name road = new Name("west");
    Name name = new Name("meeting");
    boolean removed;

    Inputs(boolean removed) throws IOException {
      this.removed = removed;
      files.put("solved", fixture(removed ? "removed" : "solved"));
      files.put("formation", fixture(removed ? "removed.formation" : "formation"));
      digests.put("own", digest(removed ? 5 : 1));
      digests.put("type", digest(2));
      digests.put("kit", digest(3));
      digests.put("roads", digest(4));
      settings.put("drive_on", 0L);
      settings.put("max_fill", 6L);
      settings.put("max_cut", 8L);
      kit.put("walk", "bricks");
      kit.put("paving", "stone");
      kit.put("curb", "smooth_stone");
    }

    private boolean partialPaving;

    private Kit kit() {
      return (Kit)
          Proxy.newProxyInstance(
              Kit.class.getClassLoader(),
              new Class<?>[] {Kit.class},
              (proxy, method, args) -> {
                if (method.getName().equals("surfaces")) {
                  return partialPaving ? List.of(new Name("paving")) : List.of();
                }
                String role = ((Name) args[0]).text();
                return switch (method.getName()) {
                  case "hasRole" -> kit.containsKey(role);
                  case "surface" ->
                      new Surface(
                          kit().role((Name) args[0]),
                          List.of(
                              new Surface.Variant(
                                  new Rational(1, 2),
                                  new BlockState("minecraft:stone", Map.of()))));
                  case "hasPart" -> hasPart && role.equals("signal");
                  case "part" -> model((KitPainter) args[1]);
                  case "role" ->
                      new BlockState(
                          "minecraft:" + kit.get(role),
                          switch (role) {
                            case "walk" -> walkProperties;
                            case "head" -> Map.of("facing", facing);
                            default -> Map.of();
                          });
                  default -> throw new AssertionError(method);
                };
              });
    }

    /// Ask the painter once per occupied offset in the kit's position order.
    private Map<Position, Part> model(KitPainter painter) {
      var result = new TreeMap<Position, Part>();
      for (int y = 0; y < 6; y++) {
        int height = y;
        if (y == 5) {
          var name = new Name("head");
          painter
              .paint(name, kit().role(name))
              .ifPresent(part -> result.put(new Position(0, 5, -1), part));
        }
        var name = new Name("post");
        painter
            .paint(name, kit().role(name))
            .ifPresent(part -> result.put(new Position(0, height, 0), part));
      }
      return result;
    }

    private ByteBuffer fileDigest(String member) throws NoSuchAlgorithmException {
      if (member.equals("kit")) {
        return digests.get("kit");
      }
      var sha = MessageDigest.getInstance("SHA-256");
      sha.update(files.get(member).duplicate());
      return ByteBuffer.wrap(sha.digest());
    }

    private Element element() {
      return (Element)
          Proxy.newProxyInstance(
              Element.class.getClassLoader(),
              new Class<?>[] {Element.class},
              (proxy, method, args) -> {
                String member = args == null ? "" : args[0] instanceof Name n ? n.text() : "kit";
                return switch (method.getName()) {
                  case "name" -> name;
                  case "has" -> member.equals("remove") ? removed : files.containsKey(member);
                  case "choice" -> removed ? 1 : 0;
                  case "integers" -> List.of(0L, 0L, 0L);
                  case "count" -> 1;
                  case "element" -> road;
                  case "setting" -> setting(settings.get(member));
                  case "dataFile" -> files.get(member).asReadOnlyBuffer();
                  case "dataFileDigest" -> fileDigest(member);
                  case "digest" -> digests.get("own");
                  case "digestOf" -> digests.get(member);
                  case "kitOrDefault" -> kit();
                  default -> throw new AssertionError(method);
                };
              });
    }

    List<Form> lower() throws LoweringRefusal {
      return Junction.declaration().lowerer().lower(element());
    }

    void stale() {
      assertEquals("stale_solution", assertThrows(LoweringRefusal.class, this::lower).getMessage());
    }
  }

  /// Synthetic lowerer input. Its reversed turns and west-facing kit head exercise property binding
  /// without claiming that the solver would choose those orientations.
  private static Inputs signals() throws IOException {
    var input = new Inputs(false);
    input.files.put("solved", fixture("post"));
    var formation = Files.readString(Path.of("../docs/fixtures/v2/junction/post.formation.hex"));
    input.files.put(
        "formation", ByteBuffer.wrap(HexFormat.of().parseHex(formation.replaceAll("\\s", ""))));
    input.kit.put("head", "observer");
    input.kit.put("post", "stone");
    return input;
  }

  @Test
  void oldPayloadsRemainReadableForHistoryButNeedAPlanRefresh()
      throws IOException, LoweringRefusal {
    for (String version : List.of("v1", "v2")) {
      var input = new Inputs(false);
      var text = Files.readString(Path.of("../docs/fixtures", version, "junction/solved.hex"));
      input.files.put(
          "solved", ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", ""))));
      var detail = JunctionDetail.read(input.files.get("solved"));
      assertEquals(14, detail.cells().size());
      assertEquals(12, detail.claims().size());
      assertEquals(-1, detail.columns().getFirst().headroom());
      input.stale();
    }
  }

  @Test
  void revisionThreePreservesHistoryButRequiresANewSolve() throws IOException, LoweringRefusal {
    var input = new Inputs(false);
    var bytes = input.files.get("solved");
    assertEquals(14, input.lower().size());
    bytes.putInt(5, 3);
    checksum(bytes);
    var previous = JunctionDetail.read(bytes);
    assertEquals(14, previous.cells().size());
    assertEquals(12, previous.claims().size());
    input.stale();

    for (int revision : List.of(2, 5)) {
      bytes.putInt(5, revision);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, () -> JunctionDetail.read(bytes));
    }
  }

  @Test
  void turnsFreshlyDecodedFittingsAgainstEachSuppliedKit() throws IOException, LoweringRefusal {
    var detail = JunctionDetail.read(fixture("post"));
    var input = signals();
    var first = JunctionForms.forms(detail, input.kit());
    assertEquals(input.lower(), first);
    input.facing = "north";
    assertThrows(LoweringRefusal.class, () -> JunctionForms.forms(detail, input.kit()));
    input.facing = "west";
    assertEquals(first, JunctionForms.forms(detail, input.kit()));
  }

  @Test
  void lowersOnlyOccupiedCellsAndTurnsTheKitPaintWithoutSupplyingDefaults()
      throws IOException, LoweringRefusal {
    var input = signals();
    var detail = JunctionDetail.read(input.files.get("solved"));
    assertEquals(34, detail.cells().size());
    assertEquals(34, detail.claims().size());
    assertEquals(0, detail.columns().get(1).top());
    assertEquals(6, detail.columns().get(1).formationTop());
    assertEquals(7, detail.columns().get(13).formationTop());
    var first = new Position(-2, 6, 0);
    var second = new Position(2, 7, 0);
    assertEquals(0, detail.part(first).turn());
    assertEquals(2, detail.part(second).turn());
    assertEquals(new Position(0, 5, -1), detail.part(second).offset());
    var forms = input.lower();
    assertEquals(34, forms.size());
    var heads =
        forms.stream()
            .map(Form.GuardedSolid.class::cast)
            .filter(solid -> solid.part().tag().equals("head"))
            .toList();
    assertEquals(List.of(first, second), heads.stream().map(solid -> solid.box().min()).toList());
    assertEquals(Map.of("facing", "west"), heads.getFirst().part().content().properties());
    assertEquals(Map.of("facing", "east"), heads.getLast().part().content().properties());
    assertEquals(SpatialClass.EDGE, heads.getLast().part().role().spatialClass());
    input.facing = "north";
    assertThrows(LoweringRefusal.class, input::lower);
    input.facing = "west";
    input.hasPart = false;
    assertThrows(LoweringRefusal.class, input::lower);
  }

  @Test
  void rejectsInvalidSparseFittingMetadataWithAValidChecksum() throws IOException {
    var bytes = fixture("post");
    reject(fixture("post").putInt(3861, 13));
    reject(fixture("post").putInt(3861, Integer.MAX_VALUE));
    reject(fixture("post").putInt(3865, 0));
    reject(fixture("post").putInt(3884, 0));
    reject(fixture("post").put(3896, (byte) 4));
    reject(fixture("post").putInt(3897, 1));
    reject(fixture("post").putInt(175, 6));
    for (int end = 3861; end < bytes.limit(); end++) {
      var cut = bytes.duplicate().limit(end);
      assertThrows(LoweringRefusal.class, () -> JunctionDetail.read(cut));
    }
  }

  @Test
  void requiresAnAirBlockUnderAnOverhangAtZeroClearance() throws IOException, LoweringRefusal {
    reject(overhang(1));
    var detail = JunctionDetail.read(overhang(2));
    assertEquals(0, detail.clearance());
    assertEquals(new Position(0, 1, -1), detail.part(new Position(-2, 2, 0)).offset());
  }

  /// Move the first signal head above the lane at (-2, 0), preserving all three position records
  /// and its offset from the origin at (-2, 1, 1).
  static ByteBuffer overhang(int height) throws IOException {
    var bytes = fixture("post").putInt(175, 0);
    bytes.putInt(938, height).putInt(2895, height).putInt(3873, height);
    bytes.putInt(3905, height - 1);
    checksum(bytes);
    return bytes;
  }

  @Test
  void lowersTheStandingOutlineAndItsGuardsOnce() throws IOException, LoweringRefusal {
    var input = new Inputs(false);
    var forms = input.lower();
    assertEquals(14, forms.size());
    var walk = assertInstanceOf(Form.GuardedSolid.class, forms.getFirst());
    assertEquals(SpatialClass.EDGE, walk.part().role().spatialClass());
    assertEquals("walk", walk.part().tag());
    assertEquals(List.of("minecraft:dirt"), walk.over());
    var upper = assertInstanceOf(Form.GuardedSolid.class, forms.get(1));
    assertEquals(new Position(-1, 1, -1), upper.box().min());
    assertEquals(List.of("minecraft:air"), upper.over());
    var lane = assertInstanceOf(Form.GuardedSolid.class, forms.get(2));
    assertEquals(SpatialClass.SURFACE, lane.part().role().spatialClass());
    assertEquals(List.of("minecraft:stone"), lane.over());
    var clear = assertInstanceOf(Form.Removal.class, forms.get(6));
    assertEquals(List.of("minecraft:oak_leaves"), clear.blocks());
    assertEquals(new Position(0, 2, -1), clear.box().min());
    var restore = assertInstanceOf(Form.GuardedSolid.class, forms.getLast());
    assertEquals(SpatialClass.EARTH, restore.part().role().spatialClass());
    assertEquals(Firmness.YIELDING, restore.part().firmness().orElseThrow());
    assertEquals("minecraft:dirt", restore.part().content().block());
    assertEquals(List.of("minecraft:stone"), restore.over());
  }

  @Test
  void withdrawalKeepsItsGuardedClearAndBothRestorations() throws IOException, LoweringRefusal {
    var forms = new Inputs(true).lower();
    assertEquals(3, forms.size());
    assertEquals(List.of("minecraft:oak_leaves"), ((Form.Removal) forms.getFirst()).blocks());
    assertEquals(List.of("minecraft:bricks"), ((Form.Removal) forms.get(1)).blocks());
    var ground = assertInstanceOf(Form.GuardedSolid.class, forms.getLast());
    assertEquals(Firmness.YIELDING, ground.part().firmness().orElseThrow());
  }

  @Test
  void refusesRestorationsBetweenClaimsOrBeyondTheLastClaim() throws IOException {
    for (int x : List.of(2, 4)) {
      var input = new Inputs(true);
      var bytes = input.files.get("solved");
      bytes.putInt(393, x);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, input::lower);
    }
  }

  @Test
  void refusesHeldClaimsOnWithdrawalButAllowsDeferredReturns() throws IOException, LoweringRefusal {
    var removed = fixture("removed");
    var extended = ByteBuffer.allocate(removed.limit() + 32);
    extended.put(removed.array(), 0, 538);
    extended.put(removed.array(), 506, 32);
    extended.putInt(0);
    extended.putInt(453, 3);
    extended.putInt(538, 4);
    extended.put(550, (byte) 0);
    reject(extended.rewind());

    for (int holding : List.of(1, 3)) {
      extended.put(550, (byte) holding);
      checksum(extended);
      var detail = JunctionDetail.read(extended);
      assertEquals(3, detail.claims().size());
      assertEquals(3, detail.cells().size());
      assertEquals(holding, detail.claims().getLast().holding());
    }
  }

  @Test
  void refusesAnIncompleteMixedOrStalePair() throws IOException {
    for (var member : List.of("solved", "formation")) {
      var input = new Inputs(false);
      input.files.remove(member);
      input.stale();
    }
    var input = new Inputs(false);
    input.files.put("formation", fixture("removed.formation"));
    input.stale();
    input = new Inputs(false);
    input.name = new Name("other");
    input.stale();
    input = new Inputs(false);
    input.road = new Name("east");
    input.stale();
    input = new Inputs(false);
    input.removed = true;
    input.stale();
    for (String member : List.of("own", "type", "kit", "roads")) {
      input = new Inputs(false);
      input.digests.put(member, digest(99));
      input.stale();
    }
    for (String setting : List.of("drive_on", "max_fill", "max_cut")) {
      input = new Inputs(false);
      input.settings.put(setting, 1L);
      input.stale();
    }
  }

  @Test
  void aDeclaredPartialTopIsBoundToItsExactKitState() throws IOException, LoweringRefusal {
    var input = new Inputs(false);
    input.kit.put("paving", "bricks");
    assertThrows(LoweringRefusal.class, input::lower);
    input.partialPaving = true;
    var paving =
        input.lower().stream()
            .map(Form.GuardedSolid.class::cast)
            .filter(solid -> solid.part().tag().equals("paving"))
            .findFirst()
            .orElseThrow();
    assertEquals(new BlockState("minecraft:stone", Map.of()), paving.part().content());
  }

  @Test
  void refusesAPlacementOutsideTheCurrentKitEvenWhenTheDigestsMatch() throws IOException {
    var input = new Inputs(false);
    input.kit.remove("paving");
    assertThrows(LoweringRefusal.class, input::lower);
    input.kit.put("paving", "dirt");
    assertThrows(LoweringRefusal.class, input::lower);
  }

  @Test
  void kitDefaultsCannotBeOverriddenByAnExtraSavedProperty() throws IOException, LoweringRefusal {
    var input = new Inputs(false);
    var saved = input.files.get("solved");
    // The first placement's target is a walk. Add an extra property to its resolved state.
    byte[] property = "\u000bwaterlogged\u0004true".getBytes(StandardCharsets.US_ASCII);
    var extended = ByteBuffer.allocate(saved.limit() + property.length);
    extended.put(saved.array(), 0, 618);
    extended.putInt(1);
    extended.put(property);
    extended.put(saved.array(), 622, saved.limit() - 622);
    checksum(extended);
    input.files.put("solved", extended.rewind());

    var detail = JunctionDetail.read(extended);
    assertEquals("true", detail.cells().getFirst().target().property("waterlogged", ""));
    var walk = assertInstanceOf(Form.GuardedSolid.class, input.lower().getFirst());
    assertEquals(new BlockState("minecraft:bricks", Map.of()), walk.part().content());
    input.walkProperties = Map.of("waterlogged", "false");
    assertThrows(LoweringRefusal.class, input::lower);
    input.walkProperties = Map.of("missing", "false");
    assertThrows(LoweringRefusal.class, input::lower);
  }

  @Test
  void refusesAllTruncationsAndChangedChecksums() throws IOException {
    var bytes = fixture("solved");
    for (int end = 0; end < bytes.limit(); end++) {
      var shortFile = bytes.duplicate().limit(end);
      assertThrows(LoweringRefusal.class, () -> JunctionDetail.read(shortFile));
    }
    bytes.put(bytes.limit() - 1, (byte) (bytes.get(bytes.limit() - 1) ^ 1));
    assertThrows(LoweringRefusal.class, () -> JunctionDetail.read(bytes));
  }

  @Test
  void rejectsDamagedRecordsWithRecomputedChecksums() throws IOException {
    for (int offset : List.of(179, 268, 560, 1412)) {
      reject(fixture("solved").putInt(offset, Integer.MAX_VALUE));
      reject(fixture("solved").putInt(offset, -1));
    }
    reject(fixture("solved").putInt(0, 0x41455244));
    reject(fixture("solved").put(4, (byte) 1));
    reject(fixture("solved").putInt(5, 1));
    reject(fixture("solved").put(26, (byte) 2));
    reject(fixture("solved").putLong(159, -1));
    reject(fixture("solved").putInt(175, 65));
    reject(fixture("solved").putInt(264, -1));
    reject(fixture("solved").putInt(284, 1));
    reject(fixture("solved").put(293, (byte) 3));
    reject(fixture("solved").put(294, (byte) 3));
    reject(fixture("solved").put(326, (byte) 0));
    reject(fixture("solved").put(358, (byte) 1));
    reject(fixture("solved").putInt(295, 2));
    reject(fixture("solved").putInt(299, 10));
    reject(fixture("solved").put(303, (byte) 1));
    reject(fixture("solved").putInt(572, 1));
    reject(fixture("solved").put(576, (byte) 1));
    reject(fixture("solved").put(1428, (byte) 2));
    reject(fixture("solved").putInt(1456, 0));
    var columns = fixture("solved");
    byte[] first = new byte[32];
    columns.get(272, first);
    columns.put(272, columns.array(), 304, 32);
    columns.put(304, first);
    reject(columns);
  }

  private static void reject(ByteBuffer bytes) {
    checksum(bytes);
    assertThrows(LoweringRefusal.class, () -> JunctionDetail.read(bytes));
  }

  private static void checksum(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
  }
}
