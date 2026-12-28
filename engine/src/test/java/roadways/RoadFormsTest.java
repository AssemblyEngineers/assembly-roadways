package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Apply the current revision to the two-station fixture and check its exact projection.
final class RoadFormsTest {
  private static ByteBuffer fixture() throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v2/road/detail.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    bytes.putInt(5, RoadDetail.REVISION);
    return bytes;
  }

  private static RoadDetail read(ByteBuffer bytes) throws LoweringRefusal {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
    return RoadDetail.read(bytes);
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
    assertEquals(RoadForms.forms(read(fixture())), RoadForms.forms(detail));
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
    assertEquals(12, forms.size());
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
    assertEquals(9, RoadForms.forms(read(bytes)).size());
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
}
