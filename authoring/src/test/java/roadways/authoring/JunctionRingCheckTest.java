package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.JunctionDetail;
import roadways.RoadForms;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Fixed bands for two named, seven-wide streets. The checker receives this table directly, without
/// the outline builder, junction painter, placement solver or writer.
final class JunctionRingCheckTest {
  private static final Name NAME = new Name("plaza");
  private static final Name MODEL = new Name("statue");
  private static final Position CENTER = at(0, 0);
  private static final Position ZERO = new Position(0, 0, 0);
  private static final Box SITE = new Box(at(-20, -20), new Position(30, 90, 30));
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private final RoadDeck east = road("east", at(-12, 0), at(12, 0), 3);
  private final RoadDeck south = road("south", at(0, -12), at(0, 12), 1);
  private final Map<Position, Column> columns = new LinkedHashMap<>();
  private final Map<Position, LoweredCell> actual = new LinkedHashMap<>();
  private final List<Position> model = new ArrayList<>(List.of(ZERO, new Position(0, 1, 0)));
  private final List<Form> forms = new ArrayList<>();
  private final List<Arm> arms = new ArrayList<>();
  private JunctionStyle style;
  private boolean absent;
  private String missingRole = "";

  private static Position at(int x, int z) {
    return new Position(5 + x, 64, -4 + z);
  }

  private static RoadDeck road(String name, Position first, Position last, long rank) {
    var strips =
        List.of(
            RoadMembers.strip("ring_walk", 1, 1),
            RoadMembers.remainder("ring_drive", 0),
            RoadMembers.strip("ring_splitter", 1, 1));
    return RoadDeck.lay(
        RoadMembers.element(name, Map.of("line", List.of(first, last), "width", 7L)),
        RoadMembers.type(Map.of("rank", rank, "strips", strips)));
  }

  private static JunctionRing ring(boolean square, int splitter) {
    return new JunctionRing(
        square,
        3,
        2,
        1,
        splitter,
        new Name("paving"),
        new Name("curb"),
        Optional.of(new Name("walk")),
        List.of(
            new JunctionRing.Island(2, new Name("grass"), 1),
            new JunctionRing.Island(0, new Name("plinth"), 2)),
        Optional.of(MODEL));
  }

  private static Column band(
      Position at, RoadDeck source, String name, Use use, String role, long up) {
    return new Column(
        at,
        source,
        12,
        0,
        new Strip(new Name(name), use, 0, 1, up, new Name(role)),
        Optional.empty(),
        Optional.empty());
  }

  private Column band(Position at, long distance) {
    if (distance <= 1) {
      return band(at, east, "ring_island_1", Use.EDGE, "plinth", 2);
    }
    if (distance <= 9) {
      return band(at, east, "ring_island_0", Use.EDGE, "grass", 1);
    }
    if (distance <= 16) {
      return band(at, east, "ring_inner", Use.EDGE, "curb", 0);
    }
    if (distance <= 36) {
      return band(at, east, "ring_drive", Use.DRIVE, "paving", 0);
    }
    if (distance <= 49) {
      return band(at, east, "ring_outer", Use.EDGE, "curb", 0);
    }
    return band(at, east, "ring_walk", Use.WALK, "walk", 1);
  }

  /// Width two on the positive arm is -1,0 on the right-hand site and 0,1 on the left. The negative
  /// end has the opposite offset. The two roads are written east and south.
  private void table(boolean square, int traffic, boolean split) {
    var mark = new JunctionStyle.Mark(new Name("stop"), 1, 1, true, 1, 0, new Name("line"), 0);
    style = new JunctionStyle(List.of(mark), List.of(), traffic, ring(square, split ? 2 : 0));
    arms.addAll(
        List.of(
            new Arm(south, 4, -1, 1),
            new Arm(east, 20, 1, 1),
            new Arm(south, 20, 1, 1),
            new Arm(east, 4, -1, 1)));
    bands(square);
    for (var road : List.of(east, south)) {
      approaches(road, square, traffic, split);
    }
  }

