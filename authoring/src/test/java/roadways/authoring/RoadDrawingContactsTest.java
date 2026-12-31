package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.authoring.api.ToolPeers;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import urban_infrastructure.Engine;
import urban_infrastructure.Solved;

/// Exercise the registered worker sessions with member-only views and ordinary sequence positions.
final class RoadDrawingContactsTest {
  private static final Name ROAD = new Name("road");
  private static final Name DRAWN = new Name("drawn");
  private static final Element DRIVE = type(remainder("lane", 0));
  private static final Element PRESET =
      element(RoadPreset.VALUE.type().text(), Map.of("strips", List.of(remainder("way", 0))));

  /// A second read of a capture or any member after opening fails immediately.
  private static final class Binding implements ToolPeers {
    private final List<Element> roads;
    private final List<Element> types;
    private final OptionalLong written;
    private final List<String> reads = new ArrayList<>();
    private boolean closed;

    Binding(List<Element> roads, List<Element> types, OptionalLong written) {
      this.roads = roads;
      this.types = types;
      this.written = written;
    }

    private Element guard(Element element) {
      return CapturedView.forward(
          Element.class,
          element,
          (_, _) -> {
            if (closed) {
              throw new AssertionError("Member read after opening");
            }
            return null;
          });
    }

    @Override
    public List<Element> peers(Name kind) {
      reads.add(kind.text());
      var members =
          switch (kind.text()) {
            case "road" -> roads;
            case "road_type" -> types;
            default -> throw new AssertionError(kind);
          };
      return members.stream().map(this::guard).toList();
    }

    @Override
    public List<Element> peersNear(Name kind, List<Box> boxes) {
      throw new AssertionError("The session already has its peers");
    }

    ToolView view() {
      return new ToolView(
          Optional.of(this),
          (group, name) -> {
            assertEquals("urban_infrastructure", group.text());
            assertEquals("clear_over_road", name.text());
            reads.add(name.text());
            var setting =
                (Setting)
                    Proxy.newProxyInstance(
                        Setting.class.getClassLoader(),
                        new Class<?>[] {Setting.class},
                        (_, method, _) ->
                            switch (method.getName()) {
                              case "integerOrDefault" -> written.orElse(Engine.CLEAR_OVER_ROAD);
                              default -> throw new AssertionError(method);
                            });
            return Optional.of(setting);
          });
    }

    void checkReads() {
      assertEquals(List.of("clear_over_road", "road_type", "road"), reads);
    }
  }

  @Test
  void aTentativePointShowsTheChosenHeightAndUsesTheSameRulesAsTheLine() {
    var binding = binding(street("west", 64, 3, -12, 12));
    var session = scratch(binding.view());
    binding.closed = true;
    var point = new SequenceInput(List.of(new Position(0, 67, 0)));
    var automatic = session.preview(point, List.of());
    assertEquals(
        new OverlayColumn(0, 0, 64, 64, OverlayStyle.PROPOSED), automatic.overlay().getFirst());
    assertTrue(automatic.text().orElseThrow().contains("Took road height 64"));
    var typed = session.preview(point, List.of(0));
    assertTrue(typed.text().orElseThrow().contains("Typed height 67"));
    assertTrue(typed.text().orElseThrow().contains("gap 3 blocks. Roads clash."));
    assertEquals(new OverlayColumn(0, 0, 64, 67, OverlayStyle.WARNING), typed.overlay().getLast());
    var line = new SequenceInput(List.of(new Position(0, 67, -24), point.points().getFirst()));
    assertTrue(session.preview(line, List.of(1)).overlay().contains(typed.overlay().getLast()));
    var same = new SequenceInput(List.of(new Position(0, 64, 0)));
    assertTrue(session.preview(same, List.of(0)).text().orElseThrow().contains("Typed height 64"));
    assertEquals(automatic, session.preview(same, List.of()));
    var higher = new SequenceInput(List.of(new Position(0, 69, 0)));
    assertTrue(
        session.preview(higher, List.of(0)).text().orElseThrow().contains("Roads pass over."));
    var lower = new SequenceInput(List.of(new Position(0, 59, 0)));
    assertTrue(
        session.preview(lower, List.of(0)).text().orElseThrow().contains("Roads pass over."));
    assertTrue(session.state().handles().isEmpty());
    binding.checkReads();
  }

