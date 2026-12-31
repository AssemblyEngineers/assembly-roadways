package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionMarkCheck.Section;
import roadways.authoring.JunctionMarkCheck.Surface;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Use;

/// Compare mouth openings to the unmodified road bands. Follow each side separately so a connection
/// through another arm, the opposite carriageway or a corner alone cannot hide a cut.
final class JunctionMouthCheck {
  private record Opening(RoadDeck road, RoadDeck.Column original, boolean splitter) {}

  private final JunctionOutline outline;
  private final JunctionLimit limit;
  private final Map<Position, Surface> surfaces;
  private final JunctionRing ring;
  private final Position center;
  private final Map<Position, Opening> openings = new HashMap<>();
  private final Set<Position> originals = new HashSet<>();
  private final Map<Arm, Mouth> mouths = new LinkedHashMap<>();
  private final Map<RoadDeck, Map<Integer, Mouth>> roads = new LinkedHashMap<>();
  private final Map<RoadDeck, Integer> anchors = new HashMap<>();
  private final Map<RoadDeck, Map<Integer, Section>> sections = new LinkedHashMap<>();

  JunctionMouthCheck(
      JunctionOutline outline, JunctionLimit limit, Map<Position, Surface> surfaces) {
    this.outline = outline;
    this.limit = limit;
    this.surfaces = surfaces;
    ring = Objects.requireNonNull(outline.style().ring());
    center = outline.center();
  }

  /// Read each road once. Its nearest station divides the two arms of a through road. The sole arm
  /// of a terminating road takes the whole approach.
  void read() {
    for (var arm : outline.arms()) {
      limit.poll();
      var mouth = new Mouth(arm);
      if (Math.abs(arm.direction()) != 1
          || arm.extent() < 0
          || roads.computeIfAbsent(arm.road(), _ -> new HashMap<>()).put(arm.direction(), mouth)
              != null) {
        throw fail(center, "The ring has an invalid or duplicate arm.");
      }
      mouths.put(arm, mouth);
    }
    if (roads.size() < 2) {
      throw fail(center, "The ring requires more than one road.");
    }
    for (var entry : roads.entrySet()) {
      var road = entry.getKey();
      var sides = entry.getValue();
      anchors.put(road, stations(road, sides));
      for (var original : road.columns()) {
        limit.poll();
        read(mouth(road, original.station()), original);
      }
    }
  }

  private Mouth mouth(RoadDeck road, int station) {
    var sides = Objects.requireNonNull(roads.get(road));
    return sides.size() == 1
        ? sides.values().iterator().next()
        : Objects.requireNonNull(
            sides.get(station < Objects.requireNonNull(anchors.get(road)) ? -1 : 1));
  }

  /// Locate the core interval independently. Every road station in it and its extensions must be
  /// level, and both ends that continue must have their own arm.
  private int stations(RoadDeck road, Map<Integer, Mouth> sides) {
    int first = -1;
    int last = -1;
    int anchor = -1;
    long nearest = Long.MAX_VALUE;
    var stations = road.stations();
    long radius = outline.radius();
    for (int i = 0; i < stations.size(); i++) {
      limit.poll();
      var at = stations.get(i);
      long distance = ring.distance(center, at);
      if (distance <= radius * radius) {
        if (at.y() != center.y() || last >= 0 && i != last + 1) {
          throw fail(at, "The ring approach is not level or returns to the core.");
        }
        if (first < 0) {
          first = i;
        }
        last = i;
      }
      long squared = JunctionOutline.distance(center, at);
      if (squared < nearest) {
        anchor = i;
        nearest = squared;
      }
    }
    if (first < 0 || anchor < first || anchor > last) {
      throw fail(center, "The ring does not contain the road's meeting station.");
    }
    edge(sides.get(-1), first, first > 0);
    edge(sides.get(1), last, last + 1 < stations.size());
    return anchor;
  }

  private void edge(@Nullable Mouth mouth, int station, boolean continues) {
    if ((mouth != null) != continues) {
      throw fail(center, "The ring omits an approach or continues past the end of a road.");
    }
    if (mouth != null) {
      var arm = mouth.arm;
      int exit = arm.station(Math.addExact(arm.extent(), 1));
      if (arm.edge() != station || exit < 0 || exit >= arm.road().stations().size()) {
        throw fail(center, "The ring arm has the wrong edge or extent.");
      }
    }
  }

