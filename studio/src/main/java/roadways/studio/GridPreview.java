package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.Point;

/// Studio exposes the proposed design only in its review. Draw the surveyed bands from the
/// confirmed box and spacing, using the worker's reported common level and checking its count.
final class GridPreview {
  private static final Pattern REPORT =
      Pattern.compile("Proposed ([1-9][0-9]{0,3}) roads at y (0|-?[1-9][0-9]{0,18})\\.(?: .*)?");
  private static final String ROAD = "cad-selection";
  private static final String MAIN = "cad-snap";

  private final List<Viewport.Primitive> bands = new ArrayList<>();
  private final List<Viewport.Line> centers = new ArrayList<>();
  private final long width;
  private final long mainWidth;
  private final long every;
  private final long level;

  private GridPreview(Map<String, String> settings, long level) {
    this.level = level;
    width = Long.parseLong(settings.get("width"));
    mainWidth = Long.parseLong(settings.get("main_width"));
    every = Long.parseLong(settings.get("main_every"));
  }

  /// Leave an unrecognized report to Studio's normal text review.
  static Optional<Jobs.Preview> prepare(Jobs.SurveyRequest request, Jobs.Box box, String summary) {
    var report = REPORT.matcher(summary);
    if (!report.matches()) return Optional.empty();

    try {
      int count = Integer.parseInt(report.group(1));
      long level = Long.parseLong(report.group(2));
      if (count < 4 || count > 1024 || level < box.min().y() || level > box.max().y())
        return Optional.empty();

      var settings = request.settings();
      var grid = new GridPreview(settings, level);
      if (!grid.draw(box, settings, count)) return Optional.empty();
      return Optional.of(grid.preview(summary));
    } catch (ArithmeticException | NumberFormatException invalid) {
      return Optional.empty();
    }
  }

  private boolean draw(Jobs.Box box, Map<String, String> settings, int count) {
    var low = box.min();
    var high = box.max();
    if (!exact(low.x()) || !exact(low.z()) || !exact(high.x()) || !exact(high.z()) || !exact(level))
      return false;
    if (width <= 0 || mainWidth <= 0 || every <= 0 || width % 2 == 0 || mainWidth % 2 == 0)
      return false;

    long spacingZ = Long.parseLong(settings.get("spacing_z"));
    long spacingX = Long.parseLong(settings.get("spacing_x"));
    return axis(true, low.z(), high.z(), low.x(), high.x(), spacingZ, count)
        && axis(false, low.x(), high.x(), low.z(), high.z(), spacingX, count)
        && bands.size() == count;
  }

  /// The view uses doubles. Cell boundaries and half-cell centers must remain distinct.
  private static boolean exact(long value) {
    return value >= -(1L << 52) && value < (1L << 52);
  }

  /// Place the first band against the low edge, then step by center distance. A clipped last street
  /// is omitted. Bound the work by the reported count even for an inconsistent box.
  private boolean axis(
      boolean alongX, long low, long high, long start, long end, long spacing, int count) {
    if (spacing <= 0 || start >= end) return false;
    long center = Math.addExact(low, halfWidth(1));
    int number = 1;
    while (center <= high) {
      long half = halfWidth(number);
      if (Math.addExact(center, half) > high) break;
      if (bands.size() == count) return false;

      band(alongX, start, end, center, half, number % every == 0);
      number++;
      if (spacing > high - center) break;
      center += spacing;
    }
    return number > 2;
  }

  private long halfWidth(int number) {
    return (number % every == 0 ? mainWidth : width) / 2;
  }

  private void band(boolean alongX, long start, long end, long center, long half, boolean main) {
    long left = Math.subtractExact(center, half);
    long right = Math.addExact(center, half) + 1;
    String color = main ? MAIN : ROAD;
    bands.add(
        new Viewport.Shape(
            List.of(
                point(alongX, start, left),
                point(alongX, end + 1, left),
                point(alongX, end + 1, right),
                point(alongX, start, right)),
            color));
    centers.add(
        new Viewport.Line(
            point(alongX, start + 0.5, center + 0.5),
            point(alongX, end + 0.5, center + 0.5),
            "surface-canvas",
            "stroke-hairline"));
  }

  private Point point(boolean alongX, double along, double across) {
    return alongX ? new Point(along, level + 0.5, across) : new Point(across, level + 0.5, along);
  }

  private Jobs.Preview preview(String summary) {
    bands.addAll(centers);
    var legend =
        List.of(
            new Viewport.LegendEntry("Road", ROAD), new Viewport.LegendEntry("Main street", MAIN));
    var overlay = new Viewport.Overlay(bands, legend, "Street grid at y " + level);
    return new Jobs.Preview(new Viewport.Overlay(List.of()), overlay, summary, side -> {});
  }
}
