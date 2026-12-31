package roadways.studio;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.jspecify.annotations.Nullable;

/// A proposed crossing reference. Suggest a position only for a unique intersection of straight,
/// level runs. A bend, slope or multiple crossings can be located by entering the coordinates.
record Crossing(RoadTypes.Source source, List<Coordinate> corners, boolean rounded) {
  static Optional<Crossing> road(RoadTypes.Source source, RoadTypes types) {
    var block = source.block();
    var line = types.line(block.name());
    if (line == null
        || line.width() == 0
        || line.points().size() > 1024
        || !block.name().matches("[a-z][a-z0-9_]*")
        || block.name().length() > 255
        || source.shipped()) return Optional.empty();
    try {
      var fields = block.fields();
      var type = Design.scalar(fields, "type", "");
      if (types.source(type) == null || types.ambiguous(type)) return Optional.empty();
      var radius = fields.get("radius");
      if (radius != null && radius.items().size() != line.points().size() - 2)
        return Optional.empty();
      long length = 0;
      for (int i = 1; i < line.points().size(); i++) {
        var a = line.points().get(i - 1);
        var b = line.points().get(i);
        length += Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z());
        if (length >= 1_048_576) return Optional.empty();
      }
      return Optional.of(new Crossing(source, line.points(), line.rounded()));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  /// Only an unambiguous centerline intersection can supply the lower deck height automatically.
  Optional<Coordinate> with(Crossing other) {
    if (rounded || other.rounded) return Optional.empty();
    @Nullable Coordinate result = null;
    for (int i = 1; i < corners.size(); i++) {
      var a = corners.get(i - 1);
      var b = corners.get(i);
      for (int j = 1; j < other.corners.size(); j++) {
        var c = other.corners.get(j - 1);
        var d = other.corners.get(j);
        var next = intersection(a, b, c, d);
        if (next == null) continue;
        if (result != null && !result.equals(next)) return Optional.empty();
        result = next;
      }
    }
    return Optional.ofNullable(result);
  }

  private static @Nullable Coordinate intersection(
      Coordinate a, Coordinate b, Coordinate c, Coordinate d) {
    if (a.y() != b.y() || c.y() != d.y()) return null;
    long ax = b.x() - a.x();
    long az = b.z() - a.z();
    long cx = d.x() - c.x();
    long cz = d.z() - c.z();
    long dx = c.x() - a.x();
    long dz = c.z() - a.z();
    long denominator = ax * cz - az * cx;
    if (denominator == 0) return null;
    long first = dx * cz - dz * cx;
    long second = dx * az - dz * ax;
    if (!within(first, denominator) || !within(second, denominator)) return null;
    if (ax * first % denominator != 0 || az * first % denominator != 0) return null;
    return new Coordinate(
        (int) (a.x() + ax * first / denominator),
        Math.min(a.y(), c.y()),
        (int) (a.z() + az * first / denominator));
  }

  private static boolean within(long value, long denominator) {
    return denominator > 0
        ? value >= 0 && value <= denominator
        : value <= 0 && value >= denominator;
  }
}
