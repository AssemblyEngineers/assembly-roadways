package roadways.authoring;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionMarkCheck.Surface;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

/// Read the declared bands independently of the outline painter. Every position in the disk has a
/// prescribed use, even where a road originally crossed the center.
final class JunctionRingCheck {
  private record Band(Name name, Use use, Name paint, Rational height) {
    boolean matches(Column column, @Nullable RoadDeck source) {
      var strip = column.strip();
      return source == column.road()
          && strip.name().equals(name)
          && strip.use() == use
          && strip.paint().equals(paint)
          && strip.actual().equals(height)
          && column.rise() == height.ceil()
          && column.paint().isEmpty()
          && column.original().isEmpty()
          && column.step().isEmpty();
    }
  }

  private final JunctionOutline outline;
  private final JunctionLimit limit;
  private final Map<Position, Surface> surfaces;
  private final JunctionRing ring;
  private final Position center;
  private final NavigableMap<Long, Band> bands = new TreeMap<>();
  private final Set<Position> lanes = new LinkedHashSet<>();
  private final Set<Position> added = new LinkedHashSet<>();
  private final Set<Position> exterior = new LinkedHashSet<>();
  private final Set<Position> borrowed = new LinkedHashSet<>();
  private final Band splitter;
  private @Nullable RoadDeck source;

  JunctionRingCheck(JunctionOutline outline, JunctionLimit limit, Map<Position, Surface> surfaces) {
    this.outline = outline;
    this.limit = limit;
    this.surfaces = surfaces;
    ring = Objects.requireNonNull(outline.style().ring());
    center = outline.center();
    splitter = new Band(new Name("ring_splitter"), Use.EDGE, ring.curb(), new Rational(1, 1));
  }

  /// A disk contains the square of half its radius on each side. Use that lower bound before
  /// scanning coordinates, even if an incomplete answer claims an enormous radius.
  void check() {
    limit.poll();
    long outer = ring.outerRadius();
    requireDimensions(outer);
    for (var arm : outline.arms()) {
      limit.poll();
      if (source == null || JunctionOutline.RANK.compare(arm.road(), source) < 0) {
        source = arm.road();
      }
    }
    bands();
    var mouths = new JunctionMouthCheck(outline, limit, surfaces);
    mouths.read();
    for (var surface : surfaces.values()) {
      limit.poll();
      var column = surface.source;
      if (column.strip().use() == Use.DRIVE
          && column.original().isEmpty()
          && ring.bandDistance(center, column.at()) > ring.laneRadius() * ring.laneRadius()) {
        added.add(column.at());
      }
    }
    for (var surface : surfaces.values()) {
      limit.poll();
      checkColumn(surface, mouths, outer);
    }
    coverage(outer);
    circulation();
    mouths.connect(lanes);
    if (!exterior.isEmpty() || !borrowed.isEmpty()) {
      checkExterior();
    }
  }

  private void requireDimensions(long outer) {
    if (outer > Solved.MAX_COORDINATE
        || outer * outer > surfaces.size()
        || outline.radius() < outer
        || outline.radius() > Solved.MAX_COORDINATE
        || ring.radius() < 1
        || ring.laneWidth() < 1
        || ring.walk() < 0
        || ring.splitter() < 0
        || ring.island().isEmpty()
        || ring.sidewalk().isPresent() != (ring.walk() > 0)) {
      throw fail(center, "The ring dimensions or core do not fit the proposed columns.");
    }
  }

  private void checkColumn(Surface surface, JunctionMouthCheck mouths, long outer) {
    var at = surface.source.at();
    if (at.y() != center.y()
        || at.y() < Solved.MIN_HEIGHT
        || surface.top() > Solved.MAX_HEIGHT
        || Math.abs(at.x()) > Solved.MAX_COORDINATE
        || Math.abs(at.z()) > Solved.MAX_COORDINATE) {
      throw fail(at, "The ring must be level and within the saved coordinates.");
    }
    long distance = ring.bandDistance(center, at);
    if (distance <= outer * outer) {
      band(surface.source, distance, mouths);
    } else if (!mouths.roadColumn(surface.source)) {
      exterior(surface.source);
    } else if (surface.source.original().isEmpty() && surface.source.strip().use() != Use.DRIVE) {
      borrowed.add(at);
    }
  }

  /// Index each band by its inclusive outer boundary. The innermost strip can be just the center.
  private void bands() {
    long radius = ring.radius();
    int index = 0;
    for (var strip : ring.island()) {
      limit.poll();
      if (strip.up() < 0
          || strip.width() < 0
          || strip.width() > radius
          || (!ring.square() && strip.width() == radius)
          || (strip.width() == 0) != (index == ring.island().size() - 1)) {
        throw fail(center, "The island strips must leave the center to the last strip.");
      }
      put(radius, "ring_island_" + index, Use.EDGE, strip.paint(), strip.actual());
      radius -= strip.width();
      index++;
    }
    put(ring.radius() + 1, "ring_inner", Use.EDGE, ring.curb(), 0);
    put(ring.laneRadius(), "ring_drive", Use.DRIVE, ring.paint(), 0);
    put(ring.laneRadius() + 1, "ring_outer", Use.EDGE, ring.curb(), 0);
    if (ring.walk() > 0) {
      put(ring.outerRadius(), "ring_walk", Use.WALK, ring.sidewalk().orElseThrow(), ring.actual());
    }
  }

