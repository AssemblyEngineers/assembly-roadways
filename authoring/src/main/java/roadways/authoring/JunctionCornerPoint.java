package roadways.authoring;

import java.math.BigInteger;

/// A projected disk center or an intersection of two offset boundaries. Both coordinates have the
/// same denominator and square root. Comparing squared distances in this field avoids a tolerance
/// at tangencies and at the strict boundary of the test disk.
final class JunctionCornerPoint {
  private JunctionCornerPoint() {}

  private record Term(BigInteger plain, BigInteger root) {
    Term minus(BigInteger value) {
      return new Term(plain.subtract(value), root);
    }

    Term plus(Term other) {
      return new Term(plain.add(other.plain), root.add(other.root));
    }

    Term square(BigInteger radical) {
      return new Term(
          plain.pow(2).add(root.pow(2).multiply(radical)), plain.multiply(root).shiftLeft(1));
    }

    /// Only opposite signs need a comparison of magnitudes. The square root is nonnegative.
    int sign(BigInteger radical) {
      if (root.signum() == 0 || radical.signum() == 0) {
        return plain.signum();
      }
      if (plain.signum() == 0 || plain.signum() == root.signum()) {
        return root.signum();
      }
      return plain.signum() * plain.pow(2).compareTo(root.pow(2).multiply(radical));
    }
  }

  record Point(Term x, Term z, BigInteger divisor, BigInteger radical) {
    /// Compare with a grid coordinate without rounding the free axis of a line or arc crossing.
    int compare(boolean vertical, long coordinate) {
      Term value = vertical ? x : z;
      return value.minus(divisor.multiply(BigInteger.valueOf(coordinate))).sign(radical);
    }

    /// Test the open radius around a closed rectangle, which can also be a single point.
    boolean within(long left, long right, long north, long south, long radius) {
      Term dx = difference(x, left, right);
      Term dz = difference(z, north, south);
      var squared = dx.square(radical).plus(dz.square(radical));
      return squared.minus(divisor.multiply(BigInteger.valueOf(radius)).pow(2)).sign(radical) < 0;
    }

    private Term difference(Term value, long lower, long upper) {
      Term low = value.minus(divisor.multiply(BigInteger.valueOf(lower)));
      if (low.sign(radical) < 0) {
        return low;
      }
      Term high = value.minus(divisor.multiply(BigInteger.valueOf(upper)));
      return high.sign(radical) > 0 ? high : new Term(BigInteger.ZERO, BigInteger.ZERO);
    }
  }

  private static Term term(long plain, long root, BigInteger divisor) {
    return new Term(divisor.multiply(BigInteger.valueOf(plain)), BigInteger.valueOf(root));
  }

  static Point integer(long x, long z) {
    return new Point(
        term(x, 0, BigInteger.ONE), term(z, 0, BigInteger.ONE), BigInteger.ONE, BigInteger.ZERO);
  }

  /// Move from the nearest point of the rectangle along the normal to the test point.
  static Point project(long x, long z, long targetX, long targetZ, long radius) {
    long dx = targetX - x;
    long dz = targetZ - z;
    if (dx == 0 || dz == 0) {
      return integer(x + Long.signum(dx) * radius, z + Long.signum(dz) * radius);
    }
    var squared = BigInteger.valueOf(dx * dx + dz * dz);
    return new Point(
        term(x, dx * radius, squared), term(z, dz * radius, squared), squared, squared);
  }

  /// A line cuts a circle at the two signed square roots along its free axis.
  static Point cross(boolean vertical, long fixed, long along, long squared, int sign) {
    var first = term(fixed, 0, BigInteger.ONE);
    var second = term(along, sign, BigInteger.ONE);
    return new Point(
        vertical ? first : second,
        vertical ? second : first,
        BigInteger.ONE,
        BigInteger.valueOf(squared));
  }

  /// Equal circles meet on the perpendicular bisector. For center separation squared d, the
  /// displacement from the midpoint is the perpendicular vector times sqrt(d * (4 * radius^2 - d))
  /// / (2 * d).
  static Point cross(long x, long z, long otherX, long otherZ, long radius, int sign) {
    long dx = otherX - x;
    long dz = otherZ - z;
    long squared = dx * dx + dz * dz;
    var distance = BigInteger.valueOf(squared);
    var root = distance.multiply(BigInteger.valueOf(4 * radius * radius - squared));
    return new Point(
        term(x + otherX, -sign * dz, distance),
        term(z + otherZ, sign * dx, distance),
        distance.shiftLeft(1),
        root);
  }
}
