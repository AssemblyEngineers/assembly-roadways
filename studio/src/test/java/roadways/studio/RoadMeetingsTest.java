package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Pick;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.Test;
import roadways.studio.RoadColumns.Column;
import roadways.studio.RoadMeetings.Kind;
import roadways.studio.RoadNetwork.Face;

class RoadMeetingsTest {
  private static final String REASON =
      "Roads west and east are 3 blocks apart at (37, -58, 34). "
          + "Raise west or lower east by 2 blocks to join. "
          + "To pass over, raise east or lower west by 3 blocks.";

  @Test
  void measuresOnlyTheFinishedWinningLayersInBothDirections() throws Exception {
    var lower = RoadColumns.read("west", detail(65, 2));
    var upper = RoadColumns.read("east", detail(72, 0));
    assertEquals(67, lower.columns().get(RoadColumns.plan(0, 0)).top());
    assertEquals(66, lower.columns().get(RoadColumns.plan(1, 0)).top());

    var above = contacts(lower, upper);
    var below = contacts(upper, lower);
    assertEquals(Kind.ABOVE, above.contact().kind());
    assertEquals(Kind.BELOW, below.contact().kind());
    assertEquals(4, above.mark().room());
    assertEquals(4, below.mark().room());
    assertEquals(67, above.mark().low());
    assertEquals(72, below.mark().high());
    assertEquals(2, above.cells().size());

    var shortRoad = RoadColumns.read("east", detail(71, 0));
    var shortfall = contacts(lower, shortRoad);
    assertEquals(3, shortfall.mark().room());
    assertTrue(shortfall.contact().shortfall());
    var drawing = drawing(lower, shortfall);
    assertEquals(MarkerState.WARNING, drawing.markers().getLast().state());
    assertTrue(drawing.markers().getLast().label().contains("Short 1"));
    assertEquals("cad-conflict", drawing.lines().getLast().colorToken());
    assertEquals(1, drawing.clearance().primitives().size());
  }

  @Test
  void appliesTheUpperStationBandInBothDirectionsAndOnlyToTheNamedCrossing() throws Exception {
    var lower = RoadColumns.read("west", detail(65, 2));
    var upper = RoadColumns.read("east", detail(72, 0));
    var band = new CarrierFile.Band(1, 1, 66, 4, 2);
    var bands = Map.of("east", List.of(new RoadCoverage.Crossing("arch", "west", band)));
    for (var own : List.of(lower, upper)) {
      var peer = own == lower ? upper : lower;
      var groups = RoadMeetings.find(own, index(peer), false, false, 5, bands).groups();
      assertEquals(2, groups.size());
      var gap = groups.getFirst();
      assertEquals(4, gap.mark().room());
      assertTrue(gap.contact().shortfall());
      assertTrue(
          drawing(own, gap)
              .markers()
              .getLast()
              .label()
              .contains("4 clear, 5 asked · Short 1 · Saved request 4"));
      var beam = groups.getLast();
      assertEquals(2, beam.mark().room());
      assertEquals(66, beam.mark().low());
      assertEquals(69, beam.mark().clearTo());
      assertEquals(72, beam.mark().high());
      var drawing = drawing(own, beam);
      assertEquals(MarkerState.WARNING, drawing.markers().getLast().state());
      assertTrue(
          drawing
              .markers()
              .getLast()
              .label()
              .contains("2 clear, 5 asked · Short 3 · Saved request 4 · arch S1 to 1"));
      assertEquals("cad-conflict", drawing.lines().getLast().colorToken());
      var pick = (Viewport.Pickable) drawing.clearance().primitives().getFirst();
      assertEquals(drawing.markers().getLast().label(), pick.description());
      assertEquals("cad-conflict", ((Viewport.Outline) pick.parts().getFirst()).colorToken());
    }
    var other = Map.of("east", List.of(new RoadCoverage.Crossing("arch", "other", band)));
    var groups = RoadMeetings.find(lower, index(upper), false, false, null, other).groups();
    assertEquals(1, groups.size());
    assertEquals(4, groups.getFirst().mark().room());
  }