  @Test
  void deliberateChoicesFollowTheirVerticesAcrossInsertionsRemovalAndRetries() {
    var binding = binding(street("west", 64, 3, -12, 12));
    var session = scratch(binding.view());
    binding.closed = true;
    var first = new Position(0, 69, 0);
    var last = new Position(0, 69, 24);
    var input = new SequenceInput(List.of(first, last));
    var before = session.gesture(input, List.of(0));
    var preview = session.preview(input, List.of());
    assertEquals(
        new Position(0, 64, 0), ((OverlayLine) preview.overlay().getFirst()).points().getFirst());
    assertEquals(before, session.state());
    assertEquals(before.proposal(), session.commit());
    assertEquals(before, session.gesture(input, List.of(0)));
    var extra = new Position(0, 69, -24);
    var edited = new SequenceInput(List.of(extra, first, last));
    var changed = session.gesture(edited, List.of(1));
    assertEquals(lineEdit(edited.points()), changed.proposal().edits().getFirst());
    assertEquals(before, session.remove(RoadTool.LINE, 0));
    assertEquals(before, session.gesture(input, List.of(0)));
    assertEquals(preview.overlay(), session.gesture(input, List.of()).overlay());
    binding.checkReads();
  }

  @Test
  void stackedRoadsKeepTheSuppliedHeightAndDoNotInventAContact() {
    var binding = binding(street("low", 64, 3, -12, 12), street("high", 74, 3, -12, 12));
    var session = scratch(binding.view());
    binding.closed = true;
    var input = new SequenceInput(List.of(new Position(0, 69, 0)));
    var preview = session.preview(input, List.of());
    assertTrue(preview.text().orElseThrow().contains("Several road heights"));
    assertEquals(
        List.of(new OverlayColumn(0, 0, 69, 69, OverlayStyle.PROPOSED)), preview.overlay());
    binding.checkReads();
  }

  @Test
  void invalidChoicesAndRefusedLinesLeaveTheLastProposalIntact() {
    var session = scratch(binding(street("west", 64, 3, -12, 12)).view());
    var input = new SequenceInput(line(69));
    var before = session.gesture(input, List.of());
    for (var indices : List.of(List.of(-1), List.of(2), List.of(1, 0), List.of(0, 0))) {
      assertThrows(ToolInputRefused.class, () -> session.preview(input, indices));
      assertThrows(ToolInputRefused.class, () -> session.gesture(input, indices));
    }
    assertThrows(
        ToolInputRefused.class, () -> session.preview(new SequenceInput(List.of()), List.of()));
    assertThrows(
        ToolInputRefused.class,
        () -> session.gesture(new SequenceInput(List.of(input.points().getFirst())), List.of()));
    var repeated = new SequenceInput(List.of(input.points().getFirst(), input.points().getFirst()));
    assertThrows(ToolInputRefused.class, () -> session.preview(repeated, List.of(1)));
    assertEquals(before, session.state());
    assertEquals(before.proposal(), session.commit());
  }

  @Test
  void changingACapturedClimbDoesNotChangeTheChosenHeightButTheSolverSeesTheClash() {
    var roads = new ArrayList<>(List.of(street("west", 64, 3, -12, 12)));
    var binding = new Binding(roads, List.of(DRIVE, PRESET), OptionalLong.empty());
    var session = scratch(binding.view());
    binding.closed = true;
    var input = new SequenceInput(List.of(new Position(0, 64, -24), new Position(0, 80, 0)));
    var before = session.preview(input, List.of());
    roads.set(0, street("west", 67, 3, -12, 12));
    assertEquals(before, session.preview(input, List.of()));
    var chosen = ((OverlayLine) before.overlay().getFirst()).points();
    assertEquals(64, chosen.getLast().y());
    assertEquals(before.overlay(), session.gesture(input, List.of()).overlay());
    assertEquals(lineEdit(chosen), session.commit().edits().getFirst());
    var deck = RoadDeck.proposed(DRAWN, RoadPreset.VALUE.width(), PRESET, chosen, List.of());
    var peer = RoadDeck.lay(roads.getFirst(), DRIVE);
    assertThrows(
        RoadDeck.Refusal.class,
        () -> deck.meet(List.of(peer), Math.toIntExact(Engine.CLEAR_OVER_ROAD)));
    binding.checkReads();
  }

