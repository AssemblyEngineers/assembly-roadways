package roadways.authoring;

import earthworks.authoring.NaturalGround;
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

  /// A verified giving-back write can be superseded when the fitted earthwork takes its fill away.
  record Restoration(BlockState original, BlockState predecessor) {
    /// The fitted earthwork returned a plant where the road had given back original air.
    boolean matchesAir(RoadMeeting.Witness witness, Name road) {
      return witness != null
          && original.equals(witness.original())
          && witness.returnedAirBy(road, predecessor);
    }

    boolean matchesSoil(RoadMeeting.Witness witness, Name road, NaturalGround ground) {
      return witness != null
          && witness.restoredBy(road)
          && witness.original().equals(original)
          && witness.witnessed().equals(predecessor)
          && ground.kindOf(original) == NaturalGround.Kind.SOIL
          && RoadCheck.waterLevel(original) == null
          && RoadMaterials.bearsLane(predecessor)
          && RoadCheck.waterLevel(predecessor) == null;
    }
  }

  /// Keep both sides of a released soil claim for the independent check of the new placement.
  record SoilRelease(
      Restoration returned, RoadMeeting.Witness witness, BlockState guard, BlockState target) {}

  /// A withdrawal releases the road's claims. Before an unapplied proposal can be revised, its
  /// exact guard must still describe the standing plant and the keeper's original.
  record PlantHistory(
      boolean withdrawn,
      Map<Position, BlockState> guards,
      Map<Position, BlockState> returnedPetals) {
    PlantHistory(boolean withdrawn, Map<Position, BlockState> guards) {
      this(withdrawn, guards, Map.of());
    }

    static PlantHistory of(SavedParticipant prior, Map<Position, Restoration> restorations) {
      if (prior == null) {
        return new PlantHistory(false, Map.of());
      }
      return new PlantHistory(
          prior.removed(), plantGuards(prior.cells()), returnedPetals(restorations));
    }

    /// A giving-back claim and its guarded restoration must describe the same complete patch.
    private static Map<Position, BlockState> returnedPetals(
        Map<Position, Restoration> restorations) {
      var restored = new LinkedHashMap<Position, BlockState>();
      for (var entry : restorations.entrySet()) {
        var record = entry.getValue();
        if (RoadMaterials.petals(record.original())
            && record.predecessor().equals(new BlockState("minecraft:air", Map.of()))) {
          restored.put(entry.getKey(), record.original());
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

  /// Match the verified withdrawal's exact action-2 guard to the giving-back claim.
  static Map<Position, Restoration> restorations(SavedParticipant prior) {
    if (prior == null || !prior.removed()) {
      return Map.of();
    }
    var claims = new LinkedHashMap<Position, BlockState>();
    for (var claim : prior.claims()) {
      if (claim.holding() == 1) {
        claims.put(claim.at(), claim.original());
      }
    }
    var returns = new LinkedHashMap<Position, Restoration>();
    for (var cell : prior.cells()) {
      if (cell.action() == 2 && cell.target().equals(claims.get(cell.at()))) {
        returns.put(cell.at(), new Restoration(cell.target(), cell.predecessor()));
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
        plantGuards(cells),
        history.soilReleases(cells));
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
