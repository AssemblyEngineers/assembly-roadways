package roadways.authoring;

import java.math.BigInteger;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;

/// The deck already has a full base. Heights here are extra above that base.
final class SurfaceHeight {
  private static final Name UP = new Name("up");

  private SurfaceHeight() {}

  /// A full walk on a grade keeps the road's original step. At level approaches and on partial
  /// walks, compare the actual heights of the opening and the next walk.
  static boolean checkWalkApproach(RoadDeck.Strip outside, long grade) {
    // A descending grade may already have raised a half walk to a full tread.
    return outside.use() == RoadDeck.Use.WALK
        && (grade == 0 || outside.requested().denominator() != 1);
  }

  /// A flush opening meeting a walk one deck level higher needs a succession of half treads.
  static int crossingTreads(JunctionOutline.Column inside, Position at, RoadDeck.Strip outside) {
    if (outside.use() != RoadDeck.Use.WALK
        || !outside.name().equals(inside.strip().name())
        || at.y() - inside.at().y() != 1) {
      return 0;
    }
    if (outside.actual().equals(new Rational(1, 2))) {
      return 2;
    }
    return 0;
  }

  static Rational halfSteps(int count) {
    return count == 2 ? new Rational(1, 1) : new Rational(count, 2);
  }

  static Position inward(Position at, Position side) {
    return new Position(at.x() + (at.x() - side.x()), at.y(), at.z() + (at.z() - side.z()));
  }

  static boolean sameCrossing(JunctionOutline.Column outside, JunctionOutline.Column inside) {
    return inside.opened()
        && inside.road() == outside.road()
        && inside.strip().name().equals(outside.strip().name())
        && inside.offset() == outside.offset();
  }

  /// A fixture row must keep its full bearing surface at deck level on a grade.
  static boolean needsApproachStep(RoadDeck.Strip low, long rise) {
    return rise == 1 && !low.fixtureRow();
  }

  static Rational requested(RecordValue row, long fallback) {
    return row.has(UP) ? row.number(UP) : new Rational(fallback, 1);
  }

  /// Ask for the whole stack so even a positive raise can round down to the full base. Without a
  /// local kit, a peer or a draft can only reserve the written height.
  static Rational actual(
      @Nullable Element owner, Name paint, Rational up, StopSubject subject, Position start) {
    if (owner == null || up.denominator() == 1) {
      return up;
    }
    var kit = owner.kitOrDefault(RoadSurface.KIT);
    if (!kit.hasRole(paint)) {
      throw new Refusal(
          subject, start, "The kit " + kit.name().text() + " lacks the role " + paint.text() + ".");
    }

    var surface = kit.surfaces().contains(paint) ? kit.surface(paint) : kit.wholeSurface(paint);
    try {
      var stack = new Rational(Math.addExact(up.numerator(), up.denominator()), up.denominator());
      var height = surface.nearest(stack).actual();
      return new Rational(height.numerator() - height.denominator(), height.denominator());
    } catch (ArithmeticException | IllegalArgumentException outside) {
      throw new Refusal(
          subject,
          start,
          "The raise up for " + paint.text() + " exceeds the surface height range. Reduce up.");
    }
  }

  /// A replacement material must supply the very same top, including on a gap in a painted band.
  static BlockState top(Kit kit, Name role, Rational height, StopSubject subject, Position at) {
    if (height.denominator() == 1) {
      return kit.role(role);
    }
    var partial = new Rational(height.numerator() % height.denominator(), height.denominator());
    if (kit.surfaces().contains(role)) {
      for (var variant : kit.surface(role).variants()) {
        if (variant.height().equals(partial)) {
          return variant.block();
        }
      }
    }
    throw new Refusal(
        subject,
        at,
        "The kit "
            + kit.name().text()
            + " needs a "
            + text(partial)
            + " height for "
            + role.text()
            + ".");
  }

  /// Compare in exact half-block units. A difference within half a block takes no step, a rise up
  /// to one block takes one, and anything above that cannot be spanned by one intermediate tread.
  static int steps(Rational low, Rational high, long baseRise) {
    if (low.denominator() == 1 && high.denominator() == 1) {
      long rise = high.numerator() - low.numerator();
      if (rise > 2 || rise + baseRise > 1) {
        return 2;
      }
      return rise + baseRise > 0 ? 1 : 0;
    }
    var base = BigInteger.valueOf(low.denominator());
    var scale = BigInteger.valueOf(high.denominator());
    var unit = base.multiply(scale);
    var delta =
        BigInteger.valueOf(high.numerator())
            .multiply(base)
            .subtract(BigInteger.valueOf(low.numerator()).multiply(scale))
            .add(unit.multiply(BigInteger.valueOf(baseRise)));
    if (delta.compareTo(unit) > 0) {
      return 2;
    }
    return delta.shiftLeft(1).compareTo(unit) > 0 ? 1 : 0;
  }

  static boolean needsStep(Rational low, Rational high) {
    return steps(low, high, 0) > 0;
  }

  /// A one-block step admits exactly one intermediate height if both faces must be walkable.
  static Rational midpoint(Rational height, StopSubject subject, Position at) {
    var numerator =
        BigInteger.valueOf(height.numerator())
            .shiftLeft(1)
            .add(BigInteger.valueOf(height.denominator()));
    var denominator = BigInteger.valueOf(height.denominator()).shiftLeft(1);
    var divisor = numerator.gcd(denominator);
    try {
      return new Rational(
          numerator.divide(divisor).longValueExact(), denominator.divide(divisor).longValueExact());
    } catch (ArithmeticException outside) {
      throw new Refusal(
          subject, at, "The half-block step is outside the representable height range.");
    }
  }

  static String text(Rational height) {
    return height.denominator() == 1
        ? Long.toString(height.numerator())
        : height.numerator() + "/" + height.denominator();
  }
}
