package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Fit both ways to each search, preserving the exact points between legs. Every candidate is
/// checked on the actual road geometry before being compared with the direct line.
final class RouteFit {
  // The nearest-station search visits square rings around every deck column. Budget the
  // entire fit before entering the geometry library, where polling cannot interrupt a ring.
  private static final long MAX_RING_WORK = 268435456;
  private final RouteRequest request;
  private final RouteSurface terrain;
  private final RouteEndpoints endpoints;
  private final List<Long> radii = new ArrayList<>();
  private RouteRequest.@Nullable Failure failure;
  private @Nullable RouteMeasure rounded;

  RouteFit(RouteRequest request, RouteSurface terrain, RouteEndpoints endpoints) {
    this.request = request;
    this.terrain = terrain;
    this.endpoints = endpoints;
    for (long radius : List.of(24L, 16L, 12L, 8L, 6L)) {
      if (radius > request.radius) {
        radii.add(radius);
      }
    }
    radii.add(request.radius);
  }

  /// The direct baseline is only eligible when it meets the same limits as a found line.
  @Nullable RouteMeasure direct() {
    var straight = fit(request.points);
    if (straight == null && request.radius > 0 && request.points.size() > 2) {
      var reason = failure;
      rounded = aroundAnchors();
      failure = reason;
    }
    return straight;
  }

  /// A rounded approach is independently measured and may survive a failed grid leg.
  @Nullable RouteMeasure fallback(@Nullable RouteMeasure straight, RouteWeights weights) {
    return better(rounded, straight, weights);
  }

  RouteRequest.Failure failure() {
    return Objects.requireNonNull(failure);
  }

  @Nullable RouteMeasure best(
      List<List<Position>> legs, RouteWeights weights, @Nullable RouteMeasure direct) {
    var chords = fit(corners(legs, true));
    var runs = fit(corners(legs, false));
    var fitted = better(chords, runs, weights);
    if (chords != null
        && runs != null
        && gentler(chords, runs)
        && chords.cost(weights).multiply(100).compareTo(runs.cost(weights).multiply(101)) <= 0) {
      fitted = chords;
    }
    return better(better(fitted, rounded, weights), direct, weights);
  }

  /// On a right-angle change of direction, pass straight through the exact anchor on the diagonal.
  /// Round the approach and departure outside the anchor, at the same elevation.
  private @Nullable RouteMeasure aroundAnchors() {
    for (long radius : radii) {
      if (radius == 0 || radius > request.length / 4) {
        continue;
      }
      var points = new ArrayList<Position>();
      points.add(request.points.getFirst());
      for (int i = 1; i < request.points.size() - 1; i++) {
        var p = request.points.get(i);
        if (RoadLine.turn(request.points, i)) {
          approach(points, request.points.get(i - 1), p, request.points.get(i + 1), radius);
        } else {
          points.add(p);
        }
      }
      points.add(request.points.getLast());
      if (points.size() > request.points.size()) {
        var candidate = fit(points);
        if (candidate != null) {
          return candidate;
        }
      }
    }
    return null;
  }

  private static void approach(List<Position> points, Position a, Position p, Position b, long d) {
    long ax = Long.signum(p.x() - a.x());
    long az = Long.signum(p.z() - a.z());
    long bx = Long.signum(b.x() - p.x());
    long bz = Long.signum(b.z() - p.z());
    if (ax * bx + az * bz != 0
        || Math.abs(ax) + Math.abs(az) != 1
        || Math.abs(bx) + Math.abs(bz) != 1) {
      points.add(p);
      return;
    }
    points.add(new Position(p.x() - 2 * d * ax, p.y(), p.z() - 2 * d * az));
    points.add(new Position(p.x() - d * (ax + bx), p.y(), p.z() - d * (az + bz)));
    points.add(p);
    points.add(new Position(p.x() + d * (ax + bx), p.y(), p.z() + d * (az + bz)));
    points.add(new Position(p.x() + 2 * d * bx, p.y(), p.z() + 2 * d * bz));
  }

  /// Reuse the first candidate on a complete tie, keeping chord fit ahead of runs and direct.
  private static @Nullable RouteMeasure better(
      @Nullable RouteMeasure first, @Nullable RouteMeasure second, RouteWeights weights) {
    if (first == null || second == null) {
      return first == null ? second : first;
    }
    int order = first.cost(weights).compareTo(second.cost(weights));
    if (order == 0) {
      order = Long.compare(second.tightest(), first.tightest());
    }
    if (order == 0) {
      order = Integer.compare(first.deck().corners().size(), second.deck().corners().size());
    }
    return order <= 0 ? first : second;
  }

  /// Favor the least demanding curve, then the smaller set of handles on equally gentle lines.
  private static boolean gentler(RouteMeasure chords, RouteMeasure runs) {
    return chords.tightest() > runs.tightest()
        || chords.tightest() == runs.tightest()
            && chords.deck().corners().size() < runs.deck().corners().size();
  }

  private List<Position> corners(List<List<Position>> legs, boolean chords) {
    var result = new ArrayList<Position>();
    result.add(request.points.getFirst());
    for (var leg : legs) {
      if (chords) {
        chords(leg, result);
      } else {
        runs(leg, result);
      }
    }
    return result;
  }

