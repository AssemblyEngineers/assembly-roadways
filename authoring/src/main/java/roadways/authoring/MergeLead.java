package roadways.authoring;

import earthworks.authoring.Line;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// A straight lead that ends inside a continuing deck. Its projecting side narrows to the
/// continuing rim. Unlike a change of width between two end-to-end roads, this never moves a
/// station or adds a column outside the written band.
record MergeLead(
    Position end,
    long dx,
    long dz,
    int side,
    int outward,
    long half,
    long depth,
    long length,
    Map<Position, Set<Position>> guards) {
  /// Only plain shoulders can move into an adjacent drive strip. Retain the road's own paint.
  record Shape(
      List<Position> corners,
      Line line,
      long width,
      long rank,
      long taper,
      boolean shoulders,
      boolean widened,
      Supplier<Map<Position, Long>> bases,
      Map<Position, Long> heights,
      Map<Position, Long> band) {
    Shape(
        List<Position> corners,
        Line line,
        long width,
        long rank,
        long taper,
        boolean shoulders,
        boolean widened,
        Supplier<Map<Position, Long>> bases) {
      this(
          corners,
          line,
          width,
          rank,
          taper,
          shoulders,
          widened,
          bases,
          new HashMap<>(),
          new HashMap<>());
    }

    /// Check the local stepped deck, including changes of grade within the shared stretch.
    boolean reaches(Position at, long height) {
      if (heights.isEmpty()) {
        long level = corners.getFirst().y();
        if (corners.stream().allMatch(point -> point.y() == level)) {
          return Math.abs(level - height) <= 1;
        }
        heights.putAll(bases.get());
      }
      var base = heights.get(at);
      return base != null && Math.abs(base - height) <= 1;
    }

    /// Index the walked offsets only when a plausible parallel lead needs the band.
    boolean covers(Position at) {
      if (band.isEmpty()) {
        for (var cell : line.cells(width)) {
          band.put(cell.at(), cell.across());
        }
      }
      return band.containsKey(at);
    }
  }

  /// The solver and the independent checker both start with the written corners and strips.
  record Ends(@Nullable MergeLead first, @Nullable MergeLead last) {
    static final Ends NONE = new Ends(null, null);

    boolean slantedLead(Position at) {
      return first != null && first.slantedLead(at) || last != null && last.slantedLead(at);
    }

    /// A ramp can leave and rejoin the same side. Each end can expose a different face.
    List<Position> splitFaces(Position at, long offset) {
      var fromFirst = first == null ? null : first.splitFace(at, offset);
      var fromLast = last == null ? null : last.splitFace(at, offset);
      if (fromFirst == null) {
        return fromLast == null ? List.of() : List.of(fromLast);
      }
      return fromLast == null ? List.of(fromFirst) : List.of(fromFirst, fromLast);
    }

    boolean present() {
      return first != null || last != null;
    }

    @Nullable MergeLead at(Position position) {
      if (first != null && first.includes(position)) {
        return first;
      }
      return last != null && last.includes(position) ? last : null;
    }
  }

  /// A lead can clip either road. Test both directions so the continuing road cannot accept a pair
  /// that the projecting road would refuse.
  static @Nullable Position wideningConflict(Shape road, List<Shape> neighbors) {
    for (var other : neighbors) {
      if (!road.widened() && !other.widened()) {
        continue;
      }
      var lead = find(road, List.of(other));
      if (!lead.present()) {
        lead = find(other, List.of(road));
      }
      if (lead.first() != null) {
        return lead.first().end();
      }
      if (lead.last() != null) {
        return lead.last().end();
      }
    }
    return null;
  }

  static Ends find(Shape road, List<Shape> neighbors) {
    if (!road.shoulders()) {
      return Ends.NONE;
    }
    return new Ends(find(road, neighbors, true), find(road, neighbors, false));
  }

  /// Find the continuing road by geometry. A coincident pair of ends has no exposed longitudinal
  /// step. A sloping ramp leg, crossing or side contact isn't a parallel merge.
  private static @Nullable MergeLead find(Shape road, List<Shape> neighbors, boolean first) {
    var corners = first ? road.corners() : road.corners().reversed();
    var at = corners.getFirst();
    int leg = 1;
    while (continues(road, first ? leg : corners.size() - 1 - leg)
        && level(corners.get(leg), corners.get(leg + 1), at)) {
      leg++;
    }
    var next = corners.get(leg);
    long x = next.x() - at.x();
    long z = next.z() - at.z();
    if (next.y() != at.y()) {
      return null;
    }
    MergeLead best = null;
    for (var other : neighbors) {
      if (other == road
          || other.rank() <= road.rank()
          || other.width() < road.width()
          || !other.shoulders()) {
        continue;
      }
      for (int i = 1; i < other.corners().size(); i++) {
        var start = other.corners().get(i - 1);
        var finish = other.corners().get(i);
        var lead = against(road, other, at, start, finish, x, z, first, i);
        if (lead != null && (best == null || lead.depth() > best.depth())) {
          best = lead;
        }
      }
    }
    return best;
  }

  private static @Nullable MergeLead against(
      Shape road,
      Shape other,
      Position at,
      Position a,
      Position b,
      long dx,
      long dz,
      boolean first,
      int leg) {
    long x = b.x() - a.x();
    long z = b.z() - a.z();
    if (!aligned(x, z, dx, dz) || !canJoin(a, b, at, dx, dz)) {
      return null;
    }
    long start = (a.x() - at.x()) * dx + (a.z() - at.z()) * dz;
    long finish = (b.x() - at.x()) * dx + (b.z() - at.z()) * dz;
    if (Math.min(start, finish) > 0
        || Math.max(start, finish) < 0
        || start == 0 && !continues(other, leg - 1)
        || finish == 0 && !continues(other, leg)) {
      return null;
    }
    // Measure against the continuing line, then orient its normal along the lead.
    long cross = x * (at.z() - a.z()) - z * (at.x() - a.x());
    long offset = Math.round(Math.abs(cross) / StrictMath.hypot(x, z));
    long half = road.width() / 2;
    long depth = offset + half - other.width() / 2;
    if (depth <= 0 || depth > half || !other.covers(GroundWire.column(at))) {
      return null;
    }
    int outward = Long.signum(cross) * Long.signum(x * dx + z * dz);
    int side = outward * (first ? 1 : -1);
    var lead = new MergeLead(at, dx, dz, side, outward, half, depth, road.taper(), Map.of());
    return lead.fit(road, other, first);
  }

  /// Reject a separated deck rather than treating its height mismatch as a short shoulder.
  private @Nullable MergeLead fit(Shape road, Shape other, boolean first) {
    long length = available(road, other, first);
    if (length < 0) {
      return null;
    }
    var fitted = new MergeLead(end, dx, dz, side, outward, half, depth, length, Map.of());
    var guards = fitted.guards(road);
    return new MergeLead(end, dx, dz, side, outward, half, depth, length, guards);
  }

  /// Only axial leads can follow a grade. Slant offsets can reach an adjacent leg.
  private static boolean canJoin(Position a, Position b, Position at, long dx, long dz) {
    return level(a, b, at) || dx == 0 && a.x() == b.x() || dz == 0 && a.z() == b.z();
  }

  private static boolean level(Position a, Position b, Position at) {
    return a.y() == at.y() && b.y() == at.y();
  }

  /// A turn rounds the end of its lead to a grid cell. Measure the deviation at that end against
  /// the continuing direction, allowing half a cell on each coordinate.
  private static boolean aligned(long x, long z, long dx, long dz) {
    long cross = Math.abs(x * dz - z * dx);
    if (cross <= Math.max(Math.abs(dx), Math.abs(dz))) {
      return true;
    }
    return dx != 0 && dz != 0 && x != 0 && z != 0 && cross <= (Math.abs(x) + Math.abs(z)) / 2;
  }

  /// A waypoint in the middle of a straight run is a single continuing station.
  private static boolean continues(Shape road, int index) {
    var corners = road.corners();
    if (index == 0 || index == corners.size() - 1) {
      return false;
    }
    var a = corners.get(index - 1);
    var b = corners.get(index);
    var c = corners.get(index + 1);
    long x = b.x() - a.x();
    long z = b.z() - a.z();
    long nextX = c.x() - b.x();
    long nextZ = c.z() - b.z();
    return x * nextZ == z * nextX && x * nextX + z * nextZ > 0;
  }

  /// Follow the actual straight portion of the lead. The continuing shoulder must still be under
  /// the proposed rim. A bend can consume part of either written straight.
  private long available(Shape road, Shape other, boolean first) {
    var cells = road.line().stations();
    var walk = first ? cells : cells.reversed();
    long count = 0;
    for (var cell : walk) {
      var at = cell.at();
      long station = distance(at);
      if (station >= length || station >= Math.max(Math.abs(dx), Math.abs(dz))) {
        break;
      }
      if (!other.covers(at) || !straight(at)) {
        break;
      }
      // Even a zero-length taper can close the tip, so check its height before the rim.
      if ((dx == 0 || dz == 0) && !other.reaches(at, end.y())) {
        return -1;
      }
      if (!onRim(other, at)) {
        break;
      }
      count = station + 1;
    }
    return Math.min(count, length);
  }

  /// The axis-aligned shoulder must still meet the same physical rim, even at a curved neighbor.
  /// For a slant the offset walk can alternate between two adjacent faces.
  private boolean onRim(Shape other, Position at) {
    if (dx != 0 && dz != 0) {
      return true;
    }
    long reach = outward * (half - depth);
    var rim = new Position(at.x() - reach * Long.signum(dz), 0, at.z() + reach * Long.signum(dx));
    return other.covers(rim) && !other.covers(outside(rim));
  }

  private boolean straight(Position at) {
    long cross = dx * (at.z() - end.z()) - dz * (at.x() - end.x());
    long tolerance = dx == 0 || dz == 0 ? 0 : Math.max(Math.abs(dx), Math.abs(dz));
    return Math.abs(cross) <= tolerance;
  }

  private long distance(Position at) {
    long along = (at.x() - end.x()) * dx + (at.z() - end.z()) * dz;
    return Math.round(along / StrictMath.hypot(dx, dz));
  }

  /// One stepped cell immediately behind the terminal can touch the continuing shoulder.
  private boolean slantedLead(Position at) {
    if (dx == 0 || dz == 0) {
      return false;
    }
    long station = distance(at);
    return station >= -1 && station <= Math.max(1, length) && withinWidth(at);
  }

  /// An axial lead can turn away from the continuing road. At the last joined inner shoulder the
  /// face along the lead can look into the gap even though the lateral face still joins.
  private @Nullable Position splitFace(Position at, long offset) {
    if (offset * side != -half || dx != 0 && dz != 0 || distance(at) < length) {
      return null;
    }
    return new Position(at.x() + Long.signum(dx), 0, at.z() + Long.signum(dz));
  }

  private boolean includes(Position at) {
    long distance = distance(at);
    return guards.containsKey(at) || distance >= 0 && distance < length && withinWidth(at);
  }

  private boolean withinWidth(Position at) {
    long across = dx * (at.z() - end.z()) - dz * (at.x() - end.x());
    return Math.abs(across) <= (half + 1) * StrictMath.hypot(dx, dz);
  }

  /// Retreat by whole columns at the taper's evenly spaced stations. If the lead cannot fit the
  /// requested taper, retain the outer strip as a cap across the unwidened end instead.
  private long edge(Position at) {
    return length < depth ? half - depth : half - depth + depth * distance(at) / length;
  }

  boolean clipped(Position at, long offset) {
    return length >= depth && offset * side > edge(at);
  }

  boolean shoulder(Position at, long offset) {
    long projected = offset * side;
    return guards.containsKey(at) || length >= depth && projected == edge(at);
  }

  Position outside(Position at) {
    return new Position(at.x() - outward * Long.signum(dz), 0, at.z() + outward * Long.signum(dx));
  }

  /// A slant can leave another face exposed at a taper step. Follow the actual cut, including the
  /// first cell beyond the taper and the filled corners of a short cap.
  private Map<Position, Set<Position>> guards(Shape road) {
    if (length >= depth && (dx == 0 || dz == 0)) {
      return Map.of();
    }
    var faces = new HashMap<Position, Set<Position>>();
    road.covers(GroundWire.column(end));
    for (var entry : road.band().entrySet()) {
      var at = entry.getKey();
      long station = distance(at);
      if (entry.getValue() * side < half - depth
          || station < -1
          || station > Math.max(1, length)
          || !withinWidth(at)
          || includes(at) && clipped(at, entry.getValue())) {
        continue;
      }
      for (var neighbor : RoadLanes.neighbors(at)) {
        if (exposes(road, at, neighbor)) {
          faces.computeIfAbsent(at, ignored -> new LinkedHashSet<>()).add(neighbor);
        }
      }
    }
    return faces;
  }

  private boolean exposes(Shape road, Position at, Position neighbor) {
    if (length < depth) {
      return distance(at) <= 1 && distance(neighbor) < distance(at) && !road.covers(neighbor);
    }
    var offset = road.band().get(neighbor);
    return offset != null && includes(neighbor) && clipped(neighbor, offset);
  }
}