  /// Use the actual assigned offset, including a median inside the drive envelope. A splitter
  /// replaces the paint only between the circulation and the outer sidewalk.
  private void read(Mouth mouth, RoadDeck.Column original) {
    var arm = mouth.arm;
    var at = original.at();
    long distance = ring.bandDistance(center, at);
    boolean outside = (original.station() - arm.last()) * arm.direction() > 0;
    if (outside) {
      if (original.strip().use() == Use.DRIVE) {
        mouth.exit(at);
      }
      return;
    }
    if (at.y() != center.y()) {
      throw fail(at, "The ring approach must be level.");
    }
    if (distance <= ring.laneRadius() * ring.laneRadius()) {
      return;
    }
    var section = section(arm.road(), original.station());
    long offset = original.offset();
    boolean envelope = offset >= section.first() && offset <= section.last();
    boolean band = distance <= ring.outerRadius() * ring.outerRadius();
    if (band && envelope) {
      boolean split = mouth.split(offset);
      if (openings.put(at, new Opening(arm.road(), original, split)) != null) {
        throw fail(at, "Two ring mouths share a column.");
      }
      if (split) {
        mouth.divider.add(at);
        mouth.offsets.add(offset);
        return;
      }
    }
    if (!band || envelope) {
      requireColumn(arm.road(), original);
    }
    if (original.strip().use() == Use.DRIVE) {
      mouth.required.add(at);
      mouth.drive(at, offset, section);
    }
  }

  private void requireColumn(RoadDeck road, RoadDeck.Column original) {
    var at = original.at();
    var surface = surfaces.get(at);
    if (surface == null) {
      throw fail(at, "The ring omits a road column at its mouth.");
    }
    if (surface.source.road() == road && surface.source.original().equals(Optional.of(original))) {
      originals.add(at);
    }
  }

  private Section section(RoadDeck road, int station) {
    return sections
        .computeIfAbsent(road, _ -> new HashMap<>())
        .computeIfAbsent(station, i -> Section.read(road, i, Use.DRIVE));
  }

  boolean splitter(Position at) {
    var opening = openings.get(at);
    return opening != null && opening.splitter();
  }

  boolean opening(Column column) {
    var at = column.at();
    var opening = openings.get(at);
    if (opening != null) {
      if (column.road() != opening.road()
          || !column.original().equals(Optional.of(opening.original()))
          || !roadColumn(column)) {
        throw fail(at, "The ring mouth omits or changes the original road strip.");
      }
      return true;
    }
    return column.original().isEmpty() && column.strip().use() == Use.DRIVE && roadColumn(column);
  }

  /// A rounded travel column can carry a facing strip without an original. Confirm the strip and
  /// its offset against the named road, independently of the strip's spelling.
  boolean roadColumn(Column column) {
    var road = column.road();
    int station = column.station();
    if (!sections.containsKey(road) || station < 0 || station >= road.stations().size()) {
      return false;
    }
    var strip = column.strip();
    if (column.offset() < strip.offset()
        || column.offset() >= strip.offset() + strip.width()
        || !section(road, station).strips().contains(strip)) {
      return false;
    }
    if (column.original().isEmpty()) {
      if (strip.use() == Use.DRIVE) {
        mouth(road, station).drive(column.at(), column.offset(), section(road, station));
      }
      return true;
    }
    var original = column.original().orElseThrow();
    return originals.contains(column.at())
        && original.station() == station
        && original.offset() == column.offset()
        && original.strip().equals(strip);
  }

  void connect(Set<Position> lanes) {
    for (var mouth : mouths.values()) {
      limit.poll();
      mouth.connect(lanes);
    }
  }

  private final class Mouth {
    private final Arm arm;
    private final boolean nearLeft;
    private final Set<Position> near = new LinkedHashSet<>();
    private final Set<Position> far = new LinkedHashSet<>();
    private final Set<Position> middle = new LinkedHashSet<>();
    private final Set<Position> required = new HashSet<>();
    private final Set<Position> exits = new HashSet<>();
    private final Set<Position> divider = new LinkedHashSet<>();
    private final Set<Long> offsets = new HashSet<>();

    Mouth(Arm arm) {
      this.arm = arm;
      nearLeft = (arm.direction() > 0) == (outline.style().driveOn() == 0);
    }

    /// Only a travel face on the unowned side of the cut can serve as an exit. Keep at most the
    /// immediate neighbors of the checked answer, even if the approach is very long.
    void exit(Position at) {
      var plan = new Position(at.x(), center.y(), at.z());
      if (surfaces.containsKey(plan)) {
        return;
      }
      for (var side : JunctionOutline.sides(plan)) {
        var surface = surfaces.get(side);
        if (surface != null
            && surface.source.road() == arm.road()
            && surface.source.strip().use() == Use.DRIVE) {
          exits.add(plan);
          return;
        }
      }
    }

