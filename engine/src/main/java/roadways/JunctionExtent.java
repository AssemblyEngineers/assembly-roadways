package roadways;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.ReferencePlace.Bound;
import org.assemblyengine.extension.api.ReferencePlace.Projection;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.Solved;

/// A centered meeting of flat, axial lines. Each station has an exact integer cross section. The
/// full bands include all shared contacts, even when coincident roads share an entire run.
final class JunctionExtent {
  private static final long CLEARANCE = 64;
  private static final long MARGIN = 2;
  private static final long HIGH = StrictMath.addExact(Solved.MAX_HEIGHT, CLEARANCE);
  private final Position at;
  private final List<Box> boxes = new ArrayList<>();
  private long reach;
  private long core = Solved.MAX_COORDINATE;

  private JunctionExtent(Position at) {
    this.at = at;
  }

  /// The written point must be a full-width station on every line, even after any possible end
  /// taper. It is then itself a contact and wins the nearest-center test at distance zero.
  static Optional<Bound> bound(Projection design) {
    var coordinates = design.integers("at");
    var roads = design.elements("roads");
    if (coordinates.size() != 3 || roads.size() == 0 || roads.size() > 2 || removed(design)) {
      return Optional.empty();
    }
    var at = new Position(coordinates.get(0), coordinates.get(1), coordinates.get(2));
    if (!valid(at) || roads.size() == 2 && roads.get(0).name().equals(roads.get(1).name())) {
      return Optional.empty();
    }

    var extent = new JunctionExtent(at);
    for (var road : roads) {
      if (!extent.approach(road)) {
        return Optional.empty();
      }
    }
    var style = design.element("type");
    if (!extent.style(style, roads.size())) {
      return Optional.empty();
    }

    // A raw question can consist of at alone. The automatic question uses the actual boxes.
    long height = StrictMath.subtractExact(Solved.MAX_HEIGHT, Solved.MIN_HEIGHT);
    return Optional.of(
        new Bound(extent.boxes, extent.reach, StrictMath.addExact(height, CLEARANCE), height));
  }

  private static boolean removed(Projection element) {
    return element.has("remove") && element.choice("remove") != 0;
  }

  private static boolean valid(Position point) {
    return coordinate(point.x())
        && coordinate(point.z())
        && point.y() > Solved.MIN_HEIGHT
        && point.y() <= Solved.MAX_HEIGHT;
  }

  private static boolean coordinate(long value) {
    return value >= -Solved.MAX_COORDINATE && value <= Solved.MAX_COORDINATE;
  }

  /// A two-point axial walk advances one station per block. Include both terminal bands and all
  /// offsets from -width/2 through width/2. A taper can only discard these columns.
  private boolean approach(Projection road) {
    var line = road.positions("line");
    long width = road.integer("width");
    if (!straight(road, line, width)) {
      return false;
    }
    var start = line.get(0);
    var end = line.get(1);
    boolean alongX = start.z() == end.z() && start.z() == at.z();
    boolean alongZ = start.x() == end.x() && start.x() == at.x();
    if (alongX == alongZ) {
      return false;
    }

    long first = alongX ? start.x() : start.z();
    long last = alongX ? end.x() : end.z();
    long center = alongX ? at.x() : at.z();
    long low = StrictMath.min(first, last);
    long high = StrictMath.max(first, last);
    long steps = StrictMath.subtractExact(high, low);
    if (steps >= Solved.MAX_STATIONS
        || width > Solved.MAX_BYTES / 20 / StrictMath.addExact(steps, 1)) {
      return false;
    }
    long before = StrictMath.subtractExact(center, low);
    long after = StrictMath.subtractExact(high, center);
    var type = road.element("type");
    if (!fullStation(type, StrictMath.min(before, after)) || !strips(type, width)) {
      return false;
    }

    // A successful core must leave at least one end outside on each road. Its radius
    // therefore cannot reach the more distant endpoint, even for a square ring.
    core = StrictMath.min(core, StrictMath.subtractExact(StrictMath.max(before, after), 1));
    long half = width / 2;
    long across = alongX ? at.z() : at.x();
    long left = StrictMath.subtractExact(across, half);
    long right = StrictMath.addExact(across, half);
    return alongX ? cover(low, left, high, right) : cover(left, low, right, high);
  }

