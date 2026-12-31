package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.JunctionDetail;
import roadways.authoring.RoadHistory.Survey;
import roadways.authoring.RoadWriter.Write;

/// Compare the writer with the independent format examples and verify both members as a unit.
final class JunctionFilesTest {
  private static final Name MEETING = new Name("meeting");
  private static final Name WEST = new Name("west");
  private static final Position CENTER = new Position(0, 0, 0);
  private static final BlockState AIR = block("air");
  private static final BlockState DIRT = block("dirt");
  private static final BlockState STONE = block("stone");
  private static final BlockState LEAVES =
      new BlockState("minecraft:oak_leaves", Map.of("distance", "1"));
  private static final Map<String, BlockState> ROLES =
      Map.of("walk", block("bricks"), "paving", STONE, "curb", block("smooth_stone"));

  private static BlockState block(String id) {
    return new BlockState("minecraft:" + id, Map.of());
  }

  private static ByteBuffer fixture(String name) throws IOException {
    String hex =
        Files.readString(
            Path.of(
                "../docs/fixtures",
                name.contains("formation") ? name.startsWith("post") ? "v2" : "v1" : "v3",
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

  private static <T> T view(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (proxy, method, args) -> read.apply(method.getName(), args)));
  }

  /// Expose only declared reads. A proposal must never look up its own old formation.
  private static Element element(
      boolean removed, long limit, ByteBuffer kitDigest, Map<String, BlockState> roles) {
    return element(removed, limit, kitDigest, roles, List.of(WEST));
  }

  private static Element element(
      boolean removed,
      long limit,
      ByteBuffer kitDigest,
      Map<String, BlockState> roles,
      List<Name> roads) {
    var kit =
        view(
            Kit.class,
            (method, args) -> {
              var role = ((Name) args[0]).text();
              return switch (method) {
                case "hasRole" -> roles.containsKey(role);
                case "role" -> roles.get(role);
                default -> throw new AssertionError(method);
              };
            });
    return view(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> MEETING;
              case "digest" -> digest(removed ? 5 : 1);
              case "digestOf" -> digest(args.length == 1 ? 2 : 4 + (int) args[1]);
              case "dataFileDigest" -> {
                assertEquals(new Name("kit"), args[0]);
                yield kitDigest;
              }
              case "kitOrDefault" -> kit;
              case "count" -> roads.size();
              case "element" -> roads.get((int) args[1]);
              case "integers" -> List.of(0L, 0L, 0L);
              case "has" -> removed;
              case "choice" -> 1;
              case "setting" -> {
                var setting = ((Name) args[0]).text();
                yield view(
                    Setting.class,
                    (read, ignored) ->
                        switch (read) {
                          case "choiceOrDefault" -> 0;
                          case "integerOrDefault" -> setting.equals("max_fill") ? limit : 8L;
                          default -> throw new AssertionError(read);
                        });
              }
              default -> throw new AssertionError(method);
            });
  }

