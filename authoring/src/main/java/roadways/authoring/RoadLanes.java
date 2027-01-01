package roadways.authoring;

import earthworks.authoring.Line;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path.BandCell;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.SteppedHeights;

/// The drive columns a road asks for and the finished tops to check for clearance. With no drive
/// strip, the walk strips supply those tops. Keys are positions in plan, at y zero.
final class RoadLanes {
  private static final Name RADIUS = new Name("radius");

  /// Strip data comes from the design. A drive group can contain adjacent strips of different
  /// paint.
  record Strip(
      int use,
      int group,
      Rational height,
      String paint,
      String step,
      @Nullable String marking,
      boolean opensWalk,
      boolean adjustable,
      String name,
      boolean fixtureRow) {
    Strip(int use, int group, long raise, String paint, String step, @Nullable String marking) {
      this(use, group, new Rational(raise, 1), paint, step, marking, true, false, paint, false);
    }

    long raise() {
      return height.ceil();
    }

    int priority() {
      return use == 1 && !opensWalk ? 3 : use;
    }

    boolean drive() {
      return use == 0;
    }

    boolean walk() {
      return use == 2;
    }

    boolean accepts(String tag) {
      return paint.equals(tag) || step.equals(tag) || tag.equals(marking);
    }

    Strip marked(String mark) {
      return new Strip(
          use, group, height, paint, step, mark, opensWalk, adjustable, name, fixtureRow);
    }
  }

  private final Map<Position, Strip> columns = new LinkedHashMap<>();
  private final List<Element> peers;
  private final Map<Name, RoadBand> bands;
  private final Map<Position, Strip> footprint;
  private final Map<Position, Position> tops = new LinkedHashMap<>();
  private final Set<Position> losses = new HashSet<>();
  private final long firstHeight;
  private final List<Position> corners;
  private final Element road;

  /// Read the design directly. The solver's column list could omit the very gap we need to find.
  RoadLanes(
      Problem problem,
      Map<Position, LoweredCell> cells,
      boolean junction,
      RoadPeers.Neighborhood neighbors) {
    this.peers = neighbors.roads();
    road = problem.element();
    corners =
        junction || road.has(new Name("remove")) && road.choice(new Name("remove")) == 1
            ? List.of()
            : road.positions(new Name("line"));
    bands = RoadBand.read(problem, junction, neighbors.inputs());
    var band = bands.get(road.name());
    if (band == null || band.invalid() != null) {
      firstHeight = 0;
      footprint = Map.of();
      return;
    }

    firstHeight = road.positions(new Name("line")).getFirst().y();
    footprint = band.footprint();
    for (var entry : footprint.entrySet()) {
      if (entry.getValue().drive()) {
        columns.put(entry.getKey(), entry.getValue());
      }
    }
    cells.forEach(this::takeSurface);
  }

  List<Element> peers() {
    return peers;
  }

  @Nullable RoadBand band(Name name) {
    return bands.get(name);
  }

  /// Only a checked band supplies an elected deck.
  RoadBand requiredBand(Name name) {
    return Objects.requireNonNull(band(name));
  }

  /// Check a peer's members independently of whether it supplied geometric evidence. A malformed
  /// strip layout or a path the Engine cannot walk belongs to the peer's own solve.
  static @Nullable Map<Position, Long> checkedBases(
      Element road,
      Element type,
      Box bounds,
      Line line,
      List<BandCell> cells,
      Map<Position, Strip> band) {
    for (var column : band.keySet()) {
      if (column.x() < bounds.min().x()
          || column.x() > bounds.max().x()
          || column.z() < bounds.min().z()
          || column.z() > bounds.max().z()) {
        return null;
      }
    }
    return withinLimits(road, type, road.positions(new Name("line")), line, cells, band, bounds);
  }