  private boolean straight(Projection road, List<Position> line, long width) {
    if (removed(road)
        || road.has("move")
        || road.has("widen")
        || road.written("widen_by")
        || line.size() != 2
        || width <= 0
        || width % 2 == 0
        || road.has("radius") && road.integers("radius").size() != 0) {
      return false;
    }
    var start = line.get(0);
    var end = line.get(1);
    return valid(start) && valid(end) && start.y() == at.y() && end.y() == at.y();
  }

  /// The end taper cannot consume the full-width station at its own length.
  private static boolean fullStation(Projection type, long fromEnd) {
    long taper = type.has("taper") ? type.integer("taper") : 8;
    return taper >= 1 && fromEnd >= taper;
  }

  /// Resolve the single optional remainder and check heights before adding any strip widths.
  private boolean strips(Projection type, long width) {
    long remaining = width;
    int flexible = 0;
    boolean travel = false;
    for (var strip : type.records("strips")) {
      if (!validRaise(strip, 0)) {
        return false;
      }
      boolean fixtures = strip.has("fixtures") && strip.choice("fixtures") == 1;
      if (fixtures && !fixtureRow(strip)) {
        return false;
      }
      travel |= strip.choice("use") != 1;
      if (strip.has("auxiliary") && strip.choice("auxiliary") == 1) {
        return false;
      }
      if (!strip.has("width")) {
        flexible = StrictMath.addExact(flexible, 1);
        continue;
      }
      long fixed = strip.integer("width");
      if (fixed < 0 || fixed == 0 && !fixtures || fixed > remaining) {
        return false;
      }
      remaining = StrictMath.subtractExact(remaining, fixed);
    }
    return travel && flexible == (remaining == 0 ? 0 : 1);
  }

  private static boolean fixtureRow(Projection strip) {
    return strip.choice("use") == 1
        && strip.has("width")
        && (!strip.has("up") || strip.number("up").numerator() == 0);
  }

  /// An accepted ring lies inside the fitted core. Every changed corner passes the same radius
  /// check, including its exterior strips. Marks, raised steps and arm fittings occupy complete
  /// station bands, already covered out to the ends.
  private boolean style(Projection type, int roads) {
    long corner = type.has("corner") ? type.integer("corner") : 0;
    if (corner < 0 || corner > core || !extensions(type)) {
      return false;
    }
    var rings = records(type, "ring");
    var islands = records(type, "island");
    if (rings.size() == 0 && islands.size() == 0 && corner == 0) {
      return true;
    }
    if ((rings.size() != 0 || islands.size() != 0)
        && (roads != 2 || rings.size() != 1 || !ring(rings.get(0), islands))) {
      return false;
    }

    return cover(
        StrictMath.subtractExact(at.x(), core),
        StrictMath.subtractExact(at.z(), core),
        StrictMath.addExact(at.x(), core),
        StrictMath.addExact(at.z(), core));
  }

  /// A raised mark reserves one extra station for its low step. Fitting origins are measured from
  /// the core edge. Reject distances that cannot fit a walked road.
  private boolean extensions(Projection type) {
    for (var mark : records(type, "marks")) {
      if (!markFits(mark)) {
        return false;
      }
      long on = mark.has("on") ? mark.integer("on") : 1;
      long off = mark.has("off") ? mark.integer("off") : 0;
      if (on < 1 || off < 0 || off > StrictMath.subtractExact(Long.MAX_VALUE, on)) {
        return false;
      }
    }
    for (var part : records(type, "parts")) {
      if (!distance(part.integer("back")) || part.integer("back") > core) {
        return false;
      }
    }
    return true;
  }

