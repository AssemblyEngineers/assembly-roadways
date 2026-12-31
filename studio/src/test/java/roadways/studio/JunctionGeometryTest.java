package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.zip.CRC32;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.junit.jupiter.api.Test;

/// Check the crossing suggestion separately from the worker's accepted core.
class JunctionGeometryTest {
  private static RoadLine line(String name, String points) {
    var block = Design.blocks("road " + name + " { line = [" + points + "] }").getFirst();
    return RoadLine.of(block).orElseThrow();
  }

  private static RoadLine deck(String name, int width, String points) {
    var text = "road " + name + " { width = " + width + " line = [" + points + "] }";
    return RoadLine.of(Design.blocks(text).getFirst()).orElseThrow();
  }

  @Test
  void suggestsTheLowerStationForAdjoiningEndsInEitherOrderAndDirection() throws Exception {
    for (boolean horizontal : List.of(true, false)) {
      var start = horizontal ? "[-25, 64, 0]" : "[0, 64, -25]";
      var end = horizontal ? "[25, 64, 0]" : "[0, 64, 25]";
      var next = horizontal ? "[1, 64, 0]" : "[0, 64, 1]";
      var origin = "[0, 64, 0]";
      for (var before : List.of(start + ", " + origin, origin + ", " + start)) {
        for (var after : List.of(next + ", " + end, end + ", " + next)) {
          var first = deck("short", 3, before);
          var second = deck("touching", 3, after);
          var expected = Optional.of(new Coordinate(0, 64, 0));
          assertEquals(expected, RoadLine.crossing(List.of(first, second)));
          assertEquals(expected, RoadLine.crossing(List.of(second, first)));
        }
      }
    }
  }

  @Test
  void usesTheTransverseContactAtASplitThroughRoad() throws Exception {
    var west = deck("west", 7, "[-40, 64, 0], [0, 64, 0]");
    var stem = deck("stem", 3, "[0, 64, 40], [0, 64, 4]");
    var expected = Optional.of(new Coordinate(0, 64, 3));
    for (int start : List.of(0, 1)) {
      var east = deck("east", 7, "[" + start + ", 64, 0], [40, 64, 0]");
      for (var roads :
          List.of(
              List.of(west, east, stem),
              List.of(west, stem, east),
              List.of(east, west, stem),
              List.of(east, stem, west),
              List.of(stem, west, east),
              List.of(stem, east, west))) {
        assertEquals(expected, RoadLine.crossing(roads));
      }
    }
  }

  @Test
  void keepsNeighboringProjectionsWithoutASeamAmbiguous() throws Exception {
    var across = deck("across", 7, "[-40, 64, 0], [40, 64, 0]");
    var loop = deck("loop", 1, "[0, 64, 4], [0, 64, 40], [1, 64, 40], [1, 64, 4]");
    assertTrue(RoadLine.crossing(List.of(across, loop)).isEmpty());
    assertTrue(RoadLine.crossing(List.of(loop, across)).isEmpty());
  }

  @Test
  void leavesParallelStretchesAndSeparateSeamsForManualPlacement() throws Exception {
    var west = deck("west", 3, "[-25, 64, 0], [0, 64, 0]");
    var parallel = deck("parallel", 3, "[-25, 64, 3], [0, 64, 3]");
    var overlap = deck("overlap", 3, "[-1, 64, 0], [25, 64, 0]");
    var offset = deck("offset", 3, "[1, 64, 1], [25, 64, 1]");
    var loop =
        deck(
            "loop",
            3,
            "[1, 64, 0], [25, 64, 0], [25, 64, 10], [-35, 64, 10], [-35, 64, 0], [-26, 64, 0]");
    for (var other : List.of(parallel, overlap, offset, loop)) {
      assertTrue(RoadLine.crossing(List.of(west, other)).isEmpty());
      assertTrue(RoadLine.crossing(List.of(other, west)).isEmpty());
    }
  }

  @Test
  void findsTheSideContactOfAPathEndingAtTheWideDeck() throws Exception {
    var divided = deck("divided", 7, "[-40, 64, 0], [40, 64, 0]");
    var branch = deck("branch", 3, "[0, 64, 4], [0, 64, 40]");
    var expected = Optional.of(new Coordinate(0, 64, 3));
    assertEquals(expected, RoadLine.crossing(List.of(divided, branch)));
    assertEquals(expected, RoadLine.crossing(List.of(branch, divided)));
    var split = deck("divided", 7, "[-40, 64, 0], [-1, 64, 0], [40, 64, 0]");
    assertEquals(expected, RoadLine.crossing(List.of(split, branch)));
    assertEquals(expected, RoadLine.crossing(List.of(branch, split)));
    var rising = deck("rising", 3, "[0, 64, 4], [0, 64, 40], [0, 65, 80]");
    assertEquals(expected, RoadLine.crossing(List.of(divided, rising)));
    assertEquals(expected, RoadLine.crossing(List.of(rising, divided)));
    var uncertain = deck("uncertain", 3, "[0, 64, 4], [0, 65, 40]");
    assertTrue(RoadLine.crossing(List.of(divided, uncertain)).isEmpty());
    assertTrue(RoadLine.crossing(List.of(uncertain, divided)).isEmpty());
    var detached = deck("detached", 3, "[0, 64, 5], [0, 64, 40]");
    assertTrue(RoadLine.crossing(List.of(divided, detached)).isEmpty());
    var raised = deck("raised", 3, "[0, 80, 4], [0, 80, 40]");
    assertTrue(RoadLine.crossing(List.of(divided, raised)).isEmpty());
  }