  /// Apply the published turn and grade limits to actual walked stations. A peer whose walk cannot
  /// be stepped belongs to its own solve, even if every individual leg would fit.
  private static @Nullable Map<Position, Long> withinLimits(
      Element road,
      Element type,
      List<Position> corners,
      Line line,
      List<BandCell> cells,
      Map<Position, Strip> band,
      Box bounds) {
    if (!validLimits(type) || !validLimits(road)) {
      return null;
    }
    long smallest = minimumRadius(road, type);
    var steepest = maximumGrade(road, type);
    var walk = line.stations().stream().map(cell -> cell.at()).toList();
    var radii = line.path().radii();
    var stations = new int[corners.size()];
    var bends = new ArrayList<Integer>();
    for (int i = 1; i < corners.size(); i++) {
      var before = corners.get(i - 1);
      var at = corners.get(i);
      if (i + 1 < corners.size() && turns(before, at, corners.get(i + 1))) {
        if (radii.get(i) < smallest) {
          return null;
        }
        bends.add(i);
      }
      stations[i] =
          i + 1 == corners.size()
              ? walk.size() - 1
              : SteppedHeights.cornerStation(walk, corners, radii, i, stations[i - 1]);
      int run = stations[i] - stations[i - 1];
      if (run <= 0 || tooSteep(before.y(), at.y(), run, steepest)) {
        return null;
      }
    }
    // A level road already satisfies every height constraint. Avoid building the nearest-station
    // search and step graph for the common case of many level streets.
    long level = corners.getFirst().y();
    if (corners.stream().allMatch(at -> at.y() == level)) {
      return fittingBases(band, bounds, new long[] {level}, null);
    }
    var deck = SteppedHeights.Deck.nearest(walk, cells);
    var heights = SteppedHeights.place(walk, corners, stations, List.of(deck), 1);
    if (heights == null || !consistentReturns(walk, heights)) {
      return null;
    }
    long width = road.integer(new Name("width"));
    if (!CheckedReturns.agree(line.path(), width, bends, walk, stations, heights)) {
      return null;
    }
    var nearest = SteppedHeights.stationsOf(walk, new ArrayList<>(band.keySet()));
    return fittingBases(band, bounds, heights, nearest);
  }

  /// A road may cross itself in plan, including a return to the first cell. Repeated stations must
  /// agree in elevation because the footprint carries only one deck in that column.
  private static boolean consistentReturns(List<Position> walk, long[] heights) {
    var seen = new LinkedHashMap<Position, Long>();
    for (int i = 0; i < walk.size(); i++) {
      var earlier = seen.putIfAbsent(walk.get(i), heights[i]);
      if (earlier != null && earlier != heights[i]) {
        return false;
      }
    }
    return true;
  }

  /// Count the walk and all raised layers before checking the one extra step a low column needs.
  static boolean raisedLanesFit(
      Map<Position, Strip> band, Box bounds, long[] heights, int @Nullable [] nearest) {
    return fittingBases(band, bounds, heights, nearest) != null;
  }

  static @Nullable Map<Position, Long> fittingBases(
      Map<Position, Strip> band, Box bounds, long[] heights, int @Nullable [] nearest) {
    var bases = new LinkedHashMap<Position, Long>();
    long remaining = RoadBand.MAX_HOST_LAYERS;
    int index = 0;
    for (var entry : band.entrySet()) {
      long base = heights[nearest == null ? 0 : nearest[index]];
      index++;
      var strip = entry.getValue();
      if (strip.raise() >= remaining
          || base <= bounds.min().y()
          || base > bounds.max().y()
          || strip.raise() > bounds.max().y() - base) {
        return null;
      }
      remaining -= strip.raise() + 1;
      bases.put(entry.getKey(), base);
    }

    for (var entry : bases.entrySet()) {
      var column = entry.getKey();
      int step = stepLayers(column, band, bases);
      if (step < 0
          || step > remaining
          || entry.getValue() + Objects.requireNonNull(band.get(column)).raise() + step
              > bounds.max().y()) {
        return null;
      }
      remaining -= step;
    }
    return bases;
  }

  /// A rise on any face takes one extra layer on the low side. Only a pair of drives compares
  /// raised surfaces. An unwalkable drive pair invalidates the deck.
  static int stepLayers(Position column, Map<Position, Strip> band, Map<Position, Long> bases) {
    var strip = Objects.requireNonNull(band.get(column));
    if (strip.fixtureRow()) {
      return 0;
    }
    long base = Objects.requireNonNull(bases.get(column));
    int step = 0;
    for (var side : neighbors(column)) {
      var other = band.get(side);
      if (other == null) {
        continue;
      }
      long rise = Objects.requireNonNull(bases.get(side)) - base;
      if (strip.drive() && other.drive()) {
        int needed = SurfaceHeight.steps(strip.height(), other.height(), rise);
        if (needed > 1 || SurfaceHeight.steps(other.height(), strip.height(), -rise) > 1) {
          return -1;
        }
        rise = needed;
      }
      if (rise > 0
          && (strip.height().denominator() == 1
              || SurfaceHeight.needsStep(
                  new Rational(strip.height().floor(), 1), strip.height()))) {
        step = 1;
      }
    }
    return step;
  }

