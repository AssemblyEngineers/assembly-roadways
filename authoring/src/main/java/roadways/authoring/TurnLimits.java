package roadways.authoring;

import java.math.BigInteger;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Limits for every turn of the interchange, including the strip allocation at its full width.
record TurnLimits(Element type, long width, int clearance, Box site, long radius, Rational grade) {
  TurnLimits(Element type, long width, int clearance, Box site, TurnMove first) {
    this(
        type,
        width,
        clearance,
        site,
        RoadLine.minimumRadius(type, first.at()),
        RoadLine.maximumGrade(type, first.at()));
    RoadStrips.read(first.name(), width, type, first.at());
    if (clearance < 0 || clearance > 64) {
      throw first.stop("needs clear_over_road between 0 and 64 blocks.");
    }
    long span = Math.max(site.max().x() - site.min().x(), site.max().z() - site.min().z()) + 1;
    if (width > span) {
      throw first.stop(
          "needs " + (width - span) + " more blocks of assembly width for width " + width + ".");
    }
  }

  /// One block per station is also the limit on adjacent deck heights.
  long capacity(int stations) {
    var rise =
        BigInteger.valueOf(stations)
            .multiply(BigInteger.valueOf(grade.numerator()))
            .divide(BigInteger.valueOf(grade.denominator()));
    return rise.min(BigInteger.valueOf(stations)).longValueExact();
  }

  /// Include the loss of fractional blocks at corners when reporting the extra run needed.
  BigInteger stationsFor(BigInteger rise) {
    var numerator = BigInteger.valueOf(Math.min(grade.numerator(), grade.denominator()));
    var denominator = BigInteger.valueOf(grade.denominator());
    return rise.multiply(denominator).add(numerator.subtract(BigInteger.ONE)).divide(numerator);
  }

  /// The full assembly contains the written corners as well as the laid deck and raised strips.
  void checkBounds(TurnMove move, Position at) {
    long missing =
        Math.max(
            outside(at.x(), site.min().x(), site.max().x()),
            Math.max(
                outside(at.z(), site.min().z(), site.max().z()),
                outside(at.y(), site.min().y(), site.max().y())));
    if (missing > 0) {
      throw move.stop(
          at,
          "needs "
              + missing
              + " more blocks inside the assembly at "
              + RoadDeck.Refusal.coordinates(at)
              + ".");
    }
  }

  private static long outside(long value, long minimum, long maximum) {
    return Math.max(0, Math.max(minimum - value, value - maximum));
  }
}