  private void bands(boolean square) {
    for (int x = -8; x <= 8; x++) {
      for (int z = -8; z <= 8; z++) {
        int distance = distance(square, x, z);
        if (distance <= 64) {
          columns.put(at(x, z), band(at(x, z), distance));
        }
      }
    }
  }

  private void approaches(RoadDeck road, boolean square, int traffic, boolean split) {
    for (var original : road.columns()) {
      var position = original.at();
      int x = (int) (position.x() - CENTER.x());
      int z = (int) (position.z() - CENTER.z());
      int axial = road == east ? x : z;
      int distance = distance(square, x, z);
      if (Math.abs(axial) > 9 || distance <= 36) {
        continue;
      }
      long offset = original.offset();
      long arrival = (traffic == 0 ? -1 : 1) * Integer.signum(axial) * offset;
      if (distance <= 64 && Math.abs(offset) == 3) {
        continue;
      }
      var column = Column.from(road, original);
      if (split && distance <= 64 && (arrival == 0 || arrival == 1)) {
        column = band(position, east, "ring_splitter", Use.EDGE, "curb", 1);
      }
      if (Math.abs(axial) == 9 && (arrival == 1 || arrival == 2)) {
        column = column.marked(0, Optional.of(new Name("line")));
      }
      columns.put(position, column);
    }
  }

  private static int distance(boolean square, int x, int z) {
    if (square) {
      return Math.max(x * x, z * z);
    }
    return x * x + z * z + (x * z == 0 && (x != 0 || z != 0) ? 1 : 0);
  }

  private JunctionMarkCheck marks(JunctionLimit limit) {
    var outline = new JunctionOutline(NAME, CENTER, 8, arms, columns, style);
    return new JunctionMarkCheck(outline, limit);
  }

  private Map<Position, JunctionMarkCheck.Surface> check() {
    return marks(new JunctionLimit(NAME, CENTER, () -> false)).check();
  }

  private void refused(String reason) {
    var failure = assertThrows(RoadDeck.Refusal.class, this::check);
    assertTrue(failure.getMessage().contains(reason), failure.getMessage());
  }

  @Test
  void acceptsRightTrafficAndKeepsTheRoadStripNames() {
    table(true, 0, true);
    var surface = check();
    assertEquals("paving", surface.get(at(5, 0)).paintAt(64).text());
    assertEquals("brick", surface.get(at(7, 1)).paintAt(64).text());
    assertEquals("line", surface.get(at(9, -1)).paintAt(64).text());
    assertEquals("stone", surface.get(at(9, 3)).paintAt(64).text());
    assertEquals("curb", surface.get(at(-8, 1)).paintAt(65).text());
  }

  @Test
  void leftTrafficTakesTheExtraColumnOnTheOtherSide() {
    table(true, 1, true);
    check();
    var wrong = at(7, -1);
    columns.put(wrong, band(wrong, east, "ring_splitter", Use.EDGE, "curb", 1));
    refused("blocks");
  }

  @Test
  void acceptsTheCircularBoundaryAndItsFourMouthsWithoutSplitters() {
    table(false, 0, false);
    var surface = check();
    assertEquals("grass", surface.get(at(2, 2)).paintAt(65).text());
    assertEquals("curb", surface.get(at(3, 2)).paintAt(64).text());
    assertEquals("paving", surface.get(at(4, 3)).paintAt(64).text());
  }

  @Test
  void rejectsAMissingFixedStripEvenWhenTheColumnsMatch() {
    table(false, 0, false);
    var ring = style.ring();
    assertNotNull(ring);
    var strips = List.of(new JunctionRing.Island(3, new Name("grass"), 1), ring.island().getLast());
    var collapsed =
        new JunctionRing(
            false,
            3,
            2,
            1,
            0,
            ring.paint(),
            ring.curb(),
            ring.sidewalk(),
            strips,
            ring.centerPart());
    style = new JunctionStyle(style.marks(), List.of(), 0, collapsed);
    refused("island strips");
  }