  @Test
  void measuresPreviewCallbacksAgainstOneOpeningCapture() {
    for (int size : List.of(60, 500)) {
      measure(size);
    }
  }

  /// Measure local callbacks only. The engine and Studio measure transport and display separately.
  private static void measure(int size) {
    var roads = new ArrayList<Element>();
    for (int index = 0; index < size; index++) {
      roads.add(
          road(
              "street_" + index,
              3,
              List.of(new Position(-12, 64, index * 12L), new Position(12, 64, index * 12L))));
    }
    var binding = new Binding(roads, List.of(DRIVE, PRESET), OptionalLong.empty());
    long start = System.nanoTime();
    var session = scratch(binding.view());
    long opening = System.nanoTime() - start;
    binding.closed = true;
    var times = new long[300];
    var memory = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    long thread = Thread.currentThread().threadId();
    long allocated = memory.getThreadAllocatedBytes(thread);
    long first = 0;
    for (int index = -1; index < times.length; index++) {
      var input =
          new SequenceInput(List.of(new Position(0, 64, -12), new Position(index % 3, 64, 36)));
      start = System.nanoTime();
      var preview = session.preview(input, List.of());
      long elapsed = System.nanoTime() - start;
      assertTrue(preview.text().orElseThrow().contains("Roads join"));
      if (index < 0) {
        first = elapsed;
      } else {
        times[index] = elapsed;
      }
    }
    allocated = memory.getThreadAllocatedBytes(thread) - allocated;
    Arrays.sort(times);
    System.out.printf(
        "Roads %d opening %d first %d median %d p95 %d worst %d total %d ns, allocated %d bytes%n",
        size,
        opening,
        first,
        times[149],
        times[284],
        times[299],
        Arrays.stream(times).sum(),
        allocated);
    binding.checkReads();
  }

  @Test
  void joinsTwoClimbingStreetsAtTheirOuterColumnsWithoutTypedHeights() {
    var west = road("west", 5, List.of(new Position(-18, 61, -12), new Position(18, 67, -12)));
    var east = road("east", 5, List.of(new Position(-18, 64, 12), new Position(18, 70, 12)));
    var binding = binding(west, east);
    var session = scratch(binding.view());
    binding.closed = true;
    var points = List.of(new Position(0, 64, -10), new Position(0, 67, 10));
    var input = new SequenceInput(List.of(new Position(0, 90, -10), new Position(0, 90, 10)));
    var preview = session.preview(input, List.of());
    assertTrue(preview.text().orElseThrow().contains("Took road height 67"));
    assertTrue(preview.text().orElseThrow().contains("Roads join"));
    var drawn = session.gesture(input, List.of());
    assertEquals(preview.overlay(), drawn.overlay());
    assertEquals(new Point(0, 64000, -10000), drawn.handles().getFirst().position());
    assertEquals(new Point(0, 67000, 10000), drawn.handles().getLast().position());
    assertEquals(lineEdit(points), session.commit().edits().getFirst());
    assertMark(drawn, 0, -10, 64, 64, OverlayStyle.GUIDE);
    assertMark(drawn, 0, 10, 67, 67, OverlayStyle.GUIDE);
    var lane = RoadDeck.proposed(DRAWN, RoadPreset.VALUE.width(), PRESET, points, List.of());
    var joined =
        lane.meet(
            List.of(RoadDeck.lay(west, DRIVE), RoadDeck.lay(east, DRIVE)),
            Math.toIntExact(Engine.CLEAR_OVER_ROAD));
    for (var point : points) {
      assertTrue(
          joined.crossed(
              joined.columns().stream()
                  .filter(column -> column.at().equals(point))
                  .findFirst()
                  .orElseThrow()));
    }
    binding.checkReads();
  }

