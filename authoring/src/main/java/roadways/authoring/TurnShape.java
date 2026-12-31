package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.TurnApproach.Mouth;
import roadways.authoring.TurnMove.Form;

/// Propose corners on the two chosen approaches. A direct connection stays outside any loops in its
/// quadrant. A flyover uses a separate, high middle run. A stem can carry the far end of a loop.
final class TurnShape {
  private final TurnMove move;
  private final TurnApproach from;
  private final TurnApproach to;
  private final TurnLimits limits;
  private final long radius;
  private final int drive;
  private final double run;
  private final boolean stagger;

  TurnShape(TurnMove move, InterchangeRoads roads, TurnLimits limits, List<TurnMove> moves) {
    this.move = move;
    this.limits = limits;
    var approaches = roads.approaches(move);
    from = approaches.getFirst();
    to = approaches.getLast();
    drive = roads.drive();
    stagger =
        move.form() == Form.OVER
            && moves.stream()
                .anyMatch(other ->
                    other.form() == Form.OVER
                        && other.level() == move.level()
                        && other.from() != move.from());
    radius = Math.max(limits.radius(), limits.width() / 2 + 1);
    run = Math.max(24, radius * 2);
    var requested = move.loopRadius();
    if (requested != null) {
      checkRadius(requested.blocks());
    }
    if (Math.abs(from.heading().cross(to.heading())) < 1e-6) {
      throw move.stop("needs distinct approaches at the crossing.");
    }
  }

  TurnMove move() {
    return move;
  }

  private void checkRadius(long requested) {
    if (requested < 1 || requested > RoadLine.MAX_RADIUS) {
      throw move.stop(
          "needs loop_radius between 1 and "
              + RoadLine.MAX_RADIUS
              + " blocks, got "
              + requested
              + ".");
    }
    if (requested < limits.radius()) {
      throw move.stop(
          "has loop_radius " + requested + " below the ramp's min_radius " + limits.radius() + ".");
    }
    if (requested < radius) {
      throw move.stop(
          "has loop_radius " + requested + " too small for ramp width " + limits.width() + ".");
    }
  }

  /// Try the first layout at the chosen approaches. A grade shortfall can be met by moving the
  /// mouths farther out or enlarging a single circuit.
  TurnFit fit(InterchangeRoads crossing, List<TurnFit> previous) {
    if (move.loopRadius() != null) {
      return fixedLoop(crossing, previous);
    }
    double extra = 0;
    boolean compact = move.form() == Form.LOOP;
    InterchangeGeometry.Stop shortfall = null;
    for (int attempt = 0; attempt < 8; attempt++) {
      try {
        return checked(crossing, previous, extra, compact);
      } catch (InterchangeGeometry.Stop failure) {
        if (move.form() == Form.LOOP && compact && failure.stations() == 0) {
          compact = false;
          continue;
        }
        if (failure.advice() == InterchangeGeometry.Stop.Advice.SHORTEN
            && !compact
            && move.form() != Form.LOOP
            && !previous.isEmpty()) {
          compact = true;
          continue;
        }
        if (failure.advice() == InterchangeGeometry.Stop.Advice.EXTEND) {
          shortfall = failure;
          extra += run;
          continue;
        }
        if (failure.stations() == 0) {
          throw shortfall == null ? failure : shortfall;
        }
        shortfall = failure;
        extra += Math.max(4, failure.stations()) / (move.form() == Form.LOOP ? 4.0 : 1.0);
      }
    }
    throw shortfall;
  }

  /// A fixed circuit can try both leads. A grade shortfall requires a different radius.
  private TurnFit fixedLoop(InterchangeRoads crossing, List<TurnFit> previous) {
    try {
      return checked(crossing, previous, 0, true);
    } catch (InterchangeGeometry.Stop failure) {
      if (failure.stations() > 0) {
        throw failure;
      }
      return checked(crossing, previous, 0, false);
    }
  }

  private TurnFit checked(
      InterchangeRoads crossing, List<TurnFit> previous, double extra, boolean compact) {
    var fit = candidate(previous, extra, compact);
    TurnFit.check(fit, crossing, previous, limits);
    return fit;
  }

  private TurnFit candidate(List<TurnFit> previous, double extra, boolean compact) {
    var path =
        switch (move.form()) {
          case DIRECT -> direct(previous, extra, compact);
          case LOOP -> loop(extra, compact);
          case OVER -> over(previous, extra, compact);
        };
    Long height = move.form() == Form.OVER ? height(previous) : null;
    var deck = path.lay(move, limits, height);
    return new TurnFit(
        move,
        from.index(),
        to.index(),
        deck,
        deck.cornerStations().get(path.leave()),
        deck.cornerStations().get(path.join()));
  }

