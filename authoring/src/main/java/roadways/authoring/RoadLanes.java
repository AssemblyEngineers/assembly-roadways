package roadways.authoring;

import earthworks.authoring.Line;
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
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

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
    var strips = strips(type, width);
    var band = new LinkedHashMap<Position, Strip>();
    for (var cell : line(road, road.positions(new Name("line"))).cells(width)) {
      band.put(cell.at(), strips.floorEntry(cell.across()).getValue());
    }
    return band;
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