  @Test
  void marksTheMatchingStackAndKeepsTheUpperDeckSeparateFromTheBandMinimum() throws Exception {
    var lower = RoadColumns.read("west", detail(65, 2));
    var upper = RoadColumns.read("east", detail(72, 0));
    for (var own : List.of(lower, upper)) {
      var peer = own == lower ? upper : lower;
      var band = new CarrierFile.Band(0, 1, 66, 4, 2);
      var bands = Map.of("east", List.of(new RoadCoverage.Crossing("arch", "west", band)));
      var group = RoadMeetings.find(own, index(peer), false, false, 5, bands).groups().getFirst();
      assertEquals(1, group.mark().column().station());
      var drawing = drawing(own, group);
      var pick = (Viewport.Pickable) drawing.clearance().primitives().getFirst();
      var outlines =
          pick.parts().stream()
              .filter(Viewport.Outline.class::isInstance)
              .map(Viewport.Outline.class::cast)
              .map(Viewport.Outline::minimum)
              .toList();
      assertEquals(List.of(new Workspace.Point(1, 66, 0), new Workspace.Point(1, 72, 0)), outlines);
      assertEquals(69, ((Viewport.Line) pick.parts().get(2)).to().y());
      assertEquals(own == lower ? 72 : 66, drawing.markers().getLast().low());
      assertEquals(own == lower ? 72 : 66, drawing.lines().getLast().points().getFirst().height());
    }
  }

  @Test
  void keepsTheSavedBandRangeWhenNoStackMatchesItsSurface() throws Exception {
    var lower = RoadColumns.read("west", detail(65, 2));
    var upper = RoadColumns.read("east", detail(72, 0));
    var band = new CarrierFile.Band(0, 1, 64, 4, 2);
    var bands = Map.of("east", List.of(new RoadCoverage.Crossing("arch", "west", band)));
    var group = RoadMeetings.find(lower, index(upper), false, false, 5, bands).groups().getFirst();
    var drawing = drawing(lower, group);
    var marker = drawing.markers().getLast();
    assertTrue(marker.label().contains("arch S0 to 1 · Band minimum, location unknown"));
    assertTrue(marker.cells().isEmpty());
    assertEquals(MarkerState.WARNING, marker.state());
    var pick = (Viewport.Pickable) drawing.clearance().primitives().getFirst();
    assertEquals(1, pick.parts().stream().filter(Viewport.Outline.class::isInstance).count());
  }

  @Test
  void distinguishesSurrenderedStationsFromPartlyHeldStations() throws Exception {
    var walk =
        List.of(
            new RoadDetail.Station(0, 72, 0, 60, 1, ""),
            new RoadDetail.Station(1, 72, 0, 60, 1, ""));
    var first = new Column(0, 0, 0, 72, 71, "east");
    var next = new Column(1, 0, 1, 72, 71, "east");
    var retained = new Column(1, 1, 1, 72, 72, "west");
    var columns =
        new RoadColumns(
            "west", 4, Map.of(first.key(), first, next.key(), next, retained.key(), retained));
    var stretches = RoadSelection.stretches(walk, columns);
    assertEquals(2, stretches.size());
    assertEquals("Station 0. This road holds no columns here.", stretches.getFirst().description());
    var drawing = RoadDrawing.prepare(new RoadDetail(walk, List.of()), stretches, false, i -> {});
    assertEquals("No columns held · Station 0", drawing.markers().getFirst().label());
    assertTrue(drawing.markers().get(1).label().startsWith("Bridge needed"));
    var lost = new RoadColumns("west", 4, Map.of(first.key(), first, next.key(), next));
    var all = RoadSelection.stretches(walk, lost);
    assertEquals(1, all.size());
    assertTrue(all.getFirst().surrendered());
    var coverage = RoadCoverage.unchecked(all);
    assertEquals("No columns held", coverage.runs().getFirst().label());
  }

