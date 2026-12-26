package roadways.authoring;

import earthworks.authoring.Line;
import earthworks.authoring.VanillaTraits;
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

  private record Lane(int group, long raise, Set<String> paints) {}

  private final Map<Position, Lane> columns = new LinkedHashMap<>();
  private final Map<Position, Position> tops = new LinkedHashMap<>();
  private final long firstHeight;

  /// Read the design directly. The solver's column list could omit the very gap we need to find.
  RoadLanes(Problem problem, Map<Position, LoweredCell> cells) {
    var road = problem.element();
    var remove = new Name("remove");
    if (road.has(remove) && road.choice(remove) == 1) {
      firstHeight = 0;
      return;
    }

    var corners = road.positions(new Name("line"));
    firstHeight = corners.getFirst().y();
    var type = problem.named(road.element(new Name("type")));
    long width = road.integer(WIDTH);
    var strips = strips(type, width);
    if (strips.values().stream().allMatch(lane -> lane == null)) {
      return;
    }

    for (var cell : line(road, corners).cells(width)) {
      var lane = strips.floorEntry(cell.across()).getValue();
      if (lane != null) {
        columns.put(cell.at(), lane);
      }
    }
    cells.forEach(this::takeSurface);
  }

  /// Index strip starts by offset. Adjacent drive strips share a group, even with different paint.
  private static TreeMap<Long, Lane> strips(Element type, long width) {
    int count = type.count(STRIPS);
    long remainder = width;
    for (int i = 0; i < count; i++) {
      var strip = type.record(STRIPS, i);
      if (strip.has(WIDTH)) {
        remainder -= strip.integer(WIDTH);
      }
    }

    var starts = new TreeMap<Long, Lane>();
    long offset = -(width / 2);
    int group = 0;
    for (int i = 0; i < count; i++) {
      var strip = type.record(STRIPS, i);
      if (strip.choice(new Name("use")) == 0) {
        starts.put(offset, lane(type, strip, group));
      } else {
        starts.put(offset, null);
        group++;
      }
      offset += strip.has(WIDTH) ? strip.integer(WIDTH) : remainder;
    }
    return starts;
  }

  /// A marking can replace the top paint, as can a step on the low side of a rise.
  private static Lane lane(Element type, RecordValue strip, int group) {
    var paints = new HashSet<String>();
    paints.add(strip.name(PAINT).text());
    paints.add(type.has(STEP) ? type.name(STEP).text() : STEP.text());

    if (type.has(LINES)) {
      var name = strip.name(new Name("name"));
      for (int i = 0; i < type.count(LINES); i++) {
        var marking = type.record(LINES, i);
        if (marking.name(new Name("on_strip")).equals(name)) {
          paints.add(marking.name(PAINT).text());
        }
      }
    }
    return new Lane(group, strip.has(UP) ? strip.integer(UP) : 0, paints);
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
    if (part.role().spatialClass() == SpatialClass.SURFACE && lane.paints().contains(part.tag())) {
      var top = tops.get(column);
      if (top == null || at.y() > top.y()) {
        tops.put(column, at);
      }
    }
  }

  /// A paint tag cannot make a torch or a plant into a surface. The authoring API has no general
  /// collision query. Reject known non-bearing materials and allow unfamiliar blocks and steps.
  static boolean bearing(BlockState state) {
    if (RoadCheck.air(state) || RoadCheck.openWater(state)) {
      return false;
    }
    var id = state.block();
    if (!id.startsWith("minecraft:")) {
      return true;
    }
    return !VanillaTraits.foliage().contains(id)
        && !id.endsWith("_torch")
        && !id.endsWith("_rail")
        && !id.endsWith("_button")
        && !id.endsWith("_pressure_plate")
        && switch (id) {
          case "minecraft:lava",
              "minecraft:torch",
              "minecraft:rail",
              "minecraft:vine",
              "minecraft:fire",
              "minecraft:soul_fire",
              "minecraft:light",
              "minecraft:structure_void",
              "minecraft:powder_snow",
              "minecraft:cobweb",
              "minecraft:redstone_wire",
              "minecraft:tripwire",
              "minecraft:lever" ->
              false;
          default -> true;
        };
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
  private Position missingAt(Position column, Lane lane) {
    long height = firstHeight + lane.raise();
    for (var next : neighbors(column)) {
      if (tops.containsKey(next)) {
        height = tops.get(next).y();
        break;
      }
    }
    return new Position(column.x(), height, column.z());
  }

  private static List<Position> neighbors(Position at) {
    return List.of(
        new Position(at.x() - 1, 0, at.z()),
        new Position(at.x() + 1, 0, at.z()),
        new Position(at.x(), 0, at.z() - 1),
        new Position(at.x(), 0, at.z() + 1));
  }
}