  private void put(long radius, String name, Use use, Name paint, long rise) {
    put(radius, name, use, paint, new Rational(rise, 1));
  }

  private void put(long radius, String name, Use use, Name paint, Rational rise) {
    bands.put(radius * radius, new Band(new Name(name), use, paint, rise));
  }

  /// A mouth can replace the outer bands only. An original strip with a ring-like name is
  /// identified by its assignment on the road and its actual position in that mouth.
  private void band(Column column, long distance, JunctionMouthCheck mouths) {
    var at = column.at();
    var expected = bands.ceilingEntry(distance).getValue();
    if (distance > ring.laneRadius() * ring.laneRadius()) {
      if (mouths.splitter(at)) {
        expected = splitter;
      } else if (mouths.opening(column)) {
        return;
      } else if (expected.use() == Use.WALK && touchesAddedDrive(at)) {
        expected = outerCurb();
      }
    }
    if (!expected.matches(column, source)) {
      throw fail(at, "The ring column differs from " + expected.name().text() + " in the design.");
    }
    if (expected.use() == Use.DRIVE) {
      lanes.add(at);
    }
  }

  /// All eight neighboring closed squares are within one block of the column center. A nominal walk
  /// lies farther than that from the original circulation.
  private boolean touchesAddedDrive(Position at) {
    if (added.isEmpty()) {
      return false;
    }
    for (int z = -1; z <= 1; z++) {
      for (int x = -1; x <= 1; x++) {
        if (added.contains(JunctionOutline.move(at, x, z))) {
          return true;
        }
      }
    }
    return false;
  }

  private Band outerCurb() {
    long radius = ring.laneRadius() + 1;
    return Objects.requireNonNull(bands.get(radius * radius));
  }

  /// A rounded exterior can borrow the ring's curb or walk, but only beside added travel.
  private void exterior(Column column) {
    if (!added.isEmpty()
        && (outerCurb().matches(column, source)
            || ring.walk() > 0 && bands.lastEntry().getValue().matches(column, source))) {
      exterior.add(column.at());
      return;
    }
    throw fail(column.at(), "The column outside the ring has no matching road or exterior strip.");
  }

  /// Beyond the declared disk, compare the distances to the original circulation and the actual
  /// added travel. The ring can extend its exterior only where the latter is nearer or tied.
  /// Distances are squared in half blocks, including the closed square boundary.
  private void checkExterior() {
    var rounded = new JunctionRingSquares(added, limit);
    var original = new JunctionRingSquares(lanes, limit);
    for (var at : borrowed) {
      limit.poll();
      checkBorrowed(Objects.requireNonNull(surfaces.get(at)).source, rounded, original);
    }
    long width = ring.walk() + 1;
    for (var at : exterior) {
      limit.poll();
      long distance = rounded.distance(at, 4 * width * width);
      var expected = distance <= 4 ? outerCurb() : bands.lastEntry().getValue();
      if (distance > 4 * width * width
          || original.distance(at, distance) < distance
          || !expected.matches(Objects.requireNonNull(surfaces.get(at)).source, source)) {
        throw fail(at, "The ring exterior does not follow the rounded drive.");
      }
    }
  }

  /// A borrowed verge must occupy the matching outward band of a rounded drive. Measure from the
  /// closed added squares and count all exterior strips between the drive and this strip.
  private void checkBorrowed(
      Column column, JunctionRingSquares rounded, JunctionRingSquares original) {
    var at = column.at();
    var strip = column.strip();
    var section = JunctionMarkCheck.Section.read(column.road(), column.station(), Use.DRIVE);
    long end = strip.offset() + strip.width() - 1;
    boolean right = strip.offset() > section.last();
    long width = right ? end - section.last() : section.first() - strip.offset();
    if (width < strip.width() || column.offset() != (right ? end : strip.offset())) {
      throw fail(at, "The borrowed strip is not on the exterior of the road.");
    }
    long inner = width - strip.width();
    long limitSquared = 4 * width * width;
    long distance = rounded.distance(at, limitSquared);
    if (distance <= 4 * inner * inner
        || distance > limitSquared
        || original.distance(at, distance) < distance) {
      throw fail(at, "The borrowed exterior does not follow the rounded drive.");
    }
  }

  private void coverage(long outer) {
    for (long z = -outer; z <= outer; z++) {
      for (long x = -outer; x <= outer; x++) {
        limit.poll();
        var at = JunctionOutline.move(center, x, z);
        if (ring.bandDistance(center, at) <= outer * outer && !surfaces.containsKey(at)) {
          throw fail(at, "The junction omits a ring column.");
        }
      }
    }
  }

  /// Follow the lane annulus alone. A shortcut through a mouth or the island cannot repair it.
  private void circulation() {
    var pending = new ArrayDeque<Position>();
    var reached = new LinkedHashSet<Position>();
    pending.add(lanes.iterator().next());
    while (!pending.isEmpty()) {
      limit.poll();
      var at = pending.removeFirst();
      if (lanes.contains(at) && reached.add(at)) {
        pending.addAll(JunctionOutline.sides(at));
      }
    }
    if (reached.size() != lanes.size()) {
      throw fail(center, "The circulating lanes do not form a single face-connected ring.");
    }
  }

  private RoadDeck.Refusal fail(Position at, String reason) {
    return JunctionOutline.stop(outline.name(), at, reason);
  }
}
