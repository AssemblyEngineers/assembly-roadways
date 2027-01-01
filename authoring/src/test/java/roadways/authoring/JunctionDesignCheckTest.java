package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import java.util.function.BiFunction;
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
import roadways.authoring.JunctionStyle.Fitting;
import roadways.authoring.JunctionStyle.Mark;

/// Hand-written AERJ 3 evidence for an asymmetric two-sided crossing. Neither the road painter,
/// junction solver, history writer nor the kit turn code supplies any of the observations.
final class JunctionDesignCheckTest {
  private static final Name MEETING = new Name("meeting");
  private static final Name ROAD = new Name("street");
  private static final Name LAMP = new Name("lamp");
  private static final Position CENTER = at(0, 0, 0);
  private static final Box SITE = new Box(at(-8, -2, -8), at(8, 10, 8));
  private static final BlockState STONE = block("stone");
  private static final BlockState AIR = block("air");
  private static final Position HEAD = at(3, 4, -1);
  private static final Position STOP = at(3, 0, -1);
  private final RoadDeck road =
      RoadDeck.lay(
          RoadMembers.road(7, List.of(at(-5, 0, 0), at(5, 0, 0))),
          RoadMembers.type(border("edge", 1), RoadMembers.remainder("lane", 0), border("walk", 2)));
  private final Map<Position, Column> columns = new LinkedHashMap<>();
  private final Map<Position, LoweredCell> actual =
      new TreeMap<>(
          Comparator.comparingLong(Position::x)
              .thenComparingLong(Position::z)
              .thenComparingLong(Position::y));
  private final Map<Position, JunctionDetail.Fitting> fittings = new LinkedHashMap<>();
  private final List<Formation.Row> pins = new ArrayList<>();
  private final List<RoadMeeting.Column> records = new ArrayList<>();
  private final List<RoadDeck> roads = new ArrayList<>(List.of(road));
  private final Map<Position, Name> model = new LinkedHashMap<>();
  private final List<Mark> marks =
      List.of(
          new Mark(new Name("band"), 1, 1, false, 1, 1, new Name("stripe"), 1),
          new Mark(new Name("stop"), 1, 1, true, 1, 0, new Name("bar"), 0));
  private JunctionStyle style = new JunctionStyle(marks, List.of(new Fitting(LAMP, 1, 0)), 0);
  private String absent = "";
  private int openingHeadroom = 2;

  JunctionDesignCheckTest() {
    for (var original : road.columns()) {
      var at = original.at();
      if (Math.abs(at.x()) <= 3) {
        columns.put(at, surface(Column.from(road, original)));
      }
    }
    for (int x = -3; x <= 3; x++) {
      for (int z = -3; z <= 3; z++) {
        deck(x, z);
      }
    }
    for (int y = 0; y <= 2; y++) {
      model.put(at(0, y, 0), new Name("pole"));
    }
    model.put(at(0, 2, 1), new Name("face"));
    fitting(3, -2, 0, "east");
    fitting(-3, 2, 2, "west");
  }

  private static org.assemblyengine.extension.api.RecordValue border(String name, int use) {
    return RoadMembers.strip(
        Map.of(
            "name", new Name(name), "use", use, "width", 2L, "paint", new Name("stone"), "up", 1L));
  }

  private static Position at(int x, int y, int z) {
    return new Position(x, y, z);
  }

  private static BlockState block(String name) {
    return new BlockState("minecraft:" + name, Map.of());
  }

  private static BlockState face(String direction) {
    return new BlockState("minecraft:observer", Map.of("facing", direction, "powered", "false"));
  }

  private static Column surface(Column column) {
    var at = column.at();
    if (Math.abs(at.z()) >= 2) {
      return at.x() == 0 && at.z() >= 2 ? column.marked(1, Optional.empty()) : column;
    }
    if (at.x() == 0) {
      return column.marked(1, at.z() == 0 ? Optional.empty() : Optional.of(new Name("stripe")));
    }
    if (Math.abs(at.x()) == 1) {
      return column.withStep(new Position(at.x(), 1, at.z()));
    }
    if (Math.abs(at.x()) == 3 && at.z() == -Long.signum(at.x())) {
      return column.marked(0, Optional.of(new Name("bar")));
    }
    return column;
  }

