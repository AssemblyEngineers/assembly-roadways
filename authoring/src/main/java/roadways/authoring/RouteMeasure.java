package roadways.authoring;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RouteSurface.Column;
import urban_infrastructure.Solved;

/// Actual walked distances and original-ground volumes. These values also supply the comparison
/// with the straight line and the later following-road review.
record RouteMeasure(
    RoadDeck deck,
    int length,
    int bridge,
    int tunnel,
    long cut,
    long fill,
    int edgeFlags,
    int wetStanding,
    long minimumWaterGap,
    long minimumBridgeGap,
    int turns,
    long travel,
    int starts,
    Fraction grade,
    int changes,
    List<Integer> support,
    String plantWarning) {

  /// A score is rational because grade changes and cut and fill per unit of width are fractional.
  record Fraction(BigInteger numerator, BigInteger denominator) implements Comparable<Fraction> {
    static final Fraction ZERO = of(0, 1);

    static Fraction of(long numerator, long denominator) {
      return new Fraction(BigInteger.valueOf(numerator), BigInteger.valueOf(denominator));
    }

    Fraction {
      var divisor = numerator.gcd(denominator);
      numerator = numerator.divide(divisor);
      denominator = denominator.divide(divisor);
    }

    Fraction add(Fraction other) {
      return new Fraction(
          numerator.multiply(other.denominator).add(other.numerator.multiply(denominator)),
          denominator.multiply(other.denominator));
    }

    Fraction multiply(long value) {
      return new Fraction(numerator.multiply(BigInteger.valueOf(value)), denominator);
    }

    String decimal(int places) {
      return new BigDecimal(numerator)
          .divide(new BigDecimal(denominator), places, RoundingMode.HALF_UP)
          .toPlainString();
    }

    @Override
    public int compareTo(Fraction other) {
      return numerator.multiply(other.denominator).compareTo(other.numerator.multiply(denominator));
    }
  }

  /// Price a deck only after measuring its true station spacing and the actual occupied columns.
  Fraction cost(RouteWeights weights) {
    long total =
        (long) length * RouteWeights.LENGTH
            + travel * weights.climb()
            + (long) bridge * weights.bridge()
            + (long) tunnel * weights.tunnel()
            + (long) turns * weights.turn()
            + (long) starts * weights.spanStart();
    long volume = cut * weights.cut() + fill * weights.fill();
    return Fraction.of(total, 1)
        .add(Fraction.of(volume, deck.width()))
        .add(Fraction.of((long) changes * weights.gradeChange(), 1));
  }

  String gradeText() {
    return grade.multiply(100).decimal(2) + "%";
  }

  /// The tightest turn determines how much room remains for a later edit.
  long tightest() {
    long radius = Long.MAX_VALUE;
    for (int i = 1; i < deck.corners().size() - 1; i++) {
      if (RoadLine.turn(deck.corners(), i)) {
        radius = Math.min(radius, deck.radii().get(i));
      }
    }
    return radius;
  }

  String curveText() {
    long radius = tightest();
    return radius == Long.MAX_VALUE
        ? "There are no turns."
        : "The tightest turn has radius " + radius + " blocks.";
  }

  /// A repeated fit can write different corners for the same walked deck. Show it only once.
  boolean sameRoad(RouteMeasure other) {
    return deck.stations().equals(other.deck.stations())
        && deck.columns().equals(other.deck.columns())
        && support.equals(other.support);
  }

  static RouteMeasure read(
      RouteRequest request, RouteSurface terrain, RouteEndpoints endpoints, RoadDeck deck) {
    var measure = new Measurement(request, terrain, endpoints, deck);
    measure.stations();
    measure.columns();
    return measure.finish();
  }

  /// A fit that fails a physical check may be replaced by a different fit of the same search.
  static final class Rejected extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient Position at;
    final int point;

    Rejected(Position at, String reason) {
      this(at, reason, -1);
    }

    Rejected(Position at, String reason, int point) {
      super(reason);
      this.at = at;
      this.point = point;
    }
  }

  private static final class Measurement {
    private final RouteRequest request;
    private final RouteSurface terrain;
    private final RouteEndpoints endpoints;
    private final RoadDeck deck;
    private final List<Integer> support = new ArrayList<>();
    private String plantWarning = "";
    private int bridge;
    private int tunnel;
    private int starts;
    private int edgeFlags;
    private int wetStanding;
    private long minimumWaterGap = Long.MAX_VALUE;
    private long minimumBridgeGap = Long.MAX_VALUE;
    private long cut;
    private long fill;

    Measurement(
        RouteRequest request, RouteSurface terrain, RouteEndpoints endpoints, RoadDeck deck) {
      this.request = request;
      this.terrain = terrain;
      this.endpoints = endpoints;
      this.deck = deck;
    }

    private void stations() {
      int prior = 0;
      int next = 0;
      for (var at : deck.stations()) {
        if (next < request.points.size() && at.equals(request.points.get(next))) {
          next++;
        }
        var ground = column(at);
        int kind = ground.support(at.y(), request.settings);
        if (kind != 0) {
          requireCarrierRoom(kind, ground);
        }
        if (!support.isEmpty()) {
          if (kind != 0 && prior != kind) {
            starts++;
          }
          if (kind == 1) {
            bridge++;
          } else if (kind == 2) {
            tunnel++;
          }
        }
        support.add(kind);
        if (support.size() > 1) {
          prior = kind;
        }
      }
      if (next != request.points.size()) {
        throw new Rejected(request.points.get(next), "the fitted walk misses this point", next);
      }
    }

    /// Keep the ordinary road's station and reason, but report the destination of this leg.
    private void requireCarrierRoom(int kind, Column ground) {
      int station = support.size();
      try {
        int code = ground.water() != RouteSurface.NONE ? 2 : roadSupport(kind);
        RoadGround.requireCarrierRoom(deck, station, code);
      } catch (RoadDeck.Refusal refused) {
        throw reject(
            refused.stop().box().min(), station, Objects.requireNonNull(refused.getMessage()));
      }
    }

    /// RoadGround reserves code 2 for water and code 3 for a tunnel.
    private static int roadSupport(int kind) {
      return kind == 2 ? 3 : kind;
    }

    private Column column(Position at) {
      var ground = survey(at, support.size());
      if (ground.water() != RouteSurface.NONE
          && at.y() < ground.bridgeFloor(request.clearOverWater, true)) {
        throw reject(at, support.size(), ground.waterRefusal(request.clearOverWater, true));
      }
      return ground;
    }

    private Column survey(Position at, int station) {
      try {
        return terrain.column((int) at.x(), (int) at.z());
      } catch (RouteTerrain.Exhausted exhausted) {
        throw exhausted.atPoint(request, pointFor(station));
      }
    }

    private Rejected reject(Position at, int station, String reason) {
      return new Rejected(at, reason, pointFor(station));
    }

    /// Map a finished station to the destination of its leg. At an exact anchor the anchor itself
    /// is the destination, including point one at the start.
    private int pointFor(int station) {
      for (int point = 0; point < request.points.size(); point++) {
        int anchor = deck.corners().indexOf(request.points.get(point));
        if (anchor >= 0 && deck.cornerStations().get(anchor) >= station) {
          return point;
        }
      }
      return request.points.size() - 1;
    }

    /// Preserve the railing's station even if a nearby waypoint is on the previous leg.
    private Set<Position> rails() {
      var codes = support.stream().map(Measurement::roadSupport).toList();
      try {
        return RoadRailings.exposedRails(deck, codes, endpoints.faces());
      } catch (RoadDeck.Refusal refused) {
        var at = refused.stop().box().min();
        for (var column : deck.columns()) {
          if (column.at().x() == at.x() && column.at().z() == at.z()) {
            throw reject(at, column.station(), Objects.requireNonNull(refused.getMessage()));
          }
        }
        throw refused;
      }
    }

    private void columns() {
      var rails = rails();
      int index = 0;
      for (var column : deck.columns()) {
        if ((index++ & 255) == 0) {
          request.progress();
        }
        var at = column.at();
        var ground = survey(at, column.station());
        int kind = support.get(column.station());
        if (ground.water() != RouteSurface.NONE) {
          checkWater(column, ground, kind);
        }
        long low = at.y();
        long top = column.top();
        if (!rails.isEmpty() && rails.contains(new Position(at.x(), top + 1, at.z()))) {
          top++;
          if (top > Solved.MAX_HEIGHT) {
            throw reject(at, column.station(), "the railing exceeds the host height range");
          }
        }
        long high = top + request.settings.clearance();
        if (kind == 0) {
          long pin = at.y() - 1;
          long bearing =
              ground.ground() == RouteSurface.NONE ? request.bounds.min().y() - 1 : ground.ground();
          low = Math.min(pin, bearing);
          high = Math.max(high, bearing);
          cut += Math.max(0, bearing - pin);
          fill += Math.max(0, pin - bearing);
          if (ground.support(at.y(), request.settings) != 0) {
            edgeFlags++;
          }
        }
        check(column, top, low, high);
      }
      endpoints.connections(deck, support, rails);
    }

    /// Standing edges still need a dry pin. Their fill may depend on a separate shoreline change.
    private void checkWater(RoadDeck.Column column, Column ground, int kind) {
      var at = column.at();
      long gap = at.y() - ground.water() - 1;
      minimumWaterGap = Math.min(minimumWaterGap, gap);
      if (kind == 1) {
        if (at.y() < ground.bridgeFloor(request.clearOverWater, false)) {
          throw reject(at, column.station(), ground.waterRefusal(request.clearOverWater, false));
        }
        minimumBridgeGap = Math.min(minimumBridgeGap, gap);
      } else if (at.y() <= ground.water()) {
        throw reject(at, column.station(), "the outer deck would be submerged in water");
      } else if (kind == 0) {
        wetStanding++;
      }
    }

    private void check(RoadDeck.Column column, long top, long low, long high) {
      var at = column.at();
      String reason = request.exclusion(at.x(), low, high, at.z());
      if (reason == null) {
        reason = endpoints.conflict(column, top);
      }
      if (reason != null) {
        throw reject(at, column.station(), reason);
      }
      try {
        String warning = terrain.checkDeck(column, support.get(column.station()), low, top, high);
        if (plantWarning.isEmpty()) {
          plantWarning = warning;
        }
      } catch (RouteTerrain.Exhausted exhausted) {
        throw exhausted.atPoint(request, pointFor(column.station()));
      } catch (RouteTerrain.Obstruction obstruction) {
        throw reject(
            obstruction.at, column.station(), Objects.requireNonNull(obstruction.getMessage()));
      }
    }

    private RouteMeasure finish() {
      var corners = deck.corners();
      var stations = deck.cornerStations();
      Fraction steepest = Fraction.ZERO;
      int changes = 0;
      Fraction prior = null;
      long travel = 0;
      int turns = 0;
      for (int i = 1; i < corners.size(); i++) {
        long rise = corners.get(i).y() - corners.get(i - 1).y();
        int run = stations.get(i) - stations.get(i - 1);
        var grade = Fraction.of(rise, run);
        var absolute = Fraction.of(Math.abs(rise), run);
        if (absolute.compareTo(steepest) > 0) {
          steepest = absolute;
        }
        if (prior != null) {
          if (!grade.equals(prior)) {
            changes++;
          }
          if (RoadLine.turn(corners, i - 1)) {
            turns++;
          }
        }
        travel += Math.abs(rise);
        prior = grade;
      }
      return new RouteMeasure(
          deck,
          support.size() - 1,
          bridge,
          tunnel,
          cut,
          fill,
          edgeFlags,
          wetStanding,
          minimumWaterGap,
          minimumBridgeGap,
          turns,
          travel,
          starts,
          steepest,
          changes,
          List.copyOf(support),
          plantWarning);
    }
  }
}