  private static JunctionOutline outline(boolean plain) {
    var line = List.of(new Position(-2, 0, 0), new Position(2, 0, 0));
    var road = RoadMembers.element("west", Map.of("line", line, "width", 3L));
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
                    new Name(plain ? "surface" : "walk"))),
            RoadMembers.strip(
                Map.of(
                    "name",
                    new Name("lane"),
                    "use",
                    0,
                    "width",
                    1L,
                    "paint",
                    new Name(plain ? "asphalt" : "paving"))),
            RoadMembers.strip(
                Map.of(
                    "name", new Name("curb"), "use", 1, "width", 1L, "paint", new Name("curb"))));
    var deck = RoadDeck.lay(road, type);
    var bounds = new Box(new Position(-8, -4, -8), new Position(8, 8, 8));
    return JunctionOutline.lay(MEETING, CENTER, List.of(WEST), 0, List.of(deck), bounds, 4);
  }

  /// Build the standing answer from the actual outline, in plan order rather than wire order.
  private static ByteBuffer standing(
      long limit, ByteBuffer kitDigest, Map<String, BlockState> roles)
      throws IOException, LoweringRefusal {
    var outline = outline(roles.containsKey("surface"));
    var surveys = new HashMap<Position, Survey>();
    var edits = new HashMap<Position, Write>();
    for (var column : outline.columns()) {
      var at = column.at();
      surveys.put(at, new Survey(0, false));
      String role = column.strip().paint().text();
      var predecessor = at.equals(new Position(-1, 0, 0)) ? STONE : DIRT;
      edits.put(at, new Write(0, role, predecessor, roles.get(role)));
      if (column.top() > at.y()) {
        edits.put(new Position(at.x(), 1, at.z()), new Write(0, role, AIR, roles.get(role)));
      }
    }
    edits.put(new Position(0, 2, -1), new Write(1, "clear", LEAVES, AIR));
    edits.put(new Position(3, 0, 0), new Write(2, "restore", STONE, DIRT));
    var formation = fixture("formation");
    return JunctionWriter.write(
        element(false, limit, kitDigest, roles),
        outline,
        RoadFiles.settings(0, limit, 8, 4),
        formation,
        surveys,
        edits,
        Formation.decode(formation).claims());
  }

  @Test
  void writesEveryStandingByteAndChecksTheOriginalsAndPins() throws IOException, LoweringRefusal {
    var payload = standing(6, digest(3), ROLES);
    assertEquals(fixture("solved"), payload);
    var detail = JunctionDetail.read(payload);
    assertEquals(CENTER, detail.center());
    assertEquals(1, detail.radius());
    assertEquals(List.of(WEST), detail.roads());
    assertEquals(9, detail.columns().size());
    assertEquals(1, detail.columns().getFirst().top());
    assertEquals(
        List.of(0, 1, 0, 0, 1, 0, 0, 1, 0),
        detail.columns().stream().map(JunctionDetail.Column::headroom).toList());
    assertEquals(0, detail.columns().getFirst().ground());
    assertFalse(detail.columns().getFirst().water());
    assertEquals(12, detail.claims().size());
    assertEquals(LEAVES, detail.cells().get(6).predecessor());
    var verified = JunctionFiles.verify(detail, fixture("formation"));
    assertEquals(6, verified.rows().getFirst().clearAbove());
    assertEquals(5, verified.rows().get(1).clearAbove());
    assertTrue(verified.openings().isEmpty());
  }

  @Test
  void eachSparsePartCellContributesToItsPinAndHasAnOriginal() throws IOException, LoweringRefusal {
    var detail = JunctionDetail.read(fixture("post"));
    var formation = JunctionFiles.verify(detail, fixture("post.formation"));
    assertEquals(15, formation.rows().size());
    assertEquals(23, formation.claims().size());
    assertEquals(11, formation.rows().get(1).clearAbove());
    assertEquals(12, formation.rows().get(13).clearAbove());
    assertEquals(0, detail.columns().get(13).top());
    assertEquals(7, detail.columns().get(13).formationTop());
    assertEquals(34, detail.claims().size());
    assertNull(detail.part(new Position(2, 1, 0)));
    assertEquals(
        AIR,
        detail.claims().stream()
            .filter(claim -> claim.at().equals(new Position(2, 7, 0)))
            .findFirst()
            .orElseThrow()
            .original());
    assertTrue(
        detail.claims().stream().noneMatch(claim -> claim.at().equals(new Position(2, 1, 0))));
  }

  @Test
  void bindsBothRoadsInDesignOrderAndUsesEachColumnSource() throws IOException, LoweringRefusal {
    var roadNames = List.of(WEST, new Name("south"));
    var type =
        RoadMembers.type(
            RoadMembers.strip(
                Map.of("name", new Name("lane"), "use", 0, "paint", new Name("paving"))));
    var west =
        RoadDeck.lay(
            RoadMembers.element(
                "west",
                Map.of(
                    "width", 1L, "line", List.of(new Position(-8, 0, 0), new Position(8, 0, 0)))),
            type);
    var south =
        RoadDeck.lay(
            RoadMembers.element(
                "south",
                Map.of(
                    "width", 1L, "line", List.of(new Position(0, 0, -8), new Position(0, 0, 8)))),
            type);
    var bounds = new Box(new Position(-8, -4, -8), new Position(8, 8, 8));
    var outline =
        JunctionOutline.lay(MEETING, CENTER, roadNames, 0, List.of(south, west), bounds, 4);

    var edits = new HashMap<Position, Write>();
    var surveys = new HashMap<Position, Survey>();
    var builder = Formation.builder();
    for (var column : outline.columns()) {
      var at = column.at();
      edits.put(at, new Write(0, "paving", DIRT, STONE));
      surveys.put(at, new Survey(0, false));
      builder.column((int) at.x(), (int) at.z(), -1, 5);
    }
    var formation = new ByteArrayOutputStream();
    builder.writeTo(formation);
    var payload =
        JunctionWriter.write(
            element(false, 6, digest(3), ROLES, roadNames),
            outline,
            RoadFiles.settings(0, 6, 8, 4),
            ByteBuffer.wrap(formation.toByteArray()),
            surveys,
            edits,
            List.of());

    var saved = JunctionDetail.read(payload);
    assertEquals(roadNames, saved.roads());
    assertArrayEquals(digest(4).array(), saved.roadDigest(0));
    assertArrayEquals(digest(5).array(), saved.roadDigest(1));
    assertTrue(saved.columns().stream().anyMatch(column -> column.road().equals(WEST)));
    assertTrue(saved.columns().stream().anyMatch(column -> column.road().equals(south.name())));
    assertThrows(
        LoweringRefusal.class,
        () -> saved.requireInputs(element(false, 6, digest(3), ROLES, roadNames.reversed())));
  }

  @Test
  void writesTheWithdrawalWithoutAnOutlineOrPin() throws IOException, LoweringRefusal {
    var formation = fixture("removed.formation");
    var edits =
        Map.of(
            new Position(0, 2, 0), new Write(1, "clear", LEAVES, AIR),
            new Position(1, 1, 0), new Write(2, "restore", block("bricks"), AIR),
            new Position(3, 0, 0), new Write(2, "restore", STONE, DIRT));
    var payload =
        JunctionWriter.write(
            element(true, 6, digest(3), ROLES),
            null,
            RoadFiles.settings(0, 6, 8, 4),
            formation,
            Map.of(),
            edits,
            Formation.decode(formation).claims());
    assertEquals(fixture("removed"), payload);
    var detail = JunctionDetail.read(payload);
    assertTrue(detail.removed());
    assertNull(detail.center());
    assertEquals(List.of(), detail.columns());
    assertEquals(3, detail.claims().getFirst().holding());
    assertEquals(LEAVES, detail.claims().getFirst().original());
    assertTrue(JunctionFiles.verify(detail, formation).rows().isEmpty());
  }

  @Test
  void bindsRealKitBytesAndFullWidthGroundLimits() throws IOException, LoweringRefusal {
    var bytes = Files.readAllBytes(Path.of("../library/data/kits/plain.aekit"));
    var kit = ByteBuffer.wrap(RoadFiles.digest(ByteBuffer.wrap(bytes)));
    var roles =
        Map.of(
            "surface",
            block("bricks"),
            "asphalt",
            block("gray_concrete"),
            "curb",
            block("polished_andesite"));
    var text = new String(bytes, StandardCharsets.US_ASCII);
    roles.forEach(
        (name, state) -> assertTrue(text.contains(name + " = \"" + state.block() + "\"")));
    var detail = JunctionDetail.read(standing(Long.MAX_VALUE, kit, roles));
    assertArrayEquals(kit.array(), detail.kitDigest());
    assertEquals(Long.MAX_VALUE, detail.maxFill());
    detail.requireInputs(element(false, Long.MAX_VALUE, kit, roles));
    bytes[0] ^= 1;
    var changed = ByteBuffer.wrap(RoadFiles.digest(ByteBuffer.wrap(bytes)));
    assertThrows(
        LoweringRefusal.class,
        () -> detail.requireInputs(element(false, Long.MAX_VALUE, changed, roles)));
  }

  @Test
  void refusesAnotherFormationAndAChangedSettingsDigest() throws IOException, LoweringRefusal {
    var solved = fixture("solved");
    var detail = JunctionDetail.read(solved);
    assertThrows(
        LoweringRefusal.class, () -> JunctionFiles.verify(detail, fixture("removed.formation")));
    solved.put(123, (byte) (solved.get(123) ^ 1));
    checksum(solved);
    var damaged = JunctionDetail.read(solved);
    assertThrows(LoweringRefusal.class, () -> JunctionFiles.verify(damaged, fixture("formation")));
  }

  @Test
  void checksThePinsAndClaimsEvenWhenTheFormationDigestHasBeenReplaced()
      throws IOException, LoweringRefusal {
    for (int offset : List.of(17, 21, 25, 489)) {
      var formation = fixture("formation");
      formation.put(offset, (byte) (formation.get(offset) ^ 1));
      var solved = fixture("solved");
      solved.put(220, RoadFiles.digest(formation));
      checksum(solved);
      var detail = JunctionDetail.read(solved);
      assertThrows(LoweringRefusal.class, () -> JunctionFiles.verify(detail, formation));
    }
  }

  private static void checksum(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
  }
}
