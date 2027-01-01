package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;

/// The declared bands. Distances are squared for both shapes so a boundary test needs no rounding.
record JunctionRing(
    boolean square,
    long radius,
    long laneWidth,
    long walk,
    long splitter,
    Name paint,
    Name curb,
    Optional<Name> sidewalk,
    List<Island> island,
    Optional<Name> centerPart,
    Rational requested,
    Rational actual) {
  JunctionRing(
      boolean square,
      long radius,
      long laneWidth,
      long walk,
      long splitter,
      Name paint,
      Name curb,
      Optional<Name> sidewalk,
      List<Island> island,
      Optional<Name> centerPart) {
    this(
        square,
        radius,
        laneWidth,
        walk,
        splitter,
        paint,
        curb,
        sidewalk,
        island,
        centerPart,
        new Rational(1, 1),
        new Rational(1, 1));
  }

  private static final Name RING = new Name("ring");
  private static final Name ISLAND = new Name("island");
  private static final Name WIDTH = new Name("width");
  private static final Name PAINT = new Name("paint");
  private static final Name PART = new Name("part");
  private static final Name SIDEWALK = new Name("sidewalk");

  /// A fixed width is measured inward. Zero denotes the last strip's remainder.
  record Island(long width, Name paint, Rational requested, Rational actual) {
    Island(long width, Name paint, long up) {
      this(width, paint, new Rational(up, 1), new Rational(up, 1));
    }

    long up() {
      return actual.ceil();
    }
  }

  /// Read only type members. A peer solving a road has no access to the junction kit.
  static @Nullable JunctionRing read(Element type, Position at) {
    return read(type, at, null);
  }

  static @Nullable JunctionRing read(Element type, Position at, @Nullable Element owner) {
    int count = type.has(RING) ? type.count(RING) : 0;
    int strips = type.has(ISLAND) ? type.count(ISLAND) : 0;
    if (count == 0 && strips == 0) {
      return null;
    }
    if (count != 1 || strips == 0) {
      throw invalid(
          type,
          at,
          count == 1 ? ISLAND : RING,
          "A roundabout needs exactly one ring and at least one island strip.");
    }
    var row = type.record(RING, 0);
    long radius = row.integer(new Name("radius"));
    long lanes = field(row, "lanes", 1);
    long width = row.integer(WIDTH);
    long walk = field(row, "walk", 0);
    long splitter = field(row, "splitter", 0);
    if (!valid(radius, lanes, width, walk, splitter)) {
      throw invalid(
          type,
          at,
          RING,
          "Set positive ring dimensions and nonnegative walk and splitter within the coordinate limits.");
    }
    if (row.has(SIDEWALK) != (walk > 0)) {
      throw invalid(type, at, RING, "Give the ring a sidewalk role exactly when walk is positive.");
    }
    var up = SurfaceHeight.requested(row, 1);
    if (up.numerator() < 0 || up.ceil() > RoadLine.MAX_RADIUS) {
      throw invalid(type, at, RING, "Set ring up to a nonnegative height within the assembly.");
    }
    var actual =
        walk == 0
            ? up
            : SurfaceHeight.actual(
                owner, row.name(SIDEWALK), up, new StopSubject(type.name(), RING), at);
    var shape = new Name("shape");
    var last = type.record(ISLAND, strips - 1);
    return new JunctionRing(
        row.has(shape) && row.choice(shape) == 1,
        radius,
        lanes * width,
        walk,
        splitter,
        row.name(PAINT),
        row.name(new Name("curb")),
        optional(row, SIDEWALK),
        strips(type, at, strips, radius, owner),
        optional(last, PART),
        up,
        actual);
  }

  private static boolean valid(long radius, long lanes, long width, long walk, long splitter) {
    long max = RoadLine.MAX_RADIUS;
    return radius > 0
        && radius <= max
        && lanes > 0
        && width > 0
        && lanes <= max / width
        && walk >= 0
        && walk <= max
        && splitter >= 0
        && splitter <= max
        && radius + lanes * width + walk + 2 <= max;
  }

  private static List<Island> strips(
      Element type, Position at, int count, long radius, @Nullable Element owner) {
    var result = new ArrayList<Island>();
    long remaining = radius;
    for (int i = 0; i < count; i++) {
      var row = type.record(ISLAND, i);
      boolean last = i == count - 1;
      if (last == row.has(WIDTH) || !last && row.has(PART)) {
        throw invalid(
            type,
            at,
            ISLAND,
            "Give every island strip except the last a width. Only the last may carry a part.");
      }
      long width = last ? 0 : row.integer(WIDTH);
      var up = SurfaceHeight.requested(row, 0);
      if (!last && (width < 1 || width > remaining)) {
        throw invalid(type, at, ISLAND, "Island widths must leave the center for the last strip.");
      }
      if (up.numerator() < 0 || up.ceil() > RoadLine.MAX_RADIUS) {
        throw invalid(
            type, at, ISLAND, "Set island up to a nonnegative height within the assembly.");
      }
      remaining -= width;
      var paint = row.name(PAINT);
      var actual =
          SurfaceHeight.actual(
              owner, paint, up, new StopSubject(type.name(), ISLAND, i, new Name("up")), at);
      result.add(new Island(width, paint, up, actual));
    }
    return List.copyOf(result);
  }

  private static long field(RecordValue row, String label, long fallback) {
    var key = new Name(label);
    return row.has(key) ? row.integer(key) : fallback;
  }

  private static Optional<Name> optional(RecordValue row, Name key) {
    return row.has(key) ? Optional.of(row.name(key)) : Optional.empty();
  }

  private static Refusal invalid(Element type, Position at, Name member, String reason) {
    return new Refusal(new StopSubject(type.name(), member), at, reason);
  }

  JunctionRing withRadius(long trial) {
    return new JunctionRing(
        square,
        trial,
        laneWidth,
        walk,
        splitter,
        paint,
        curb,
        sidewalk,
        island,
        centerPart,
        requested,
        actual);
  }

  /// A round island needs a positive remainder radius because disks zero and one coincide.
  long innerRadius() {
    return radius - island.stream().mapToLong(Island::width).sum();
  }

  long laneRadius() {
    return radius + 1 + laneWidth;
  }

  long outerRadius() {
    return laneRadius() + 1 + walk;
  }

  /// The core uses its full nominal radius, including the station at each compass point.
  long distance(Position center, Position at) {
    if (!square) {
      return JunctionOutline.distance(center, at);
    }
    long span = Math.max(Math.abs(at.x() - center.x()), Math.abs(at.z() - center.z()));
    return span * span;
  }

  /// A positive integer circle ends in a single cell on each axis. Exclude that cell from its disk,
  /// but keep the next row. Its squared distance is then past this boundary and inside the next
  /// one. This shifts every band together without changing its width.
  long bandDistance(Position center, Position at) {
    long squared = distance(center, at);
    if (!square && squared > 0 && (at.x() == center.x() || at.z() == center.z())) {
      return squared + 1;
    }
    return squared;
  }
}
