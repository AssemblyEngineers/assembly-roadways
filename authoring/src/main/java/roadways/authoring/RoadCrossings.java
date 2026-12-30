package roadways.authoring;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// Shared columns at different heights. Keep each road's own station numbers since the bridge
/// belongs to the upper road and the tunnel belongs to the lower one.
record RoadCrossings(Element upper, Element lower, BitSet upperStations, BitSet lowerStations) {
  private static final Name ROAD = new Name("road");

  /// Use the edited target for geometry and the worker's actual peers for design questions.
  static List<RoadCrossings> read(Problem problem, Element target, RoadMeetings meetings) {
    var crossings = new ArrayList<RoadCrossings>();
    var deck = meetings.deck();
    if (deck == null || meetings.others().isEmpty()) {
      return crossings;
    }
    var own = new HashMap<Position, RoadDeck.Column>();
    for (var column : deck.fullColumns()) {
      own.put(GroundWire.column(column.at()), column);
    }
    for (var peer :
        meetings.others().stream()
            .sorted(Comparator.comparing(road -> road.name().text()))
            .toList()) {
      var targetAbove = new BitSet();
      var targetBelow = new BitSet();
      var peerAbove = new BitSet();
      var peerBelow = new BitSet();
      for (var column : peer.fullColumns()) {
        var here = own.get(GroundWire.column(column.at()));
        if (here == null) {
          continue;
        }
        long difference = column.at().y() - here.at().y();
        if (difference < -1) {
          targetAbove.set(here.station());
          peerBelow.set(column.station());
        } else if (difference > 1) {
          targetBelow.set(here.station());
          peerAbove.set(column.station());
        }
      }
      if (targetAbove.isEmpty() && targetBelow.isEmpty()) {
        continue;
      }
      var other = problem.peer(ROAD, peer.name()).orElseThrow();
      if (!peerAbove.isEmpty()) {
        crossings.add(new RoadCrossings(other, target, peerAbove, targetBelow));
      }
      if (!peerBelow.isEmpty()) {
        crossings.add(new RoadCrossings(target, other, targetAbove, peerBelow));
      }
    }
    return List.copyOf(crossings);
  }
}
