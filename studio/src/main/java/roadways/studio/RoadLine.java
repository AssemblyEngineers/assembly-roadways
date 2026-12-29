package roadways.studio;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.jspecify.annotations.Nullable;

/// Written center lines for suggesting a place. A suggestion is a starting point for the worker's
/// meeting search. The worker also considers widths, radii and shared or neighboring columns.
record RoadLine(String name, List<Coordinate> points, long width, boolean rounded) {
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
      var radii = fields.get("radius");
      boolean rounded =
          radii != null && radii.items().stream().anyMatch(value -> !"0".equals(value.scalar()));
      return Optional.of(new RoadLine(block.name(), points, width(fields.get("width")), rounded));
    } catch (IllegalArgumentException invalid) {
      return Optional.empty();
    }
  }

  /// An incomplete draft still has a usable center line, but its deck has no known width.
  private static long width(Design.@Nullable Value value) {
    if (value == null) return 0;
    try {
      long blocks = Long.parseLong(value.scalar());
      return blocks > 0 && blocks <= 2 * LIMIT + 1 && blocks % 2 == 1 ? blocks : 0;
    } catch (IllegalArgumentException invalid) {
      return 0;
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

  /// Narrow each segment of the first road against the remaining roads. A shared stretch can become
  /// a single point when another road crosses it. Count shared endpoints only once.
  static Optional<Coordinate> crossing(List<RoadLine> roads) throws InterruptedException {
    if (roads.size() < 2) return Optional.empty();
    var center = centerline(roads);
    if (roads.stream().anyMatch(road -> road.width == 0)) return center;
    return RoadContacts.suggest(roads, center);
  }

  private static Optional<Coordinate> centerline(List<RoadLine> roads) throws InterruptedException {
    var others = roads.subList(1, roads.size()).stream().map(RoadLine::segments).toList();
    Meeting meeting = null;
    for (var line : roads.getFirst().segments()) {
      if (Thread.interrupted()) throw new InterruptedException();
      var points = new ArrayList<Meeting>();
      var spans = intersect(line, others, points);
      for (var span : spans) {
        if (span.low != span.high) return Optional.empty();
        points.add(line.at(span.low));
      }
      for (var candidate : points) {
        if (Thread.interrupted()) throw new InterruptedException();
        if (!onAll(candidate, others)) continue;
        if (meeting != null && !meeting.samePlace(candidate)) return Optional.empty();
        meeting = candidate;
      }
    }
    return Optional.ofNullable(meeting).map(Meeting::rounded);
  }

  /// Keep isolated crossings for checking against all roads. Only collinear spans need further
  /// clipping, since their points are still undetermined.
  private static LinkedHashSet<Span> intersect(
      Segment line, List<List<Segment>> roads, List<Meeting> points) throws InterruptedException {
    var spans = new LinkedHashSet<Span>();
    spans.add(line.span());
    for (var road : roads) {
      var remaining = new LinkedHashSet<Span>();
      for (var span : spans) {
        for (var segment : road) {
          if (Thread.interrupted()) throw new InterruptedException();
          if (span.collinear(segment)) {
            var shared = span.clip(segment);
            if (shared != null) remaining.add(shared);
          } else {
            var candidate = line.crossing(segment);
            if (candidate != null && span.contains(candidate)) points.add(candidate);
          }
        }
      }
      spans = remaining;
      if (spans.isEmpty()) break;
    }
    return spans;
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

  /// A collinear intersection retains its original segment for height interpolation. Use X as its
  /// parameter unless it runs along Z. Clipping only selects existing integer endpoints.
  private record Span(Segment line, long low, long high) {
    boolean collinear(Segment other) {
      if (line.side(other.start) != 0 || line.side(other.end) != 0) return false;
      return Math.max(line.start.y(), line.end.y()) >= Math.min(other.start.y(), other.end.y())
          && Math.max(other.start.y(), other.end.y()) >= Math.min(line.start.y(), line.end.y());
    }

    @Nullable Span clip(Segment other) {
      long start = line.axis(other.start);
      long end = line.axis(other.end);
      long first = Math.max(low, Math.min(start, end));
      long last = Math.min(high, Math.max(start, end));
      return first <= last ? new Span(line, first, last) : null;
    }

    boolean contains(Meeting point) {
      var value = line.dx() == 0 ? point.z : point.x;
      return value.compareTo(point.scale.multiply(BigInteger.valueOf(low))) >= 0
          && value.compareTo(point.scale.multiply(BigInteger.valueOf(high))) <= 0;
    }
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

    long axis(Coordinate point) {
      return dx() == 0 ? point.z() : point.x();
    }

    Span span() {
      long a = axis(start);
      long b = axis(end);
      return new Span(this, Math.min(a, b), Math.max(a, b));
    }

    Meeting at(long axis) {
      var distance = BigInteger.valueOf(Math.abs(axis - axis(start)));
      var scale = BigInteger.valueOf(Math.abs(axis(end) - axis(start)));
      return at(distance, scale);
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

    @Nullable Meeting crossing(Segment other) {
      long determinant = dx() * other.dz() - dz() * other.dx();
      if (determinant == 0) return null;
      long direction = Long.signum(determinant);
      long along = direction * other.side(start);
      long across = -direction * side(other.start);
      long scale = Math.abs(determinant);
      if (along < 0 || along > scale || across < 0 || across > scale) return null;

      var denominator = BigInteger.valueOf(scale);
      var distance = BigInteger.valueOf(along);
      var meeting = at(distance, denominator);
      return meeting.y == other.height(BigInteger.valueOf(across), denominator) ? meeting : null;
    }

    private Meeting at(BigInteger distance, BigInteger denominator) {
      return new Meeting(
          interpolate(start.x(), dx(), distance, denominator),
          interpolate(start.z(), dz(), distance, denominator),
          denominator,
          height(distance, denominator));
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
