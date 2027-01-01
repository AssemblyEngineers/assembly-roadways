package roadways.studio;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Contributions.Picture.Point;
import org.assemblyengine.studio.api.Contributions.Picture.Stroke;

/// A type drawn from left to right along the road. The picker shows the minimum usable width when
/// the road's width is not known. The Inspector shows the selected road's actual width.
record CrossSection(List<Strip> strips, List<Double> markings, long width) {
  record Strip(String name, String use, long width, long rise, String paint) {
    String color() {
      return switch (use) {
        case "walk" -> "cad-role-3";
        case "edge" -> "cad-role-1";
        case "drive" -> "cad-role-5";
        default -> throw new IllegalArgumentException("Unknown strip use.");
      };
    }
  }

  static Optional<CrossSection> of(Design.Block type, long width) {
    try {
      var fields = type.fields();
      var strips = readStrips(Objects.requireNonNull(fields.get("strips")).items(), width);
      long total = strips.stream().mapToLong(Strip::width).sum();
      return Optional.of(new CrossSection(strips, markings(fields, strips), total));
    } catch (IllegalArgumentException | ArithmeticException | NullPointerException invalid) {
      return Optional.empty();
    }
  }

  /// Reserve fixed widths first and give the remaining blocks to the one flexible strip.
  private static List<Strip> readStrips(List<Design.Value> rows, long width) {
    var result = new ArrayList<Strip>();
    var names = new HashSet<String>();
    long fixed = 0;
    int flexible = -1;
    for (var row : rows) {
      var values = row.fields();
      String name = Objects.requireNonNull(values.get("name")).scalar();
      if (!names.add(name)) throw new IllegalArgumentException("Duplicate strip name.");
      long size = Long.parseLong(Design.scalar(values, "width", "0"));
      long rise = rise(Design.scalar(values, "up", "0"));
      String use = Objects.requireNonNull(values.get("use")).scalar();
      if (Design.scalar(values, "fixtures", "no").equals("yes")) {
        if (!use.equals("edge") || !values.containsKey("width") || rise != 0) {
          throw new IllegalArgumentException("Invalid fixture row.");
        }
        if (size == 0) {
          continue;
        }
      }
      if (size < 0 || rise < 0 || (size == 0 && (flexible >= 0 || values.containsKey("width")))) {
        throw new IllegalArgumentException("Invalid strip dimensions.");
      }
      if (size == 0) flexible = result.size();
      fixed = Math.addExact(fixed, size);
      var strip =
          new Strip(name, use, size, rise, Objects.requireNonNull(values.get("paint")).scalar());
      strip.color();
      result.add(strip);
    }
    width = fit(width, fixed, flexible);
    if (flexible >= 0) {
      var strip = result.get(flexible);
      result.set(
          flexible,
          new Strip(strip.name(), strip.use(), width - fixed, strip.rise(), strip.paint()));
    }
    return List.copyOf(result);
  }

  /// Reserve the whole cell occupied by a fractional top in the contact preview.
  private static long rise(String value) {
    var parts = value.split("/", -1);
    var height = new BigDecimal(parts[0]);
    if (height.signum() < 0) {
      throw new IllegalArgumentException("Invalid strip height.");
    }
    if (parts.length == 1) {
      return height.setScale(0, RoundingMode.CEILING).longValueExact();
    }
    if (parts.length != 2 || new BigDecimal(parts[1]).signum() <= 0) {
      throw new IllegalArgumentException("Invalid strip height.");
    }
    return height.divide(new BigDecimal(parts[1]), 0, RoundingMode.CEILING).longValueExact();
  }

  private static long fit(long width, long fixed, int flexible) {
    if (width == 0) {
      width = flexible < 0 ? fixed : Math.addExact(fixed, 1 + fixed % 2);
    }
    if (width < 1
        || width % 2 == 0
        || width > 67_108_865
        || fixed > width
        || (flexible < 0) != (fixed == width)) {
      throw new IllegalArgumentException("The strips do not fit.");
    }
    return width;
  }

  /// Draw each marking at its column center, with half-column ties going right.
  private static List<Double> markings(Map<String, Design.Value> fields, List<Strip> strips) {
    var lines = fields.get("lines");
    if (lines == null) return List.of();
    var offsets = new LinkedHashMap<String, Long>();
    var widths = new LinkedHashMap<String, Long>();
    long left = 0;
    for (var strip : strips) {
      offsets.put(strip.name(), left);
      widths.put(strip.name(), strip.width());
      left += strip.width();
    }
    var marks = new ArrayList<Double>();
    for (var row : lines.items()) {
      var values = row.fields();
      String strip = Objects.requireNonNull(values.get("on_strip")).scalar();
      String[] fraction = Objects.requireNonNull(values.get("at")).scalar().split("/", -1);
      if (fraction.length > 2) throw new IllegalArgumentException("Invalid marking.");
      var numerator = new BigDecimal(fraction[0]);
      var denominator = fraction.length == 2 ? new BigDecimal(fraction[1]) : BigDecimal.ONE;
      if (numerator.signum() < 0
          || denominator.signum() <= 0
          || numerator.compareTo(denominator) > 0) {
        throw new IllegalArgumentException("Invalid marking.");
      }
      long column =
          numerator
              .multiply(BigDecimal.valueOf(Objects.requireNonNull(widths.get(strip)) - 1))
              .divide(denominator, 0, RoundingMode.HALF_UP)
              .longValueExact();
      marks.add(Objects.requireNonNull(offsets.get(strip)) + column + 0.5);
    }
    return List.copyOf(marks);
  }

  /// The same picture is used in the picker and in the Inspector.
  Picture picture() {
    var strokes = new ArrayList<Stroke>();
    long left = 0;
    double height = width / 4.0;
    for (var strip : strips) {
      long right = left + strip.width();
      strokes.add(
          new Stroke(
              List.of(
                  new Point(left, 0),
                  new Point(right, 0),
                  new Point(right, height),
                  new Point(left, height)),
              true,
              strip.color()));
      if (left > 0) strokes.add(vertical(left, height, "surface-panel"));
      left = right;
    }
    for (double mark : markings) {
      strokes.add(vertical(mark, height, "surface-panel"));
    }
    return new Picture(width, height, strokes);
  }

  private static Stroke vertical(double x, double height, String color) {
    return new Stroke(List.of(new Point(x, 0), new Point(x, height)), false, color);
  }
}