  private boolean markFits(Projection mark) {
    long back = mark.integer("back");
    long deep = mark.integer("deep");
    var raise = mark.has("up") ? mark.number("up") : new Rational(0, 1);
    long up = raise.ceil();
    if (!distance(back)
        || !distance(deep)
        || raise.numerator() < 0
        || up > 1
        || up == 1 && mark.has("lanes") && mark.choice("lanes") != 0) {
      return false;
    }
    long last = StrictMath.subtractExact(StrictMath.addExact(back, deep), 1);
    long extent = StrictMath.addExact(last, up);
    return extent <= core && up <= StrictMath.subtractExact(Solved.MAX_HEIGHT, at.y());
  }

  private static boolean distance(long value) {
    return value > 0 && value < Solved.MAX_STATIONS;
  }

  private static List<Projection> records(Projection type, String name) {
    return type.has(name) ? type.records(name) : List.of();
  }

  /// Count both curbs and the walk beyond the lane band. Reject oversized operands before
  /// multiplication. A center part must fit on the final island strip.
  private boolean ring(Projection ring, List<Projection> islands) {
    long radius = ring.integer("radius");
    long lanes = ring.has("lanes") ? ring.integer("lanes") : 1;
    long width = ring.integer("width");
    long walk = ring.has("walk") ? ring.integer("walk") : 0;
    long splitter = ring.has("splitter") ? ring.integer("splitter") : 0;
    if (!validRaise(ring, 1) || islands.size() == 0 || ring.has("sidewalk") != (walk > 0)) {
      return false;
    }
    if (radius < 1
        || radius > core
        || lanes < 1
        || width < 1
        || lanes > core / width
        || !withinCore(walk)
        || !withinCore(splitter)) {
      return false;
    }
    long laneBand = StrictMath.multiplyExact(lanes, width);
    long outside = StrictMath.addExact(radius, laneBand);
    long outerRadius = StrictMath.addExact(StrictMath.addExact(outside, walk), 2);
    return outerRadius <= core && island(islands, radius);
  }

  private boolean validRaise(Projection row, long fallback) {
    var raise = row.has("up") ? row.number("up") : new Rational(fallback, 1);
    return raise.numerator() >= 0
        && raise.ceil() <= StrictMath.subtractExact(Solved.MAX_HEIGHT, at.y());
  }

  private boolean withinCore(long length) {
    return length >= 0 && length <= core;
  }

  private boolean island(List<Projection> islands, long remaining) {
    for (int i = 0; i < islands.size(); i++) {
      var strip = islands.get(i);
      boolean last = i == StrictMath.subtractExact(islands.size(), 1);
      if (!validRaise(strip, 0) || last == strip.has("width") || !last && strip.has("part")) {
        return false;
      }
      if (!last) {
        long width = strip.integer("width");
        if (width < 1 || width > remaining) {
          return false;
        }
        remaining = StrictMath.subtractExact(remaining, width);
      }
    }
    return true;
  }

  /// Two cells cover closed-square boundaries and adjacent face checks. The host height includes
  /// ground, raised layers and fitting peaks. Reserve the full clear_over_road limit above it,
  /// independently of the current setting or kit.
  private boolean cover(long lowX, long lowZ, long highX, long highZ) {
    long west = StrictMath.subtractExact(lowX, MARGIN);
    long north = StrictMath.subtractExact(lowZ, MARGIN);
    long east = StrictMath.addExact(highX, MARGIN);
    long south = StrictMath.addExact(highZ, MARGIN);
    if (!coordinate(west) || !coordinate(north) || !coordinate(east) || !coordinate(south)) {
      return false;
    }
    boxes.add(
        new Box(new Position(west, Solved.MIN_HEIGHT, north), new Position(east, HIGH, south)));
    reach =
        StrictMath.max(
            reach,
            StrictMath.max(
                StrictMath.subtractExact(at.x(), west), StrictMath.subtractExact(east, at.x())));
    reach =
        StrictMath.max(
            reach,
            StrictMath.max(
                StrictMath.subtractExact(at.z(), north), StrictMath.subtractExact(south, at.z())));
    return true;
  }
}