  /// Leave the air under the overhang empty, but pin through its last block.
  private void deck(int x, int z) {
    var base = at(x, 0, z);
    records.add(new RoadMeeting.Column(base, MEETING));
    int use = z <= -2 ? 1 : z >= 2 ? 2 : 0;
    int top = use != 0 || Math.abs(x) <= 1 ? 1 : 0;
    int high = Math.abs(x) == 3 && z * x < 0 && Math.abs(z) <= 2 ? 4 : top;
    pins.add(new Formation.Row(x, z, -1, high + 4, 0));
    for (int y = 0; y <= top; y++) {
      String paint = paint(x, y, z, use);
      put(at(x, y, z), use, paint, STONE);
    }
  }

  private static String paint(int x, int y, int z, int use) {
    if (use != 0) {
      return "stone";
    }
    if (y == 1 && Math.abs(x) == 1) {
      return "step";
    }
    if (y == 1 && z != 0) {
      return "stripe";
    }
    return Math.abs(x) == 3 && z == -Integer.signum(x) ? "bar" : "brick";
  }

  private void put(Position at, int use, String tag, BlockState state) {
    var part = Part.of(RoadForms.role(use), tag, state);
    actual.put(at, new LoweredCell(state, Optional.of(part)));
  }

  private void fitting(int x, int z, int turn, String direction) {
    var origin = at(x, 2, z);
    for (int y = 0; y <= 2; y++) {
      var at = at(x, 2 + y, z);
      put(at, 1, "pole", STONE);
      fittings.put(
          at, new JunctionDetail.Fitting(LAMP, origin, turn, at(0, y, 0), new Name("pole")));
    }
    var at = at(x, 4, z + Integer.signum(x));
    put(at, 1, "face", face(direction));
    fittings.put(at, new JunctionDetail.Fitting(LAMP, origin, turn, at(0, 2, 1), new Name("face")));
  }

  @Test
  void acceptsTheRaisedGapTwoStepsEnteringHalfAndTurnedCantilevers() throws LoweringRefusal {
    assertNull(check());
  }

  @Test
  void rejectsAnOpeningRecordedAsAnOrdinaryWalk() throws LoweringRefusal {
    openingHeadroom = 0;
    var failure = check();
    assertNotNull(failure);
    assertEquals(at(0, 0, 2), failure.box().min());
  }

  @Test
  void rejectsANonBearingTopOnTheOpenedWalk() throws LoweringRefusal {
    var top = at(0, 1, 2);
    put(top, 2, "stone", block("torch"));
    var failure = check();
    assertNotNull(failure);
    assertEquals(top, failure.box().min());
    assertTrue(failure.reason().contains("bearing surface"), failure.reason());
  }

  @Test
  void rejectsAReversedStopLineAndPaintOnTheMiddleLane() throws LoweringRefusal {
    columns.put(STOP, columns.get(STOP).marked(0, Optional.empty()));
    columns.put(at(3, 0, 1), columns.get(at(3, 0, 1)).marked(0, Optional.of(new Name("bar"))));
    stopped("mark");
    columns.put(STOP, columns.get(STOP).marked(0, Optional.of(new Name("bar"))));
    columns.put(at(3, 0, 1), columns.get(at(3, 0, 1)).marked(0, Optional.empty()));
    columns.put(at(3, 0, 0), columns.get(at(3, 0, 0)).marked(0, Optional.of(new Name("bar"))));
    stopped("mark");
  }

  @Test
  void rejectsAFlatGapOrMissingLowStepEvenWhenTheOutlineAgreesWithItself() throws LoweringRefusal {
    columns.put(CENTER, columns.get(CENTER).marked(0, Optional.empty()));
    stopped("rise");
    columns.put(CENTER, columns.get(CENTER).marked(1, Optional.empty()));
    var low = at(-1, 0, 0);
    columns.put(low, columns.get(low).marked(0, Optional.empty()));
    stopped("step");
  }

  @Test
  void rejectsWrongTurnedPropertiesEvenWhenTheSavedAndLoweredStatesAgree() throws LoweringRefusal {
    put(HEAD, 1, "face", face("west"));
    stopped("turn");
  }

  @Test
  void rejectsAConsistentlyReversedSavedTurnAndOffset() throws LoweringRefusal {
    var west = at(-3, 2, 2);
    for (int y = 0; y <= 2; y++) {
      fittings.put(
          at(-3, 2 + y, 2),
          new JunctionDetail.Fitting(LAMP, west, 0, at(0, y, 0), new Name("pole")));
    }
    fittings.put(
        at(-3, 4, 1), new JunctionDetail.Fitting(LAMP, west, 0, at(0, 2, -1), new Name("face")));
    stopped("mismatched");
  }