  @Test
  void rejectsTheOldSingleCellTipButKeepsTheWiderRow() {
    table(false, 0, false);
    var surface = check();
    assertEquals("grass", surface.get(at(2, 0)).paintAt(65).text());
    assertEquals("curb", surface.get(at(3, 0)).paintAt(64).text());
    columns.put(at(3, 0), band(at(3, 0), 9));
    refused("ring_inner");
  }

  @Test
  void followsAOneLaneSlantByFacesAndRejectsACornerOnlyConnection() {
    var diagonal =
        RoadDeck.lay(
            RoadMembers.element("slant", Map.of("line", List.of(CENTER, at(12, 12)), "width", 1L)),
            RoadMembers.type(RoadMembers.remainder("lane", 0)));
    style = new JunctionStyle(List.of(), List.of(), 0, ring(true, 0));
    bands(true);
    var deck = diagonal.columns().stream().filter(c -> c.station() <= 16).toList();
    slant(diagonal);
    check();

    var gap = deck.stream().filter(c -> c.station() == 14).findFirst().orElseThrow();
    var broken =
        diagonal.tapered(
            diagonal.columns().stream().filter(c -> c != gap).toList(), RoadTapers.Profiles.NONE);
    arms.clear();
    columns.put(gap.at(), band(gap.at(), 49));
    slant(broken);
    refused("face-connected");

    // The two diagonal neighbors of the gap can instead meet over a rounded drive column.
    var corner = at(6, 8);
    columns.put(
        corner, new Column(corner, broken, 13, 0, gap.strip(), Optional.empty(), Optional.empty()));
    columns.put(at(5, 8), band(at(5, 8), 49));
    check();
  }

  @Test
  void anAddedCornerCanReachTheExitThroughTheCirculation() {
    table(true, 0, true);
    var facing = columns.get(at(7, 2)).strip();
    var corner = at(7, 5);
    columns.put(
        corner, new Column(corner, east, 19, 2, facing, Optional.empty(), Optional.empty()));
    for (int z = 4; z <= 6; z++) {
      columns.put(at(8, z), band(at(8, z), 49));
    }
    check();

    // Shifting the same addition one block outward severs its only face to the annulus.
    columns.put(corner, band(corner, 49));
    var isolated = at(8, 5);
    columns.put(
        isolated, new Column(isolated, east, 20, 2, facing, Optional.empty(), Optional.empty()));
    refused("face-connected");
  }

  @Test
  void movesTheCurbOverTheWalkOnlyBesideARealRoundedDrive() {
    table(true, 0, true);
    var added = at(7, 3);
    var facing = columns.get(at(7, 2));
    columns.put(
        added, new Column(added, east, 19, 2, facing.strip(), Optional.empty(), Optional.empty()));
    columns.put(at(8, 3), band(at(8, 3), 49));
    columns.put(at(8, 4), band(at(8, 4), 49));
    columns.put(at(9, 4), band(at(9, 4), 64));
    check();

    columns.put(at(8, 4), band(at(8, 4), 64));
    refused("ring_outer");
    columns.put(at(8, 4), band(at(8, 4), 49));
    columns.put(at(8, 5), band(at(8, 5), 49));
    refused("ring_walk");
    columns.put(at(8, 5), band(at(8, 5), 64));
    columns.put(at(9, 5), band(at(9, 5), 64));
    refused("rounded drive");
  }