  @Test
  void leavesTheLoopAmbiguousWhenOnlyOneMeetingCrossesTheCenterLine() throws Exception {
    var across = deck("across", 5, "[-40, 64, 0], [40, 64, 0]");
    var loop =
        deck(
            "loop",
            1,
            "[0, 64, -3], [0, 64, -20], [20, 64, -20], [20, 64, 20], [0, 64, 20], [0, 64, 3]");
    assertTrue(RoadLine.crossing(List.of(across, loop)).isEmpty());
    assertTrue(RoadLine.crossing(List.of(loop, across)).isEmpty());
    var clear = deck("clear", 1, "[0, 64, -4], [0, 64, -20], [20, 64, -20], [20, 64, 20]");
    assertEquals(Optional.of(new Coordinate(20, 64, 0)), RoadLine.crossing(List.of(across, clear)));
  }

  @Test
  void ignoresAnElevatedOverlapWhenAnotherSegmentCrossesAtGrade() throws Exception {
    var west = deck("west", 5, "[-20, 65, 0], [40, 65, 0]");
    var bridge =
        deck("bridge", 3, "[-10, 80, 0], [0, 80, 0], [0, 80, 20], [20, 65, 20], [20, 65, -20]");
    var expected = Optional.of(new Coordinate(20, 65, 0));
    assertEquals(expected, RoadLine.crossing(List.of(west, bridge)));
    assertEquals(expected, RoadLine.crossing(List.of(bridge, west)));
  }

  @Test
  void countsSharedEndpointsOnceAndChecksEveryPickedRoad() throws Exception {
    var west = line("west", "[-10, 5, 0], [0, 5, 0], [10, 5, 0]");
    var south = line("south", "[0, 5, 10], [0, 5, 0]");
    var bend = line("bend", "[6, 5, 6], [-6, 5, -6]");
    var offset = line("offset", "[2, 5, -10], [2, 5, 10]");
    assertEquals(
        Optional.of(new Coordinate(0, 5, 0)), RoadLine.crossing(List.of(west, south, bend)));
    assertTrue(RoadLine.crossing(List.of(west, south, offset)).isEmpty());
    assertTrue(RoadLine.crossing(List.of(west)).isEmpty());
  }

  @Test
  void verifiesTheUnroundedMeetingInEveryRoadOrder() throws Exception {
    var west = line("west", "[-10, 5, 0], [11, 5, 0]");
    var north = line("north", "[-10, 5, -7], [11, 5, 7]");
    var south = line("south", "[-10, 5, 7], [11, 5, -7]");
    var expected = Optional.of(new Coordinate(1, 5, 0));
    for (var roads :
        List.of(
            List.of(west, north, south),
            List.of(west, south, north),
            List.of(north, west, south),
            List.of(north, south, west),
            List.of(south, west, north),
            List.of(south, north, west))) {
      assertEquals(expected, RoadLine.crossing(roads));
    }
    var throughRoundedPoint = line("offset", "[1, 5, -5], [1, 5, 5]");
    assertTrue(RoadLine.crossing(List.of(west, north, throughRoundedPoint)).isEmpty());
  }

  @Test
  void narrowsAnOverlapToTheOnlyMeetingInEveryRoadOrder() throws Exception {
    var west = line("west", "[-20, 65, 0], [1, 65, 0]");
    var east = line("east", "[-1, 65, 0], [20, 65, 0]");
    var north = line("north", "[0, 65, -20], [0, 65, 0]");
    var expected = Optional.of(new Coordinate(0, 65, 0));
    for (var roads :
        List.of(
            List.of(west, east, north),
            List.of(west, north, east),
            List.of(east, west, north),
            List.of(east, north, west),
            List.of(north, west, east),
            List.of(north, east, west))) {
      assertEquals(expected, RoadLine.crossing(roads));
    }
    assertTrue(RoadLine.crossing(List.of(west, east)).isEmpty());
    var shared = line("shared", "[0, 65, 0], [10, 65, 0]");
    assertTrue(RoadLine.crossing(List.of(west, east, shared)).isEmpty());
    var end = line("end", "[1, 65, 0], [10, 65, 0]");
    assertEquals(
        Optional.of(new Coordinate(1, 65, 0)), RoadLine.crossing(List.of(west, east, end)));
  }

  @Test
  void keepsDistinctCrossingsInTheSameBlockAmbiguous() throws Exception {
    var west = line("west", "[-10, 5, 0], [10, 5, 0]");
    var bend = line("bend", "[-1, 5, -4], [0, 5, 1], [1, 5, -4]");
    assertTrue(RoadLine.crossing(List.of(west, bend)).isEmpty());
  }

