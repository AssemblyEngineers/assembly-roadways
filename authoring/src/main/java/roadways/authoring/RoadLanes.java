package roadways.authoring;

import earthworks.authoring.Line;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.SteppedHeights;

/// The drive columns a road asks for and the tops that the finished blocks actually give them. Keys
/// are positions in plan, at y zero. A median separates two independent runs of lanes.
final class RoadLanes {
  private static final Name STRIPS = new Name("strips");
  private static final Name WIDTH = new Name("width");
  private static final Name PAINT = new Name("paint");
  private static final Name LINES = new Name("lines");
  private static final Name STEP = new Name("step");
  private static final Name UP = new Name("up");
  private static final Name RADIUS = new Name("radius");

  /// Strip data comes from the design. A drive group can contain adjacent strips of different
  /// paint.
  record Strip(int use, int group, long raise, String paint, String step, Set<String> markings) {
    boolean drive() {
      return use == 0;
    }

    boolean accepts(String tag) {
      return paint.equals(tag) || step.equals(tag) || markings.contains(tag);
    }
  }

  private final Map<Position, Strip> columns = new LinkedHashMap<>();
  private final Map<Position, Strip> footprint;
  private final Map<Position, Position> tops = new LinkedHashMap<>();
  private final Set<Position> losses = new HashSet<>();
  private final long firstHeight;

  /// Read the design directly. The solver's column list could omit the very gap we need to find.
  RoadLanes(Problem problem, Map<Position, LoweredCell> cells) {
    var road = problem.element();
    var remove = new Name("remove");
    if (road.has(remove) && road.choice(remove) == 1) {
      firstHeight = 0;
      footprint = Map.of();
      return;
    }

    var corners = road.positions(new Name("line"));
    firstHeight = corners.getFirst().y();
    var type = problem.named(road.element(new Name("type")));
    footprint = footprint(road, type);
    for (var entry : footprint.entrySet()) {
      if (entry.getValue().drive()) {
        columns.put(entry.getKey(), entry.getValue());
      }
    }
    cells.forEach(this::takeSurface);
  }

  /// Resolve every strip of a road, including its walk and edge columns, from its members.
  static Map<Position, Strip> footprint(Element road, Element type) {
    long width = road.integer(WIDTH);
    return footprint(type, width, line(road, road.positions(new Name("line"))).cells(width));
  }

  private static Map<Position, Strip> footprint(Element type, long width, List<BandCell> cells) {
    var strips = strips(type, width);
    var band = new LinkedHashMap<Position, Strip>();
    for (var cell : cells) {
      band.put(cell.at(), strips.floorEntry(cell.across()).getValue());
    }
    return band;
  }

  /// Check a peer's members independently of whether it supplied geometric evidence. A malformed
  /// strip layout or a path the Engine cannot walk belongs to the peer's own solve.
  static Map<Position, Strip> readableFootprint(Element road, Element type, Box bounds) {
    try {
      var corners = road.positions(new Name("line"));
      long width = road.integer(WIDTH);
      if (corners.size() < 2 || width < 1 || width % 2 == 0 || !fitsStrips(type, width)) {
        return Map.of();
      }
      if (width
          > Math.max(bounds.max().x() - bounds.min().x(), bounds.max().z() - bounds.min().z())
              + 1) {
        return Map.of();
      }
      var line = line(road, corners);
      var cells = line.cells(width);
      if (!withinLimits(road, type, corners, line, cells)) {
        return Map.of();
      }
      var band = footprint(type, width, cells);
      for (var column : band.keySet()) {
        if (column.x() < bounds.min().x()
            || column.x() > bounds.max().x()
            || column.z() < bounds.min().z()
            || column.z() > bounds.max().z()) {
          return Map.of();
        }
      }
      return band;
    } catch (IllegalArgumentException | IllegalStateException invalid) {
      return Map.of();
    }
  }

