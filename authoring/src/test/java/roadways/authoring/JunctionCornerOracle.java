package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;

/// Slow reference for small fixtures. Use individual unit squares and all their supporting lines
/// and circles. A nearest legal center is either the query, a normal projection onto one support,
/// or a crossing of two supports. Allow even extensions of the pieces and check every candidate
/// against the actual squares. No merging, neighborhood bounds, pruning or cached answers.
final class JunctionCornerOracle {
  private final List<Site> cells = new ArrayList<>();
  private final List<Site> vertices;
  private final Set<Long> vertical = new LinkedHashSet<>();
  private final Set<Long> horizontal = new LinkedHashSet<>();
  private final long radius;

  JunctionCornerOracle(Set<Position> travel, int corner) {
    radius = 2L * corner;
    var corners = new LinkedHashSet<Site>();
    for (var at : travel) {
      var cell = new Site(2 * at.x(), 2 * at.z());
      cells.add(cell);
      for (int dx : List.of(-1, 1)) {
        vertical.add(cell.x + dx * (1 + radius));
        horizontal.add(cell.z + dx * (1 + radius));
        for (int dz : List.of(-1, 1)) {
          corners.add(new Site(cell.x + dx, cell.z + dz));
        }
      }
    }
    vertices = new ArrayList<>(corners);
  }

  boolean adds(Position at) {
    var query = new Site(2 * at.x(), 2 * at.z());
    if (cells.contains(query) || clear(query, Center.integer(query.x, query.z))) {
      return false;
    }
    for (long x : vertical) {
      if (clear(query, Center.integer(x, query.z))) {
        return false;
      }
      for (long z : horizontal) {
        if (clear(query, Center.integer(x, z))) {
          return false;
        }
      }
    }
    for (long z : horizontal) {
      if (clear(query, Center.integer(query.x, z))) {
        return false;
      }
    }
    for (var vertex : vertices) {
      if (radial(query, vertex) || lineCrossings(query, vertex)) {
        return false;
      }
    }
    return !circleCrossings(query);
  }

  private boolean clear(Site query, Center center) {
    if (!center.inside(query, 0, radius)) {
      return false;
    }
    for (var cell : cells) {
      if (center.inside(cell, 1, radius)) {
        return false;
      }
    }
    return true;
  }

  private boolean radial(Site query, Site vertex) {
    long dx = query.x - vertex.x;
    long dz = query.z - vertex.z;
    long d = dx * dx + dz * dz;
    return clear(query, new Center(vertex.x * d, vertex.z * d, dx * radius, dz * radius, d, d));
  }

  private boolean lineCrossings(Site query, Site vertex) {
    for (long x : vertical) {
      long square = radius * radius - (x - vertex.x) * (x - vertex.x);
      if (square >= 0
          && (clear(query, new Center(x, vertex.z, 0, 1, square, 1))
              || clear(query, new Center(x, vertex.z, 0, -1, square, 1)))) {
        return true;
      }
    }
    for (long z : horizontal) {
      long square = radius * radius - (z - vertex.z) * (z - vertex.z);
      if (square >= 0
          && (clear(query, new Center(vertex.x, z, 1, 0, square, 1))
              || clear(query, new Center(vertex.x, z, -1, 0, square, 1)))) {
        return true;
      }
    }
    return false;
  }

  /// Solve the equal-radius equations by subtracting them to get the bisector. Its signed
  /// displacement from the midpoint is perpendicular to the vector between the vertices.
  private boolean circleCrossings(Site query) {
    for (int i = 0; i < vertices.size(); i++) {
      var a = vertices.get(i);
      for (int j = 0; j < i; j++) {
        var b = vertices.get(j);
        long dx = a.x - b.x;
        long dz = a.z - b.z;
        long d = dx * dx + dz * dz;
        long square = d * (4 * radius * radius - d);
        if (d == 0 || square < 0) {
          continue;
        }
        long x = (a.x + b.x) * d;
        long z = (a.z + b.z) * d;
        if (clear(query, new Center(x, z, dz, -dx, square, 2 * d))
            || clear(query, new Center(x, z, -dz, dx, square, 2 * d))) {
          return true;
        }
      }
    }
    return false;
  }

  private record Site(long x, long z) {}

  /// Numerators are x + u sqrt(square) and z + v sqrt(square). For a unit square, remove one
  /// half-block from the absolute difference on each axis. A query has zero extent.
  private record Center(long x, long z, long u, long v, long square, long divisor) {
    static Center integer(long x, long z) {
      return new Center(x, z, 0, 0, 0, 1);
    }

    boolean inside(Site site, long extent, long radius) {
      long dx = x - divisor * site.x;
      long dz = z - divisor * site.z;
      long margin = extent * divisor;
      long sx = sign(dx, u);
      long sz = sign(dz, v);
      long a = sx * dx - margin;
      long b = sz * dz - margin;
      long c = sx * u;
      long d = sz * v;
      if (sign(a, c) <= 0) {
        a = 0;
        c = 0;
      }
      if (sign(b, d) <= 0) {
        b = 0;
        d = 0;
      }
      long plain = a * a + b * b + (c * c + d * d) * square - radius * radius * divisor * divisor;
      return sign(plain, 2 * (a * c + b * d)) < 0;
    }

    private int sign(long a, long b) {
      if (b == 0 || square == 0) {
        return Long.signum(a);
      }
      if (a == 0 || Long.signum(a) == Long.signum(b)) {
        return Long.signum(b);
      }
      var left = BigInteger.valueOf(a).pow(2);
      var right = BigInteger.valueOf(b).pow(2).multiply(BigInteger.valueOf(square));
      return Long.signum(a) * left.compareTo(right);
    }
  }
}
