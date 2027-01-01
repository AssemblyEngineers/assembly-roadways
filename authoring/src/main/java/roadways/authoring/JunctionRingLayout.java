package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// A single trial of the declared ring. The radius can change between trials, but expanding the
/// core to include the rounded corners never changes the ring itself.
final class JunctionRingLayout {
  /// A band or mouth that needs a different island radius.
  static final class NoFit extends RuntimeException {
    private static final long serialVersionUID = 1L;

    NoFit(String reason) {
      super(reason);
    }
  }

  private final JunctionRing ring;
  private final JunctionLimit limit;
  private final Position center;
  private final RoadDeck source;
  private final int anchor;
  private final int driveOn;
  private final Map<Position, Column> bands = new LinkedHashMap<>();
  private final Map<Position, Arm> mouths = new LinkedHashMap<>();
  private final Map<Position, Column> covered = new LinkedHashMap<>();
  private final Set<RoadDeck> through = new HashSet<>();
  private final Set<Position> lanes = new HashSet<>();
  private final Map<RoadDeck, JunctionOutlineMeeting.Approach> roads = new LinkedHashMap<>();
  private final Strip curb;
  private final Strip walk;
  private final Strip splitter;

  JunctionRingLayout(
      JunctionRing ring,
      JunctionOutlineMeeting meeting,
      int driveOn,
      Box site,
      JunctionLimit limit) {
    this.ring = ring;
    this.limit = limit;
    this.driveOn = driveOn;
    center = meeting.center();
    for (var approach : meeting.approaches()) {
      roads.put(approach.road().deck(), approach);
    }
    source = roads.keySet().stream().min(JunctionOutline.RANK).orElseThrow();
    anchor = Objects.requireNonNull(roads.get(source)).anchor();
    curb = new Strip(new Name("ring_outer"), Use.EDGE, 0, 1, 0, ring.curb());
    walk =
        new Strip(
            new Name("ring_walk"),
            Use.WALK,
            0,
            ring.walk(),
            ring.requested(),
            ring.actual(),
            ring.sidewalk().orElse(ring.curb()),
            true,
            false);
    splitter = new Strip(new Name("ring_splitter"), Use.EDGE, 0, ring.splitter(), 1, ring.curb());
    if (!ring.square() && ring.innerRadius() == 0) {
      throw new NoFit("The fixed island widths leave no room for the innermost fixed strip.");
    }
    bounds(site);
    draw();
    connected();
  }

  /// The four axial extremes also bound a disk. Count the exact footprint before allocating it.
  private void bounds(Box site) {
    long radius = ring.outerRadius();
    long extent = extent(radius);
    if (radius > RoadLine.MAX_RADIUS
        || Math.abs(center.x()) + extent > RoadLine.MAX_RADIUS
        || Math.abs(center.z()) + extent > RoadLine.MAX_RADIUS
        || !JunctionOutline.inside(site, JunctionOutline.move(center, -extent, -extent))
        || !JunctionOutline.inside(site, JunctionOutline.move(center, extent, extent))) {
      throw JunctionOutline.stop(
          limit.name(), center, "The ring extends outside the assembly or coordinate limits.");
    }
    long half = ring.square() ? radius : radius * 7 / 10;
    limit.columns(Math.toIntExact(Math.min(Integer.MAX_VALUE, (2 * half + 1) * (2 * half + 1))));
    int count = 0;
    for (long z = -extent; z <= extent; z++) {
      limit.poll();
      count += Math.toIntExact(2 * side(radius, z) + 1);
      limit.columns(count);
    }
  }

  private long extent(long radius) {
    return ring.square() ? radius : radius - 1;
  }

  private long side(long radius, long z) {
    if (ring.square() || z == 0) {
      return extent(radius);
    }
    long squared = radius * radius - z * z;
    long end = JunctionOutline.radius(squared);
    return end * end == squared ? end : end - 1;
  }

  /// Fill the rows from outside inward. Each band owns its trimmed boundary, with the last strip
  /// owning the center.
  private void draw() {
    var inner = new Strip(new Name("ring_inner"), Use.EDGE, 0, 1, 0, ring.curb());
    var drive = new Strip(new Name("ring_drive"), Use.DRIVE, 0, ring.laneWidth(), 0, ring.paint());
    long radius = ring.outerRadius();
    long extent = extent(radius);
    for (long z = -extent; z <= extent; z++) {
      long end = side(radius, z);
      for (long x = -end; x <= end; x++) {
        limit.poll();
        var at = JunctionOutline.move(center, x, z);
        long distance = ring.bandDistance(center, at);
        Strip strip;
        if (distance <= square(ring.radius())) {
          strip = island(distance);
        } else if (distance <= square(ring.radius() + 1)) {
          strip = inner;
        } else if (distance <= square(ring.laneRadius())) {
          strip = drive;
          lanes.add(at);
        } else {
          strip = distance <= square(ring.laneRadius() + 1) ? curb : walk;
        }
        bands.put(at, column(at, strip));
      }
    }
  }