  /// Hold the first and last corners beyond the parent decks to their parents' heights. A direct
  /// turn across the traffic direction uses an ordinary junction on the second road.
  private TurnPath direct(List<TurnFit> previous, double extra, boolean compact) {
    boolean crosses = from.crossesTraffic(to);
    boolean junction = crosses || move.junction();
    double distance = Math.max(4 * run + radius, 2 * run + 100);
    var source = from.heading();
    var target = to.heading();
    if (crosses && move.from() == 1) {
      source = source.rotate(Math.PI);
    } else if (crosses) {
      target = target.rotate(Math.PI);
    }
    double arc = StrictMath.acos(Math.clamp(-source.dot(target), -1.0, 1.0));
    var outward = target.plus(source, -1).unit();
    for (var prior : previous) {
      var loop = prior.move();
      if (loop.form() == Form.LOOP
          && loop.from() != move.from()
          && loop.depart() == move.arrive()
          && loop.arrive() == move.depart()) {
        distance = Math.max(distance, outside(prior, arc, outward));
      }
    }
    distance += extra;
    if (!compact) {
      distance = staggerMouths(previous, distance);
    }
    var corners = new ArrayList<Position>();
    corners.addAll(lead(from, to, distance, junction && move.from() == 1));
    corners.addAll(lead(to, from, distance, junction && move.from() == 0).reversed());
    return TurnPath.from(corners, 2, 3, radius);
  }

  /// Opposing ramps that share an arm need room for both leads. A lone turn can use either road as
  /// its source at the same distance.
  private double staggerMouths(List<TurnFit> previous, double distance) {
    for (var prior : previous) {
      if (prior.move().form() == Form.DIRECT && prior.move().from() != move.from()) {
        double depth = TurnPoint.of(prior.deck().corners().getLast()).minus(from.origin()).length();
        if (Math.abs(distance - depth) < 2 * run + limits.width()) {
          distance = depth + 2 * run + limits.width();
        }
      }
    }
    return distance;
  }

  /// Project the previous circuit onto the outside chord. A circuit in another quadrant does not
  /// enlarge this turn. The chord is shortened at both ends by the two tangent leads.
  private double outside(TurnFit prior, double arc, TurnPoint outward) {
    var center = from.origin().plus(to.origin().minus(from.origin()), 0.5);
    double extent = 0;
    for (var column : prior.deck().columns()) {
      extent = Math.max(extent, TurnPoint.of(column.at()).minus(center).dot(outward));
    }
    return 2 * run + (extent + limits.width() + 4) / StrictMath.cos(arc / 2);
  }

  /// Each lead runs from a driving column out to a free corner. The junction case approaches the
  /// crossroad at right angles and reaches the chosen lane across its width.
  private List<Position> lead(
      TurnApproach approach, TurnApproach opposite, double distance, boolean junction) {
    int direction = junction && from.crossesTraffic(to) ? -approach.end() : approach.end();
    var mouth = approach.mouth(distance, direction, radius);
    var along = mouth.direction();
    var out = along.right(drive);
    if (junction) {
      double sign = Math.signum(out.dot(opposite.heading())) * opposite.end();
      return lead(mouth, out, sign, 0);
    }
    return lead(mouth, along, -approach.end(), margin(approach));
  }

  private List<Position> lead(Mouth mouth, TurnPoint along, double sign, double offset) {
    var start = TurnPoint.of(mouth.at());
    var bend = start.plus(along, sign * run);
    var free = bend.plus(along, sign * run).plus(mouth.direction().right(drive), offset);
    return List.of(mouth.at(), bend.at(mouth.at().y()), free.at(mouth.at().y()));
  }

  private double margin(TurnApproach approach) {
    return approach.road().width() / 2 + limits.width() / 2 + 8;
  }

  /// The circle is tangent to the two offset roads. The major arc runs in the traffic direction.
  /// Use the intersections of its tangents as corners, leaving room for rounding and the band.
  private TurnPath loop(double extra, boolean compact) {
    var u = from.heading();
    var v = to.heading();
    double angle = StrictMath.atan2(u.cross(v) * drive, u.dot(v));
    if (angle >= 0) {
      throw move.stop("needs a loop in the opposite turning direction for this traffic side.");
    }

    double sweep = 2 * Math.PI + angle;
    double tangent = StrictMath.tan(-angle / 2);
    double lead = compact ? Math.max(radius * 1.5, limits.width() * 2) : run;
    var requested = move.loopRadius();
    double size =
        requested == null
            ? automaticSize(u, v, tangent, lead, compact, extra)
            : requested.blocks() + 10;
    var n = u.right(drive);
    var m = v.right(drive);
    var first = from.origin().plus(n, margin(from) + size);
    var second = to.origin().plus(m, margin(to) + size);
    var center = first.intersection(u, second, v);
    var entry = center.plus(n, -size);
    var exit = center.plus(m, -size);
    double depth = entry.minus(from.origin()).dot(u) - lead;
    if (depth < 0) {
      throw move.stop("needs " + (long) Math.ceil(-depth) + " more blocks for the loop approach.");
    }

    var start = from.mouth(depth, 1, radius);
    var end = loopEnd(exit, v, lead);
    var corners = new ArrayList<Position>();
    corners.add(start.at());
    corners.add(entry.at(start.at().y()));
    int pieces = (int) Math.ceil(sweep / (Math.PI / 2));
    double step = sweep / pieces;
    for (int i = 0; i < pieces; i++) {
      var tangentPoint = u.rotate(drive * step * i);
      var point =
          center
              .plus(tangentPoint.right(drive), -size)
              .plus(tangentPoint, size * StrictMath.tan(step / 2));
      corners.add(point.at(0));
    }
    int join = corners.size();
    corners.add(exit.at(end.at().y()));
    if (stem()) {
      corners.add(to.origin().plus(m, margin(to)).plus(v, run + 32).at(end.at().y()));
    }
    corners.add(end.at());
    var path = TurnPath.from(corners, 1, join, radius);
    var radii = new ArrayList<>(path.radii());
    // Leave room for the entrance and exit bends and for rounding the tangent intersections.
    long arcRadius =
        requested == null ? Math.max(radius, (long) Math.floor(size) - 10) : requested.blocks();
    for (int i = 1; i < join - 1; i++) {
      radii.set(i, arcRadius);
    }
    return new TurnPath(path.corners(), List.copyOf(radii), 1, join);
  }

