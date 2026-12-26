package roadways.authoring;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The target's finished column records and the bare deck positions of participating peers.
/// Positions are at deck height before any strip raises. Peer entries carry no ownership decisions.
/// Surfaces contain accepted non-air layers by writer and exact position for matching designs.
/// Guarded clears contain the exact predecessor of each finished clear, by position.
record RoadMeeting(
    List<Column> columns,
    Map<Name, List<Position>> peers,
    Map<Name, Map<Position, BlockState>> surfaces,
    Map<Position, BlockState> guardedClears) {
  RoadMeeting(
      List<Column> columns,
      Map<Name, List<Position>> peers,
      Map<Name, Map<Position, BlockState>> surfaces) {
    this(columns, peers, surfaces, Map.of());
  }

  RoadMeeting(List<Column> columns, Map<Name, List<Position>> peers) {
    this(columns, peers, Map.of());
  }

  /// One column of the target, including a loss to a peer.
  record Column(Position at, Name winner) {}
}
