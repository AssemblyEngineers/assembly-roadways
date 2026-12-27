package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.Controls.Coordinate;

/// Written center lines for suggesting a place. A suggestion is a starting point for the worker's
/// meeting search. The worker also considers widths, radii and shared or neighboring columns.
record RoadLine(String name, List<Coordinate> points) {
  static final long LIMIT = 33_554_432;

  /// Only active roads with usable coordinates are candidates. Incomplete drafts can be repaired in
  /// the design and will enter the picker on the next read.
  static Optional<RoadLine> of(Design.Block block) {
    try {
      var fields = block.fields();
      if (!Design.scalar(fields, "remove", "no").equals("no")) return Optional.empty();
      var line = fields.get("line");
      if (line == null) return Optional.empty();
      var points = line.items().stream().map(RoadLine::point).toList();
      if (points.size() < 2) return Optional.empty();
      for (int i = 1; i < points.size(); i++) {
        var previous = points.get(i - 1);
        var current = points.get(i);
        if (previous.x() == current.x() && previous.z() == current.z()) return Optional.empty();
      }
      return Optional.of(new RoadLine(block.name(), points));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  static Coordinate point(Design.Value value) {
    var axes = value.items();
    if (axes.size() != 3) throw new IllegalArgumentException("Expected three coordinates.");
    long x = Long.parseLong(axes.get(0).scalar());
    long y = Long.parseLong(axes.get(1).scalar());
    long z = Long.parseLong(axes.get(2).scalar());
    if (x < -LIMIT || x > LIMIT || z < -LIMIT || z > LIMIT || y < -2048 || y > 2047) {
      throw new IllegalArgumentException("Check the coordinates.");
    }
    return new Coordinate(x, y, z);
  }

  /// Intersect the first two polylines in plan, then keep only crossings on every other road. Count
  /// a shared endpoint once, even when several segments end there. Leave overlaps, repeated
  /// meetings and different deck heights to an explicit choice.
  static Optional<Coordinate> crossing(List<RoadLine> roads) throws InterruptedException {
    if (roads.size() < 2) return Optional.empty();
    var first = roads.getFirst().segments();
    var second = roads.get(1).segments();
    var others = roads.subList(2, roads.size()).stream().map(RoadLine::segments).toList();
    Coordinate meeting = null;
    for (var a : first) {
      if (Thread.interrupted()) throw new InterruptedException();
      for (var b : second) {
        if (a.overlaps(b)) return Optional.empty();
        var candidate = a.crossing(b);
        if (candidate == null || !onAll(candidate, others)) continue;
        if (meeting != null && !meeting.equals(candidate)) return Optional.empty();
        meeting = candidate;
      }
    }
    return Optional.ofNullable(meeting);
  }

  private static boolean onAll(Coordinate point, List<List<Segment>> roads) {
    return roads.stream()
        .allMatch(road -> road.stream().anyMatch(segment -> segment.contains(point)));
  }

  private List<Segment> segments() {
    var segments = new ArrayList<Segment>();
    for (int i = 1; i < points.size(); i++) {
      segments.add(new Segment(points.get(i - 1), points.get(i)));
    }
    return segments;
  }

  /// The coordinate limits bound every determinant to less than 2^54.
  private record Segment(Coordinate start, Coordinate end) {
    long dx() {
      return end.x() - start.x();
    }

    long dz() {
      return end.z() - start.z();
    }

    long side(Coordinate point) {
      return dx() * (point.z() - start.z()) - dz() * (point.x() - start.x());
    }

    boolean overlaps(Segment other) {
      return side(other.start) == 0
          && side(other.end) == 0
          && (overlap(start.x(), end.x(), other.start.x(), other.end.x())
              || overlap(start.z(), end.z(), other.start.z(), other.end.z()));
    }

    private static boolean overlap(long a, long b, long c, long d) {
      return Math.max(Math.min(a, b), Math.min(c, d)) < Math.min(Math.max(a, b), Math.max(c, d));
    }

    boolean contains(Coordinate point) {
      if (side(point) != 0
          || !between(point.x(), start.x(), end.x())
          || !between(point.z(), start.z(), end.z())) return false;
      double fraction =
          dx() == 0
              ? (point.z() - start.z()) / (double) dz()
              : (point.x() - start.x()) / (double) dx();
      return height(fraction) == point.y();
    }

    private static boolean between(long value, long a, long b) {
      return value >= Math.min(a, b) && value <= Math.max(a, b);
    }

    Coordinate crossing(Segment other) {
      long determinant = dx() * other.dz() - dz() * other.dx();
      if (determinant == 0) {
        if (other.contains(start)) return start;
        return other.contains(end) ? end : null;
      }
      double along = other.side(start) / (double) determinant;
      double across = -side(other.start) / (double) determinant;
      if (along < 0 || along > 1 || across < 0 || across > 1) return null;
      long y = height(along);
      if (y != other.height(across)) return null;
      return new Coordinate(
          Math.round(start.x() + along * dx()), y, Math.round(start.z() + along * dz()));
    }

    private long height(double fraction) {
      return Math.round(start.y() + fraction * (end.y() - start.y()));
    }
  }
}