  @Test
  void rejectsTheWrongRoleOnAnOtherwiseCorrectPart() throws LoweringRefusal {
    put(HEAD, 0, "face", face("east"));
    stopped("role");
  }

  @Test
  void rejectsAnUndeclaredFittingAndAnOmittedPartBlock() throws LoweringRefusal {
    style = new JunctionStyle(marks, List.of(), 0);
    stopped("top");
    style = new JunctionStyle(marks, List.of(new Fitting(LAMP, 1, 0)), 0);
    actual.remove(HEAD);
    fittings.remove(HEAD);
    stopped("top");
  }

  @Test
  void rejectsAChangedKitOffsetOrADisconnectedModel() throws LoweringRefusal {
    model.remove(at(0, 2, 1));
    model.put(at(0, 2, -1), new Name("pole"));
    model.put(at(0, 2, -2), new Name("face"));
    stopped("outline");
    model.remove(at(0, 2, 0));
    stopped("disconnected");
  }

  @Test
  void rejectsMissingKitEntriesAndUnsupportedFooting() throws LoweringRefusal {
    absent = "stripe";
    stopped("mark role");
    absent = "lamp";
    stopped("lacks part");
    absent = "";
    put(at(3, 1, -2), 1, "stone", block("torch"));
    stopped("supporting");
  }

  @Test
  void rejectsIntrusionThroughTheLastClearBlockAndOverlappingParts() throws LoweringRefusal {
    model.remove(at(0, 2, 1));
    model.put(at(0, 1, 1), new Name("face"));
    stopped("lane clearance");
    model.remove(at(0, 1, 1));
    style = new JunctionStyle(marks, List.of(new Fitting(LAMP, 1, 0), new Fitting(LAMP, 1, 0)), 0);
    stopped("overlap");
  }

  @Test
  void rejectsAFalsePinOrAnOverheadRoadTooCloseToTheLamp() throws LoweringRefusal {
    var pin = pins.getFirst();
    pins.set(0, new Formation.Row(pin.x(), pin.z(), -1, 4, 0));
    stopped("pins");
    pins.set(0, pin);
    roads.add(
        RoadDeck.lay(
            RoadMembers.road(1, List.of(at(3, 7, -5), at(3, 7, 5))),
            RoadMembers.type(RoadMembers.remainder("lane", 0))));
    stopped("clearance");
  }

  @Test
  void refusesAStopWithOnlyDepartingAndMiddleOffsetsOnOneArm() {
    var stop = new Mark(new Name("stop"), 1, 1, true, 1, 0, new Name("bar"), 0);
    var outline = sparseBand(new JunctionStyle(List.of(stop), List.of(), 0), 1);
    var failure = assertThrows(RoadDeck.Refusal.class, () -> checkMarks(outline));
    assertTrue(failure.getMessage().contains("no selected travel column"));
    assertEquals(at(3, 0, 0), failure.stop().box().min());
  }

  @Test
  void acceptsSelectionOnOnlyOneStationAndCountsAnUnpaintedGap() {
    var deep = new Mark(new Name("deep"), 1, 2, true, 1, 0, new Name("bar"), 0);
    checkMarks(sparseBand(new JunctionStyle(List.of(deep), List.of(), 0), 2));
    var gap = new Mark(new Name("gap"), 1, 1, true, 1, 1, new Name("bar"), 0);
    checkMarks(sparseBand(new JunctionStyle(List.of(gap), List.of(), 0), 1));
  }

  @Test
  void requiresAirOverTravelEvenWithoutConfiguredClearance() {
    var request = new JunctionStyle(List.of(), List.of(new Fitting(LAMP, 2, 0)), 0);
    var outline = sparseBand(request, 2);
    model.clear();
    model.put(CENTER, new Name("pole"));
    model.put(at(0, 0, 1), new Name("pole"));
    var failure =
        assertThrows(RoadDeck.Refusal.class, () -> checkParts(outline, new ArrayList<>(), 0));
    assertTrue(failure.getMessage().contains("lane clearance"));

    model.remove(at(0, 0, 1));
    model.put(at(0, 1, 0), new Name("pole"));
    model.put(at(0, 1, 1), new Name("pole"));
    var forms = new ArrayList<Form>();
    checkParts(outline, forms, 0);
    assertEquals(2, forms.size());
  }