  @Test
  void showsBothDirectionsAndTheClashBetweenCornersWhileKeepingTheEnteredHeight() {
    var binding = binding(street("west", 64, 3, -12, 12));
    var draft = scratch(binding.view());
    binding.closed = true;
    assertMark(draw(draft, 65), 0, 0, 64, 65, OverlayStyle.GUIDE);
    assertMark(draw(draft, 67), 0, 0, 64, 67, OverlayStyle.WARNING);
    assertMark(draw(draft, 69), 0, 0, 64, 69, OverlayStyle.GUIDE);
    assertMark(draw(draft, 59), 0, 0, 59, 64, OverlayStyle.GUIDE);
    assertMark(draw(draft, 61), 0, 0, 61, 64, OverlayStyle.WARNING);
    var points = List.of(new Position(0, 70, -24), new Position(0, 70, 0));
    var drawn = draft.gesture(new SequenceInput(points), List.of(1));
    assertEquals(new Point(0, 70000, 0), drawn.handles().getLast().position());
    assertEquals(lineEdit(points), draft.commit().edits().getFirst());
    assertMark(drawn, 0, 0, 64, 70, OverlayStyle.GUIDE);
    binding.checkReads();
  }

  @Test
  void aTentativeCenterClearsEvenWhenItsRightCurbWouldClash() {
    var curb =
        strip(
            Map.of(
                "name",
                new Name("curb"),
                "use",
                1,
                "width",
                1L,
                "up",
                1L,
                "paint",
                new Name("stone")));
    var surface = element("mixed", Map.of("strips", List.of(remainder("lane", 0), curb)));
    var binding =
        new Binding(
            List.of(street("upper", 69, 3, -12, 12)), List.of(DRIVE, surface), OptionalLong.of(4));
    var target = element("drawn", Map.of("type", surface.name(), "width", 3L, "line", line(64)));
    var session =
        (SequencePreviewSession) RoadTool.declaration().tool().begin(target, binding.view());
    binding.closed = true;
    var point = new SequenceInput(List.of(new Position(0, 64, 0)));
    var preview = session.preview(point, List.of(0));
    assertTrue(preview.text().orElseThrow().contains("gap 5 blocks. Roads pass over."));
    assertEquals(new OverlayColumn(0, 0, 64, 69, OverlayStyle.GUIDE), preview.overlay().getLast());
    assertTrue(session.state().overlay().contains(preview.overlay().getLast()));
    binding.checkReads();
  }

  @Test
  void aTentativeCenterOutsideTheHostRangeCannotReportAContact() {
    for (long up : List.of((long) Solved.MAX_HEIGHT - 63, Long.MAX_VALUE)) {
      var session = raisedCenter(up);
      var point = new SequenceInput(List.of(new Position(0, 64, 0)));
      var preview = session.preview(point, List.of(0));
      assertEquals(
          List.of(new OverlayColumn(0, 0, 64, 64, OverlayStyle.PROPOSED)), preview.overlay());
      assertTrue(preview.text().orElseThrow().contains("Check the line before comparing roads."));
    }
  }

  @Test
  void anOverlappingSurfaceReportsOverlapForThePointAndTheFullLine() {
    var session = raisedCenter(8);
    var point = new SequenceInput(List.of(new Position(0, 64, 0)));
    var single = session.preview(point, List.of(0));
    var full = session.preview(new SequenceInput(line(64)), List.of());
    for (var preview : List.of(single, full)) {
      assertTrue(preview.text().orElseThrow().contains("overlap 3 blocks. Roads clash."));
      assertTrue(preview.overlay().contains(new OverlayColumn(0, 0, 69, 72, OverlayStyle.WARNING)));
    }
  }

  private static SequencePreviewSession raisedCenter(long up) {
    var bank =
        strip(Map.of("name", new Name("bank"), "use", 1, "up", up, "paint", new Name("stone")));
    var surface = element("raised", Map.of("strips", List.of(bank)));
    var binding =
        new Binding(
            List.of(street("upper", 69, 3, -12, 12)), List.of(DRIVE, surface), OptionalLong.of(4));
    var target = element("drawn", Map.of("type", surface.name(), "width", 3L, "line", line(64)));
    var session =
        (SequencePreviewSession) RoadTool.declaration().tool().begin(target, binding.view());
    binding.closed = true;
    return session;
  }