  /// Apply the published turn and grade limits to actual walked stations. A peer whose walk cannot
  /// be stepped belongs to its own solve, even if every individual leg would fit.
  private static boolean withinLimits(
      Element road, Element type, List<Position> corners, Line line, List<BandCell> cells) {
    long smallest = minimumRadius(road, type);
    var steepest = maximumGrade(road, type);
    if (smallest < 0 || steepest.numerator() < 0 || line.crossing().isPresent()) {
      return false;
    }
    var walk = line.stations().stream().map(cell -> cell.at()).toList();
    var radii = line.path().radii();
    var stations = new int[corners.size()];
    for (int i = 1; i < corners.size(); i++) {
      var before = corners.get(i - 1);
      var at = corners.get(i);
      if (i + 1 < corners.size()
          && radii.get(i) < smallest
          && turns(before, at, corners.get(i + 1))) {
        return false;
      }
      stations[i] =
          i + 1 == corners.size()
              ? walk.size() - 1
              : SteppedHeights.cornerStation(walk, corners, radii, i, stations[i - 1]);
      int run = stations[i] - stations[i - 1];
      if (run <= 0 || tooSteep(before.y(), at.y(), run, steepest)) {
        return false;
      }
    }
    // A level road already satisfies every height constraint. Avoid building the nearest-station
    // search and step graph for the common case of many level streets.
    if (corners.stream().allMatch(at -> at.y() == corners.getFirst().y())) {
      return true;
    }
    var deck = SteppedHeights.Deck.nearest(walk, cells);
    return SteppedHeights.place(walk, corners, stations, List.of(deck), 1) != null;
  }

  private static long minimumRadius(Element road, Element type) {
    var member = new Name("min_radius");
    if (road.has(member)) {
      return road.integer(member);
    }
    return type.has(member) ? type.integer(member) : 0;
  }

  private static Rational maximumGrade(Element road, Element type) {
    var member = new Name("max_grade");
    if (road.has(member)) {
      return road.number(member);
    }
    return type.has(member) ? type.number(member) : new Rational(1, 6);
  }

  private static boolean turns(Position before, Position at, Position after) {
    long dx = at.x() - before.x();
    long dz = at.z() - before.z();
    long nextX = after.x() - at.x();
    long nextZ = after.z() - at.z();
    return dx * nextZ != dz * nextX || dx * nextX + dz * nextZ <= 0;
  }

  private static boolean tooSteep(long from, long to, int run, Rational grade) {
    var rise = BigInteger.valueOf(to).subtract(BigInteger.valueOf(from)).abs();
    var measured = rise.multiply(BigInteger.valueOf(grade.denominator()));
    var allowed = BigInteger.valueOf(grade.numerator()).multiply(BigInteger.valueOf(run));
    return measured.compareTo(allowed) > 0;
  }

  private static boolean fitsStrips(Element type, long width) {
    var names = new HashSet<Name>();
    long remaining = width;
    boolean remainder = false;
    for (int i = 0; i < type.count(STRIPS); i++) {
      var strip = type.record(STRIPS, i);
      if (!names.add(strip.name(new Name("name"))) || strip.has(UP) && strip.integer(UP) < 0) {
        return false;
      }
      if (!strip.has(WIDTH)) {
        if (remainder) {
          return false;
        }
        remainder = true;
        continue;
      }
      long fixed = strip.integer(WIDTH);
      if (fixed < 1 || fixed > remaining) {
        return false;
      }
      remaining -= fixed;
    }
    return remainder ? remaining > 0 : remaining == 0;
  }

  Map<Position, Strip> footprint() {
    return footprint;
  }

  /// A peer's projected surface connects the target's approaches. Its blocks are checked by that
  /// peer, so this road only tests its own lowered cells for clearance.
  void join(Position column, Position peerTop) {
    if (columns.containsKey(column)) {
      tops.put(column, peerTop);
      losses.add(column);
    }
  }

  boolean lost(Position column) {
    return losses.contains(column);
  }

  /// Index strip starts by offset. Adjacent drive strips share a group, even with different paint.
  private static TreeMap<Long, Strip> strips(Element type, long width) {
    int count = type.count(STRIPS);
    long remainder = width;
    for (int i = 0; i < count; i++) {
      var strip = type.record(STRIPS, i);
      if (strip.has(WIDTH)) {
        remainder -= strip.integer(WIDTH);
      }
    }

    var starts = new TreeMap<Long, Strip>();
    long offset = -(width / 2);
    int group = 0;
    for (int i = 0; i < count; i++) {
      var strip = type.record(STRIPS, i);
      var use = strip.choice(new Name("use"));
      starts.put(offset, strip(type, strip, group, use));
      if (use != 0) {
        group++;
      }
      offset += strip.has(WIDTH) ? strip.integer(WIDTH) : remainder;
    }
    return starts;
  }

