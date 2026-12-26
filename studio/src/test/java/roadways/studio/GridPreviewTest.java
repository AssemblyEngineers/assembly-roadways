package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.Point;
import org.junit.jupiter.api.Test;

/// Only a successful survey with a coherent count and level can supply the drawing for Review.
class GridPreviewTest {
  private final Jobs.Box box = new Jobs.Box(new Jobs.Cell(11, 50, 11), new Jobs.Cell(123, 80, 123));
  private final Jobs.SurveyRequest request = request("20", "20", "7", "13", "3");

  private static Jobs.SurveyRequest request(
      String x, String z, String width, String main, String every) {
    return new Jobs.SurveyRequest(
        "street_grid",
        Jobs.SurveyArea.DRAWN_BOX,
        Map.of(
            "spacing_x",
            x,
            "spacing_z",
            z,
            "width",
            width,
            "main_width",
            main,
            "main_every",
            every,
            "prefix",
            "township",
            "type",
            "local",
            "main_type",
            "large"),
        "streets.ae");
  }

  @Test
  void drawsFullBandsAndCentersAtTheReportedHeight() {
    var preview =
        GridPreview.prepare(request, box, "Proposed 12 roads at y 65. Use an empty box.")
            .orElseThrow();
    var primitives = preview.proposed().primitives();
    assertEquals(24, primitives.size());
    for (int i = 0; i < 6; i++) {
      int center = 14 + i * 20;
      int half = (i + 1) % 3 == 0 ? 6 : 3;
      var alongX = (Viewport.Shape) primitives.get(i);
      var alongZ = (Viewport.Shape) primitives.get(i + 6);
      assertEquals(
          List.of(
              new Point(11, 65.5, center - half),
              new Point(124, 65.5, center - half),
              new Point(124, 65.5, center + half + 1),
              new Point(11, 65.5, center + half + 1)),
          alongX.vertices());
      assertEquals(
          List.of(
              new Point(center - half, 65.5, 11),
              new Point(center - half, 65.5, 124),
              new Point(center + half + 1, 65.5, 124),
              new Point(center + half + 1, 65.5, 11)),
          alongZ.vertices());
      assertEquals(half == 6 ? "cad-snap" : "cad-selection", alongX.colorToken());
      assertEquals(alongX.colorToken(), alongZ.colorToken());
      var line = (Viewport.Line) primitives.get(i + 12);
      assertEquals(new Point(11.5, 65.5, center + 0.5), line.from());
      assertEquals(new Point(123.5, 65.5, center + 0.5), line.to());
    }
  }

  @Test
  void clipsOnlyTheLastIncompleteBandAndCountsIndependentlyAlongEachAxis() {
    var area = new Jobs.Box(new Jobs.Cell(-15, -64, 2), new Jobs.Cell(17, -50, 46));
    var settings = request("10", "14", "3", "7", "2");
    var preview = GridPreview.prepare(settings, area, "Proposed 6 roads at y -60.").orElseThrow();
    var lines =
        preview.proposed().primitives().stream()
            .filter(Viewport.Line.class::isInstance)
            .map(Viewport.Line.class::cast)
            .toList();
    assertEquals(
        List.of(
            new Point(-14.5, -59.5, 3.5),
            new Point(-14.5, -59.5, 17.5),
            new Point(-14.5, -59.5, 31.5),
            new Point(-13.5, -59.5, 2.5),
            new Point(-3.5, -59.5, 2.5),
            new Point(6.5, -59.5, 2.5)),
        lines.stream().map(Viewport.Line::from).toList());
    assertEquals(new Point(6.5, -59.5, 46.5), lines.getLast().to());
  }

  @Test
  void countsTheFirstMainStreetFromTheLowEdge() {
    var settings = request("20", "20", "3", "13", "1");
    var preview = GridPreview.prepare(settings, box, "Proposed 12 roads at y 50.").orElseThrow();
    var first = (Viewport.Line) preview.proposed().primitives().get(12);
    assertEquals(new Point(11.5, 50.5, 17.5), first.from());
    assertEquals(new Point(123.5, 50.5, 17.5), first.to());
  }

  @Test
  void leavesUncertainResultsToStudio() {
    for (String summary :
        List.of(
            "",
            "No roads at y 65.",
            "Earlier. Proposed 12 roads at y 65.",
            "Proposed 12 roads at y 65.5.",
            "Proposed 12 roads at y 81.",
            "Proposed 12 roads at y 49.",
            "Proposed 12 roads at y 9223372036854775808.",
            "Proposed 13 roads at y 65.",
            "Proposed 11 roads at y 65.",
            "Proposed 1025 roads at y 65.")) {
      assertTrue(GridPreview.prepare(request, box, summary).isEmpty(), summary);
    }
    var overflow = new Jobs.Box(new Jobs.Cell(11, 50, 11), new Jobs.Cell(Long.MAX_VALUE, 80, 123));
    assertTrue(GridPreview.prepare(request, overflow, "Proposed 12 roads at y 65.").isEmpty());
    var reversed = new Jobs.Box(box.max(), box.min());
    assertTrue(GridPreview.prepare(request, reversed, "Proposed 12 roads at y 65.").isEmpty());
    var huge = request("20", "20", Long.toString(Long.MAX_VALUE), "13", "3");
    assertTrue(GridPreview.prepare(huge, box, "Proposed 12 roads at y 65.").isEmpty());
  }
}
