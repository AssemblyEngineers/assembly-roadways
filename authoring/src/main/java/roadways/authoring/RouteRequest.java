package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;
import urban_infrastructure.Solved;

/// Inputs fixed for one search. The same limits apply to both preferences and the straight line.
final class RouteRequest {
  static final Name THROUGH = new Name("through");
  static final Name TYPE = new Name("type");
  static final Name CHOICE = new Name("choice");
  static final Name SOLVED = new Name("solved");
  static final Name WIDTH = new Name("width");
  private static final Name AVOID = new Name("avoid");
  private static final Name BOX = new Name("box");
  static final int MAX_STATIONS = 8192;
  static final int MAX_COLUMNS = 262144;

  /// A stop with the affected request and the place that made it fail.
  static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient Stop stop;
    final boolean recoverable;

    Failure(Stop stop) {
      this(stop, false);
    }

    Failure(Stop stop, boolean recoverable) {
      super(stop.reason());
      this.stop = stop;
      this.recoverable = recoverable;
    }
  }

  final Element route;
  final Element type;
  final List<Position> points;
  final int width;
  final long radius;
  final Rational grade;
  final RoadSettings settings;
  final Box bounds;
  final List<Box> avoid = new ArrayList<>();
  final List<Box> protections;
  final Job job;
  final int length;
  private long work;

  RouteRequest(Problem problem, Job job) {
    this.job = job;
    poll();
    route = problem.element();
    bounds = problem.bounds();
    points = route.positions(THROUGH);
    length = checkPoints();
    type = problem.named(route.element(TYPE));
    var start = points.getFirst();
    radius = RoadLine.minimumRadius(type, start);
    grade = RoadLine.maximumGrade(type, start);
    long requested = route.integer(WIDTH);
    RoadStrips.read(route.name(), requested, type, start);
    long span =
        Math.max(bounds.max().x() - bounds.min().x(), bounds.max().z() - bounds.min().z()) + 1;
    if (requested > span) {
      throw fail(0, start, "the requested width exceeds the site's horizontal span");
    }
    if (requested > MAX_COLUMNS / (length + 1)) {
      throw fail(0, start, "the requested width exceeds the deck search limit");
    }
    width = Math.toIntExact(requested);
    settings = RoadSettings.read(problem);
    protections = problem.protections();
    if (route.has(AVOID)) {
      if (route.count(AVOID) > 64) {
        throw fail(0, start, "use at most 64 boxes in avoid");
      }
      for (int i = 0; i < route.count(AVOID); i++) {
        avoid.add(route.record(AVOID, i).box(BOX));
      }
    }
  }

  private int checkPoints() {
    if (points.size() < 2 || points.size() > 64) {
      throw new Failure(
          new Stop(
              "Give 2 to 64 points in through.", bounds, new StopSubject(route.name(), THROUGH)));
    }
    var seen = new HashSet<Position>();
    long total = 0;
    for (int i = 0; i < points.size(); i++) {
      var at = points.get(i);
      if (!inside(bounds, at.x(), at.y(), at.y(), at.z())) {
        throw fail(i, at, "the point lies outside the site");
      }
      if (at.x() < -Solved.MAX_COORDINATE
          || at.x() > Solved.MAX_COORDINATE
          || at.z() < -Solved.MAX_COORDINATE
          || at.z() > Solved.MAX_COORDINATE
          || at.y() < Solved.MIN_HEIGHT
          || at.y() > Solved.MAX_HEIGHT) {
        throw fail(i, at, "the point is outside the road's coordinate range");
      }
      if (!seen.add(GroundWire.column(at))) {
        throw fail(i, at, "another point uses the same column");
      }
      if (i > 0) {
        var prior = points.get(i - 1);
        total += Math.abs(at.x() - prior.x()) + Math.abs(at.z() - prior.z());
        if (total > 4096) {
          throw fail(i, at, "the 4,096-block search limit is reached. Split the route");
        }
      }
    }
    return Math.toIntExact(total);
  }

  /// Check the full vertical interval. Both faces of each exclusion are inclusive.
  @Nullable String exclusion(long x, long low, long high, long z) {
    if (!inside(bounds, x, low, high, z)) {
      return "the full deck or clearance leaves the site bounds";
    }
    for (int i = 0; i < avoid.size(); i++) {
      if (overlaps(avoid.get(i), x, low, high, z)) {
        return "the road enters box " + (i + 1) + " in avoid";
      }
    }
    for (var box : protections) {
      if (overlaps(box, x, low, high, z)) {
        return "the road enters a site protection";
      }
    }
    return null;
  }

  private static boolean inside(Box box, long x, long low, long high, long z) {
    return x >= box.min().x()
        && x <= box.max().x()
        && low >= box.min().y()
        && high <= box.max().y()
        && z >= box.min().z()
        && z <= box.max().z();
  }

  private static boolean overlaps(Box box, long x, long low, long high, long z) {
    return x >= box.min().x()
        && x <= box.max().x()
        && low <= box.max().y()
        && high >= box.min().y()
        && z >= box.min().z()
        && z <= box.max().z();
  }

  /// A partial search never produces a plan.
  void poll() {
    if (job.cancelled()) {
      throw new IllegalArgumentException("The route search was canceled.");
    }
  }

  void progress() {
    poll();
    job.progress(++work);
  }

  Failure fail(int index, Position at, String reason) {
    return failure(index, at, reason, false);
  }

  Failure blocked(int index, Position at, String reason) {
    return failure(index, at, reason, true);
  }

  /// A terrain limit ends the solve even when a different candidate might be buildable.
  Failure exhausted(int index, Box column, String reason) {
    return new Failure(stop(index, column, pointLabel(index) + " could not be checked. " + reason));
  }

  private Failure failure(int index, Position at, String reason, boolean recoverable) {
    String message =
        pointLabel(index)
            + " cannot be reached. "
            + reason
            + " at "
            + RoadDeck.Refusal.coordinates(at)
            + ".";
    return new Failure(stop(index, new Box(at, at), message), recoverable);
  }

  private String pointLabel(int index) {
    return "Point "
        + (index + 1)
        + " in through at "
        + RoadDeck.Refusal.coordinates(points.get(index));
  }

  private Stop stop(int index, Box place, String message) {
    return new Stop(message, place, new StopSubject(route.name(), THROUGH, index));
  }

  /// The accepted history survives a new search even when the points and type have changed.
  List<RoadPlan.Proposal> history()
      throws org.assemblyengine.extension.api.lowering.LoweringRefusal {
    if (!route.has(SOLVED)) {
      return List.of();
    }
    var saved = PlanWriter.read(route.dataFile(SOLVED));
    if (!saved.route() || !saved.owner().equals(route.name())) {
      throw new IllegalArgumentException(
          "Restore the last accepted plan for " + route.name().text() + ".");
    }
    return saved.proposals();
  }
}
