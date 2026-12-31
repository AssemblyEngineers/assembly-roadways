package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Check the two-station fixtures and their exact projections.
final class RoadFormsTest {
  private static ByteBuffer fixture() throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v2/road/detail.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    bytes.putInt(5, 10);
    return bytes;
  }

  private static RoadDetail read(ByteBuffer bytes) throws LoweringRefusal {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
    return RoadDetail.read(bytes);
  }

  @Test
  void checksConnectedWalkIndices() throws IOException, LoweringRefusal {
    var hex = Files.readString(Path.of("../docs/fixtures/v3/road/detail.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    var detail = read(bytes);
    assertEquals(
        List.of(new Position(0, 0, -1), new Position(1, 0, -1)),
        detail.columns().stream()
            .filter(RoadDetail.Column::connectedWalk)
            .map(RoadDetail.Column::at)
            .toList());
    assertFalse(detail.currentRevision());
    assertTrue(detail.recordsHeldClears());
    bytes.putInt(5, 13);
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 14);
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 15);
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 16);
    var current = read(bytes);
    assertTrue(current.currentRevision());
    assertEquals(
        detail.columns().stream()
            .filter(RoadDetail.Column::connectedWalk)
            .map(RoadDetail.Column::at)
            .toList(),
        current.columns().stream()
            .filter(RoadDetail.Column::connectedWalk)
            .map(RoadDetail.Column::at)
            .toList());
    for (int revision : List.of(10, 17)) {
      bytes.putInt(5, revision);
      assertThrows(LoweringRefusal.class, () -> read(bytes));
    }
    bytes.putInt(5, 13);
    int start = bytes.limit() - 12;
    for (int index : List.of(-1, 0, 1, 6)) {
      bytes.putInt(start + 4, index);
      assertThrows(LoweringRefusal.class, () -> read(bytes));
    }
    bytes.putInt(start, 3).putInt(start + 4, 0);
    assertThrows(LoweringRefusal.class, () -> read(bytes));
  }

  @Test
  void rejectsChangedBridgeInputs() throws IOException, LoweringRefusal {
    var hex = Files.readString(Path.of("../docs/fixtures/v6/road/bridge.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 14);
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 16);
    checkInputs(bytes, List.of("bridge_type", "bridge_kit"));
  }

  @Test
  void rejectsChangedTunnelAndBridgeInputs() throws IOException, LoweringRefusal {
    var hex = Files.readString(Path.of("../docs/fixtures/v7/road/detail.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 16);
    checkInputs(bytes, List.of("bridge_type", "bridge_kit", "tunnel_type", "tunnel_kit"));
    bytes.put(237, (byte) 2);
    assertThrows(LoweringRefusal.class, () -> read(bytes));
    bytes.put(237, (byte) 1).putInt(5, 13);
    assertThrows(LoweringRefusal.class, () -> read(bytes));
  }

  @Test
  void checksTheCapturedAdjoiningBridgesInOrder() throws IOException, LoweringRefusal {
    var hex = Files.readString(Path.of("../docs/fixtures/v8/road/detail.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    assertFalse(read(bytes).currentRevision());
    bytes.putInt(5, 16);
    var detail = read(bytes);
    var digests = new HashMap<String, ByteBuffer>();
    digests.put("bridges", bytes.slice(243, 64));
    int offset = bytes.limit() - 4 - detail.proposalBytes();
    for (var key : List.of("bridge_type", "bridge_kit", "tunnel_type", "tunnel_kit")) {
      digests.put(key, bytes.slice(offset, 32));
      offset += 32;
    }
    detail.requireCurrent(road(detail, digests));
    for (int size : List.of(0, 32, 64)) {
      var changed = new HashMap<>(digests);
      var replacement = ByteBuffer.allocate(size).put(bytes.slice(243, size)).flip();
      if (size == 64) {
        replacement.put(32, (byte) 0);
      }
      changed.put("bridges", replacement);
      var refusal =
          assertThrows(LoweringRefusal.class, () -> detail.requireCurrent(road(detail, changed)));
      assertEquals("stale_solution", refusal.getMessage());
    }
    for (int count : List.of(-1, 0, Integer.MAX_VALUE)) {
      bytes.putInt(239, count);
      assertThrows(LoweringRefusal.class, () -> read(bytes));
    }
  }

  /// Each selected type and kit must match the digest used by the solver.
  private static void checkInputs(ByteBuffer bytes, List<String> names) throws LoweringRefusal {
    var detail = read(bytes);
    int offset = bytes.limit() - 4 - names.size() * 32;
    var digests = new HashMap<String, ByteBuffer>();
    for (var name : names) {
      digests.put(name, bytes.slice(offset, 32));
      offset += 32;
    }
    detail.requireCurrent(road(detail, digests));
    assertThrows(LoweringRefusal.class, () -> detail.requireCurrent(road(detail, Map.of())));
    var truncated = bytes.duplicate().limit(bytes.limit() - 1);
    assertThrows(LoweringRefusal.class, () -> read(truncated));

    for (String kit : names) {
      var changed = new HashMap<>(digests);
      var replacement = ByteBuffer.allocate(32).put(digests.get(kit).duplicate()).flip();
      replacement.put(0, (byte) (replacement.get(0) ^ 1));
      changed.put(kit, replacement);
      var failure =
          assertThrows(LoweringRefusal.class, () -> detail.requireCurrent(road(detail, changed)));
      assertEquals("stale_solution", failure.getMessage());
    }
  }

  /// Present the saved road inputs and the supplied carrier digests to the lowerer.
  private static Element road(RoadDetail detail, Map<String, ByteBuffer> digests) {
    return (Element)
        Proxy.newProxyInstance(
            Element.class.getClassLoader(),
            new Class<?>[] {Element.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "name" -> detail.name();
                  case "has" -> digests.containsKey(((Name) args[0]).text());
                  case "count" -> digests.get("bridges").remaining() / 32;
                  case "digest" -> ByteBuffer.wrap(detail.roadDigest());
                  case "digestOf" ->
                      switch (((Name) args[0]).text()) {
                        case "type" -> ByteBuffer.wrap(detail.typeDigest());
                        case "bridges" -> digests.get("bridges").slice((int) args[1] * 32, 32);
                        case "bridge_type", "tunnel_type" -> digests.get(((Name) args[0]).text());
                        default -> throw new AssertionError(args[0]);
                      };
                  case "dataFileDigest" ->
                      switch (((Name) args[0]).text()) {
                        case "kit" -> ByteBuffer.wrap(detail.kitDigest());
                        case "solved" -> ByteBuffer.wrap(detail.solvedDigest());
                        case "formation" -> ByteBuffer.wrap(detail.formationDigest());
                        case "bridge_kit", "tunnel_kit" -> digests.get(((Name) args[0]).text());
                        default -> throw new AssertionError(args[0]);
                      };
                  case "positions" ->
                      Collections.nCopies(
                          detail.cornerStations().length, detail.stations().getFirst().at());
                  case "setting" -> setting(detail, (Name) args[0]);
                  default -> throw new AssertionError(method);
                });
  }

  private static Setting setting(RoadDetail detail, Name name) {
    return (Setting)
        Proxy.newProxyInstance(
            Setting.class.getClassLoader(),
            new Class<?>[] {Setting.class},
            (_, method, _) ->
                switch (name.text()) {
                  case "drive_on" -> detail.driveOn();
                  case "max_fill" -> detail.maxFill();
                  case "max_cut" -> detail.maxCut();
                  default -> throw new AssertionError(method);
                });
  }

  /// Replace just the slots in the two-station fixture with empty declarations.
  private static ByteBuffer slots(String... names) throws IOException {
    var bytes = fixture();
    var result = ByteBuffer.allocate(bytes.limit() + 64);
    result.put(bytes.limit(bytes.limit() - 51));
    result.putInt(names.length);
    for (String name : names) {
      result.put((byte) name.length());
      result.put(name.getBytes(StandardCharsets.US_ASCII));
      result.putInt(0);
    }
    result.putInt(0);
    return result.flip();
  }

  @Test
  void retainsAnEmptySlotWithoutAColumnOrExtraForm() throws IOException, LoweringRefusal {
    var detail = read(slots("curb", "walk"));
    assertEquals("walk", detail.slots().get(1).name().text());
    assertEquals(List.of(), detail.slots().get(1).points());
    var forms = RoadForms.forms(read(fixture()));
    assertInstanceOf(Form.Sweep.class, forms.getLast());
    assertEquals(forms.subList(0, forms.size() - 1), RoadForms.forms(detail));
  }

  @Test
  void refusesMissingObservedStripsDriveNamesAndBadOrder() throws IOException {
    for (var names :
        List.of(
            List.of("walk"),
            List.of("curb", "lanes"),
            List.of("curb", "curb"),
            List.of("walk", "curb"))) {
      var bytes = slots(names.toArray(String[]::new));
      assertThrows(LoweringRefusal.class, () -> read(bytes));
    }
  }

  @Test
  void refusesAPlaceOnAnUnobservedStrip() throws IOException {
    var bytes = slots("curb", "walk");
    bytes.position(bytes.limit() - 8);
    bytes.limit(bytes.capacity());
    // A point above a real curb cannot belong to the absent walk.
    bytes.putInt(1).putInt(0).putInt(0).putInt(-1).putInt(1).put((byte) 1).putInt(0);
    bytes.flip();
    assertThrows(LoweringRefusal.class, () -> read(bytes));
  }

  @Test
  void refusesADeclarationOnAWithdrawnRoad() throws IOException {
    var bytes = fixture();
    bytes.put(19, (byte) 1);
    bytes.position(237);
    for (int i = 0; i < 6; i++) {
      bytes.putInt(0);
    }
    bytes.putInt(1).put((byte) 4).putInt(0x77616c6b).putInt(0).putInt(0);
    bytes.flip();
    assertThrows(LoweringRefusal.class, () -> read(bytes));
  }

  @Test
  void emitsOnlyHangingBasesAndSplitsReasons() throws IOException, LoweringRefusal {
    var bytes = fixture();
    bytes.putInt(253, Integer.MIN_VALUE);
    bytes.put(257, (byte) 1);
    bytes.put(275, (byte) 2);
    var forms = RoadForms.forms(read(bytes));
    assertEquals(13, forms.size());
    assertInstanceOf(Form.Sweep.class, forms.getLast());
    for (int i = 0; i < 6; i++) {
      var at = new Position(i / 3, 0, i % 3 - 1);
      assertEquals(new Form.Span(new Box(at, at), "station " + i / 3), forms.get(6 + i));
    }

    bytes.put(257, (byte) 2);
    forms = RoadForms.forms(read(bytes));
    for (var form : forms.subList(6, 12)) {
      assertEquals("stations 0 to 1", ((Form.Span) form).label());
    }

    bytes.put(275, (byte) 0);
    assertEquals(10, RoadForms.forms(read(bytes)).size());
  }

  @Test
  void refusesWrongSupportEvenWithAValidChecksum() throws IOException {
    for (int support : List.of(1, 3, 4)) {
      var bytes = fixture();
      bytes.put(257, (byte) support);
      assertThrows(LoweringRefusal.class, () -> read(bytes));
    }
    var bytes = fixture();
    bytes.putInt(253, Integer.MIN_VALUE);
    assertThrows(LoweringRefusal.class, () -> read(bytes));
    bytes.put(257, (byte) 1);
    bytes.putInt(5, 7);
    assertThrows(LoweringRefusal.class, () -> read(bytes));
  }

  private static ByteBuffer withPlaces() throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v5/road/slots/detail.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
  }

  @Test
  void refusesWalkPlacesWithoutWinningDriveColumns() throws IOException, LoweringRefusal {
    var source = withPlaces();
    for (int offset : List.of(313, 340, 368, 396, 423, 451)) {
      source.put(offset, (byte) 2);
    }
    var bytes = ByteBuffer.allocate(source.limit() + 10);
    bytes.put(source.limit(source.limit() - 4));
    bytes.putInt(1013, 2);
    bytes.put((byte) 5).put("lanes".getBytes(StandardCharsets.US_ASCII)).putInt(0);
    bytes.putInt(0).flip();
    var failure = assertThrows(LoweringRefusal.class, () -> read(bytes));
    assertEquals(RoadWire.broken("slot point").getMessage(), failure.getMessage());

    // Keep both names and make just the first point list empty.
    bytes.position(1026);
    bytes.putInt(1022, 0);
    bytes.put((byte) 5).put("lanes".getBytes(StandardCharsets.US_ASCII)).putInt(0);
    bytes.putInt(0).flip();
    assertEquals(2, read(bytes).slots().size());
  }

  @Test
  void refusesAPointAtAGuardedClearOrRestorationOfAir() throws IOException {
    for (int action : List.of(1, 2)) {
      var source = withPlaces();
      var bytes = ByteBuffer.allocate(source.limit() + 128);
      bytes.put(source.limit(524));
      bytes.putInt(463, 7);
      bytes.putInt(0).putInt(-1).putInt(1).put((byte) action);
      for (String token :
          List.of(action == 1 ? "clear" : "restore", "minecraft:grass", "minecraft:air")) {
        bytes.put((byte) token.length()).put(token.getBytes(StandardCharsets.US_ASCII));
        if (token.startsWith("minecraft:")) {
          bytes.putInt(0);
        }
      }
      if (action == 2) {
        // The restoration requires a giving-back claim for the original air.
        int claims = bytes.position() + 817 - 524;
        bytes.put(source.limit(853));
        bytes.putInt(claims, 7);
        bytes.putInt(0).putInt(-1).putInt(1).put((byte) 1);
        bytes.put((byte) 13).put("minecraft:air".getBytes(StandardCharsets.US_ASCII)).putInt(0);
      }
      bytes.put(source.limit(source.capacity())).flip();
      var failure = assertThrows(LoweringRefusal.class, () -> read(bytes));
      assertEquals(RoadWire.broken("slot point").getMessage(), failure.getMessage());
    }
  }
}