  private static void runs(List<Position> leg, List<Position> result) {
    for (int i = 1; i < leg.size() - 1; i++) {
      var a = leg.get(i - 1);
      var b = leg.get(i);
      var c = leg.get(i + 1);
      long prior = (b.y() - a.y()) * distance(b, c);
      long next = (c.y() - b.y()) * distance(a, b);
      if (prior != next || RoadLine.turn(leg, i)) {
        result.add(leg.get(i));
      }
    }
    result.add(leg.getLast());
  }

  private static long distance(Position a, Position b) {
    return Math.abs(b.x() - a.x()) + Math.abs(b.z() - a.z());
  }

  /// Find the farthest anchor that stays within the trial tolerances along the major axis.
  private void chords(List<Position> leg, List<Position> result) {
    var start = leg.getFirst();
    var end = leg.getLast();
    boolean alongX = Math.abs(end.x() - start.x()) >= Math.abs(end.z() - start.z());
    int last = leg.size() - 1;
    int from = 0;
    while (from < last) {
      request.poll();
      int to = last;
      while (to > from + 1 && !fits(leg, from, to, alongX)) {
        to--;
      }
      result.add(leg.get(to));
      from = to;
    }
  }

  private boolean fits(List<Position> leg, int from, int to, boolean alongX) {
    var a = leg.get(from);
    var b = leg.get(to);
    long run = Math.abs(alongX ? b.x() - a.x() : b.z() - a.z());
    long across = alongX ? b.z() - a.z() : b.x() - a.x();
    long rise = b.y() - a.y();
    var allowed =
        BigInteger.valueOf(request.grade.numerator())
            .multiply(BigInteger.valueOf(run + Math.abs(across)));
    if (BigInteger.valueOf(request.grade.denominator())
            .multiply(BigInteger.valueOf(Math.abs(rise)))
            .compareTo(allowed)
        > 0) {
      return false;
    }
    for (int i = from + 1; i < to; i++) {
      Position at = leg.get(i);
      long distance = Math.abs(alongX ? at.x() - a.x() : at.z() - a.z());
      long side = alongX ? at.z() - a.z() : at.x() - a.x();
      if (Math.abs(side * run - across * distance) > 3 * run
          || 4 * Math.abs((at.y() - a.y()) * run - rise * distance) > 5 * run) {
        return false;
      }
    }
    return true;
  }

  private @Nullable RouteMeasure fit(List<Position> corners) {
    for (long radius : radii) {
      request.progress();
      var inner = radii(corners, radius);
      try {
        return check(corners, inner);
      } catch (RoadDeck.Refusal bad) {
        rejected(bad.stop().box().min(), Objects.requireNonNull(bad.getMessage()));
      } catch (RouteMeasure.Rejected bad) {
        if (bad.point >= 0) {
          failure =
              request.fail(
                  bad.point,
                  bad.at,
                  "the fitted road failed because " + Objects.requireNonNull(bad.getMessage()));
        } else {
          rejected(bad.at, Objects.requireNonNull(bad.getMessage()));
        }
      } catch (IllegalArgumentException bad) {
        rejected(corners.getLast(), Objects.requireNonNull(bad.getMessage()));
      }
      if (!inner.contains(radius) || radius == 0) {
        break;
      }
    }
    return null;
  }

  private List<Long> radii(List<Position> corners, long radius) {
    var inner = new ArrayList<Long>();
    for (int i = 1; i < corners.size() - 1; i++) {
      boolean turn = RoadLine.turn(corners, i);
      inner.add(turn && !request.points.contains(corners.get(i)) ? radius : 0L);
    }
    return inner;
  }

  private RouteMeasure check(List<Position> corners, List<Long> inner) {
    long length = 1;
    for (int i = 1; i < corners.size(); i++) {
      var a = corners.get(i - 1);
      var b = corners.get(i);
      length += Math.abs(b.x() - a.x()) + Math.abs(b.z() - a.z());
      if (length > RouteRequest.MAX_STATIONS || length * request.width > RouteRequest.MAX_COLUMNS) {
        throw new RouteMeasure.Rejected(
            b, "the fitted deck exceeds the station or column limit. Split the route");
      }
    }
    long ringWork = length * request.width * request.width * request.width;
    if (ringWork > MAX_RING_WORK) {
      throw new RouteMeasure.Rejected(
          corners.getLast(),
          "the width and length exceed the deck fitting limit. Narrow the road or split the route");
    }
    request.poll();
    var deck = RoadDeck.proposed(request.route.name(), request.width, request.type, corners, inner);
    RoadSolver.requireBuildable(deck, request.type, request.bounds);
    if (deck.columns().size() > RouteRequest.MAX_COLUMNS
        || deck.stations().size() > RouteRequest.MAX_STATIONS) {
      throw new RouteMeasure.Rejected(
          corners.getLast(), "the fitted deck exceeds the search limits");
    }
    var tapered = endpoints.taper(deck);
    if (tapered != deck) {
      tapered.requireWithin(request.bounds);
    }
    return RouteMeasure.read(request, terrain, endpoints, tapered);
  }

  private void rejected(Position at, String reason) {
    int closest = 0;
    long distance = Long.MAX_VALUE;
    for (int i = 0; i < request.points.size(); i++) {
      var point = request.points.get(i);
      long candidate = Math.abs(point.x() - at.x()) + Math.abs(point.z() - at.z());
      if (candidate < distance) {
        closest = i;
        distance = candidate;
      }
    }
    failure = request.fail(closest, at, "the fitted road failed because " + reason);
  }
}