  @Test
  void checksBorrowedEdgesAgainstTheWidthOfTheRoundedExterior() {
    table(true, 0, true);
    var facing = columns.get(at(7, 2)).strip();
    for (int x : List.of(7, 8)) {
      var added = at(x, 3);
      columns.put(
          added, new Column(added, east, 19, 2, facing, Optional.empty(), Optional.empty()));
    }
    columns.put(at(8, 4), band(at(8, 4), 49));
    var edge = at(9, 4);
    columns.put(
        edge,
        new Column(edge, east, 19, 3, east.strips().getLast(), Optional.empty(), Optional.empty()));
    check();
    var beyond = at(9, 5);
    columns.put(
        beyond,
        new Column(
            beyond, east, 19, 3, east.strips().getLast(), Optional.empty(), Optional.empty()));
    refused("borrowed exterior");
  }

  @Test
  void refusesADetachedBorrowedEdgeEvenWithARealStripAndStation() {
    table(true, 0, true);
    var detached = at(15, 15);
    columns.put(
        detached,
        new Column(
            detached, east, 19, 3, east.strips().getLast(), Optional.empty(), Optional.empty()));
    refused("borrowed exterior");
  }

  @Test
  void refusesAnUnjustifiedCurbOrWalkBeyondTheRing() {
    table(true, 0, true);
    columns.put(at(9, 5), band(at(9, 5), 49));
    refused("outside the ring");
    columns.put(at(9, 5), band(at(9, 5), 64));
    refused("outside the ring");
  }

  private void slant(RoadDeck road) {
    arms.addAll(List.of(new Arm(east, 4, -1), new Arm(east, 20, 1), new Arm(road, 16, 1)));
    for (var street : List.of(east, road)) {
      for (var original : street.columns()) {
        var at = original.at();
        long radius = Math.max(Math.abs(at.x() - CENTER.x()), Math.abs(at.z() - CENTER.z()));
        if (radius > 6 && radius <= 8 && original.strip().use() == Use.DRIVE) {
          columns.put(at, Column.from(street, original));
        }
      }
    }
  }

  @Test
  void rejectsMissingLanesAndAChordAcrossTheIsland() {
    table(true, 0, true);
    var lane = at(0, 5);
    var original = columns.remove(lane);
    refused("omits");
    columns.put(lane, original);
    columns.put(at(3, 0), band(at(3, 0), east, "ring_drive", Use.DRIVE, "paving", 0));
    refused("ring_island_0");
  }

  @Test
  void rejectsAReplacedInnerCurbAndAnUnrequestedStep() {
    table(true, 0, true);
    var curb = at(4, 0);
    var original = columns.get(curb);
    columns.put(curb, band(curb, east, "ring_drive", Use.DRIVE, "paving", 0));
    refused("ring_inner");
    columns.put(curb, original);
    var lane = at(5, 0);
    columns.put(lane, columns.get(lane).withStep(new Position(lane.x(), 65, lane.z())));
    refused("ring_drive");
  }

  @Test
  void rejectsAnIncorrectSourceAndAFlatIslandEvenWithMatchingRiseMetadata() {
    table(true, 0, true);
    columns.put(CENTER, band(CENTER, south, "ring_island_1", Use.EDGE, "plinth", 2));
    refused("ring_island_1");
    columns.put(CENTER, band(CENTER, east, "ring_island_1", Use.EDGE, "plinth", 0));
    refused("ring_island_1");
  }

  @Test
  void rejectsAnUnopenedLaneAndTheWrongSideOfAnEvenSplitter() {
    table(true, 0, true);
    var at = at(7, 2);
    var original = columns.get(at);
    columns.put(at, band(at, east, "ring_outer", Use.EDGE, "curb", 0));
    refused("blocks");
    columns.put(at, original);
    var wrong = at(7, -1);
    columns.put(wrong, band(wrong, east, "ring_outer", Use.EDGE, "curb", 0));
    refused("ring_splitter");
  }

