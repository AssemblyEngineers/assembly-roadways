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
import java.util.Optional;
import java.util.Set;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail;
import roadways.RoadForms;
import urban_infrastructure.HostSlots;
import urban_infrastructure.SolvedInputs;
import urban_infrastructure.SolvedLine;
import urban_infrastructure.authoring.SolvedWriter;

/// Check the old history companions and the new host independently of the solver.
final class RoadFilesTest {
  private static ByteBuffer fixture(String name) throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v1", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
  }

  @Test
  void readsTheCompleteVersionOneSet() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(fixture("detail"));
    var solved = fixture("solved");
    RoadFiles.verifyHistory(detail, solved, fixture("formation"));
    assertEquals("lane", detail.name().text());
    assertEquals(2, detail.stations().size());
    assertArrayEquals(new int[0], detail.cornerStations());
    assertEquals(6, detail.columns().size());
    assertEquals(6, detail.claims().size());
    assertEquals(1, detail.slots().size());
    var stale = assertThrows(LoweringRefusal.class, () -> HostSlots.read(solved));
    assertEquals("stale_solution", stale.getMessage());
    assertEquals(
        "stale_solution",
        assertThrows(
                LoweringRefusal.class, () -> RoadFiles.verify(detail, solved, fixture("formation")))
            .getMessage());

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

  private static ByteBuffer current(String name) throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v5/road", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
  }

  @Test
  void checksUnobservedDeclarationsAgainstTheType() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(current("detail"));
    var curb = RoadMembers.strip("curb", 1, 1);
    var drive = RoadMembers.remainder("lanes", 0);
    RoadStrips.requireSlots(detail, RoadMembers.type(drive, curb));
    var extra = RoadMembers.strip("walk", 2, 1);
    assertThrows(
        LoweringRefusal.class,
        () -> RoadStrips.requireSlots(detail, RoadMembers.type(drive, curb, extra)));
    assertThrows(
        LoweringRefusal.class, () -> RoadStrips.requireSlots(detail, RoadMembers.type(drive)));
  }

  @Test
  void readsAndRewritesTheVersionFiveHost() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(current("detail"));
    var solved = current("solved");
    var formation = fixture("formation");
    RoadFiles.verify(detail, solved, formation);
    var host = HostSlots.read(solved);
    assertEquals(List.of(new Slot(new Name("curb"), 0, 1, 1)), host.slots());
    assertEquals(List.of(), host.points(0));
    assertEquals(List.of(), host.line().sweep().slots());
    assertEquals(List.of(), host.line().sweep().keys().getFirst().sections());
    assertEquals(6, host.cells().size());
    assertEquals(List.of(), host.cleared());
    assertEquals(
        List.of(
            new Box(new Position(0, 0, 0), new Position(1, 0, 0)),
            new Box(new Position(0, 0, 1), new Position(1, 0, 1))),
        host.lanes().orElseThrow());

    var inputs =
        new SolvedInputs(new Name("road"), ByteBuffer.wrap(detail.roadDigest()))
            .with(new Name("type"), ByteBuffer.wrap(detail.typeDigest()))
            .with(new Name("kit"), ByteBuffer.wrap(detail.kitDigest()));
    var lanes =
        Set.of(
            new Position(0, 0, 0),
            new Position(1, 0, 0),
            new Position(0, 0, 1),
            new Position(1, 0, 1));
    var line = SolvedWriter.withLanes(host.line(), lanes);
    assertEquals(solved, SolvedWriter.write(1, inputs, formation, line, host.cells()));
  }

  @Test
  void readsTheFinishedCurbPlacesWithoutAddingBlocks() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(current("slots/detail"));
    var solved = current("slots/solved");
    var formation = fixture("formation");
    RoadFiles.verify(detail, solved, formation);
    var host = HostSlots.read(solved);
    assertEquals(2, host.points(0).size());
    for (int i = 0; i < 2; i++) {
      var point = host.points(0).get(i);
      assertEquals(i, point.station());
      assertEquals(new Position(i, 1, -1), point.at());
      assertEquals(Side.EAST, point.facing());
    }
    var inputs =
        new SolvedInputs(new Name("road"), ByteBuffer.wrap(detail.roadDigest()))
            .with(new Name("type"), ByteBuffer.wrap(detail.typeDigest()))
            .with(new Name("kit"), ByteBuffer.wrap(detail.kitDigest()));
    assertEquals(solved, SolvedWriter.write(1, inputs, formation, host.line(), host.cells()));
    assertEquals(6, host.cells().size());
    assertEquals(List.of(), host.line().sweep().slots());
    var forms = RoadForms.forms(detail);
    assertEquals(7, forms.size());
    var sweep = (Form.Sweep) forms.getLast();
    assertEquals(List.of(new Slot(new Name("curb"), 0, 0, 1)), sweep.slots());
    assertEquals(List.of(), sweep.profile());
    assertEquals(List.of(), sweep.keys());
  }

  @Test
  void refusesAChangedHostPointWithRepairedBindings() throws IOException, LoweringRefusal {
    for (int offset : List.of(291, 295, 299, 300)) {
      var detail = current("slots/detail");
      var solved = current("slots/solved");
      solved.put(offset, (byte) (solved.get(offset) ^ 1));
      checksum(solved);
      detail.put(173, RoadFiles.digest(solved));
      checksum(detail);
      var road = RoadDetail.read(detail);
      assertThrows(
          LoweringRefusal.class, () -> RoadFiles.verify(road, solved, fixture("formation")));
    }
  }

  @Test
  void rejectsPointsAboveTheWrongSurfaceOrAtTheWrongStation() throws IOException {
    for (int offset : List.of(1029, 1033, 1037, 1041)) {
      var detail = current("slots/detail");
      detail.put(offset, (byte) (detail.get(offset) ^ 1));
      checksum(detail);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(detail));
    }
  }

  @Test
  void distinguishesEmptyLanesFromAnUndeclaredRoadway() throws IOException, LoweringRefusal {
    var host = HostSlots.read(current("solved"));
    var line = host.line();
    var unknown =
        new SolvedLine(
            2, 0, 1, line.sweep(), line.slots(), line.pointLists(), List.of(), Optional.empty());
    var inputs = new SolvedInputs(new Name("road"), ByteBuffer.allocate(32));
    var unreported = HostSlots.read(SolvedWriter.write(1, inputs, null, unknown, List.of()));
    assertEquals(Optional.empty(), unreported.lanes());

    var empty = SolvedWriter.withLanes(unknown, Set.of());
    var lost = HostSlots.read(SolvedWriter.write(1, inputs, null, empty, List.of()));
    assertEquals(Optional.of(List.of()), lost.lanes());
    assertEquals(host.slots(), lost.slots());
    assertEquals(List.of(), lost.points(0));
    assertEquals(List.of(), lost.cells());
    assertEquals(List.of(lost.line().sweep()), lost.forms());
  }

  @Test
  void refusesTwoDrivenHeightsForTheSameColumn() throws IOException, LoweringRefusal {
    var line = HostSlots.read(current("solved")).line();
    var stacked = Set.of(new Position(0, 0, 0), new Position(0, 1, 0));
    assertThrows(IllegalArgumentException.class, () -> SolvedWriter.withLanes(line, stacked));
  }

  @Test
  void refusesAnIncorrectLaneEvenWithRepairedBindings() throws IOException, LoweringRefusal {
    var solved = current("solved");
    var detail = current("detail");
    // Raise the first run by one without changing the actual cells.
    solved.putInt(309, 1);
    checksum(solved);
    detail.put(173, RoadFiles.digest(solved));
    checksum(detail);
    var road = RoadDetail.read(detail);
    var error =
        assertThrows(
            LoweringRefusal.class, () -> RoadFiles.verify(road, solved, fixture("formation")));
    assertEquals(
        "The host lane differs from the road at Position[x=0, y=1, z=0].", error.getMessage());
  }

  @Test
  void rejectsDamagedLegacyHeadersEvenWithARepairedDetailDigest()
      throws IOException, LoweringRefusal {
    for (int offset : List.of(0, 8, 14, 55, 139)) {
      var solved = fixture("solved");
      var detail = fixture("detail");
      solved.put(offset, (byte) (solved.get(offset) ^ 1));
      checksum(solved);
      detail.put(173, RoadFiles.digest(solved));
      checksum(detail);
      var road = RoadDetail.read(detail);
      assertThrows(
          LoweringRefusal.class, () -> RoadFiles.verifyHistory(road, solved, fixture("formation")));
    }
  }

  @Test
  void unknownHostVersionRequiresRecovery() throws IOException, LoweringRefusal {
    var solved = fixture("solved");
    var detail = fixture("detail");
    solved.put(4, (byte) 3);
    checksum(solved);
    detail.put(173, RoadFiles.digest(solved));
    checksum(detail);
    var road = RoadDetail.read(detail);
    var error =
        assertThrows(
            LoweringRefusal.class,
            () -> RoadFiles.verifyHistory(road, solved, fixture("formation")));
    assertEquals(
        "The saved host is unsupported or damaged. Restore the matching solution and ground files.",
        error.getMessage());
  }

  private static ByteBuffer versionTwo() throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v2/road/detail.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
  }

  @Test
  void readsVersionTwoWithTheSameCompanionsAndForms() throws IOException, LoweringRefusal {
    var detail = RoadDetail.read(versionTwo());
    RoadFiles.verifyHistory(detail, fixture("solved"), fixture("formation"));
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
    for (int revision = 1; revision <= 10; revision++) {
      bytes.putInt(5, revision);
      checksum(bytes);
      assertEquals(6, RoadDetail.read(bytes).columns().size());
    }
    for (int revision : List.of(0, 11, RoadDetail.REVISION, RoadDetail.REVISION + 1)) {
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
      RoadFiles.verifyHistory(detail, fixture("solved"), fixture("formation"));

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