  @Test
  void handlesLargeDeterminantsAndNegativeHalfBlocks() throws Exception {
    var west = line("west", "[-33554432, 5, 0], [33554431, 5, 0]");
    var north = line("north", "[-33554432, 4, -33554432], [33554431, 5, 33554432]");
    var south = line("south", "[33554431, 5, -33554432], [-33554432, 5, 33554432]");
    assertEquals(
        Optional.of(new Coordinate(0, 5, 0)), RoadLine.crossing(List.of(west, north, south)));
  }

  @Test
  void infersAnObliqueCrossingAndLeavesAmbiguityForTheBuilder() throws Exception {
    var west = line("west", "[-10, 5, 0], [10, 5, 0]");
    var diagonal = line("diagonal", "[10, 5, -5], [-6, 5, 5]");
    var two = line("two", "[-6, 5, -6], [0, 5, 6], [6, 5, -6]");
    var overlap = line("overlap", "[-4, 5, 0], [4, 5, 0]");
    var overpass = line("overpass", "[0, 12, 10], [0, 12, -10]");
    assertEquals(Optional.of(new Coordinate(2, 5, 0)), RoadLine.crossing(List.of(west, diagonal)));
    for (var other : List.of(two, overlap, overpass)) {
      assertTrue(RoadLine.crossing(List.of(west, other)).isEmpty());
    }
  }

  @Test
  void rejectsAnOldWalkAfterReroutingBetweenTheSameEndpoints() {
    var stations = new ArrayList<RoadDetail.Station>();
    for (int x = -3; x <= 3; x++) {
      stations.add(new RoadDetail.Station(x, 64, 0, 63, 0, ""));
    }
    var detail = new RoadDetail(stations, List.of(0, 2, 3, 6));
    var straight = line("west", "[-3, 64, 0], [-1, 64, 0], [0, 64, 0], [3, 64, 0]");
    var rerouted = line("west", "[-3, 64, 0], [0, 64, 2], [0, 64, 0], [3, 64, 0]");
    assertTrue(JunctionArms.matchesWalk(straight, detail));
    assertFalse(JunctionArms.matchesWalk(rerouted, detail));
  }

  @Test
  void previewsAStraightenedRoadWhenTheOldBentWalkHasNoCornerStations() {
    var oldWalk =
        new RoadDetail(
            List.of(
                new RoadDetail.Station(-1, 64, 0, 63, 0, ""),
                new RoadDetail.Station(-1, 64, 1, 63, 0, ""),
                new RoadDetail.Station(0, 64, 1, 63, 0, ""),
                new RoadDetail.Station(0, 64, 0, 63, 0, ""),
                new RoadDetail.Station(1, 64, 0, 63, 0, "")),
            List.of());
    var straight = line("west", "[-1, 64, 0], [1, 64, 0]");
    assertFalse(JunctionArms.matchesWalk(straight, oldWalk));
  }

  private static byte[] file(int version, String name) throws Exception {
    var path = Path.of("../docs/fixtures/v" + version + "/junction/" + name + ".hex");
    var payload = HexFormat.of().parseHex(Files.readString(path).replaceAll("\\s+", ""));
    var file = ByteBuffer.allocate(13 + payload.length);
    file.put("AEJOBDAT".getBytes(StandardCharsets.US_ASCII));
    file.put((byte) 1).putInt(0).put(payload);
    return file.array();
  }

  @Test
  void readsBothRevisionsOfTheVersionThreeCore() throws Exception {
    var bytes = file(3, "solved");
    var payload = ByteBuffer.wrap(bytes, 13, bytes.length - 13).slice();
    for (int revision : List.of(3, 4)) {
      payload.putInt(5, revision);
      var checksum = new CRC32();
      checksum.update(bytes, 13, payload.limit() - 4);
      payload.putInt(payload.limit() - 4, (int) checksum.getValue());
      assertEquals(
          new JunctionArms(new Coordinate(0, 0, 0), 1),
          JunctionArms.core(bytes, "meeting", List.of("west"), false));
    }
  }

  @Test
  void readsAcceptedCoreVersionsAndChecksTheRoadsAndWithdrawal() throws Exception {
    for (int version : List.of(1, 2, 3)) {
      var bytes = file(version, "solved");
      var roads = List.of("west");
      assertEquals(
          new JunctionArms(new Coordinate(0, 0, 0), 1),
          JunctionArms.core(bytes, "meeting", roads, false));
      assertNull(JunctionArms.core(file(version, "removed"), "meeting", roads, true));
      assertThrows(
          IllegalArgumentException.class,
          () -> JunctionArms.core(bytes, "meeting", List.of("east"), false));
      assertThrows(
          IllegalArgumentException.class, () -> JunctionArms.core(bytes, "meeting", roads, true));
      bytes[bytes.length - 1] ^= 1;
      assertThrows(
          IllegalArgumentException.class, () -> JunctionArms.core(bytes, "meeting", roads, false));
    }
  }
}
