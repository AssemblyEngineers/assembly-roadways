package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;

/// Fit interchange moves against the main roads' written decks. The input order is the order of
/// roads, with reverse carriageways after the two mains. The output follows moves order.
public final class InterchangeGeometry {
  private InterchangeGeometry() {}

  /// Keep the road at each warned junction and the fitted loop radii for the solve summary.
  record Plan(List<Turn> turns, Map<Name, Name> junctionWarnings, Map<Name, Long> loopRadii) {}

  /// An ordinary road's written corners and inner radii. The two summary values come from the
  /// fitted turns and station runs. A straight line has no tightest radius.
  public record Turn(
      Name name, List<Position> corners, List<Long> radii, long tightest, Rational steepest) {
    public Turn {
      corners = List.copyOf(corners);
      radii = List.copyOf(radii);
    }

    static Turn of(RoadDeck deck) {
      long tightest = Long.MAX_VALUE;
      var steepest = new Rational(0, 1);
      var corners = deck.corners();
      var stations = deck.cornerStations();
      for (int i = 1; i < corners.size(); i++) {
        long rise = Math.abs(corners.get(i).y() - corners.get(i - 1).y());
        long run = stations.get(i) - stations.get(i - 1);
        if (rise * steepest.denominator() > run * steepest.numerator()) {
          long divisor =
              java.math.BigInteger.valueOf(rise)
                  .gcd(java.math.BigInteger.valueOf(run))
                  .longValueExact();
          steepest = new Rational(rise / divisor, run / divisor);
        }
        if (i + 1 < corners.size() && RoadLine.turn(corners, i)) {
          tightest = Math.min(tightest, deck.radii().get(i));
        }
      }
      return new Turn(
          deck.name(), corners, deck.radii().subList(1, corners.size() - 1), tightest, steepest);
    }
  }

  /// A failed fit. The caller can put the stop on the named move and point to the obstruction.
  public static final class Stop extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient Name turn;
    private final transient Position at;
    private final long stations;
    private final Advice advice;

    enum Advice {
      STOP,
      EXTEND,
      SHORTEN
    }

    Stop(Name turn, Position at, String reason) {
      this(turn, at, reason, 0);
    }

    Stop(Name turn, Position at, String reason, long stations) {
      this(turn, at, reason, stations, Advice.STOP);
    }

    Stop(Name turn, Position at, String reason, Advice advice) {
      this(turn, at, reason, 0, advice);
    }

    private Stop(Name turn, Position at, String reason, long stations, Advice advice) {
      super("Turn " + turn.text() + " " + reason);
      this.advice = advice;
      this.stations = stations;
      this.turn = turn;
      this.at = at;
    }

    Stop(Stop original, String advice) {
      super(original.getMessage() + advice);
      turn = original.turn;
      at = original.at;
      stations = original.stations;
      this.advice = original.advice;
    }

    Advice advice() {
      return advice;
    }

    long stations() {
      return stations;
    }

    /// The move whose fit failed.
    public Name turn() {
      return turn;
    }