  /// A marking can replace the top paint, as can a step on the low side of a rise.
  private static Strip strip(Element type, RecordValue strip, int group, int use) {
    var markings = new HashSet<String>();
    var step = type.has(STEP) ? type.name(STEP).text() : STEP.text();

    if (type.has(LINES)) {
      var name = strip.name(new Name("name"));
      for (int i = 0; i < type.count(LINES); i++) {
        var marking = type.record(LINES, i);
        if (marking.name(new Name("on_strip")).equals(name)) {
          markings.add(marking.name(PAINT).text());
        }
      }
    }
    return new Strip(
        use,
        group,
        strip.has(UP) ? strip.integer(UP) : 0,
        strip.name(PAINT).text(),
        step,
        markings);
  }

  /// The design lists only inner radii. Earthworks includes a zero at each end.
  private static Line line(Element road, List<Position> corners) {
    if (!road.has(RADIUS)) {
      return Line.sharp(corners);
    }

    var radii = new ArrayList<Long>();
    radii.add(0L);
    radii.addAll(road.integers(RADIUS));
    radii.add(0L);
    return new Line(corners, radii);
  }

  /// A curb, a clear or a restoration cannot fill a gap in the road's own surface.
  private void takeSurface(Position at, LoweredCell cell) {
    var column = new Position(at.x(), 0, at.z());
    var lane = columns.get(column);
    if (lane == null || cell.part().isEmpty() || !bearing(cell.state())) {
      return;
    }

    var part = cell.part().orElseThrow();
    if (part.role().spatialClass() == SpatialClass.SURFACE && lane.accepts(part.tag())) {
      var top = tops.get(column);
      if (top == null || at.y() > top.y()) {
        tops.put(column, at);
      }
    }
  }

  /// A paint tag cannot make a torch or a plant into a surface. The authoring API has no general
  /// collision query. Reject known non-bearing materials and allow unfamiliar blocks and steps.
  static boolean bearing(BlockState state) {
    return RoadMaterials.bearsLane(state);
  }

  Map<Position, Position> tops() {
    return tops;
  }

  /// Every expected column must be present. Walk the four sides of each surface, ignoring height
  /// here so a steep step is reported by its own row.
  Position gap() {
    var visited = new HashSet<Position>();
    var groups = new HashSet<Integer>();
    for (var entry : columns.entrySet()) {
      var column = entry.getKey();
      var lane = entry.getValue();
      if (!tops.containsKey(column)) {
        return missingAt(column, lane);
      }
      if (groups.add(lane.group())) {
        visit(column, visited);
      }
      if (!visited.contains(column)) {
        return tops.get(column);
      }
    }
    return null;
  }

  private void visit(Position start, Set<Position> visited) {
    var queue = new ArrayDeque<Position>();
    queue.add(start);
    visited.add(start);
    while (!queue.isEmpty()) {
      for (var next : neighbors(queue.remove())) {
        if (tops.containsKey(next) && visited.add(next)) {
          queue.add(next);
        }
      }
    }
  }

  /// Locate a missing column at a neighboring surface's height, or at the first corner's height
  /// when the entire lane is missing.
  private Position missingAt(Position column, Strip lane) {
    long height = firstHeight + lane.raise();
    for (var next : neighbors(column)) {
      if (tops.containsKey(next)) {
        height = tops.get(next).y();
        break;
      }
    }
    return new Position(column.x(), height, column.z());
  }

  static List<Position> neighbors(Position at) {
    return List.of(
        new Position(at.x() - 1, 0, at.z()),
        new Position(at.x() + 1, 0, at.z()),
        new Position(at.x(), 0, at.z() - 1),
        new Position(at.x(), 0, at.z() + 1));
  }
}