  private static RoadMeetings.Group contacts(RoadColumns own, RoadColumns peer) throws Exception {
    return RoadMeetings.find(own, index(peer), false, false).groups().getFirst();
  }

  private static Map<Long, List<Face>> index(RoadColumns peer) {
    var index = new java.util.HashMap<Long, List<Face>>();
    for (var cell : peer.columns().values()) {
      index.put(cell.key(), List.of(new Face(peer.name(), peer.clearance(), cell, false)));
    }
    return index;
  }

  private static RoadMeetingDrawing drawing(RoadColumns own, RoadMeetings.Group contact)
      throws Exception {
    var drawing = RoadDrawing.prepare(detail(65, 2), List.of(), false, index -> {});
    return RoadMeetingDrawing.prepare(
        new RoadMeetings(own, List.of(contact), ""), drawing, false, (station, target) -> {});
  }

  @Test
  void measuresAboveTheSharedWinnerAtTheLosingRoadsStation() throws Exception {
    var low = new Column(0, 0, 1, 64, 63, "mid");
    var road = new RoadColumns("low", 4, Map.of(low.key(), low));
    var middle = new Column(0, 0, 7, 65, 65, "mid");
    var mid = new Face("mid", 4, middle, false);
    var upper = new Face("upper", 4, new Column(0, 0, 2, 70, 70, "upper"), false);
    var contacts = RoadMeetings.find(road, Map.of(low.key(), List.of(mid, upper)), false, false);
    assertEquals(
        List.of(Kind.SHARED, Kind.ABOVE),
        contacts.groups().stream().map(group -> group.contact().kind()).toList());
    assertEquals("mid", contacts.groups().getFirst().contact().owner());
    var crossing = contacts.groups().getLast();
    assertEquals(4, crossing.mark().room());
    assertEquals(65, crossing.mark().low());
    assertEquals(1, crossing.mark().column().station());
    var drawing = drawing(road, crossing);
    var marker = drawing.markers().getLast();
    assertEquals(1, marker.distance());
    assertTrue(marker.label().contains("upper above · 4 clear"));
    var pick = (Viewport.Pickable) drawing.clearance().primitives().getFirst();
    assertEquals(marker.label(), pick.description());
    var outlines =
        pick.parts().stream()
            .filter(Viewport.Outline.class::isInstance)
            .map(Viewport.Outline.class::cast)
            .map(part -> part.minimum().y())
            .toList();
    assertEquals(List.of(65.0, 70.0), outlines);

    var stale = new Face("mid", 4, middle, true);
    var conflicting = new Face("rival", 4, new Column(0, 0, 0, 64, 64, "rival"), false);
    for (var peers :
        List.of(List.of(upper), List.of(stale, upper), List.of(mid, conflicting, upper))) {
      var uncertain = RoadMeetings.find(road, Map.of(low.key(), peers), false, false);
      assertTrue(
          uncertain.groups().stream().anyMatch(group -> group.contact().kind() == Kind.UNKNOWN));
      assertTrue(
          uncertain.groups().stream().noneMatch(group -> group.contact().kind() == Kind.ABOVE));
    }
  }

