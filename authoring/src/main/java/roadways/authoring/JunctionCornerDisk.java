package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionCornerPoint.Point;

/// Test a column center against the open disks that can roll past the travel envelope. All
/// coordinates are doubled so a unit square has integer corners. A disk may touch a square, but a
/// disk that only touches the column center does not cover it.
final class JunctionCornerDisk {
  private final long radius;
  private final Runnable poll;
  private final List<Rectangle> envelope;

  JunctionCornerDisk(Set<Position> travel, long corner) {
    this(travel, corner, () -> {});
  }

  JunctionCornerDisk(Set<Position> travel, long corner, Runnable poll) {
    this.poll = poll;
    radius = 2 * corner;
    envelope = rectangles(travel, poll);
  }

  /// Coalesce consecutive cells on each row and identical runs on adjacent rows. This leaves the
  /// union unchanged, including its closed outer boundary.
  private static List<Rectangle> rectangles(Set<Position> travel, Runnable poll) {
    var rows = new ArrayList<Rectangle>();
    for (Position at : travel.stream().sorted(JunctionOutline.PLAN).toList()) {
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
  /// boundaries. A rectangle's offset has four straight pieces and four circular arcs. Extra
  /// candidates can safely be tested against the whole envelope, since any clear center proves
  /// coverage.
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
    var search = new Search(point, radius, nearby, poll);
    for (var rectangle : nearby) {
      if (rectangle.distance(point) < radius * radius
          && search.clear(rectangle.project(point, radius))) {
        return false;
      }
    }
    return !search.intersections();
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

  private record Vertex(long x, long z) {}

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

    Point project(Vertex point, long radius) {
      Vertex closest = nearest(point);
      return JunctionCornerPoint.project(closest.x, closest.z, point.x, point.z, radius);
    }

    List<Vertex> vertices() {
      return List.of(
          new Vertex(west, north),
          new Vertex(west, south),
          new Vertex(east, north),
          new Vertex(east, south));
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
  }

  private record Search(Vertex point, long radius, List<Rectangle> nearby, Runnable poll) {
    boolean clear(Point candidate) {
      if (!candidate.within(point.x, point.x, point.z, point.z, radius)) {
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
    boolean intersections() {
      for (int i = 0; i < nearby.size(); i++) {
        var a = nearby.get(i);
        for (int j = 0; j < i; j++) {
          poll.run();
          var b = nearby.get(j);
          if (lines(a, b) || arcs(a, b)) {
            return true;
          }
        }
      }
      return false;
    }

    private boolean lines(Rectangle a, Rectangle b) {
      for (var line : a.sides(radius)) {
        for (var other : b.sides(radius)) {
          if (line.vertical != other.vertical
              && line.spans(other.fixed)
              && other.spans(line.fixed)) {
            long x = line.vertical ? line.fixed : other.fixed;
            long z = line.vertical ? other.fixed : line.fixed;
            if (clear(JunctionCornerPoint.integer(x, z))) {
              return true;
            }
          }
        }
      }
      return false;
    }

    private boolean arcs(Rectangle a, Rectangle b) {
      for (var vertex : a.vertices()) {
        for (var other : b.vertices()) {
          long dx = other.x - vertex.x;
          long dz = other.z - vertex.z;
          long distance = dx * dx + dz * dz;
          if (distance > 0 && distance <= 4 * radius * radius) {
            for (int sign : List.of(-1, 1)) {
              if (clear(
                  JunctionCornerPoint.cross(vertex.x, vertex.z, other.x, other.z, radius, sign))) {
                return true;
              }
            }
          }
        }
      }
      return lineArcs(a, b) || lineArcs(b, a);
    }

    private boolean lineArcs(Rectangle a, Rectangle b) {
      for (var line : a.sides(radius)) {
        for (var vertex : b.vertices()) {
          long fixed = line.vertical ? vertex.x : vertex.z;
          long delta = line.fixed - fixed;
          long square = radius * radius - delta * delta;
          if (square >= 0) {
            long along = line.vertical ? vertex.z : vertex.x;
            for (int sign : List.of(-1, 1)) {
              if (clear(
                  JunctionCornerPoint.cross(line.vertical, line.fixed, along, square, sign))) {
                return true;
              }
            }
          }
        }
      }
      return false;
    }
  }
}
