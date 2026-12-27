package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Fit both ways to each search, preserving the exact points between legs. Every candidate is
/// checked on the actual road geometry before being compared with the direct line.
final class RouteFit {
  private final RouteRequest request;
  private final RouteSurface terrain;
  private final RouteEndpoints endpoints;
  private final List<Long> radii = new ArrayList<>();
  private RouteRequest.Failure failure;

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
  RouteMeasure direct() {
    return fit(request.points);
  }

  RouteRequest.Failure failure() {
    return failure;
  }

  RouteMeasure best(List<List<Position>> legs, RouteWeights weights, RouteMeasure direct) {
    var chords = fit(corners(legs, true));
    var runs = fit(corners(legs, false));
    var fitted = better(chords, runs, weights);
    if (chords != null
        && runs != null
        && widest(chords) > widest(runs)
        && chords.cost(weights).multiply(100).compareTo(runs.cost(weights).multiply(101)) <= 0) {
      fitted = chords;
    }
    return better(fitted, direct, weights);
  }

  /// Reuse the first candidate on a complete tie, keeping chord fit ahead of runs and direct.
  private static RouteMeasure better(
      RouteMeasure first, RouteMeasure second, RouteWeights weights) {
    if (first == null || second == null) {
      return first == null ? second : first;
    }
    int order = first.cost(weights).compareTo(second.cost(weights));
    if (order == 0) {
      order = Long.compare(widest(second), widest(first));
    }
    if (order == 0) {
      order = Integer.compare(first.deck().corners().size(), second.deck().corners().size());
    }
    return order <= 0 ? first : second;
  }

  private static long widest(RouteMeasure measure) {
    long widest = 0;
    for (long radius : measure.deck().radii()) {
      widest = Math.max(widest, radius);
    }
    return widest;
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
      long prior = leg.get(i).y() - leg.get(i - 1).y();
      long next = leg.get(i + 1).y() - leg.get(i).y();
      if (prior != next || RoadLine.turn(leg, i)) {
        result.add(leg.get(i));
      }
    }
    result.add(leg.getLast());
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

  private RouteMeasure fit(List<Position> corners) {
    for (long radius : radii) {
      request.progress();
      var inner = radii(corners, radius);
      try {
        return check(corners, inner);
      } catch (RoadDeck.Refusal bad) {
        rejected(bad.stop().box().min(), bad.getMessage());
      } catch (RouteMeasure.Rejected bad) {
        rejected(bad.at, bad.getMessage());
      } catch (IllegalArgumentException bad) {
        rejected(corners.getLast(), bad.getMessage());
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
    var deck = RoadDeck.proposed(request.route.name(), request.width, request.type, corners, inner);
    deck.requireWithin(request.bounds);
    RoadSurface.validateMarks(request.type, deck);
    if (deck.columns().size() > RouteRequest.MAX_COLUMNS
        || deck.stations().size() > RouteRequest.MAX_STATIONS) {
      throw new RouteMeasure.Rejected(
          corners.getLast(), "the fitted deck exceeds the search limits");
    }
    return RouteMeasure.read(request, terrain, endpoints, deck);
  }

  private void rejected(Position at, String reason) {
    int closest = 1;
    long distance = Long.MAX_VALUE;
    for (int i = 1; i < request.points.size(); i++) {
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