  @Test
  void keepsDisjointContactsAndUnknownOwnersSeparate() throws Exception {
    var first = new Column(0, 0, 0, 65, 65, "west");
    var last = new Column(2, 0, 2, 65, 65, "west");
    var lost = new Column(3, 0, 3, 65, 64, "missing");
    var road =
        new RoadColumns("west", 4, Map.of(first.key(), first, last.key(), last, lost.key(), lost));
    var peer = new Face("east", 4, new Column(0, 0, 0, 66, 65, "west"), false);
    var next = new Face("east", 4, new Column(2, 0, 1, 66, 65, "west"), false);
    var index = Map.of(first.key(), List.of(peer), last.key(), List.of(next));
    var groups = RoadMeetings.find(road, index, true, false).groups();
    assertEquals(3, groups.size());
    assertEquals(2, groups.stream().filter(group -> group.contact().kind() == Kind.SHARED).count());
    var unknown =
        groups.stream()
            .filter(group -> group.contact().kind() == Kind.UNKNOWN)
            .findFirst()
            .orElseThrow();
    assertEquals("missing", unknown.contact().owner());
    assertEquals(1, unknown.cells().size());

    var wrong = new Face("east", 4, new Column(0, 0, 0, 66, 66, "east"), false);
    assertEquals(
        Kind.UNKNOWN,
        RoadMeetings.find(road, Map.of(first.key(), List.of(wrong)), false, false).groups().stream()
            .filter(group -> group.mark().column() == first)
            .findFirst()
            .orElseThrow()
            .contact()
            .kind());
  }

  @Test
  void restrictsTheViewToContactsAndKeepsKnownStalePeersUnmeasured() throws Exception {
    var lower = RoadColumns.read("west", detail(65, 2));
    var index = new java.util.HashMap<Long, List<Face>>();
    for (int i = 0; i < 200; i++) {
      String name = "road_" + i;
      var cell = new Column(i + 10, 0, 0, 72, 72, name);
      index.put(cell.key(), List.of(new Face(name, 4, cell, false)));
    }
    var stale = new Column(0, 0, 0, 72, 72, "east");
    index.put(stale.key(), List.of(new Face("east", 4, stale, true)));
    var groups = RoadMeetings.find(lower, index, false, false).groups();
    assertEquals(1, groups.size());
    assertEquals(Kind.UNKNOWN, groups.getFirst().contact().kind());
    var drawing = drawing(lower, groups.getFirst());
    assertEquals(1, drawing.meetings().size());
    assertTrue(drawing.clearance().primitives().isEmpty());
    assertEquals(MarkerState.SKIPPED, drawing.markers().getLast().state());
  }

  @Test
  void checksConnectedWalksAfterSlotsOnCurrentRoads() throws Exception {
    var saved = detail(65, 2);
    var bytes = saved.records();
    int end = bytes.limit();
    bytes.limit(end + 8);
    bytes.put(8 + 16, (byte) 2);
    bytes.putInt(end, 1).putInt(end + 4, 0);
    var road = new RoadDetail(saved.stations(), saved.cornerStations(), "", bytes, 4, true);
    assertEquals(2, RoadColumns.read("west", road).columns().size());
    bytes.putInt(end + 4, 1);
    assertThrows(IllegalArgumentException.class, () -> RoadColumns.read("west", road));
    bytes.putInt(end + 4, 2);
    assertThrows(IllegalArgumentException.class, () -> RoadColumns.read("west", road));
  }

  @Test
  void rejectsDamagedColumnsAndPlacementsEvenWithACheckedStationPrefix() throws Exception {
    var valid = detail(65, 2);
    var records = valid.records();
    records.putInt(4, Integer.MAX_VALUE);
    assertThrows(IllegalArgumentException.class, () -> RoadColumns.read("west", valid));

    var badStation = detail(65, 2);
    badStation.records().putInt(8 + 8, 2);
    assertThrows(IllegalArgumentException.class, () -> RoadColumns.read("west", badStation));

    var extra = detail(65, 2);
    extra.records().limit(extra.records().limit() - 1);
    assertThrows(java.nio.BufferUnderflowException.class, () -> RoadColumns.read("west", extra));
  }

