package roadways.authoring;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionCornerPoint.Point;

/// Test a column center against the open disks that can roll past the travel envelope. All
/// coordinates are doubled so a unit square has integer corners. A disk may touch a square, but a
/// disk that only touches the column center does not cover it.
final class JunctionCornerDisk {
  private static final int MAX_TILES = 16;
  private static final int MAX_CENTERS = 512;
  private final long radius;
  private final Runnable poll;
  private final List<Rectangle> envelope;
  private final int centerLimit;
  private final LinkedHashMap<Rectangle, List<Point>> tiles = new LinkedHashMap<>();

  JunctionCornerDisk(Set<Position> travel, long corner) {
    this(travel, corner, () -> {});
  }

  JunctionCornerDisk(Set<Position> travel, long corner, Runnable poll) {
    this(travel, corner, poll, MAX_CENTERS);
  }

  JunctionCornerDisk(Set<Position> travel, long corner, Runnable poll, int centerLimit) {
    this.poll = poll;
    this.centerLimit = centerLimit;
    radius = 2 * corner;
    envelope = rectangles(travel, poll);
  }

  /// Coalesce consecutive cells on each row and identical runs on adjacent rows. This leaves the
  /// union unchanged, including its closed outer boundary.
  private static List<Rectangle> rectangles(Set<Position> travel, Runnable poll) {
    var rows = new ArrayList<Rectangle>();
    var ordered = new ArrayList<>(travel);
    ordered.sort((a, b) -> {
      poll.run();
      return JunctionOutline.PLAN.compare(a, b);
    });
    for (Position at : ordered) {
      poll.run();
      long x = at.x() * 2;
      long z = at.z() * 2;
      if (!rows.isEmpty()) {
        var last = rows.getLast();
        if (last.north == z - 1 && last.east == x - 1) {
          rows.set(rows.size() - 1, new Rectangle(last.west, x + 1, z - 1, z + 1));
          continue;
        }
      }
      rows.add(new Rectangle(x - 1, x + 1, z - 1, z + 1));
    }

    var result = new ArrayList<Rectangle>();
    var current = new java.util.HashMap<Span, Integer>();
    for (var row : rows) {
      poll.run();
      var span = new Span(row.west, row.east);
      Integer index = current.get(span);
      if (index != null && result.get(index).south == row.north) {
        var previous = result.get(index);
        result.set(index, new Rectangle(row.west, row.east, previous.north, row.south));
      } else {
        current.put(span, result.size());
        result.add(row);
      }
    }
    return result;
  }

  private record Span(long west, long east) {}

  /// A closest admissible center, if one lies strictly inside the test disk, is either the test
  /// point itself, a normal projection onto one offset boundary, or an intersection of two such
  /// boundaries. A rectangle's offset has four straight pieces and four circular arcs.
  boolean adds(Position at) {
    if (radius == 0) {
      return false;
    }
    var point = new Vertex(2 * at.x(), 2 * at.z());
    var nearby = new ArrayList<Rectangle>();
    long least = radius * radius;
    for (var rectangle : envelope) {
      poll.run();
      long distance = rectangle.distance(point);
      if (distance < 4 * radius * radius) {
        nearby.add(rectangle);
        least = Math.min(least, distance);
      }
    }
    if (least == 0 || least == radius * radius) {
      return false;
    }

    if (blockedBySides(point, nearby)) {
      return true;
    }
    var search = new Search(point.bounds(), radius, nearby, poll);
    for (var rectangle : nearby) {
      poll.run();
      if (rectangle.distance(point) < radius * radius
          && search.clear(rectangle.project(point, radius))) {
        return false;
      }
    }
    return !intersections(point, search);
  }