  private Strip island(long distance) {
    long end = ring.radius();
    int index = 0;
    for (var strip : ring.island()) {
      limit.poll();
      end -= strip.width();
      if (strip.width() == 0 || distance > square(end)) {
        return new Strip(
            new Name("ring_island_" + index),
            Use.EDGE,
            0,
            strip.width(),
            strip.requested(),
            strip.actual(),
            strip.paint(),
            true,
            false);
      }
      index++;
    }
    throw new IllegalStateException("Missing last island strip.");
  }

  private static long square(long radius) {
    return radius * radius;
  }

  Column column(Position at, Strip strip) {
    return new Column(at, source, anchor, 0, strip, Optional.empty(), Optional.empty());
  }

  /// Check the circulation independently of the approaching roads so they cannot bridge a gap.
  private void connected() {
    var pending = new ArrayDeque<Position>();
    var unseen = new HashSet<>(lanes);
    pending.add(JunctionOutline.move(center, extent(ring.laneRadius()), 0));
    while (!pending.isEmpty()) {
      limit.poll();
      Position at = pending.remove();
      if (unseen.remove(at)) {
        pending.addAll(JunctionOutline.sides(at));
      }
    }
    if (!unseen.isEmpty()) {
      throw new NoFit("The circulating lanes do not connect by faces.");
    }
  }

  /// Use the actual envelope at each station. Only its portion outside the lane band can open the
  /// curb or sidewalk. The signed offset is positive toward arriving traffic.
  void open(List<Arm> arms) {
    // A growing core can consume the short end of a through road. Restore the closed bands
    // before resolving the new arm set.
    bands.putAll(covered);
    covered.clear();
    mouths.clear();
    through.clear();
    var seen = new HashSet<RoadDeck>();
    for (var arm : arms) {
      if (!seen.add(arm.road())) {
        through.add(arm.road());
      }
    }
    for (var arm : arms) {
      var approach = Objects.requireNonNull(roads.get(arm.road()));
      var road = approach.road();
      for (var original : arm.road().columns()) {
        limit.poll();
        if (!belongs(arm, original.station())
            || !road.envelope(original)
            || !bands.containsKey(original.at())
            || insideLanes(original.at())) {
          continue;
        }
        var at = original.at();
        separate(arm, at);
        var column = Column.from(arm.road(), original);
        if (split(arm, original.offset())) {
          column = column(at, splitter);
        }
        covered.put(at, bands.put(at, column));
      }
    }
  }

  /// A terminating road has one mouth. Split a through road at its anchor, giving the anchor
  /// station to the forward arm.
  boolean belongs(Arm arm, int station) {
    if (!through.contains(arm.road())) {
      return true;
    }
    return (station < Objects.requireNonNull(roads.get(arm.road())).anchor())
        == (arm.direction() < 0);
  }

  boolean beyondRing(Position at) {
    return ring.bandDistance(center, at) > square(ring.outerRadius());
  }

  Position plan(Position at) {
    return new Position(at.x(), center.y(), at.z());
  }

  long splitterWidth() {
    return ring.splitter();
  }

  private void separate(Arm arm, Position at) {
    if (mouths.putIfAbsent(at, arm) != null
        || JunctionOutline.sides(at).stream()
            .anyMatch(side -> mouths.containsKey(side) && !mouths.get(side).equals(arm))) {
      throw new NoFit(
          "The ring mouths overlap or touch at " + RoadDeck.Refusal.coordinates(at) + ".");
    }
  }

  long signed(Arm arm, long offset) {
    return (arm.direction() < 0) == (driveOn == 0) ? offset : -offset;
  }

  boolean split(Arm arm, long offset) {
    long signed = signed(arm, offset);
    return signed >= -(ring.splitter() - 1) / 2
        && signed <= ring.splitter() / 2
        && ring.splitter() != 0;
  }

  boolean hasSplitter() {
    return ring.splitter() > 0;
  }

  @Nullable Arm mouth(Position at) {
    return mouths.get(at);
  }

  boolean insideLanes(Position at) {
    return ring.bandDistance(center, at) <= square(ring.laneRadius());
  }

  boolean protects(Position at) {
    return insideLanes(at) || mouths.containsKey(at);
  }

  boolean lane(Position at) {
    return lanes.contains(at);
  }

  Map<Position, Column> bands() {
    return bands;
  }

  @Nullable Strip exterior(long squaredDistance) {
    if (squaredDistance <= 4) {
      return curb;
    }
    return squaredDistance <= 4 * square(1 + ring.walk()) ? walk : null;
  }

  /// Check each arm separately after rounding. Both travel sides must reach the circulation by
  /// faces. A single drive column can carry both directions when there is no splitter.
  void check(List<Arm> arms, Map<Position, Column> surface) {
    for (var arm : arms) {
      new JunctionMouth(this, arm, surface, limit).check();
    }
  }
}
