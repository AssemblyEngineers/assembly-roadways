package roadways.authoring;

import org.assemblyengine.extension.api.space.Position;

/// Continuous points and unit directions used to propose corners. The proposed positions are
/// rounded once. The road walk, not a length measured here, decides whether the line fits.
record TurnPoint(double x, double z) {
  static TurnPoint of(Position p) {
    return new TurnPoint(p.x(), p.z());
  }

  Position at(long y) {
    return new Position(Math.round(x), y, Math.round(z));
  }

  TurnPoint plus(TurnPoint direction, double length) {
    return new TurnPoint(x + direction.x * length, z + direction.z * length);
  }

  TurnPoint minus(TurnPoint other) {
    return new TurnPoint(x - other.x, z - other.z);
  }

  double dot(TurnPoint other) {
    return x * other.x + z * other.z;
  }

  double cross(TurnPoint other) {
    return x * other.z - z * other.x;
  }

  double length() {
    return StrictMath.hypot(x, z);
  }

  TurnPoint unit() {
    double length = length();
    return new TurnPoint(x / length, z / length);
  }

  TurnPoint right(int drive) {
    return new TurnPoint(-drive * z, drive * x);
  }

  TurnPoint rotate(double angle) {
    double sine = StrictMath.sin(angle);
    double cosine = StrictMath.cos(angle);
    return new TurnPoint(x * cosine - z * sine, z * cosine + x * sine);
  }

  /// Intersection of two tangent lines, each through a point and parallel to its direction.
  TurnPoint intersection(TurnPoint direction, TurnPoint other, TurnPoint along) {
    return plus(direction, other.minus(this).cross(along) / direction.cross(along));
  }
}
