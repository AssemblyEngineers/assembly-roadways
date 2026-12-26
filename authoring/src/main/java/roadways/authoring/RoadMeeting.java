package roadways.authoring;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// The target's finished column records and the bare deck positions of participating peers.
/// Positions are at deck height before any strip raises. Peer entries carry no ownership decisions.
/// Surfaces contain accepted non-air layers by writer and exact position for matching designs.
/// Guarded clears contain the exact predecessor of each finished clear, by position. Witnesses
/// describe earlier handovers.
record RoadMeeting(
    List<Column> columns,
    Map<Name, List<Position>> peers,
    Map<Name, Map<Position, BlockState>> surfaces,
    Map<Position, BlockState> guardedClears,
    Map<Position, Witness> witnesses,
    Map<Name, List<Position>> peerSteps) {
  /// A newly drawn meeting has no accepted layers, handover witnesses or prior steps.
  RoadMeeting(List<Column> columns, Map<Name, List<Position>> peers) {
    this(columns, peers, Map.of(), Map.of(), Map.of(), Map.of());
  }

  /// One column of the target, including a loss to a peer.
  record Column(Position at, Name winner) {}

  /// Verified prior history at one elevation. The writer, applied block and transfer group can be
  /// absent. A retired layer has a verified withdrawal. Builder answers come from the Engine.
  record Witness(
      Name keeper,
      Name writer,
      BlockState original,
      BlockState target,
      BlockState witnessed,
      BlockState applied,
      Name transferredFrom,
      Name successor,
      BlockState transferredState,
      boolean retired,
      Name observedBuilder,
      BlockState settled) {
    /// An observed builder belongs only to the exact witnessed or verified settled state.
    Witness(
        Name keeper,
        Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        BlockState applied,
        Name transferredFrom,
        Name successor,
        BlockState transferredState,
        boolean retired,
        Name observedBuilder) {
      this(
          keeper,
          writer,
          original,
          target,
          witnessed,
          applied,
          transferredFrom,
          successor,
          transferredState,
          retired,
          observedBuilder,
          null);
    }

    /// Without an observed builder there is no settled state to verify.
    Witness(
        Name keeper,
        Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        BlockState applied,
        Name transferredFrom,
        Name successor,
        BlockState transferredState,
        boolean retired) {
      this(
          keeper,
          writer,
          original,
          target,
          witnessed,
          applied,
          transferredFrom,
          successor,
          transferredState,
          retired,
          null);
    }
  }
}