  @Test
  void aRaisedOuterStripCanClashWhenTheCenterClears() {
    var edge =
        strip(
            Map.of(
                "name",
                new Name("edge"),
                "use",
                1,
                "width",
                1L,
                "up",
                1L,
                "paint",
                new Name("stone")));
    var surface = type(edge, remainder("lane", 0));
    var binding =
        new Binding(
            List.of(street("west", 64, 3, -12, 12)),
            List.of(surface, PRESET),
            OptionalLong.empty());
    var session = scratch(binding.view());
    var preview = session.preview(new SequenceInput(line(69)), List.of());
    var text = preview.text().orElseThrow();
    assertTrue(text.contains("gap 4 blocks. Roads clash."), text);
    assertFalse(text.contains("pass over"), text);
    var state = draw(session, 69);
    assertEquals(preview.overlay(), state.overlay());
    assertMark(state, 0, 0, 64, 69, OverlayStyle.GUIDE);
    assertMark(state, 0, -1, 65, 69, OverlayStyle.WARNING);
  }

  @Test
  void readsRoundedClimbsAtTheWalkedEdgeAndLeavesTheCutCornerEmpty() {
    var grade =
        type(Map.of("strips", List.of(remainder("way", 0)), "max_grade", new Rational(1, 3)));
    var bend =
        element(
            "bend",
            Map.of(
                "type",
                grade.name(),
                "width",
                3L,
                "radius",
                List.of(8L),
                "line",
                List.of(
                    new Position(-24, 64, -24),
                    new Position(0, 79, 0),
                    new Position(-24, 94, 24))));
    var deck = RoadDeck.lay(bend, grade);
    var edge =
        deck.columns().stream()
            .filter(c -> c.offset() != 0 && c.step().isPresent())
            .findFirst()
            .orElseThrow();
    var at = edge.at();
    var binding = new Binding(List.of(bend), List.of(grade, PRESET), OptionalLong.empty());
    var draft = scratch(binding.view());
    var choice =
        draft.preview(new SequenceInput(List.of(new Position(at.x(), 100, at.z()))), List.of());
    assertTrue(choice.text().orElseThrow().contains("Took road height " + at.y()));
    assertEquals(
        new OverlayColumn(at.x(), at.z(), at.y(), at.y(), OverlayStyle.PROPOSED),
        choice.overlay().getFirst());
    var state =
        draft.gesture(
            new SequenceInput(
                List.of(
                    new Position(at.x(), edge.top() + 5, at.z() - 12),
                    new Position(at.x(), edge.top() + 5, at.z() + 12))));
    assertMark(state, at.x(), at.z(), edge.top(), edge.top() + 5, OverlayStyle.GUIDE);
    var corner = draw(draft, 79);
    assertTrue(columns(corner).stream().noneMatch(mark -> mark.x() == 0 && mark.z() == 0));
  }

  @Test
  void aCrossingBetweenCornersShowsTheGapAndKeepsOtherMeetingsMarked() {
    var binding = binding(street("west", 64, 3, -12, 12));
    var session = scratch(binding.view());
    binding.closed = true;
    var input = new SequenceInput(line(67));
    var preview = session.preview(input, List.of());
    assertTrue(preview.text().orElseThrow().contains("gap 3 blocks. Roads clash."));
    assertTrue(preview.overlay().contains(new OverlayColumn(0, 0, 64, 67, OverlayStyle.WARNING)));
    assertEquals(preview.overlay(), session.gesture(input, List.of()).overlay());
    binding.checkReads();
  }

  @Test
  void keepsTheActiveMeetingWhenTheContactBudgetFills() {
    var binding = binding(street("west", 64, 7, -150, 150));
    var session = scratch(binding.view());
    binding.closed = true;
    var input = new SequenceInput(List.of(new Position(-150, 64, 0), new Position(150, 64, 0)));
    var preview = session.preview(input, List.of());
    assertEquals(1025, preview.overlay().size());
    assertTrue(preview.overlay().contains(new OverlayColumn(150, 0, 64, 64, OverlayStyle.GUIDE)));
    assertTrue(preview.text().orElseThrow().contains("west at (150, 0)"));
    assertEquals(preview.overlay(), session.gesture(input, List.of()).overlay());
    binding.checkReads();
  }

