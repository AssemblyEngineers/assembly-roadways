package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.ProfileSource.Band;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Marker;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.junit.jupiter.api.Test;
import roadways.studio.RoadDetail.Station;

/// Check the saved block heights and the geometry Studio receives, including an isolated bearing, a
/// missing one inside a named span, and a change in support at the same height.
class RoadDrawingTest {
  @Test
  void drawsOnlyKnownBearingsAndEarthworkOnStandingStations() throws Exception {
    var walk =
        List.of(
            new Station(0, 6, 0, 4, 0, ""),
            new Station(1, 7, 0, 8, 0, ""),
            new Station(2, 7, 0, 2, 1, "pier"),
            new Station(3, 7, 0, Integer.MIN_VALUE, 1, "pier"),
            new Station(3, 7, 1, 1, 2, ""),
            new Station(3, 7, 2, Integer.MIN_VALUE, 2, ""),
            new Station(3, 7, 3, 12, 3, "bore"));
    var stretches = RoadSelection.stretches(walk);
    var detail = new RoadDetail(walk, List.of(0, 3, 6));
    var drawing = RoadDrawing.prepare(detail, stretches, false, unused -> {});
    assertEquals(
        "Stations 2 to 3. Hangs over low ground with pier. Ground at 2, with gaps in bearing.",
        stretches.get(1).description());
    assertEquals(
        List.of(
            "Deck",
            "Original ground",
            "Original ground",
            "Original ground",
            "Bridge",
            "Bridge",
            "Tunnel"),
        drawing.lines().stream().map(Line::label).toList());
    assertEquals(
        List.of(new Point(0, 6), new Point(0.5, 6), new Point(0.5, 7), new Point(6, 7)),
        drawing.lines().getFirst().points());
    assertEquals(List.of(new Point(3.5, 1), new Point(4.5, 1)), drawing.lines().get(2).points());
    assertEquals(List.of(new Point(5.5, 12), new Point(6, 12)), drawing.lines().get(3).points());
    assertEquals(List.of("Fill", "Cut"), drawing.bands().stream().map(Band::label).toList());
    assertEquals(List.of(new Point(0, 5), new Point(0.5, 5)), drawing.bands().getFirst().upper());
    assertEquals(List.of(new Point(0.5, 6), new Point(1.5, 6)), drawing.bands().getLast().lower());
    assertEquals(
        List.of(
            "support-2",
            "support-4",
            "support-6",
            "ground-3",
            "ground-5",
            "corner-0",
            "corner-3",
            "corner-6"),
        drawing.markers().stream().map(Marker::id).toList());
    assertEquals(MarkerState.NORMAL, drawing.markers().get(1).state());
    assertEquals(MarkerState.SKIPPED, drawing.markers().get(3).state());
    assertEquals(9, drawing.hanging().primitives().size());
    var bridge = (Viewport.Line) drawing.hanging().primitives().getFirst();
    assertEquals(walk.get(2).center(), bridge.from());
    assertEquals(walk.get(3).center(), bridge.to());
    assertEquals("Bridge · pier", ((Viewport.Label) drawing.hanging().primitives().get(2)).text());
    assertEquals(
        "Bridge needed · Coverage unchecked",
        ((Viewport.Label) drawing.hanging().primitives().get(5)).text());
    assertEquals(
        "Tunnel · bore", ((Viewport.Label) drawing.hanging().primitives().getLast()).text());
    assertEquals(6, drawing.center().primitives().size());
    var corner = (Viewport.Pickable) drawing.center().primitives().get(4);
    assertEquals(
        new Workspace.Point(3.5, 7.5, 0.5), ((Viewport.Line) corner.parts().getFirst()).from());
  }

  @Test
  void boundsTheHostWorkWithoutJoiningSkippedStationsOrLosingSavedCorners() throws Exception {
    var walk = new ArrayList<Station>();
    for (int i = 0; i < 100_000; i++) {
      walk.add(new Station(i, 1, 0, 1, 0, ""));
    }
    var corners = List.of(0, 418, walk.size() - 1);
    var straight = new RoadDetail(List.copyOf(walk), corners);
    var full = RoadDrawing.prepare(straight, RoadSelection.stretches(walk), false, unused -> {});
    assertEquals(23, full.center().primitives().size());
    assertEquals(2, full.lines().getFirst().points().size());
    assertFalse(full.center().caption().contains("sampled"));

    for (int i = 0; i < walk.size(); i++) {
      walk.set(i, new Station(i, 1, 0, i % 2, 0, ""));
    }
    var varied = new RoadDetail(List.copyOf(walk), corners);
    var sampled = RoadDrawing.prepare(varied, RoadSelection.stretches(walk), true, unused -> {});
    assertTrue(sampled.center().caption().contains("sampled stations"));
    assertTrue(sampled.center().primitives().size() < 600);
    assertTrue(sampled.lines().size() < 1100);
    assertTrue(
        sampled.lines().stream()
            .allMatch(line ->
                line.points().getLast().distance() - line.points().getFirst().distance() <= 2));
    assertEquals(
        List.of(0.0, 418.0, 99999.0), sampled.markers().stream().map(Marker::distance).toList());
  }