    /// A position on the obstructed approach or crossing.
    public Position at() {
      return at;
    }
  }

  /// The caller resolves the named roads, pattern, type, settings and assembly bounds. Each road
  /// supplies its full deck before meetings. No peer, follower, terrain or solution file is read.
  ///
  /// @throws Stop if the crossing, one of the moves or the combination of ramps cannot be laid
  public static List<Turn> plan(
      List<RoadDeck> roads,
      Position at,
      Element pattern,
      Element ramp,
      long width,
      boolean driveOnRight,
      int clearance,
      Box site) {
    return plan(roads, at, pattern, ramp, width, driveOnRight, clearance, site, new SavedTurns())
        .turns();
  }

  /// Fit the same turns with an interchange-wide loop radius. A loop's own radius takes precedence.
  ///
  /// @throws Stop if the crossing or the requested combination cannot be laid
  public static List<Turn> plan(
      List<RoadDeck> roads,
      Position at,
      Element pattern,
      Element ramp,
      long width,
      boolean driveOnRight,
      int clearance,
      Box site,
      long loopRadius) {
    return plan(
            roads,
            at,
            pattern,
            ramp,
            width,
            driveOnRight,
            clearance,
            site,
            new SavedTurns(),
            loopRadius)
        .turns();
  }

  /// Refit against current inputs, using prior lines only to identify the physical turns.
  static Plan plan(
      List<RoadDeck> roads,
      Position at,
      Element pattern,
      Element ramp,
      long width,
      boolean driveOnRight,
      int clearance,
      Box site,
      SavedTurns saved) {
    return plan(roads, at, pattern, ramp, width, driveOnRight, clearance, site, saved, null);
  }

  static Plan plan(
      List<RoadDeck> roads,
      Position at,
      Element pattern,
      Element ramp,
      long width,
      boolean driveOnRight,
      int clearance,
      Box site,
      SavedTurns saved,
      @Nullable Long loopRadius) {
    var rows = TurnMove.read(pattern, at, loopRadius);
    var first = rows.getFirst();
    TurnLimits limits;
    try {
      limits = new TurnLimits(ramp, width, clearance, site, first);
    } catch (Refusal fault) {
      throw first.stop(Objects.requireNonNull(fault.getMessage()));
    }
    try {
      return fit(roads, rows, limits, driveOnRight, clearance, saved);
    } catch (Stop failure) {
      var explained =
          new LoopAdvice(roads, rows, limits, driveOnRight, clearance, saved).explain(failure);
      if (roads.size() == 2 && rows.stream().noneMatch(TurnMove::near)) {
        TurnAdvice.check(roads, rows, limits, driveOnRight, clearance, site, saved, explained);
      }
      throw explained;
    }
  }

  static Plan fit(
      List<RoadDeck> roads,
      List<TurnMove> rows,
      TurnLimits limits,
      boolean driveOnRight,
      int clearance,
      SavedTurns saved) {
    var first = rows.getFirst();
    if (roads.size() > 2) {
      for (var row : rows) {
        if (row.near()) {
          throw row.stop(
              "needs two undivided roads for arrive = near. Use forward or backward to select the carriageways.");
        }
      }
    }
    try {
      var crossing = new InterchangeRoads(roads, first, driveOnRight ? 1 : -1, clearance);
      var moves = crossing.resolve(rows, saved);
      var shapes = new ArrayList<TurnShape>();
      for (var move : moves) {
        shapes.add(new TurnShape(move, crossing, limits, moves));
      }
      var plan = fit(shapes, crossing, limits, rows);
      saved.check(rows, plan.turns(), crossing, moves);
      crossing.remember(rows, moves, saved);
      return plan;
    } catch (Refusal fault) {
      throw first.stop(Objects.requireNonNull(fault.getMessage()));
    }
  }

  /// Give loops the inside of each quadrant. Fit a lower flyover before a higher one, then restore
  /// the type's order. A turn's name plays no part in its shape or priority.
  private static Plan fit(
      List<TurnShape> shapes, InterchangeRoads crossing, TurnLimits limits, List<TurnMove> rows) {
    var fitted = new ArrayList<TurnFit>();
    var order =
        Comparator.comparingInt((TurnShape shape) -> shape.move().form().ordinal())
            .thenComparingLong(shape -> shape.move().level())
            .thenComparingInt(shape -> {
              var row = rows.get(shape.move().index());
              return row.direction();
            });
    for (var shape : shapes.stream().sorted(order).toList()) {
      fitted.add(shape.fit(crossing, fitted));
    }
    fitted.sort(Comparator.comparingInt(fit -> fit.move().index()));
    var warnings = new LinkedHashMap<Name, Name>();
    var loopRadii = new LinkedHashMap<Name, Long>();
    for (var fit : fitted) {
      var move = fit.move();
      if (move.form() == TurnMove.Form.LOOP) {
        // The first inner corner is the lead. All central tangent bends share the next radius.
        loopRadii.put(move.name(), fit.deck().radii().get(2));
      }
      var approaches = crossing.approaches(move);
      if (move.junction() || approaches.getFirst().crossesTraffic(approaches.getLast())) {
        int second = move.from() == 0 ? fit.target() : fit.source();
        var road = crossing.roads().get(second);
        if (road.mergeOnly()) {
          warnings.put(move.name(), road.name());
        }
      }
    }
    return new Plan(fitted.stream().map(fit -> Turn.of(fit.deck())).toList(), warnings, loopRadii);
  }
}
