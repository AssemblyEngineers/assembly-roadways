package roadways.authoring;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;

/// Supply the independent check with the accepted column table, peer positions and exact prior
/// states. Even a withdrawal needs witnesses for every restoration.
final class RoadEvidence {
  private RoadEvidence() {}

  static RoadMeeting meeting(
      List<RoadMeeting.Column> columns,
      List<RoadDetail.Cell> cells,
      RoadMeetings meetings,
      RoadHistory history,
      List<Element> types,
      RoadHandover handover) {
    var peers = new LinkedHashMap<Name, List<Position>>();
    var steps = new LinkedHashMap<Name, List<Position>>();
    for (var peer : meetings.others()) {
      peers.put(peer.name(), peer.columns().stream().map(RoadDeck.Column::at).toList());
      steps.put(
          peer.name(), peer.columns().stream().flatMap(column -> column.step().stream()).toList());
    }
    return new RoadMeeting(
        columns,
        peers,
        history.surfaces(peers.keySet(), types),
        guardedClears(cells),
        handover.reviewWitnesses(),
        steps,
        history.acceptedClears(),
        history::savedSoil);
  }

  /// Lowering omits guards. Retain the exact predecessor of each clear in the saved answer so the
  /// independent check can verify vegetation above a neighboring surface.
  static Map<Position, BlockState> guardedClears(List<RoadDetail.Cell> cells) {
    var clears = new LinkedHashMap<Position, BlockState>();
    for (var cell : cells) {
      if (cell.action() == 1
          && cell.role().equals("clear")
          && cell.target().block().equals("minecraft:air")) {
        clears.put(cell.at(), cell.predecessor());
      }
    }
    return clears;
  }
}