  @Test
  void cutsFlushGroundAndLeavesADeckOneBlockAboveGroundAlone() throws Exception {
    var walk = List.of(new Station(0, 6, 0, 6, 0, ""), new Station(1, 7, 0, 6, 0, ""));
    var detail = new RoadDetail(walk, List.of(0, 1));
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, unused -> {});
    assertEquals(List.of("Cut"), drawing.bands().stream().map(Band::label).toList());
    var cut = drawing.bands().getFirst();
    assertEquals(List.of(new Point(0, 6), new Point(0.5, 6)), cut.upper());
    assertEquals(List.of(new Point(0, 5), new Point(0.5, 5)), cut.lower());
  }

  @Test
  void keepsRealStepsAndAShortHangBetweenSamplesOnALongDiagonal() throws Exception {
    var walk = new ArrayList<Station>();
    for (int i = 0; i < 10_001; i++) {
      walk.add(new Station(i / 2, 6, (i + 1) / 2, 6, 0, ""));
    }
    walk.set(9, new Station(4, 6, 5, Integer.MIN_VALUE, 1, ""));
    walk.set(12, new Station(6, 6, 6, 0, 1, ""));
    var detail = new RoadDetail(List.copyOf(walk), List.of(0, 9, 10_000));
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, unused -> {});
    var steps =
        drawing.center().primitives().stream()
            .filter(Viewport.Line.class::isInstance)
            .map(Viewport.Line.class::cast)
            .toList();
    assertEquals(256, steps.size());
    assertTrue(
        steps.stream()
            .allMatch(step ->
                Math.abs(step.from().x() - step.to().x())
                        + Math.abs(step.from().z() - step.to().z())
                    == 1));
    assertEquals(
        List.of("support-9", "support-12", "ground-9", "corner-0", "corner-9", "corner-10000"),
        drawing.markers().stream().map(Marker::id).toList());
    assertEquals(6, drawing.markers().stream().map(Marker::distance).distinct().count());
    assertTrue(drawing.hanging().primitives().getFirst() instanceof Viewport.Outline);
    assertEquals("Bridge", drawing.lines().getLast().label());
    assertEquals(
        List.of(new Point(11.5, 6), new Point(12.5, 6)), drawing.lines().getLast().points());
  }

  @Test
  void drawsAWholeStraightBridgeEvenWhenTheRestOfTheRoadIsSampled() throws Exception {
    var walk = new ArrayList<Station>();
    for (int i = 0; i < 5000; i++) walk.add(new Station(i, 6, 0, 0, 1, "span"));
    for (int i = 0; i < 5000; i++) walk.add(new Station(5000 + i / 2, 6, (i + 1) / 2, 6, 0, ""));
    var detail = new RoadDetail(List.copyOf(walk), List.of(0, 9999));
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, unused -> {});
    assertTrue(drawing.center().caption().contains("sampled"));
    var run = (Viewport.Line) drawing.hanging().primitives().getFirst();
    assertEquals(walk.getFirst().center(), run.from());
    assertEquals(walk.get(4999).center(), run.to());
    assertEquals(
        List.of(new Point(0, 6), new Point(4999.5, 6)), drawing.lines().getLast().points());
  }

  @Test
  void boundsSupportAndGapMarkersEvenAtTheExactCenterLimit() throws Exception {
    var walk = new ArrayList<Station>();
    for (int i = 0; i <= 4096; i++) {
      walk.add(
          i % 2 == 0
              ? new Station(i, 6, 0, Integer.MIN_VALUE, 1, "")
              : new Station(i, 6, 0, 6, 0, ""));
    }
    var detail = new RoadDetail(List.copyOf(walk), List.of(0, 4096));
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, unused -> {});
    assertFalse(drawing.center().caption().contains("sampled"));
    assertEquals(514, drawing.markers().size());
  }

  @Test
  void keepsBothCornerChipsClearOfTheFirstHangOnATwoCellRoad() throws Exception {
    var walk = List.of(new Station(7, 6, 0, 0, 1, ""), new Station(8, 6, 0, 6, 0, ""));
    var detail = new RoadDetail(walk, List.of(0, 1));
    var picks = new ArrayList<Integer>();
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, picks::add);
    var bridge = (Viewport.Label) drawing.hanging().primitives().getLast();
    var first = (Viewport.Pickable) drawing.center().primitives().get(1);
    var second = (Viewport.Pickable) drawing.center().primitives().getLast();
    var left = (Viewport.Label) first.parts().getLast();
    var right = (Viewport.Label) second.parts().getLast();
    assertEquals("Bridge needed", bridge.text());
    assertTrue(bridge.at().x() <= left.at().x() - 8);
    assertTrue(left.at().x() < right.at().x());
    first.picked().run();
    second.picked().run();
    assertEquals(List.of(0, 1), picks);
  }

  @Test
  void separatesNorthSouthCornersAndBoundsLabelsWithoutDroppingPicks() throws Exception {
    var walk = new ArrayList<Station>();
    var indices = new ArrayList<Integer>();
    for (int i = 0; i < 1024; i++) {
      walk.add(new Station(0, 6, i, i % 2 == 0 ? 0 : 6, i % 2 == 0 ? 1 : 0, ""));
      indices.add(i);
    }
    var detail = new RoadDetail(List.copyOf(walk), List.copyOf(indices));
    var picks = new ArrayList<Integer>();
    var drawing = RoadDrawing.prepare(detail, RoadSelection.stretches(walk), false, picks::add);
    var items =
        drawing.center().primitives().stream()
            .filter(Viewport.Pickable.class::isInstance)
            .map(Viewport.Pickable.class::cast)
            .toList();
    items.forEach(item -> item.picked().run());
    assertEquals(indices, picks);
    assertTrue(items.stream().filter(item -> item.parts().size() > 1).count() <= 25);
    assertEquals(
        24,
        drawing.hanging().primitives().stream().filter(Viewport.Label.class::isInstance).count());
    var first = (Viewport.Line) items.getFirst().parts().getFirst();
    var second = (Viewport.Line) items.get(1).parts().getFirst();
    assertTrue(first.to().x() < first.from().x());
    assertTrue(second.to().x() > second.from().x());
    var support = (Viewport.Label) drawing.hanging().primitives().get(2);
    assertTrue(support.at().x() > first.from().x());
  }
}
