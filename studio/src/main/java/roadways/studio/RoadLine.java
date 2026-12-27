package roadways.studio;

import java.math.BigInteger;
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
    Meeting meeting = null;
    for (var a : first) {
      if (Thread.interrupted()) throw new InterruptedException();
      for (var b : second) {
        if (a.overlaps(b)) return Optional.empty();
        var candidate = a.crossing(b);
        if (candidate == null || !onAll(candidate, others)) continue;
        if (meeting != null && !meeting.samePlace(candidate)) return Optional.empty();
        meeting = candidate;
      }
    }
    return Optional.ofNullable(meeting).map(Meeting::rounded);
  }

  private static boolean onAll(Meeting point, List<List<Segment>> roads) {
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

  /// Keep a common positive denominator for the plan coordinates. Even with bounded road
  /// coordinates, multiplying a coordinate by a determinant can exceed a long.
  private record Meeting(BigInteger x, BigInteger z, BigInteger scale, long y) {
    boolean samePlace(Meeting other) {
      return y == other.y
          && x.multiply(other.scale).equals(other.x.multiply(scale))
          && z.multiply(other.scale).equals(other.z.multiply(scale));
    }

    Coordinate rounded() {
      return new Coordinate(round(x, scale), y, round(z, scale));
    }
  }

  /// Round to the nearest block, with ties toward positive infinity as in Math.round.
  private static long round(BigInteger numerator, BigInteger denominator) {
    var parts = numerator.add(denominator.shiftRight(1)).divideAndRemainder(denominator);
    long whole = parts[0].longValueExact();
    return parts[1].signum() < 0 ? whole - 1 : whole;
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

    /// Test the exact point against this segment and interpolate the height along its nonzero axis.
    boolean contains(Meeting point) {
      var x = point.x.subtract(point.scale.multiply(BigInteger.valueOf(start.x())));
      var z = point.z.subtract(point.scale.multiply(BigInteger.valueOf(start.z())));
      var run = BigInteger.valueOf(dx());
      var rise = BigInteger.valueOf(dz());
      if (!x.multiply(rise).equals(z.multiply(run))) return false;

      var distance = dx() == 0 ? z : x;
      var length = point.scale.multiply(dx() == 0 ? rise : run);
      if (distance.signum() * length.signum() < 0 || distance.abs().compareTo(length.abs()) > 0) {
        return false;
      }
      return height(distance.abs(), length.abs()) == point.y;
    }

    Meeting crossing(Segment other) {
      long determinant = dx() * other.dz() - dz() * other.dx();
      if (determinant == 0) {
        if (start.equals(other.start) || start.equals(other.end)) return endpoint(start);
        return end.equals(other.start) || end.equals(other.end) ? endpoint(end) : null;
      }
      long direction = Long.signum(determinant);
      long along = direction * other.side(start);
      long across = -direction * side(other.start);
      long scale = Math.abs(determinant);
      if (along < 0 || along > scale || across < 0 || across > scale) return null;

      var denominator = BigInteger.valueOf(scale);
      var distance = BigInteger.valueOf(along);
      long y = height(distance, denominator);
      if (y != other.height(BigInteger.valueOf(across), denominator)) return null;
      return new Meeting(
          interpolate(start.x(), dx(), distance, denominator),
          interpolate(start.z(), dz(), distance, denominator),
          denominator,
          y);
    }

    private static Meeting endpoint(Coordinate point) {
      return new Meeting(
          BigInteger.valueOf(point.x()), BigInteger.valueOf(point.z()), BigInteger.ONE, point.y());
    }

    private long height(BigInteger distance, BigInteger scale) {
      return round(interpolate(start.y(), end.y() - start.y(), distance, scale), scale);
    }

    private static BigInteger interpolate(
        long origin, long delta, BigInteger distance, BigInteger scale) {
      return scale
          .multiply(BigInteger.valueOf(origin))
          .add(distance.multiply(BigInteger.valueOf(delta)));
    }
  }
}