  @Test
  void choosesTheNextOccupiedExteriorOffsetButNeverBorrowsFromAnotherStation() {
    var request = new JunctionStyle(List.of(), List.of(new Fitting(LAMP, 1, 0)), 0);
    var outline = sparseBand(request, 1);
    var forms = new ArrayList<Form>();
    checkParts(outline, forms);
    var stamp = (Form.Stamp) forms.getLast();
    assertEquals(new Anchor.At(at(3, 1, -4)), stamp.origin());

    var missing = sparseBand(request, 1, true);
    var failure =
        assertThrows(RoadDeck.Refusal.class, () -> checkParts(missing, new ArrayList<>()));
    assertTrue(failure.getMessage().contains("no walk or edge"));
  }

  private static void checkMarks(JunctionOutline outline) {
    new JunctionMarkCheck(outline, new JunctionLimit(MEETING, CENTER, () -> false)).check();
  }

  private void checkParts(JunctionOutline outline, List<Form> forms) {
    model.clear();
    model.put(CENTER, new Name("pole"));
    checkParts(outline, forms, 3);
  }

  private void checkParts(JunctionOutline outline, List<Form> forms, int clearance) {
    var limit = new JunctionLimit(MEETING, CENTER, () -> false);
    var checker = new JunctionMarkCheck(outline, limit);
    var surfaces = checker.check();
    var parts =
        new JunctionPartCheck(
            outline, checker, limit, kit(), SITE, clearance, surfaces, actual, forms);
    parts.check(List.of(outline.arms().getFirst().road()));
  }

  private JunctionOutline sparseBand(JunctionStyle design, int extent) {
    return sparseBand(design, extent, false);
  }

  /// Hand-build the sparse station of a slant. The written lanes are -2 through 2. At the east arm
  /// the arriving half has either no cells or only the second offset.
  private JunctionOutline sparseBand(JunctionStyle design, int extent, boolean missingSide) {
    var full =
        RoadDeck.lay(
            RoadMembers.road(9, List.of(at(-6, 0, 0), at(6, 0, 0))),
            RoadMembers.type(
                RoadMembers.strip("edge", 1, 2),
                RoadMembers.remainder("lane", 0),
                RoadMembers.strip("walk", 2, 2)));
    boolean gap = !design.marks().isEmpty() && design.marks().getFirst().off() == 1;
    var retained =
        full.columns().stream()
            .filter(c -> {
              if (c.at().x() != 3) {
                return true;
              }
              if (!design.parts().isEmpty()) {
                return c.offset() != -3 && (!missingSide || c.offset() != -4);
              }
              return c.offset() != -2 && (gap || c.offset() != -1);
            })
            .toList();
    var sparse = full.tapered(retained, RoadTapers.Profiles.NONE);
    var surface = new LinkedHashMap<Position, Column>();
    for (var original : sparse.columns()) {
      var at = original.at();
      if (Math.abs(at.x()) > 2 + extent) {
        continue;
      }
      var column = Column.from(sparse, original);
      if (!design.marks().isEmpty() && painted(at, gap)) {
        column = column.marked(0, Optional.of(new Name("bar")));
      }
      surface.put(at, column);
      put(at, original.strip().use().ordinal(), "stone", STONE);
    }
    return new JunctionOutline(
        MEETING,
        CENTER,
        2,
        List.of(new Arm(sparse, 4, -1, extent), new Arm(sparse, 8, 1, extent)),
        surface,
        design);
  }

  private static boolean painted(Position at, boolean gap) {
    if (at.x() <= -3) {
      return at.z() == 2 || !gap && at.z() == 1;
    }
    return at.x() == 4 && (at.z() == -2 || at.z() == -1);
  }

  private void stopped(String reason) throws LoweringRefusal {
    var failure = check();
    assertNotNull(failure, reason);
    assertTrue(failure.reason().contains(reason), failure.reason());
  }

  private Stop check() throws LoweringRefusal {
    var outline =
        new JunctionOutline(
            MEETING,
            CENTER,
            2,
            List.of(new Arm(road, 3, -1, 1), new Arm(road, 7, 1, 1)),
            columns,
            style);
    var detail = detail();
    var checker =
        new JunctionCheck(
            problem(), detail, new RoadMeeting(records, Map.of()), actual, () -> false);
    return checker.verify(outline, roads, new Formation.Decoded(pins, List.of(), List.of()));
  }

  private Problem problem() {
    var junction =
        view(
            Element.class,
            (method, _) ->
                switch (method) {
                  case "name" -> MEETING;
                  case "count" -> 1;
                  case "element" -> ROAD;
                  case "kitOrDefault" -> kit();
                  default -> throw new AssertionError(method);
                });
    return view(
        Problem.class,
        (method, args) ->
            switch (method) {
              case "element" -> junction;
              case "bounds" -> SITE;
              case "setting" -> view(Setting.class, (_, _) -> 3L);
              case "lower" -> lower((List<?>) args[0]);
              default -> throw new AssertionError(method);
            });
  }