  /// A road override cannot make an invalid type readable.
  private static boolean validLimits(Element element) {
    var radius = new Name("min_radius");
    var grade = new Name("max_grade");
    if (element.has(radius)) {
      long minimum = element.integer(radius);
      if (minimum < 0 || minimum > 33_554_432) {
        return false;
      }
    }
    return !element.has(grade) || element.number(grade).numerator() >= 0;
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

  Map<Position, Strip> footprint() {
    return footprint;
  }

  boolean hasDrive() {
    return !columns.isEmpty();
  }

  /// A peer's projected surface connects the target's approaches. Its blocks are checked by that
  /// peer, so this road only tests its own lowered cells for clearance.
  void join(Position column, Position peerTop) {
    if (columns.containsKey(column)) {
      tops.put(column, peerTop);
    }
    losses.add(column);
  }

  boolean lost(Position column) {
    return losses.contains(column);
  }

  /// The design lists only inner radii. Earthworks includes a zero at each end.
  static Line line(Element road, List<Position> corners) {
    if (!road.has(RADIUS)) {
      return Line.sharp(corners);
    }

    var radii = new ArrayList<Long>();
    radii.add(0L);
    radii.addAll(road.integers(RADIUS));
    radii.add(0L);
    return new Line(corners, radii);
  }

  /// Walks use the edge role, so the strip at this offset distinguishes a path from a border. A
  /// clear, a restoration or a block of unrelated paint cannot supply the surface.
  private void takeSurface(Position at, LoweredCell cell) {
    var column = new Position(at.x(), 0, at.z());
    var strip = footprint.get(column);
    if (strip == null || !(hasDrive() ? strip.drive() : strip.walk())) {
      return;
    }

    var part = cell.part().orElse(null);
    var expected = strip.drive() ? SpatialClass.SURFACE : SpatialClass.EDGE;
    if (part != null
        && part.role().spatialClass() == expected
        && strip.accepts(part.tag())
        && bearing(cell.state())) {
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

  /// Every expected column must be present. Walk the four sides of each drive surface, ignoring
  /// height here so a steep step is reported by its own row.
  @Nullable Position gap() {
    if (!hasDrive()) {
      return missingWalk();
    }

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

  /// A winning walk needs a bearing top to measure clearance from. Separate walks need not connect.
  private @Nullable Position missingWalk() {
    for (var entry : footprint.entrySet()) {
      var column = entry.getKey();
      var strip = entry.getValue();
      if (strip.walk() && !lost(column) && !tops.containsKey(column)) {
        return missingAt(column, strip);
      }
    }
    return null;
  }

  /// Walk only through usable cells, by shared faces. The finished top can include a slab step.
  @Nullable Position walkGap(
      Map<Position, RoadCheck.WalkingSurface> open, BooleanSupplier cancelled) {
    return walkGap(requiredBand(road.name()), footprint, open, this::lost, cancelled);
  }

  /// The same connectivity rules apply when the winning road changes an accepted peer's route.
  static @Nullable Position walkGap(
      RoadBand band,
      Map<Position, Strip> footprint,
      Map<Position, RoadCheck.WalkingSurface> open,
      Predicate<Position> lost,
      BooleanSupplier cancelled) {
    var terminals = band.terminals();
    var groups = new LinkedHashMap<Integer, Map<Position, RoadCheck.WalkingSurface>>();
    for (var strip : footprint.values()) {
      if (strip.walk()) {
        groups.computeIfAbsent(strip.group(), _ -> new LinkedHashMap<>());
      }
    }
    var starts = new HashSet<Integer>();
    var ends = new HashSet<Integer>();
    for (var entry : open.entrySet()) {
      int group = Objects.requireNonNull(footprint.get(entry.getKey())).group();
      Objects.requireNonNull(groups.get(group)).put(entry.getKey(), entry.getValue());
      if (terminals.start().contains(entry.getKey())) {
        starts.add(group);
      }
      if (terminals.finish().contains(entry.getKey())) {
        ends.add(group);
      }
    }
    for (var entry : groups.entrySet()) {
      if (!starts.contains(entry.getKey()) || !ends.contains(entry.getKey())) {
        return band.end(starts.contains(entry.getKey()));
      }
      var gap = disconnectedWalk(entry.getValue(), lost, cancelled);
      if (gap != null) {
        return gap;
      }
    }
    return null;
  }

  /// Each group needs one connected component, including all of its usable pockets.
  static @Nullable Position disconnectedWalk(
      Map<Position, RoadCheck.WalkingSurface> open,
      Predicate<Position> lost,
      BooleanSupplier cancelled) {
    var queue = new ArrayDeque<Position>();
    var visited = new HashSet<Position>();
    var first = open.keySet().iterator().next();
    queue.add(first);
    visited.add(first);
    while (!queue.isEmpty()) {
      var at = queue.remove();
      if (cancelled.getAsBoolean()) {
        return Objects.requireNonNull(open.get(at)).at();
      }
      for (var next : neighbors(at)) {
        var other = open.get(next);
        if (other == null) {
          continue;
        }
        if (!Objects.requireNonNull(open.get(at)).meets(other)) {
          // A detour cannot make a steep shared crossing face safe.
          if (lost.test(at) || lost.test(next)) {
            return other.at();
          }
          continue;
        }
        if (visited.add(next)) {
          queue.add(next);
        }
      }
    }
    for (var entry : open.entrySet()) {
      if (!visited.contains(entry.getKey())) {
        return entry.getValue().at();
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
  /// when the entire surface is missing.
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