  /// An intersection is independent of the test column. If it lies within one radius of this tile,
  /// every rectangle that generates or blocks it is within two radii of the tile. Cache the clear
  /// centers once, then apply the strict distance test to each column separately.
  private boolean intersections(Vertex point, Search single) {
    long west = Math.floorDiv(point.x, radius) * radius;
    long north = Math.floorDiv(point.z, radius) * radius;
    // In doubled coordinates the last column center precedes the next tile by two units.
    var tile = new Rectangle(west, west + radius - 2, north, north + radius - 2);
    var centers = tiles.get(tile);
    if (centers == null) {
      centers = collect(tile);
      if (centers == null) {
        return single.intersections(candidate -> true);
      }
      if (tiles.size() == MAX_TILES) {
        tiles.pollFirstEntry();
      }
      tiles.put(tile, centers);
    }
    for (var center : centers) {
      poll.run();
      if (center.within(point.x, point.x, point.z, point.z, radius)) {
        return true;
      }
    }
    return false;
  }

  /// Bound retained points even for a crowded tile. Discard an incomplete list and let the
  /// single-column search stop at its first witness.
  private @Nullable List<Point> collect(Rectangle tile) {
    var nearby = new ArrayList<Rectangle>();
    for (var rectangle : envelope) {
      poll.run();
      if (rectangle.distance(tile) < 4 * radius * radius) {
        nearby.add(rectangle);
      }
    }
    var centers = new ArrayList<Point>();
    var search = new Search(tile, radius, nearby, poll);
    boolean full =
        search.intersections(candidate -> {
          if (centers.size() == centerLimit) {
            return true;
          }
          centers.add(candidate);
          return false;
        });
    return full ? null : centers;
  }

  /// A rectangle spanning the whole disk of possible centers in one direction constrains the other
  /// coordinate. The center must move at least the radius minus its gap to that side. Two such
  /// bounds can rule out the open disk before any algebraic intersections are needed.
  private boolean blockedBySides(Vertex point, List<Rectangle> nearby) {
    long dx = 0;
    long dz = 0;
    for (var rectangle : nearby) {
      poll.run();
      Vertex nearest = rectangle.nearest(point);
      if (rectangle.north <= point.z - radius && rectangle.south >= point.z + radius) {
        dx = Math.max(dx, radius - Math.abs(nearest.x - point.x));
      }
      if (rectangle.west <= point.x - radius && rectangle.east >= point.x + radius) {
        dz = Math.max(dz, radius - Math.abs(nearest.z - point.z));
      }
    }
    return dx * dx + dz * dz >= radius * radius;
  }

  private record Vertex(long x, long z) {
    Rectangle bounds() {
      return new Rectangle(x, x, z, z);
    }
  }

  private record Rectangle(long west, long east, long north, long south) {
    Vertex nearest(Vertex point) {
      return new Vertex(Math.clamp(point.x, west, east), Math.clamp(point.z, north, south));
    }

    long distance(Vertex point) {
      Vertex closest = nearest(point);
      long x = point.x - closest.x;
      long z = point.z - closest.z;
      return x * x + z * z;
    }

    long distance(Rectangle other) {
      long x = Math.max(0, Math.max(west - other.east, other.west - east));
      long z = Math.max(0, Math.max(north - other.south, other.north - south));
      return x * x + z * z;
    }

    Point project(Vertex point, long radius) {
      Vertex closest = nearest(point);
      return JunctionCornerPoint.project(closest.x, closest.z, point.x, point.z, radius);
    }

    List<Arc> arcs() {
      return List.of(
          new Arc(west, north, -1, -1),
          new Arc(west, south, -1, 1),
          new Arc(east, north, 1, -1),
          new Arc(east, south, 1, 1));
    }

    List<Line> sides(long radius) {
      return List.of(
          new Line(true, west - radius, north, south),
          new Line(true, east + radius, north, south),
          new Line(false, north - radius, west, east),
          new Line(false, south + radius, west, east));
    }
  }

  /// A vertical edge fixes x and a horizontal edge fixes z.
  private record Line(boolean vertical, long fixed, long first, long last) {
    boolean spans(long coordinate) {
      return coordinate >= first && coordinate <= last;
    }

