package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail;
import roadways.RoadForms;
import urban_infrastructure.HostSlots;

/// The version 1 payloads include a real section and its slot, even though this slice only
/// publishes individual cells.
final class RoadFilesTest {
  private static ByteBuffer fixture(String name) throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v1", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
  }

  @Test
  void readsTheCompleteVersionOneSet() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(fixture("detail"));
    var solved = fixture("solved");
    RoadFiles.verify(detail, solved, fixture("formation"));
    assertEquals("lane", detail.name().text());
    assertEquals(2, detail.stations().size());
    assertArrayEquals(new int[0], detail.cornerStations());
    assertEquals(6, detail.columns().size());
    assertEquals(6, detail.claims().size());
    assertEquals(1, detail.slots().size());
    var host = HostSlots.read(solved);
    assertEquals(2, host.points(0).size());
    assertEquals(new Position(0, 1, -1), host.points(0).getFirst().at());

    List<Form> forms = RoadForms.forms(detail);
    assertEquals(6, forms.size());
    var first = (Form.GuardedSolid) forms.getFirst();
    assertEquals(List.of("minecraft:dirt"), first.over());
    assertEquals(SpatialClass.EDGE, first.part().role().spatialClass());
    assertEquals("curb", first.part().tag());
    var second = (Form.GuardedSolid) forms.get(1);
    assertEquals(SpatialClass.SURFACE, second.part().role().spatialClass());
    assertEquals("paving", second.part().tag());
  }

  private static ByteBuffer versionTwo() throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v2/road/detail.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
  }

  @Test
  void readsVersionTwoWithTheSameCompanionsAndForms() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(versionTwo());
    RoadFiles.verify(detail, fixture("solved"), fixture("formation"));
    assertArrayEquals(new int[] {0, 1}, detail.cornerStations());
    assertEquals(RoadForms.forms(RoadDetail.read(fixture("detail"))), RoadForms.forms(detail));
    detail.cornerStations()[0] = 9;
    assertArrayEquals(new int[] {0, 1}, detail.cornerStations());
  }

  @Test
  void checksCornerCountsAndOffsetsEvenWithARepairedChecksum() throws IOException {
    for (int count : List.of(-1, 0, 1, 3, 1025, Integer.MAX_VALUE)) {
      var bytes = versionTwo();
      bytes.putInt(277, count);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
    }
    for (int station : List.of(-1, 0, 2, Integer.MAX_VALUE)) {
      var bytes = versionTwo();
      bytes.putInt(285, station);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
    }
    var bytes = versionTwo();
    bytes.putInt(281, 1);
    checksum(bytes);
    assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
  }

  @Test
  void acceptsEarlierSolverRevisionsAndRefusesUnknownRevisions()
      throws IOException, LoweringRefusal {
    ByteBuffer bytes = fixture("detail");
    for (int revision = 1; revision <= RoadDetail.REVISION; revision++) {
      bytes.putInt(5, revision);
      checksum(bytes);
      assertEquals(6, RoadDetail.read(bytes).columns().size());
    }
    for (int revision : List.of(0, RoadDetail.REVISION + 1)) {
      bytes.putInt(5, revision);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
    }
  }

  @Test
  void verifiesSettingsWithFullWidthLimits() throws IOException, LoweringRefusal {
    for (long limit : List.of(1L << 32, Long.MAX_VALUE)) {
      ByteBuffer bytes = fixture("detail");
      ByteBuffer settings = RoadFiles.settings(1, limit, limit, 4);
      bytes.put(116, RoadFiles.digest(settings));
      bytes.put(148, settings.array());
      checksum(bytes);

      var detail = RoadDetail.read(bytes);
      assertEquals(limit, detail.maxFill());
      assertEquals(limit, detail.maxCut());
      assertArrayEquals(RoadFiles.digest(settings), detail.settingsDigest());
      RoadFiles.verify(detail, fixture("solved"), fixture("formation"));

      bytes.putLong(152, -1);
      checksum(bytes);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
    }
  }

  @Test
  void refusesEveryTruncationAndChangedChecksum() throws IOException {
    var bytes = fixture("detail");
    for (int end = 0; end < bytes.limit(); end++) {
      var shortFile = bytes.duplicate().limit(end);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(shortFile));
    }
    bytes.put(bytes.limit() - 1, (byte) (bytes.get(bytes.limit() - 1) ^ 1));
    assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
  }

  @Test
  void refusesBrokenReferencesEvenWithAValidChecksum() throws IOException {
    ByteBuffer bytes = fixture("detail");
    // The first column starts after the header, two stations, the step count and column count.
    int first = 285;
    int second = first + 27;
    byte[] left = new byte[27];
    bytes.get(first, left);
    bytes.put(first, bytes.array(), second, 28);
    bytes.put(first + 28, left);
    checksum(bytes);
    assertThrows(LoweringRefusal.class, () -> RoadDetail.read(bytes));
  }

  @Test
  void refusesSubstitutedCompanions() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(fixture("detail"));
    var solved = fixture("solved");
    var formation = fixture("formation");
    assertThrows(LoweringRefusal.class, () -> RoadFiles.verify(detail, formation, formation));
    assertThrows(LoweringRefusal.class, () -> RoadFiles.verify(detail, solved, solved));
  }

  private static void checksum(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
  }
}