  @Test
  void checksBothSavedBasesAndTheOrderEvenWhenTheLowerStripIsRaised() throws Exception {
    var lower = RoadColumns.read("west", detail(66, 2));
    var upper = RoadColumns.read("east", detail(74, 0));
    var fromBelow = contacts(lower, upper);
    var fromAbove = contacts(upper, lower);
    var at = new Coordinate(0, 66, 0);
    var below = new RoadContacts.Meeting(List.of("west", "east"), at, Kind.ABOVE, 74);
    var above = new RoadContacts.Meeting(List.of("east", "west"), at, Kind.BELOW, 74);
    assertTrue(below.matches(fromBelow));
    assertTrue(above.matches(fromAbove));
    var edited = new Coordinate(0, 64, 0);
    assertFalse(new RoadContacts.Meeting(below.roads(), edited, Kind.ABOVE, 74).matches(fromBelow));
    assertFalse(new RoadContacts.Meeting(above.roads(), edited, Kind.BELOW, 74).matches(fromAbove));
    assertFalse(new RoadContacts.Meeting(below.roads(), at, Kind.BELOW, 74).matches(fromBelow));
    assertFalse(new RoadContacts.Meeting(above.roads(), at, Kind.ABOVE, 74).matches(fromAbove));
  }

  @Test
  void bothMeetingPicksUseTheirOwnVerifiedPeerAndRejectRetiredGroups() throws Exception {
    var detail = detail(65, 2);
    var road = RoadColumns.read("west", detail);
    var first = road.columns().get(RoadColumns.plan(0, 0));
    var last = road.columns().get(RoadColumns.plan(1, 0));
    var groups =
        List.of(
            new RoadMeetings.Group(
                new RoadMeetings.Contact("north", "west", Kind.SHARED, false),
                List.of(new RoadMeetings.Cell(first, 65, 65, 65, 65, 0)),
                new RoadMeetings.Cell(first, 65, 65, 65, 65, 0)),
            new RoadMeetings.Group(
                new RoadMeetings.Contact("east", "west", Kind.ABOVE, false),
                List.of(new RoadMeetings.Cell(last, 65, 72, 66, 72, 5)),
                new RoadMeetings.Cell(last, 65, 72, 66, 72, 5)));
    var evidence = new RoadMeetings(road, groups, "");
    var coverage = new RoadCoverage(List.of(), List.of(), List.of(), "");
    var walk = new RoadProfile.Walk("west", detail, false, coverage, evidence);
    var join =
        new RoadContacts.Meeting(
            List.of("west", "north"), new Coordinate(0, 65, 0), Kind.SHARED, 65);
    var pass =
        new RoadContacts.Meeting(List.of("west", "east"), new Coordinate(1, 65, 0), Kind.ABOVE, 72);
    var actions = List.of(join, pass);
    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeStudioContext("dark", Map.of());
      var picked = new ArrayList<RoadContacts.Meeting>();
      try (var profile = new RoadProfile(context, picked::add)) {
        profile.show(walk, List.of(), actions);
        var overlay =
            (Viewport.Pickable) context.readOverlay("road-meetings").primitives().getFirst();
        context.pickOverlayItem("road-meetings", overlay.description());
        var marker = profile.markers().getLast();
        profile.picked(new Pick(marker.distance(), Optional.of(marker.id())));
        assertEquals(List.of(join, pass), picked);
        assertEquals(1, profile.selectedAt().orElseThrow());
        profile.clear();
        overlay.picked().run();
        profile.picked(new Pick(marker.distance(), Optional.of(marker.id())));
        assertEquals(List.of(join, pass), picked);
      } finally {
        context.close();
      }
    });
  }

  @Test
  void onlyTheAddressedCellAndSolverMovementCanSupplyAConflict() throws Exception {
    var cell = new Jobs.Cell(37, -58, 34);
    var box = new Jobs.Box(cell, cell);
    var subject = new Jobs.Subject("west", "line", OptionalInt.empty(), Optional.empty());
    var stop = new Jobs.Stop(REASON, box, Optional.of(subject));
    var wrongBox = new Jobs.Box(cell, new Jobs.Cell(37, -57, 34));
    var wrongSubject = new Jobs.Subject("west", "width", OptionalInt.empty(), Optional.empty());
    var stops =
        List.of(
            new Jobs.Stop(REASON, box),
            new Jobs.Stop(REASON, wrongBox, Optional.of(subject)),
            new Jobs.Stop(REASON, box, Optional.of(wrongSubject)),
            stop);
    var conflicts = RoadConflict.current("west", stops);
    assertEquals(1, conflicts.size());
    assertEquals("Raise west or lower east by 2 blocks to join", conflicts.getFirst().movement());
    assertTrue(RoadConflict.current("east", stops).isEmpty());
    var moved = new Jobs.Stop(REASON.replace("37, -58", "38, -58"), box, Optional.of(subject));
    assertTrue(RoadConflict.current("west", List.of(moved)).isEmpty());
    var rail =
        new Jobs.Stop(
            "Raise east by 1 block to clear the railing of west at (37, -58, 34).",
            box,
            Optional.of(subject));
    assertEquals(
        "Raise east by 1 block", RoadConflict.current("west", List.of(rail)).getFirst().movement());

    SwingUtilities.invokeAndWait(() -> {
      var context = new FakeStudioContext("dark", Map.of());
      try (var profile = new RoadProfile(context, _ -> {})) {
        profile.show(new RoadProfile.Walk("west"), conflicts, List.of());
        var mark = profile.markers().getFirst();
        assertEquals(box, mark.cells().orElseThrow());
        assertTrue(mark.label().endsWith("No saved station"));
        var overlay = context.readOverlay("road-meetings");
        var pick = (Viewport.Pickable) overlay.primitives().getFirst();
        assertEquals(REASON, pick.description());
        pick.picked().run();
        assertTrue(profile.selectedAt().isEmpty());
        assertEquals(new Workspace.Point(37.5, -57.5, 34.5), context.camera().current().target());
        profile.update(List.of());
        assertTrue(profile.markers().isEmpty());
        assertTrue(context.overlayIds().isEmpty());
      } finally {
        context.close();
      }
    });
  }

  /// Two winning columns. A raised strip and a railing occupy the first, and the second has a clear
  /// above its raised strip. The restored stone outside the deck is not road geometry.
  private static RoadDetail detail(int base, int extra) {
    var walk = new ArrayList<RoadDetail.Station>();
    var records = ByteBuffer.allocate(1024);
    records.putInt(0).putInt(2);
    String name = extra == 0 ? "east" : "west";
    for (int x = 0; x < 2; x++) {
      walk.add(new RoadDetail.Station(x, base, 0, base - 1, 0, ""));
      records.putInt(x).putInt(0).putInt(x).putInt(base).put((byte) 0);
      token(records, "lane");
      token(records, name);
    }
    records.putInt(extra == 0 ? 2 : 7);
    for (int x = 0; x < 2; x++) {
      cell(records, x, base, 0, "lane", "minecraft:stone");
      if (extra > 0) {
        cell(records, x, base + 1, 0, "raised", "minecraft:stone");
        if (x == 0) cell(records, x, base + 2, 0, "rail", "minecraft:stone");
        else cell(records, x, base + 2, 1, "clear", "minecraft:air");
      }
    }
    if (extra > 0) {
      cell(records, 2, base + 5, 2, "restore", "minecraft:stone");
      records.putInt(1).putInt(2).putInt(0).putInt(base + 5).put((byte) 1);
      token(records, "minecraft:stone");
      records.putInt(0);
    } else records.putInt(0);
    records.putInt(0);
    return new RoadDetail(walk, List.of(0, 1), "", records.flip(), 4);
  }

  private static void cell(
      ByteBuffer records, int x, int y, int action, String role, String target) {
    records.putInt(x).putInt(0).putInt(y).put((byte) action);
    token(records, role);
    token(records, "minecraft:air");
    records.putInt(0);
    token(records, target);
    records.putInt(0);
  }

  private static void token(ByteBuffer records, String token) {
    records.put((byte) token.length()).put(token.getBytes(StandardCharsets.US_ASCII));
  }
}