    boolean spans(Point candidate) {
      return candidate.compare(!vertical, first) >= 0 && candidate.compare(!vertical, last) <= 0;
    }
  }

  /// Only the outward quarter of the circle belongs to the offset boundary. Retain the endpoints
  /// where the arc joins a straight side.
  private record Arc(long x, long z, int dx, int dz) {
    boolean faces(Point candidate) {
      return dx * candidate.compare(true, x) >= 0 && dz * candidate.compare(false, z) >= 0;
    }
  }

  private record Search(Rectangle target, long radius, List<Rectangle> nearby, Runnable poll) {
    boolean clear(Point candidate) {
      poll.run();
      if (!candidate.within(target.west, target.east, target.north, target.south, radius)) {
        return false;
      }
      for (var obstacle : nearby) {
        poll.run();
        if (candidate.within(
            obstacle.west, obstacle.east, obstacle.north, obstacle.south, radius)) {
          return false;
        }
      }
      return true;
    }

    /// An offset piece can constrain the nearest center only when the original rectangle is within
    /// twice the radius. Coincident pieces need no pair test.
    boolean intersections(Predicate<Point> stop) {
      for (int i = 0; i < nearby.size(); i++) {
        var a = nearby.get(i);
        for (int j = 0; j < i; j++) {
          poll.run();
          var b = nearby.get(j);
          if (a.distance(b) <= 4 * radius * radius && (lines(a, b, stop) || arcs(a, b, stop))) {
            return true;
          }
        }
      }
      return false;
    }

    private boolean lines(Rectangle a, Rectangle b, Predicate<Point> stop) {
      for (var line : a.sides(radius)) {
        for (var other : b.sides(radius)) {
          if (line.vertical != other.vertical
              && line.spans(other.fixed)
              && other.spans(line.fixed)) {
            long x = line.vertical ? line.fixed : other.fixed;
            long z = line.vertical ? other.fixed : line.fixed;
            var candidate = JunctionCornerPoint.integer(x, z);
            if (clear(candidate) && stop.test(candidate)) {
              return true;
            }
          }
        }
      }
      return false;
    }

    private boolean arcs(Rectangle a, Rectangle b, Predicate<Point> stop) {
      for (var vertex : a.arcs()) {
        for (var other : b.arcs()) {
          long dx = other.x - vertex.x;
          long dz = other.z - vertex.z;
          long distance = dx * dx + dz * dz;
          if (distance > 0 && distance <= 4 * radius * radius) {
            for (int sign : List.of(-1, 1)) {
              poll.run();
              var candidate =
                  JunctionCornerPoint.cross(vertex.x, vertex.z, other.x, other.z, radius, sign);
              if (vertex.faces(candidate)
                  && other.faces(candidate)
                  && clear(candidate)
                  && stop.test(candidate)) {
                return true;
              }
            }
          }
        }
      }
      return lineArcs(a, b, stop) || lineArcs(b, a, stop);
    }

    private boolean lineArcs(Rectangle a, Rectangle b, Predicate<Point> stop) {
      for (var line : a.sides(radius)) {
        for (var vertex : b.arcs()) {
          long fixed = line.vertical ? vertex.x : vertex.z;
          long delta = line.fixed - fixed;
          long square = radius * radius - delta * delta;
          int direction = line.vertical ? vertex.dx : vertex.dz;
          if (square >= 0 && direction * delta >= 0) {
            long along = line.vertical ? vertex.z : vertex.x;
            int sign = line.vertical ? vertex.dz : vertex.dx;
            poll.run();
            var candidate =
                JunctionCornerPoint.cross(line.vertical, line.fixed, along, square, sign);
            if (line.spans(candidate) && clear(candidate) && stop.test(candidate)) {
              return true;
            }
          }
        }
      }
      return false;
    }
  }
}
