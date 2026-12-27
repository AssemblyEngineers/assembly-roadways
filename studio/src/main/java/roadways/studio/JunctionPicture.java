package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Contributions.Picture.Point;
import org.assemblyengine.studio.api.Contributions.Picture.Stroke;

/// A schematic plan of a junction type. Draw a representative crossing with the written ring,
/// markings and fittings. A tile describes the type before the roads and kit determine the fit.
final class JunctionPicture {
  private static final String DECK = "cad-role-5";
  private static final String EDGE = "cad-role-1";
  private static final String WALK = "cad-role-3";
  private static final String PAINT = "surface-panel";
  private final List<Stroke> strokes = new ArrayList<>();

  static Optional<Picture> of(Design.Block block) {
    try {
      var picture = new JunctionPicture();
      picture.draw(block.fields());
      return Optional.of(new Picture(100, 100, picture.strokes));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  private void draw(Map<String, Design.Value> fields) {
    var ring = fields.get("ring");
    if (ring != null && !ring.items().isEmpty()) {
      ring(ring.items().getFirst().fields());
    } else {
      double corner = Math.min(11, number(fields, "corner", 0));
      rectangle(37, 0, 63, 100, WALK);
      rectangle(0, 37, 100, 63, WALK);
      rectangle(40, 0, 60, 100, DECK);
      rectangle(0, 40, 100, 60, DECK);
      for (int side : List.of(-1, 1)) {
        for (int end : List.of(-1, 1)) {
          var inside = new Point(50 + side * 10, 50 + end * 10);
          var a = new Point(inside.x() + side * corner, inside.y());
          var b = new Point(inside.x(), inside.y() + end * corner);
          strokes.add(new Stroke(List.of(inside, a, b), true, DECK));
        }
      }
    }
    if (fields.containsKey("marks")) marks(fields.get("marks").items(), ring != null);
    if (fields.containsKey("parts")) parts(fields.get("parts").items());
  }

  private void ring(Map<String, Design.Value> ring) {
    boolean square = Design.scalar(ring, "shape", "round").equals("square");
    double radius = number(ring, "radius", 1);
    double lanes = number(ring, "lanes", 1);
    double width = number(ring, "width", 1);
    double island = 30 * radius / Math.max(1, radius + lanes * width + 2);
    rectangle(40, 0, 60, 100, DECK);
    rectangle(0, 40, 100, 60, DECK);
    if (number(ring, "walk", 0) > 0) disk(33, square, WALK);
    disk(30, square, DECK);
    disk(island + 2, square, EDGE);
    disk(island, square, WALK);
    if (number(ring, "splitter", 0) > 0) {
      rectangle(48, 10, 52, 20, EDGE);
      rectangle(48, 80, 52, 90, EDGE);
    }
  }

  private void disk(double radius, boolean square, String color) {
    if (square) {
      rectangle(50 - radius, 50 - radius, 50 + radius, 50 + radius, color);
      return;
    }
    var points = new ArrayList<Point>();
    for (int i = 0; i < 48; i++) {
      double angle = i * Math.PI / 24;
      points.add(new Point(50 + radius * Math.cos(angle), 50 + radius * Math.sin(angle)));
    }
    strokes.add(new Stroke(points, true, color));
  }

  /// Use the actual paint rhythm at a bounded scale. Show arriving-only lines on half an arm.
  private void marks(List<Design.Value> rows, boolean ring) {
    for (var row : rows) {
      var mark = row.fields();
      double y = (ring ? 17 : 35) - Math.min(12, number(mark, "back", 1) * 2);
      double deep = Math.min(6, number(mark, "deep", 1) * 2);
      double on = Math.max(1, number(mark, "on", 1) * 2);
      double off = number(mark, "off", 0) * 2;
      double start = Design.scalar(mark, "lanes", "all").equals("entering") ? 50 : 40;
      for (double x = start; x < 60; x += on + off) {
        double right = Math.min(60, x + on);
        rectangle(x, y, right, y + deep, PAINT);
        rectangle(100 - right, 100 - y - deep, 100 - x, 100 - y, PAINT);
      }
    }
  }

  private void parts(List<Design.Value> rows) {
    for (var row : rows) {
      var part = row.fields();
      String side = Design.scalar(part, "side", "near");
      double y = 32 - Math.min(23, number(part, "back", 1) * 2);
      if (!side.equals("far")) fitting(66, y);
      if (!side.equals("near")) fitting(34, y);
    }
  }

  private void fitting(double x, double y) {
    rectangle(x - 3, y - 3, x + 3, y + 3, "warning-text");
    rectangle(97 - x, 97 - y, 103 - x, 103 - y, "warning-text");
  }

  private static double number(Map<String, Design.Value> fields, String name, long fallback) {
    return Math.max(0, Long.parseLong(Design.scalar(fields, name, Long.toString(fallback))));
  }

  private void rectangle(double x, double y, double right, double top, String color) {
    strokes.add(
        new Stroke(
            List.of(new Point(x, y), new Point(right, y), new Point(right, top), new Point(x, top)),
            true,
            color));
  }
}
