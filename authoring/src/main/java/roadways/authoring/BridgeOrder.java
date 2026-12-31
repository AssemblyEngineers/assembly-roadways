package roadways.authoring;

import java.util.BitSet;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Order adjoining carriers by design. The road that continues through a shared lead takes
/// precedence over the road that departs from it. A tie needs the builder's decision.
final class BridgeOrder {
  private BridgeOrder() {}

  /// Both roads must pass through the whole contact on straight legs. A contact at an end or a bend
  /// can be an adjoining approach even if the roads turn at right angles.
  static boolean perpendicularCrossing(
      RoadDeck first, BitSet here, RoadDeck second, BitSet there, int start, int end) {
    if (here.get(start) || here.get(end)) {
      return false;
    }
    int i = throughLeg(first, here);
    int j = throughLeg(second, there);
    if (i < 0 || j < 0) {
      return false;
    }
    var a = first.corners().get(i - 1);
    var b = first.corners().get(i);
    var c = second.corners().get(j - 1);
    var d = second.corners().get(j);
    return (b.x() - a.x()) * (d.x() - c.x()) + (b.z() - a.z()) * (d.z() - c.z()) == 0;
  }

  private static int throughLeg(RoadDeck road, BitSet contact) {
    int first = contact.nextSetBit(0);
    int last = contact.length() - 1;
    var stations = road.cornerStations();
    for (int i = 1; i < stations.size(); i++) {
      if (stations.get(i - 1) < first && last < stations.get(i)) {
        return i;
      }
    }
    return -1;
  }

  /// A positive result puts the first road ahead of the second.
  static int compare(RoadDeck first, BitSet here, RoadDeck second, BitSet there) {
    int rank = Long.compare(first.rank(), second.rank());
    if (rank != 0) {
      return rank;
    }

    int order = 0;
    for (boolean reverseFirst : List.of(false, true)) {
      var a = Lead.of(first, reverseFirst);
      if (!a.touches(here)) {
        continue;
      }
      for (boolean reverseSecond : List.of(false, true)) {
        var b = Lead.of(second, reverseSecond);
        if (!b.touches(there)) {
          continue;
        }
        int departure = a.compare(b);
        if (departure != 0 && order != 0 && departure != order) {
          return 0;
        }
        if (departure != 0) {
          order = departure;
        }
      }
    }
    return order;
  }

  /// The first straight run from an end, ignoring intermediate changes of grade.
  private record Lead(Position start, Position end, Position exit, int first, int last) {
    static Lead of(RoadDeck road, boolean reverse) {
      var corners = reverse ? road.corners().reversed() : road.corners();
      var stations = reverse ? road.cornerStations().reversed() : road.cornerStations();
      int i = 1;
      while (i < corners.size() - 1 && !RoadLine.turn(corners, i)) {
        i++;
      }
      int from = stations.getFirst();
      int to = stations.get(i);
      return new Lead(
          corners.getFirst(),
          corners.get(i),
          corners.get(Math.min(i + 1, corners.size() - 1)),
          Math.min(from, to),
          Math.max(from, to));
    }

    /// A single face at a crossing cannot establish a common approach.
    boolean touches(BitSet shared) {
      int at = shared.nextSetBit(first);
      if (at < 0 || at >= last) {
        return false;
      }
      int next = shared.nextSetBit(at + 1);
      return next >= 0 && next <= last;
    }

    /// Work in the direction of the common lead. The outer line departs if it turns farther toward
    /// its own side of the pair. A straight continuation has no turn.
    int compare(Lead other) {
      long dx = end.x() - start.x();
      long dz = end.z() - start.z();
      long ox = other.end.x() - other.start.x();
      long oz = other.end.z() - other.start.z();
      if (dx * oz != dz * ox || dx * ox + dz * oz <= 0) {
        return 0;
      }

      long side = dx * (other.start.z() - start.z()) - dz * (other.start.x() - start.x());
      double a = turn(dx, dz);
      double b = other.turn(dx, dz);
      if (a == 0 || b == 0) {
        return Double.compare(Math.abs(b), Math.abs(a));
      }
      if (Math.signum(a) != Math.signum(b)) {
        return 0;
      }
      // Compare places along the shared direction, independent of where either line starts.
      // The ramp that leaves later names the one that already left.
      long split = dx * (end.x() - other.end.x()) + dz * (end.z() - other.end.z());
      if (split != 0) {
        return -Long.signum(split);
      }
      if (side == 0) {
        return 0;
      }
      // A converging pair has no departure order. Reversing the question reverses the
      // side and the angular difference together, so test divergence before choosing.
      if (Long.signum(side) != Double.compare(b, a)) {
        return 0;
      }
      return Double.compare(Math.abs(b), Math.abs(a));
    }

    /// The direction of the first departing leg relative to the lead.
    private double turn(long dx, long dz) {
      long x = exit.x() - end.x();
      long z = exit.z() - end.z();
      return Math.atan2(dx * z - dz * x, dx * x + dz * z);
    }
  }
}