  @Test
  void clipsTaperedEdgesAndKeepsSharedBases() {
    var draft =
        scratch(binding(street("west", 64, 5, -24, 0), street("east", 64, 1, 0, 24)).view());
    var state = draw(draft, 64);
    assertMark(state, 0, 0, 64, 64, OverlayStyle.GUIDE);
    assertTrue(columns(state).stream().noneMatch(mark -> mark.x() == 0 && mark.z() == 2));
  }

  @Test
  void aDraftContinuationRecomputesOnlyItsOwnTaperAndCanBeMovedAwayAgain() {
    var peer = street("west", 64, 5, -24, 0);
    var target = street("drawn", 64, 1, 0, 24);
    var binding = binding(peer);
    var session = RoadTool.declaration().tool().begin(binding.guard(target), binding.view());
    binding.closed = true;
    var initial = session.state();
    assertMark(initial, 0, 0, 64, 64, OverlayStyle.GUIDE);
    var shifted = session.move(RoadTool.LINE, 0, new Point(1000, 64000, 0));
    assertTrue(columns(shifted).isEmpty());
    assertEquals(initial, session.move(RoadTool.LINE, 0, new Point(0, 64000, 0)));
    binding.checkReads();
  }

  @Test
  void anImpossibleTaperSuppressesHintsAndTheNextGestureCanRecover() {
    var shortTaper = type(Map.of("taper", 1L, "strips", List.of(remainder("lane", 0))));
    var peer = street("west", 64, 7, -24, 0);
    var target = street("drawn", 64, 1, 0, 24);
    var binding = new Binding(List.of(peer), List.of(shortTaper), OptionalLong.empty());
    var session = RoadTool.declaration().tool().begin(target, binding.view());
    assertTrue(columns(session.state()).isEmpty());
    assertMark(draw(session, 64), 0, 0, 64, 64, OverlayStyle.GUIDE);
  }

  @Test
  void theEditedContinuationCanRestoreAValidForkAfterMovingAway() {
    var shortTaper = type(Map.of("taper", 1L, "strips", List.of(remainder("lane", 0))));
    var wide = street("west", 64, 7, -24, 0);
    var narrow = street("narrow", 64, 1, 0, 24);
    var target = street("drawn", 64, 5, 0, 20);
    var binding = new Binding(List.of(wide, narrow), List.of(shortTaper), OptionalLong.empty());
    var session = RoadTool.declaration().tool().begin(binding.guard(target), binding.view());
    binding.closed = true;
    var initial = session.state();
    assertMark(initial, 0, 2, 64, 64, OverlayStyle.GUIDE);
    var away = session.move(RoadTool.LINE, 0, new Point(1000, 64000, 0));
    assertTrue(columns(away).stream().noneMatch(mark -> mark.x() == 0));
    assertEquals(initial, session.move(RoadTool.LINE, 0, new Point(0, 64000, 0)));
    binding.checkReads();
  }

  @Test
  void aWalkStepChangesTheGapOnlyWhenThereIsRoomOnEitherSideOfTheEdit() {
    var walk = type(remainder("run", 2));
    var drive = element("drive", Map.of("strips", List.of(remainder("lane", 0))));
    var low = street("low", 64, 3, -12, 12);
    var next = street("path", 65, 1, 13, 20);
    var above =
        element(
            "above",
            Map.of(
                "line",
                List.of(new Position(-12, 70, 0), new Position(12, 70, 0)),
                "width",
                3L,
                "type",
                drive.name()));
    var binding = new Binding(List.of(low, next), List.of(walk, drive), OptionalLong.of(4));
    var session =
        (SequencePreviewSession)
            RoadTool.declaration().tool().begin(binding.guard(above), binding.view());
    binding.closed = true;
    assertMark(session.state(), 12, 0, 65, 70, OverlayStyle.GUIDE);
    var lower = List.of(new Position(-12, 69, 0), new Position(12, 69, 0));
    assertMark(
        session.gesture(new SequenceInput(lower), List.of(0, 1)),
        12,
        0,
        64,
        69,
        OverlayStyle.GUIDE);
    binding.checkReads();

    var reverse = new Binding(List.of(above, next), List.of(walk, drive), OptionalLong.of(4));
    var under = RoadTool.declaration().tool().begin(reverse.guard(low), reverse.view());
    reverse.closed = true;
    assertMark(under.state(), 12, 0, 65, 70, OverlayStyle.GUIDE);
    reverse.checkReads();
  }