  @Test
  void rejectsAnExtraOpeningAndAForbiddenMarkOnTheRing() {
    table(true, 0, true);
    var at = at(7, 4);
    var original = columns.get(at);
    columns.put(at, band(at, east, "ring_drive", Use.DRIVE, "paving", 0));
    refused("ring_outer");
    columns.put(at, original);
    var lane = at(6, 0);
    columns.put(lane, columns.get(lane).marked(0, Optional.of(new Name("line"))));
    refused("ring_drive");
  }

  @Test
  void stopsAnOversizedOrCanceledCheckBeforeExpandingTheBand() {
    table(true, 0, true);
    var large =
        new JunctionRing(
            true,
            33_000_000,
            1,
            0,
            0,
            new Name("paving"),
            new Name("curb"),
            Optional.empty(),
            ring(true, 0).island(),
            Optional.empty());
    style = new JunctionStyle(List.of(), List.of(), 0, large);
    refused("dimensions");
    var polls = new AtomicInteger();
    var limit = new JunctionLimit(NAME, CENTER, () -> polls.incrementAndGet() == 4);
    var failure = assertThrows(RoadDeck.Refusal.class, () -> marks(limit));
    assertTrue(failure.getMessage().contains("canceled"));
  }

  @Test
  void checksTheCenterOriginAndUnturnedOffsetsIndependentlyOfTheSavedTurn() {
    table(true, 0, true);
    var parts = parts();
    var stamp = (Form.Stamp) forms.getFirst();
    var origin = new Position(5, 67, -4);
    assertEquals(new Anchor.At(origin), stamp.origin());
    assertEquals(0, stamp.turns());
    var fitting = new JunctionDetail.Fitting(MODEL, origin, 0, ZERO, new Name("stone"));
    assertTrue(parts.matches(origin, fitting));
    var turned = new JunctionDetail.Fitting(MODEL, origin, 1, ZERO, new Name("stone"));
    assertFalse(parts.matches(origin, turned));
    var shifted = new JunctionDetail.Fitting(MODEL, at(1, 0), 0, ZERO, new Name("stone"));
    assertFalse(parts.matches(origin, shifted));
  }

  @Test
  void keepsTheFourArmStampsAlongsideTheCenterModel() {
    table(true, 0, true);
    var fitting = new JunctionStyle.Fitting(MODEL, 1, 0);
    style = new JunctionStyle(style.marks(), List.of(fitting), 0, style.ring());
    parts();
    assertEquals(
        List.of(0, 3, 0, 1, 2), forms.stream().map(form -> ((Form.Stamp) form).turns()).toList());
  }

  @Test
  void refusesAnOverhangingModelAndAMissingKitEntry() {
    table(true, 0, true);
    model.add(new Position(1, 1, 0));
    model.add(new Position(2, 1, 0));
    refusedPart("last island");
    absent = true;
    refusedPart("lacks part");
  }

  @Test
  void refusesANonbearingCenterAndAConflictingOverheadRoad() {
    table(true, 0, true);
    var base = new Position(5, 66, -4);
    actual.put(
        base, new LoweredCell(new BlockState("minecraft:torch", Map.of()), Optional.empty()));
    refusedPart("supporting");
    actual.put(base, new LoweredCell(STONE, Optional.empty()));
    var over = road("over", new Position(-7, 71, -4), new Position(17, 71, -4), 4);
    var failure = assertThrows(RoadDeck.Refusal.class, () -> parts(List.of(east, south, over)));
    assertTrue(failure.getMessage().contains("clearance"));
  }

  private void refusedPart(String reason) {
    var failure = assertThrows(RoadDeck.Refusal.class, this::parts);
    assertTrue(failure.getMessage().contains(reason), failure.getMessage());
  }

  private JunctionPartCheck parts() {
    return parts(List.of(east, south));
  }

