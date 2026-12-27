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

  /// A withdrawal releases the road's claims. Before an unapplied proposal can be revised, its
  /// exact guard must still describe the standing plant and the keeper's original.
  record PlantHistory(
      boolean withdrawn,
      Map<Position, BlockState> guards,
      Map<Position, BlockState> returnedPetals) {
    PlantHistory(boolean withdrawn, Map<Position, BlockState> guards) {
      this(withdrawn, guards, Map.of());
    }

    static PlantHistory of(SavedParticipant prior) {
      if (prior == null) {
        return new PlantHistory(false, Map.of());
      }
      return new PlantHistory(prior.removed(), plantGuards(prior.cells()), returnedPetals(prior));
    }

    /// A giving-back claim and its guarded restoration must describe the same complete patch.
    private static Map<Position, BlockState> returnedPetals(SavedParticipant prior) {
      if (!prior.removed()) {
        return Map.of();
      }
      var claims = new LinkedHashMap<Position, BlockState>();
      for (var claim : prior.claims()) {
        if (claim.holding() == 1 && RoadMaterials.petals(claim.original())) {
          claims.put(claim.at(), claim.original());
        }
      }
      var restored = new LinkedHashMap<Position, BlockState>();
      for (var cell : prior.cells()) {
        if (cell.action() == 2
            && cell.target().equals(claims.get(cell.at()))
            && cell.predecessor().equals(new BlockState("minecraft:air", Map.of()))) {
          restored.put(cell.at(), cell.target());
        }
      }
      return restored;
    }

    boolean permits(Position at, BlockState plant, RoadMeeting.Witness witness, Name road) {
      if (witness == null) {
        return withdrawn;
      }
      return witness.unbuiltBy(road)
          && plant.equals(witness.original())
          && plant.equals(guards.get(at));
    }
  }

  /// Include a plant under a new placement as well as a clear above the deck. Exclude restorations.
  static Map<Position, BlockState> plantGuards(List<RoadDetail.Cell> cells) {
    var guards = new LinkedHashMap<Position, BlockState>();
    for (var cell : cells) {
      if (cell.action() != 2 && RoadMaterials.growsOnSoil(cell.predecessor())) {
        guards.put(cell.at(), cell.predecessor());
      }
    }
    return guards;
  }

  /// A withdrawal over a former cut can return air while the fitted earthwork restores a plant.
  /// Keep the precise predecessor of each such restoration until the next capture settles it.
  static Map<Position, BlockState> airReturns(SavedParticipant prior) {
    var returns = new LinkedHashMap<Position, BlockState>();
    if (prior != null && prior.removed()) {
      for (var cell : prior.cells()) {
        if (cell.action() == 2 && cell.target().equals(new BlockState("minecraft:air", Map.of()))) {
          returns.put(cell.at(), cell.predecessor());
        }
      }
    }
    return returns;
  }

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
        history::savedSoil,
        history.plants(),
        plantGuards(cells));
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