  @Test
  void hostLimitsSuppressAnOversizedPeerOrDraftAndAValidMoveRecovers() {
    var raised =
        strip(
            Map.of(
                "name", new Name("bank"), "use", 1, "up", 1_000_000L, "paint", new Name("stone")));
    var oversized =
        new Binding(
            List.of(street("upper", 69, 1, -12, 12)),
            List.of(type(raised), PRESET),
            OptionalLong.empty());
    assertTrue(columns(draw(scratch(oversized.view()), 64)).isEmpty());

    var binding = binding(street("west", 64, 3, -12, 12));
    var session = scratch(binding.view());
    binding.closed = true;
    var initial = draw(session, 69);
    assertMark(initial, 0, 0, 64, 69, OverlayStyle.GUIDE);
    assertThrows(ToolInputRefused.class, () -> draw(session, Long.MAX_VALUE));
    assertEquals(initial, draw(session, 69));
    binding.checkReads();
  }

  @Test
  void changingThePeerAndSettingOnlyChangesTheNextSession() {
    var roads = new ArrayList<>(List.of(street("west", 64, 3, -12, 12)));
    var opening = new Binding(roads, List.of(DRIVE, PRESET), OptionalLong.empty());
    var old = scratch(opening.view());
    opening.closed = true;
    roads.set(0, street("west", 63, 3, -12, 12));
    var next = new Binding(roads, List.of(DRIVE, PRESET), OptionalLong.of(6));
    var current = scratch(next.view());
    next.closed = true;
    var first = draw(old, 69);
    assertMark(first, 0, 0, 64, 69, OverlayStyle.GUIDE);
    assertMark(draw(current, 69), 0, 0, 63, 69, OverlayStyle.WARNING);
    assertEquals(first, draw(old, 69));
    assertEquals(first, old.state());
    var proposed = RoadDeck.proposed(DRAWN, RoadPreset.VALUE.width(), PRESET, line(69), List.of());
    var changed = RoadDeck.lay(roads.getFirst(), DRIVE);
    assertThrows(RoadDeck.Refusal.class, () -> proposed.meet(List.of(changed), 6));
    opening.checkReads();
    next.checkReads();
  }

  @Test
  void editingExcludesSelfAndReadsOnlyAtOpenEvenOnReplay() {
    var target = road("drawn", 1, line(69));
    var binding = binding(target, street("west", 64, 3, -12, 12), street("far", 80, 7, 500, 700));
    var session = RoadTool.declaration().tool().begin(binding.guard(target), binding.view());
    binding.closed = true;
    var initial = session.state();
    assertMark(initial, 0, 0, 64, 69, OverlayStyle.GUIDE);
    for (int i = 0; i < 20; i++) {
      assertMark(draw(session, 67), 0, 0, 64, 67, OverlayStyle.WARNING);
      assertEquals(initial, draw(session, 69));
    }
    assertEquals(lineEdit(line(69)), session.commit().edits().getFirst());
    binding.checkReads();
  }

  @Test
  void incompleteOrAmbiguousViewsKeepTheOriginalDrawing() {
    var peer = street("west", 64, 3, -12, 12);
    var full = binding(peer).view();
    var noSetting = new ToolView(full.peers());
    var noPeers = new ToolView(Optional.empty(), full.settings());
    var stacked = binding(peer, street("upper", 74, 3, -12, 12)).view();
    var unreadable =
        element("hidden", Map.of("type", new Name("missing"), "line", line(63), "width", 1L));
    var original = draw(RoadTool.declaration().tool().scratch(ROAD, DRAWN), 69);
    for (var view : List.of(noSetting, noPeers, stacked, binding(peer, unreadable).view())) {
      assertEquals(original, draw(scratch(view), 69));
    }
  }

