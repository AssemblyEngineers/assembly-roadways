package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;

/// A corner can carry only a whole number of blocks. The sum of the individual runs' capacities can
/// therefore be smaller than the capacity of a single run of their combined length.
final class TurnProfile {
  private final TurnMove move;
  private final TurnLimits limits;
  private final List<Integer> stations;
  private final List<Position> corners;

  TurnProfile(TurnMove move, TurnLimits limits, List<Integer> stations, List<Position> corners) {
    this.move = move;
    this.limits = limits;
    this.stations = stations;
    this.corners = new ArrayList<>(corners);
  }

  List<Position> corners() {
    return List.copyOf(corners);
  }

  void hold(int first, int last, long height) {
    for (int i = first; i <= last; i++) {
      var point = corners.get(i);
      corners.set(i, new Position(point.x(), height, point.z()));
    }
  }

  /// Follow the even grade as closely as possible, reserving enough room to reach the next pin.
  void climb(int first, int last) {
    long from = corners.get(first).y();
    long to = corners.get(last).y();
    var change = BigInteger.valueOf(to).subtract(BigInteger.valueOf(from));
    if (change.signum() == 0) {
      hold(first, last, from);
      return;
    }
    if (limits.grade().numerator() == 0) {
      throw move.stop("needs a rise or fall of " + change.abs() + " blocks with max_grade 0.");
    }

    long[] capacity = new long[last - first + 1];
    for (int i = last; i > first; i--) {
      capacity[i - first - 1] = capacity[i - first] + limits.capacity(run(i - 1, i));
    }
    if (change.abs().compareTo(BigInteger.valueOf(capacity[0])) > 0) {
      throw shortfall(first, last, change.abs(), capacity[0]);
    }

    long rise = change.abs().longValueExact();
    long placed = 0;
    int length = run(first, last);
    for (int i = first + 1; i < last; i++) {
      long ideal = (rise * run(first, i) + length / 2) / length;
      long low = Math.max(placed, rise - capacity[i - first]);
      long high = placed + limits.capacity(run(i - 1, i));
      placed = Math.clamp(ideal, low, high);
      hold(i, i, from + change.signum() * placed);
    }
  }

  private int run(int first, int last) {
    return stations.get(last) - stations.get(first);
  }

  /// Report the least extension to one of the available runs, including its fractional remainder.
  private InterchangeGeometry.Stop shortfall(int first, int last, BigInteger rise, long total) {
    BigInteger missing = null;
    for (int i = first + 1; i <= last; i++) {
      int length = run(i - 1, i);
      var need = rise.subtract(BigInteger.valueOf(total - limits.capacity(length)));
      var required = limits.stationsFor(need).subtract(BigInteger.valueOf(length));
      missing = missing == null ? required : missing.min(required);
    }
    var stationsNeeded = Objects.requireNonNull(missing);
    return new InterchangeGeometry.Stop(
        move.name(),
        move.at(),
        "needs "
            + missing
            + (stationsNeeded.equals(BigInteger.ONE)
                ? " more station between corners "
                : " more stations between corners ")
            + (first + 1)
            + " and "
            + (last + 1)
            + " for max_grade "
            + limits.grade().numerator()
            + "/"
            + limits.grade().denominator()
            + ".",
        stationsNeeded.min(BigInteger.valueOf(1_048_576)).longValueExact());
  }
}