  private JunctionPartCheck parts(List<RoadDeck> roads) {
    var limit = new JunctionLimit(NAME, CENTER, () -> false);
    var marks = marks(limit);
    var surfaces = marks.check();
    for (var at : surfaces.keySet()) {
      var top = new Position(at.x(), surfaces.get(at).top(), at.z());
      actual.putIfAbsent(top, new LoweredCell(STONE, Optional.empty()));
    }
    var outline = new JunctionOutline(NAME, CENTER, 8, arms, columns, style);
    var parts =
        new JunctionPartCheck(outline, marks, limit, kit(), SITE, 3, surfaces, actual, forms);
    parts.check(roads);
    return parts;
  }

  @Test
  void acceptsSavedLayersAndRejectsAChangedKitRoleOrTurn() throws LoweringRefusal {
    table(true, 0, true);
    var evidence = new Evidence();
    assertNull(evidence.verify(0));
    assertTrue(evidence.verify(1).reason().contains("mismatched"));
    missingRole = "plinth";
    assertTrue(evidence.verify(0).reason().contains("lacks role plinth"));
  }

  @Test
  void rejectsTheWrongBearingRoleEvenWhenTheSavedLayerAndLoweredTagAgree() throws LoweringRefusal {
    table(true, 0, true);
    var evidence = new Evidence();
    evidence.put(new Position(5, 66, -4), 1, "grass");
    assertTrue(evidence.verify(0).reason().contains("wrong paint"));
  }

  /// Supply AERJ 2 observations in written road order, with the higher-ranked road at index one.
  /// The test's model has two vertical blocks, so even a wrong turn leaves both cells in place.
  private final class Evidence {
    private final List<Column> ordered =
        columns.values().stream()
            .sorted(
                Comparator.comparingLong((Column c) -> c.at().x())
                    .thenComparingLong(c -> c.at().z()))
            .toList();
    private final List<RoadMeeting.Column> records = new ArrayList<>();
    private final List<Formation.Row> pins = new ArrayList<>();
    private final Position origin = new Position(5, 67, -4);
    private final Map<Position, LoweredCell> cells =
        new TreeMap<>(
            Comparator.comparingLong(Position::x)
                .thenComparingLong(Position::z)
                .thenComparingLong(Position::y));

    Evidence() {
      for (var column : ordered) {
        var base = column.at();
        long peak = base.equals(CENTER) ? 68 : column.top();
        records.add(new RoadMeeting.Column(base, NAME));
        pins.add(new Formation.Row((int) base.x(), (int) base.z(), 63, (int) peak - 60, 0));
        for (long y = 64; y <= column.top(); y++) {
          var paint = column.paint().orElse(column.strip().paint());
          put(new Position(base.x(), y, base.z()), column.strip().use().ordinal(), paint.text());
        }
      }
      put(origin, 1, "stone");
      put(new Position(5, 68, -4), 1, "stone");
    }

    void put(Position at, int use, String role) {
      var part = Part.of(RoadForms.role(use), role, STONE);
      cells.put(at, new LoweredCell(STONE, Optional.of(part)));
    }

    Stop verify(int turn) throws LoweringRefusal {
      var outline = new JunctionOutline(NAME, CENTER, 8, arms, columns, style);
      var meeting = new RoadMeeting(records, Map.of());
      var check = new JunctionCheck(problem(), detail(turn), meeting, cells, () -> false);
      return check.verify(
          outline, List.of(south, east), new Formation.Decoded(pins, List.of(), List.of()));
    }

