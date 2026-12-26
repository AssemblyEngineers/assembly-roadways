package roadways.authoring;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// The target's finished column records and the bare deck positions of participating peers.
/// Positions are at deck height before any strip raises. Peer entries carry no ownership decisions.
record RoadMeeting(List<Column> columns, Map<Name, List<Position>> peers) {
  /// One column of the target, including a loss to a peer.
  record Column(Position at, Name winner) {}
}