  /// The automatic layout reserves space on the second road for the opposing departure.
  private double automaticSize(
      TurnPoint u, TurnPoint v, double tangent, double lead, boolean compact, double extra) {
    double reserve = Math.max(margin(from), margin(to)) / Math.abs(u.cross(v));
    double base =
        compact
            ? (lead + reserve) / tangent - Math.min(margin(from), margin(to))
            : (run + 32) / tangent;
    double size = Math.max(radius + 12, base) + extra;
    if (move.from() == 1) {
      size += limits.width() * 2 / tangent;
    }
    return size;
  }

  private boolean stem() {
    return to.available(-to.travel()) <= to.road().width() / 2;
  }

  /// At a terminal stem, extend the tangent beyond the through road before joining the stem.
  private Mouth loopEnd(TurnPoint exit, TurnPoint direction, double lead) {
    if (stem()) {
      return to.mouth(2 * run + 32, 1, radius);
    }
    double depth = to.origin().minus(exit).dot(direction) - lead;
    if (depth < 0) {
      throw move.stop("needs " + (long) Math.ceil(-depth) + " more blocks for the loop arrival.");
    }
    return to.mouth(depth, -1, radius);
  }

  /// Two inner corners hold the flyover level through the crossing. The shorter tangent leads
  /// remain at the parent heights. The higher crossing takes its own grade on both sides.
  private TurnPath over(List<TurnFit> previous, double extra, boolean compact) {
    double distance = Math.max(360, 10 * run) + extra;
    if (stagger) {
      return sweep(distance);
    }
    // Give the two through roads' opposing departures and arrivals distinct mouths.
    if (!compact
        && previous.stream()
            .anyMatch(
                prior -> prior.move().form() == Form.OVER && prior.move().from() != move.from())) {
      distance += 2 * run;
    }
    var start = lead(from, to, distance, false);
    var end = lead(to, from, distance, false);
    var center = from.origin().plus(to.origin().minus(from.origin()), 0.5);
    var across = from.heading().plus(to.heading(), 1).unit();
    var side = from.heading().plus(to.heading(), -1).unit();
    center = center.plus(side, -limits.width() * 2);
    var corners = new ArrayList<>(start);
    corners.add(center.plus(across, -distance / 5).at(0));
    corners.add(center.plus(across, distance / 5).at(0));
    corners.addAll(end.reversed());
    return TurnPath.from(corners, 2, 5, radius);
  }

  /// When adjacent flyovers share a level, stagger the mouths and sweep across the quadrant between
  /// them. The incoming ramp crosses the parent before reaching the neighboring mouth.
  private TurnPath sweep(double distance) {
    var start = lead(from, to, 2.5 * distance, false);
    var end = lead(to, from, distance, false);
    var corners = new ArrayList<>(start);
    var first = TurnPoint.of(start.getLast()).plus(from.heading(), distance * 0.60);
    var last = TurnPoint.of(end.getLast()).plus(to.heading(), -distance * 0.50);
    corners.add(first.at(0));
    corners.add(last.at(0));
    corners.addAll(end.reversed());
    return TurnPath.from(corners, 2, 5, radius);
  }

  private long height(List<TurnFit> previous) {
    long highest =
        Math.max(
            from.road().stations().get(from.crossing()).y(),
            to.road().stations().get(to.crossing()).y());
    for (var prior : previous) {
      if (prior.move().level() < move.level()) {
        highest =
            Math.max(
                highest,
                prior.deck().columns().stream()
                    .mapToLong(RoadDeck.Column::top)
                    .max()
                    .orElseThrow());
      }
    }
    return highest + limits.clearance() + (stagger ? 4 : 2);
  }
}