    private JunctionDetail detail(int turn) throws LoweringRefusal {
      var bytes = ByteBuffer.allocate(65536);
      bytes.putInt(0x4145524a).put((byte) 2).putInt(2);
      token(bytes, "junction");
      token(bytes, "plaza");
      bytes.put((byte) 0).put(new byte[128]).putInt(0).putLong(4).putLong(4).putInt(3);
      bytes.putInt(2);
      token(bytes, "south");
      bytes.put(new byte[32]);
      token(bytes, "east");
      bytes.put(new byte[64]);
      position(bytes, CENTER);
      bytes.putInt(8).putInt(columns.size());
      for (var column : ordered) {
        position(bytes, column.at());
        bytes.putInt(column.road() == east ? 1 : 0);
        token(bytes, column.strip().name().text());
        bytes.put((byte) column.strip().use().ordinal()).putInt((int) column.top());
        bytes.putInt(63).put((byte) 0);
      }
      bytes.putInt(cells.size());
      cells.forEach((at, cell) -> {
        position(bytes, at);
        bytes.put((byte) 0);
        token(bytes, cell.part().orElseThrow().tag());
        token(bytes, "minecraft:air");
        bytes.putInt(0);
        token(bytes, "minecraft:stone");
        bytes.putInt(0);
      });
      bytes.putInt(0).putInt(2);
      for (int y = 0; y < 2; y++) {
        position(bytes, new Position(5, 67 + y, -4));
        token(bytes, "statue");
        position(bytes, origin);
        bytes.put((byte) turn);
        position(bytes, new Position(0, y, 0));
      }
      var checksum = new CRC32();
      checksum.update(bytes.array(), 0, bytes.position());
      return JunctionDetail.read(bytes.putInt((int) checksum.getValue()).flip());
    }
  }

  private static void position(ByteBuffer bytes, Position at) {
    bytes.putInt((int) at.x()).putInt((int) at.z()).putInt((int) at.y());
  }

  private static void token(ByteBuffer bytes, String value) {
    bytes.put((byte) value.length()).put(value.getBytes(StandardCharsets.US_ASCII));
  }

  private Problem problem() {
    var junction =
        (Element)
            Proxy.newProxyInstance(
                Element.class.getClassLoader(),
                new Class<?>[] {Element.class},
                (_, method, args) ->
                    switch (method.getName()) {
                      case "name" -> NAME;
                      case "count" -> 2;
                      case "element" -> (int) args[1] == 0 ? south.name() : east.name();
                      case "kitOrDefault" -> kit();
                      default -> throw new AssertionError(method);
                    });
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" -> junction;
                  case "bounds" -> SITE;
                  case "setting" ->
                      Proxy.newProxyInstance(
                          Setting.class.getClassLoader(),
                          new Class<?>[] {Setting.class},
                          (_, _, _) -> 3L);
                  case "lower" -> lower((List<?>) args[0]);
                  default -> throw new AssertionError(method);
                });
  }

  private static Lowered lower(List<?> forms) {
    var result = new LinkedHashMap<Position, LoweredCell>();
    for (var form : forms) {
      switch (form) {
        case Form.Cells deck ->
            deck.parts()
                .forEach((at, part) ->
                    result.put(at, new LoweredCell(part.content(), Optional.of(part))));
        case Form.Stamp stamp -> {
          var origin = ((Anchor.At) stamp.origin()).position();
          assertEquals(0, stamp.turns());
          stamp
              .parts()
              .forEach((offset, part) -> {
                var at = new Position(origin.x(), origin.y() + offset.y(), origin.z());
                result.put(at, new LoweredCell(part.content(), Optional.of(part)));
              });
        }
        default -> throw new AssertionError(form);
      }
    }
    return new Lowered(result, Map.of());
  }

  private Kit kit() {
    return (Kit)
        Proxy.newProxyInstance(
            Kit.class.getClassLoader(),
            new Class<?>[] {Kit.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "hasPart" -> !absent && MODEL.equals(args[0]);
                  case "hasRole" -> !missingRole.equals(((Name) args[0]).text());
                  case "role" -> STONE;
                  case "part" -> {
                    var painter = (KitPainter) args[1];
                    var cells = new LinkedHashMap<Position, Part>();
                    for (var offset : model) {
                      cells.put(offset, painter.paint(new Name("stone"), STONE).orElseThrow());
                    }
                    yield cells;
                  }
                  default -> throw new AssertionError(method);
                });
  }
}