  @Test
  void aWrittenFollowedLineIsAReferenceButAnUnresolvedPlanCannotSupplyAHeight() {
    var followed =
        element(
            "west",
            Map.of(
                "follows",
                new Name("route"),
                "type",
                DRIVE.name(),
                "width",
                3L,
                "line",
                List.of(new Position(-12, 64, 0), new Position(12, 64, 0))));
    var unresolved =
        element("pending", Map.of("follows", new Name("route"), "type", DRIVE.name(), "width", 3L));
    assertMark(draw(scratch(binding(followed).view()), 69), 0, 0, 64, 69, OverlayStyle.GUIDE);
    assertTrue(columns(draw(scratch(binding(followed, unresolved).view()), 69)).isEmpty());
  }

  @Test
  void theEditedRoadKeepsItsOwnGradeLimitAndAnInvalidMoveCanRecover() {
    var target =
        element(
            "drawn",
            Map.of(
                "line",
                line(64),
                "width",
                1L,
                "type",
                DRIVE.name(),
                "max_grade",
                new Rational(0, 1)));
    var binding = binding(street("west", 64, 3, -12, 12));
    var session = RoadTool.declaration().tool().begin(binding.guard(target), binding.view());
    binding.closed = true;
    var opening = session.state();
    assertMark(opening, 0, 0, 64, 64, OverlayStyle.GUIDE);
    var moved = session.move(RoadTool.LINE, 1, new Point(0, 65000, 12000));
    assertTrue(columns(moved).isEmpty());
    assertEquals(opening, draw(session, 64));
    binding.checkReads();
  }

  @Test
  void followedTargetsStayReadOnlyAndRemovedPeersHaveNoVote() {
    var plan =
        element(
            "drawn",
            Map.of(
                "line", line(69), "follows", new Name("route"), "type", DRIVE.name(), "width", 1L));
    var view = binding(street("west", 64, 3, -12, 12)).view();
    var session = RoadTool.declaration().tool().begin(plan, view);
    assertTrue(columns(session.state()).isEmpty());
    assertThrows(ToolInputRefused.class, () -> draw(session, 67));
    assertThrows(
        IllegalArgumentException.class,
        () -> session.move(RoadTool.LINE, 1, new Point(0, 67000, 12000)));
    var removed =
        element(
            "removed", Map.of("remove", 1, "line", line(64), "type", DRIVE.name(), "width", 1L));
    assertTrue(columns(draw(scratch(binding(removed).view()), 69)).isEmpty());
  }

  private static Edit lineEdit(List<Position> points) {
    return new Edit(RoadTool.LINE, RoadLine.cornerText(points));
  }

  private static Binding binding(Element... roads) {
    return new Binding(List.of(roads), List.of(DRIVE, PRESET), OptionalLong.empty());
  }

  private static SequencePreviewSession scratch(ToolView view) {
    return (SequencePreviewSession) RoadTool.declaration().tool().scratch(ROAD, DRAWN, view);
  }

  private static Element street(String name, long y, long width, long start, long end) {
    return road(name, width, List.of(new Position(start, y, 0), new Position(end, y, 0)));
  }

  private static Element road(String name, long width, List<Position> points) {
    return element(name, Map.of("line", points, "width", width, "type", DRIVE.name()));
  }

  private static List<Position> line(long y) {
    return List.of(new Position(0, y, -12), new Position(0, y, 12));
  }

  private static State draw(Session session, long y) {
    return session.gesture(new SequenceInput(line(y)));
  }

  private static List<OverlayColumn> columns(State state) {
    return state.overlay().stream()
        .filter(OverlayColumn.class::isInstance)
        .map(OverlayColumn.class::cast)
        .toList();
  }

  private static void assertMark(
      State state, long x, long z, long from, long to, OverlayStyle style) {
    var expected = new OverlayColumn(x, z, from, to, style);
    assertEquals(
        List.of(expected),
        columns(state).stream().filter(mark -> mark.x() == x && mark.z() == z).toList());
  }
}