    /// Count the extra column toward the arriving side, independently of the written direction.
    boolean split(long offset) {
      long towardArrival = nearLeft ? -offset : offset;
      long width = ring.splitter();
      return width > 0 && towardArrival <= width / 2 && towardArrival >= -(width - 1) / 2;
    }

    void drive(Position at, long offset, Section section) {
      var surface = surfaces.get(at);
      if (surface == null || surface.source.strip().use() != Use.DRIVE) {
        throw fail(at, "A curb blocks a drive opening at the ring.");
      }
      if (ring.splitter() > 0) {
        if (split(offset)) {
          middle.add(at);
        } else {
          (nearLeft == (offset < 0) ? near : far).add(at);
        }
        return;
      }
      long index = section.index(offset, nearLeft);
      if (index < (section.width() + 1) / 2) {
        near.add(at);
      }
      if (index >= section.width() / 2) {
        far.add(at);
      }
    }

    void connect(Set<Position> lanes) {
      if (offsets.size() != ring.splitter()) {
        throw fail(arm.outside(), "The ring splitter does not span its declared offsets.");
      }
      if (!divider.isEmpty()) {
        reach(divider, lanes, true);
      }
      attachMiddle();
      reach(near, lanes, false);
      reach(far, lanes, false);
    }

    /// Trace the former splitter offsets from each side. A shared strip beyond the divider cannot
    /// supply the only route for either side.
    private void attachMiddle() {
      if (middle.isEmpty()) {
        return;
      }
      var fromNear = adjoining(near);
      var fromFar = adjoining(far);
      for (var at : middle) {
        limit.poll();
        boolean left = fromNear.contains(at);
        boolean right = fromFar.contains(at);
        if (!left && !right) {
          throw disconnected(false);
        }
        if (left != right) {
          (left ? near : far).add(at);
        }
      }
    }

    /// Start at the faces of one side and cross only drive cells in the splitter's offset range.
    private Set<Position> adjoining(Set<Position> side) {
      var reached = new HashSet<Position>();
      var queue = new ArrayDeque<>(side);
      while (!queue.isEmpty()) {
        limit.poll();
        for (var next : JunctionOutline.sides(queue.removeFirst())) {
          if (middle.contains(next) && reached.add(next)) {
            queue.add(next);
          }
        }
      }
      return reached;
    }

    /// A divider must stay in one piece. A median can divide a travel side into several paths, each
    /// of which must reach the circulation and the road. A rounded extension can reach the same
    /// exit through the circulation alone.
    private void reach(Set<Position> cells, Set<Position> lanes, boolean split) {
      if (cells.isEmpty()) {
        throw fail(arm.outside(), "The ring mouth has no drive lane on one side.");
      }
      boolean joined = false;
      while (!cells.isEmpty()) {
        boolean through = component(cells, lanes, split);
        if (split && joined) {
          throw disconnected(split);
        }
        joined |= through;
      }
      if (!joined) {
        throw fail(arm.outside(), "The ring mouth has no original drive lane on one side.");
      }
    }

    /// Added travel can also bridge a sparse original band. An isolated addition needs its own face
    /// contact with the annulus, even though it need not have a second contact with the exit.
    private boolean component(Set<Position> cells, Set<Position> lanes, boolean split) {
      var queue = new ArrayDeque<Position>();
      queue.add(cells.iterator().next());
      boolean inner = false;
      boolean outer = false;
      boolean through = split;
      while (!queue.isEmpty()) {
        limit.poll();
        var at = queue.removeFirst();
        if (cells.remove(at)) {
          through |= required.contains(at);
          for (var side : JunctionOutline.sides(at)) {
            inner |= lanes.contains(side);
            outer |=
                split
                    ? ring.bandDistance(center, side) > ring.outerRadius() * ring.outerRadius()
                    : exits.contains(side);
            if (cells.contains(side)) {
              queue.add(side);
            }
          }
        }
      }
      if (!inner || through && !outer) {
        throw disconnected(split);
      }
      return through;
    }

    private RoadDeck.Refusal disconnected(boolean split) {
      return fail(
          arm.outside(),
          split
              ? "The ring splitter is disconnected or incomplete."
              : "The ring mouth lacks a face-connected drive path on one side.");
    }
  }

  private RoadDeck.Refusal fail(Position at, String reason) {
    return JunctionOutline.stop(outline.name(), at, reason);
  }
}