  private Kit kit() {
    return view(
        Kit.class,
        (method, args) -> {
          var name = (Name) args[0];
          return switch (method) {
            case "hasRole", "hasPart" -> !name.text().equals(absent);
            case "role" -> name.text().equals("face") ? face("east") : STONE;
            case "part" -> {
              var painter = (KitPainter) args[1];
              var parts = new LinkedHashMap<Position, Part>();
              model.forEach((at, role) ->
                  parts.put(
                      at,
                      painter
                          .paint(role, role.text().equals("face") ? face("east") : STONE)
                          .orElseThrow()));
              yield parts;
            }
            default -> throw new AssertionError(method);
          };
        });
  }

  /// The test lowerer deliberately supports only the two expected outward turns.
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
          int sign = origin.x() > 0 ? 1 : -1;
          assertEquals(sign == 1 ? 0 : 2, stamp.turns());
          stamp
              .parts()
              .forEach((offset, part) -> {
                var at =
                    new Position(
                        origin.x() + sign * offset.x(),
                        origin.y() + offset.y(),
                        origin.z() + sign * offset.z());
                var state =
                    part.tag().equals("face") ? face(sign == 1 ? "east" : "west") : part.content();
                result.put(at, new LoweredCell(state, Optional.of(part)));
              });
        }
        default -> throw new AssertionError(form);
      }
    }
    return new Lowered(result, Map.of());
  }

  private static <T> T view(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (_, method, args) -> read.apply(method.getName(), args)));
  }

  /// Encode the fixed column table and the test's independently supplied observations.
  private JunctionDetail detail() throws LoweringRefusal {
    var bytes = ByteBuffer.allocate(16384);
    bytes.putInt(0x4145524a).put((byte) 3).putInt(3);
    token(bytes, "junction");
    token(bytes, "meeting");
    bytes.put((byte) 0).put(new byte[128]).putInt(0).putLong(4).putLong(4).putInt(3);
    bytes.putInt(1);
    token(bytes, "street");
    bytes.put(new byte[64]);
    position(bytes, CENTER);
    bytes.putInt(2).putInt(records.size());
    for (var record : records) {
      var base = record.at();
      position(bytes, base);
      bytes.putInt(0);
      token(bytes, base.z() <= -2 ? "edge" : base.z() >= 2 ? "walk" : "lane");
      bytes.put((byte) (base.z() <= -2 ? 1 : base.z() >= 2 ? 2 : 0));
      int headroom = Math.abs(base.z()) >= 2 ? 0 : 1;
      if (base.equals(at(0, 0, 3))) {
        headroom = 2;
      } else if (base.equals(at(0, 0, 2))) {
        headroom = openingHeadroom;
      }
      bytes.put((byte) headroom);
      bytes.putInt(Math.abs(base.z()) >= 2 || Math.abs(base.x()) <= 1 ? 1 : 0);
      bytes.putInt(-1).put((byte) 0);
    }
    bytes.putInt(actual.size());
    actual.forEach((at, cell) -> {
      position(bytes, at);
      bytes.put((byte) 0);
      token(bytes, cell.part().orElseThrow().tag());
      state(bytes, AIR);
      state(bytes, cell.state());
    });
    bytes.putInt(0).putInt(fittings.size());
    for (var at : actual.keySet()) {
      var fitting = fittings.get(at);
      if (fitting != null) {
        position(bytes, at);
        token(bytes, fitting.name().text());
        position(bytes, fitting.origin());
        bytes.put((byte) fitting.turn());
        position(bytes, fitting.offset());
      }
    }
    var checksum = new CRC32();
    checksum.update(bytes.array(), 0, bytes.position());
    return JunctionDetail.read(bytes.putInt((int) checksum.getValue()).flip());
  }

  private static void position(ByteBuffer bytes, Position at) {
    bytes.putInt((int) at.x()).putInt((int) at.z()).putInt((int) at.y());
  }

  private static void token(ByteBuffer bytes, String value) {
    bytes.put((byte) value.length()).put(value.getBytes(StandardCharsets.US_ASCII));
  }

  private static void state(ByteBuffer bytes, BlockState state) {
    token(bytes, state.block());
    bytes.putInt(state.properties().size());
    state
        .properties()
        .forEach((key, value) -> {
          token(bytes, key);
          token(bytes, value);
        });
  }
}
