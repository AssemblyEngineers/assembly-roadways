package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;

/// The target's finished column records and the bare deck positions of participating peers.
/// Positions are at deck height before any strip raises. Peer entries carry no ownership decisions.
/// Surfaces contain accepted non-air layers by writer and exact position for matching designs.
/// Guarded clears contain the exact predecessor of each finished clear, by position. Witnesses
/// describe earlier handovers. Accepted clears come from this keeper's previous verified detail.
/// Plant guards include both placements and clears. Only the verified prior answer can establish a
/// withdrawal or an unapplied proposal over a plant returned by a fitted cut.
record RoadMeeting(
    List<Column> columns,
    RoadEvidence.Decks decks,
    RoadEvidence.Decks clearDecks,
    Map<Position, BlockState> guardedClears,
    Map<Position, Witness> witnesses,
    Map<Position, BlockState> acceptedClears,
    Function<Position, @Nullable BlockState> savedSoil,
    Map<Position, BlockState> firstBlocks,
    RoadEvidence.PlantHistory plants,
    Map<Position, BlockState> guardedPlants,
    Map<Position, RoadEvidence.SoilRelease> soilReleases,
    Map<Name, Set<Position>> peerHanging,
    boolean hangingRoute,
    Map<Name, Set<Position>> peerRims,
    Map<Position, Witness> openingRails) {
  /// A hanging survey on its own has no accepted plant or soil evidence.
  RoadMeeting(
      List<Column> columns,
      Map<Name, List<Position>> peers,
      Map<Name, Map<Position, BlockState>> surfaces,
      Map<Position, BlockState> guardedClears,
      Map<Position, Witness> witnesses,
      Map<Name, List<Position>> peerSteps,
      Map<Name, Set<Position>> peerHanging,
      boolean hangingRoute,
      Map<Name, Set<Position>> peerRims) {
    this(
        columns,
        new RoadEvidence.Decks(peers, peerSteps, surfaces),
        new RoadEvidence.Decks(peers, peerSteps, surfaces),
        guardedClears,
        witnesses,
        Map.of(),
        at -> null,
        Map.of(),
        new RoadEvidence.PlantHistory(false, Map.of()),
        Map.of(),
        Map.of(),
        peerHanging,
        hangingRoute,
        peerRims,
        Map.of());
  }

  /// Older checks without a survey only know the hanging bases of the local road.
  RoadMeeting(
      List<Column> columns,
      Map<Name, List<Position>> peers,
      Map<Name, Map<Position, BlockState>> surfaces,
      Map<Position, BlockState> guardedClears,
      Map<Position, Witness> witnesses,
      Map<Name, List<Position>> peerSteps) {
    this(columns, peers, surfaces, guardedClears, witnesses, peerSteps, Map.of(), false, Map.of());
  }

  /// A newly drawn meeting has no accepted layers, handover witnesses or prior steps.
  RoadMeeting(List<Column> columns, Map<Name, List<Position>> peers) {
    this(columns, peers, Map.of(), Map.of(), Map.of(), Map.of());
  }

  /// One column of the target, including a loss to a peer.
  record Column(Position at, Name winner) {}

  /// Verified prior history at one elevation. The writer, applied block and transfer group can be
  /// absent. A retired layer has a verified withdrawal. A later keeper can rely on the original
  /// transfer only after checking the successor's row and the current footprint at this position.
  record Witness(
      Name keeper,
      @Nullable Name writer,
      BlockState original,
      BlockState target,
      BlockState witnessed,
      @Nullable BlockState applied,
      @Nullable Name transferredFrom,
      @Nullable Name successor,
      @Nullable BlockState transferredState,
      boolean retired,
      @Nullable Name observedBuilder,
      @Nullable BlockState settled,
      boolean handedOn,
      @Nullable Position verifiedReturn) {
    /// Only the keeper's own unapplied write can leave its original in place.
    boolean unbuiltBy(Name road) {
      return unbuiltWrite(road, road);
    }

    /// A meeting can change the writer while the first road keeps the original.
    boolean unbuiltWrite(Name owner, Name author) {
      return owner.equals(keeper)
          && author.equals(writer)
          && original.equals(witnessed)
          && direct();
    }

    /// The keeper withdrew its paving to original air, with a matching action-2 guard.
    boolean returnedAirBy(Name road, @Nullable BlockState guard) {
      return road.equals(keeper)
          && writer == null
          && original.equals(target)
          && original.block().equals("minecraft:air")
          && original.properties().isEmpty()
          && witnessed.equals(guard)
          && RoadMaterials.bearsLane(witnessed)
          && RoadCheck.waterLevel(witnessed) == null
          && direct();
    }

    boolean takesReturnedAir(
        Name owner, Name peer, BlockState before, RoadEvidence.@Nullable Restoration prior) {
      return !retired
          && owner.equals(keeper)
          && peer.equals(writer)
          && !owner.equals(peer)
          && direct()
          && original.equals(new BlockState("minecraft:air", Map.of()))
          && witnessed.equals(before)
          && dryPaving(before)
          && (prior == null
              || prior.original().equals(original) && prior.predecessor().equals(before));
    }

    /// A fitted cut returned the keeper's owed plant. The earlier clear, its witness and the
    /// applied debt must all still be vacant. A transfer or a different writer cannot prove it.
    boolean owedPlantBy(Name road, BlockState plant) {
      var air = new BlockState("minecraft:air", Map.of());
      return road.equals(keeper)
          && writer == null
          && original.equals(plant)
          && RoadMaterials.growsOnSoil(plant)
          && air.equals(target)
          && air.equals(witnessed)
          && air.equals(applied)
          && transferredFrom == null
          && successor == null
          && transferredState == null
          && observedBuilder == null
          && settled == null;
    }

    /// Repeated solves keep the exact cover over the same keeper's paving and saved soil.
    boolean holdsCover(
        Name road, @Nullable Witness lower, @Nullable BlockState guard, NaturalGround ground) {
      return RoadCheck.air(target) && matchesClearGuard(guard) && ownsCover(road, lower, ground);
    }

    /// The keeper must have written both layers directly. Compare the complete cover to the
    /// original soil, including the snow mark on grass.
    private boolean ownsCover(Name road, @Nullable Witness lower, NaturalGround ground) {
      return road.equals(keeper)
          && road.equals(writer)
          && direct()
          && lower != null
          && !lower.retired()
          && road.equals(lower.keeper())
          && road.equals(lower.writer())
          && lower.direct()
          && rootedCover(lower, ground);
    }

    /// An unchanged deck can still carry the previous builder's transfer after the keeper takes the
    /// plant clear. Only the exact accepted air guard and the matching adoption qualify.
    boolean adoptedCover(
        Name road, @Nullable Witness lower, @Nullable BlockState guard, NaturalGround ground) {
      return road.equals(keeper)
          && road.equals(writer)
          && target.equals(guard)
          && passesAdoptedCover(lower, ground);
    }

    /// A keeper-only change may have moved both claims before the former writer withdraws. The same
    /// writer must still supply the accepted air clear and the adopted paving.
    boolean passesAdoptedCover(@Nullable Witness lower, NaturalGround ground) {
      return lower != null
          && settledCover(lower, ground)
          && writer != null
          && direct()
          && keeper.equals(lower.keeper())
          && lower.adoptedPaving(writer);
    }

    /// The saved air guard and original pair identify a settled cover. Its lower layer still needs
    /// either direct ownership or the complete adoption record.
    boolean settledCover(@Nullable Witness lower, NaturalGround ground) {
      return !retired
          && target.block().equals("minecraft:air")
          && target.properties().isEmpty()
          && target.equals(witnessed)
          && lower != null
          && !lower.retired()
          && rootedCover(lower, ground);
    }

    /// A later keeper can hold the same dry paving while the recorded successor withdraws.
    private boolean adoptedPaving(Name road) {
      return !retired
          && road.equals(writer)
          && (road.equals(successor) || handedOn && road.equals(keeper))
          && matchesTransfer(road)
          && target.equals(witnessed)
          && applied == null
          && settled == null
          && dryPaving(target);
    }

    /// The original adoption keeps its builder, successor and exact state through later custody.
    private boolean matchesTransfer(Name road) {
      return successor != null
          && transferredFrom != null
          && !successor.equals(transferredFrom)
          && !road.equals(transferredFrom)
          && (observedBuilder == null || transferredFrom.equals(observedBuilder))
          && target.equals(transferredState);
    }

    /// A departing writer can pass a vacant cover with its dry deck. The keeper may already have
    /// changed, but both records must still describe the same direct write and original pair.
    boolean passesCover(@Nullable Witness lower, NaturalGround ground) {
      return lower != null
          && !lower.retired()
          && keeper.equals(lower.keeper())
          && writer != null
          && writer.equals(lower.writer())
          && direct()
          && lower.direct()
          && RoadCheck.air(target)
          && (witnessed.equals(original) || witnessed.equals(target))
          && dryPaving(lower.target())
          && rootedCover(lower, ground);
    }

    private boolean rootedCover(Witness lower, NaturalGround ground) {
      return RoadMaterials.petals(original)
              && RoadMaterials.rootedPlant(ground, original, lower.original())
          || RoadMaterials.snowOnGround(ground, original, lower.original());
    }

    /// A raised layer can consume this clear only over the same keeper's continuing dry paving.
    boolean coversClear(
        Name road, @Nullable Witness lower, @Nullable BlockState guard, NaturalGround ground) {
      return !retired
          && lower != null
          && holdsCover(road, lower, guard, ground)
          && dryPaving(lower.target());
    }

    /// On descent the keeper retires its own upper paving while retaining the patch over the base.
    boolean retiresCoverPaving(Name road, @Nullable Witness lower, NaturalGround ground) {
      return retired
          && lower != null
          && ownsCover(road, lower, ground)
          && dryPaving(target)
          && dryPaving(lower.target());
    }

    private static boolean dryPaving(BlockState state) {
      return RoadMaterials.bearsLane(state) && RoadCheck.waterLevel(state) == null;
    }

    /// A peer can raise a sidewalk over the keeper's clear. Both layers must be its direct writes
    /// over vacant air and the keeper's former paving, with the original plant still rooted below.
    boolean raisedByPeer(@Nullable Witness lower, NaturalGround ground) {
      return writer != null
          && !writer.equals(keeper)
          && direct()
          && witnessed.equals(new BlockState("minecraft:air", Map.of()))
          && dryPaving(target)
          && lower != null
          && !lower.retired()
          && keeper.equals(lower.keeper())
          && writer.equals(lower.writer())
          && lower.direct()
          && dryPaving(lower.target())
          && dryPaving(lower.witnessed())
          && RoadMaterials.rootedPlant(ground, original, lower.original());
    }

    /// A pending placement must still belong to its keeper and carry its own exact guard.
    boolean pendingPavingBy(Name road, @Nullable BlockState guard) {
      return observedBuilder == null && guardedPavingBy(road, guard);
    }

    /// After a repaint, the former builder's observation describes only the old predecessor. The
    /// caller must still prove the new placement with the keeper's live index answer.
    boolean guardedPavingBy(Name road, @Nullable BlockState guard) {
      return !retired
          && road.equals(keeper)
          && road.equals(writer)
          && applied == null
          && settled == null
          && transferredFrom == null
          && successor == null
          && transferredState == null
          && (observedBuilder == null || !road.equals(observedBuilder) && !target.equals(witnessed))
          && dryPaving(target)
          && witnessed.equals(guard);
    }

    /// A newly applied withdrawal returned the patch over its own original soil. Both saved writes
    /// must still describe that restoration, with the clear and former paving as predecessors.
    boolean restoredPetalsBy(
        Name road, @Nullable Witness lower, @Nullable BlockState restored, NaturalGround ground) {
      return retired
          && RoadMaterials.petals(original)
          && original.equals(restored)
          && restoredBy(road)
          && witnessed.equals(new BlockState("minecraft:air", Map.of()))
          && lower != null
          && !lower.retired()
          && lower.restoredBy(road)
          && RoadMaterials.bearsLane(lower.witnessed())
          && RoadCheck.waterLevel(lower.witnessed()) == null
          && RoadMaterials.rootedPlant(ground, original, lower.original());
    }

    /// A descent can take an installed dirt return only from its own exact ground record.
    boolean holdsReturnedSoil(Name road, BlockState soil, BlockState before) {
      return road.equals(keeper)
          && writer == null
          && direct()
          && original.equals(soil)
          && target.equals(before)
          && CoveredGround.temporary(original, target);
    }

    /// An older plan recorded grass. Its dirt may have lost its receipt, so require the exact
    /// indexed placement above, including an unchanged adoption awaiting withdrawal.
    boolean coveredSoilBy(
        Name road,
        BlockState before,
        @Nullable Witness above,
        BlockState standing,
        @Nullable Name builder) {
      if (above == null || builder == null || RoadCheck.air(standing)) {
        return false;
      }
      if (holdsReturnedSoil(road, original, before)) {
        return above.indexedCover(standing, builder);
      }
      return restoredBy(road)
          && CoveredGround.temporary(original, before)
          && witnessed.equals(before)
          && above.retired()
          && above.writer() == null
          && above.indexedCover(standing, builder);
    }

    private boolean indexedCover(BlockState standing, Name builder) {
      if (builder.equals(writer) && target.equals(standing)) {
        return true;
      }
      return builder.equals(transferredFrom)
          && keeper.equals(successor)
          && standing.equals(transferredState)
          && (target.equals(standing) || retired && writer == null && witnessed.equals(standing));
    }

    boolean restoredBy(Name road) {
      return road.equals(keeper) && writer == null && target.equals(original) && direct();
    }

    boolean direct() {
      return applied == null
          && observedBuilder == null
          && settled == null
          && transferredFrom == null
          && successor == null
          && transferredState == null;
    }

    /// Every clear must match the keeper's exact action-1 predecessor in the accepted detail. After
    /// an immediate descent that predecessor can still be the former paving.
    boolean matchesClearGuard(@Nullable BlockState acceptedGuard) {
      return witnessed.equals(acceptedGuard)
          && (witnessed.equals(original)
              || witnessed.equals(target)
              || RoadMaterials.bearsLane(witnessed) && RoadCheck.waterLevel(witnessed) == null);
    }

    /// A transfer history alone cannot prove a pending return at a particular position.
    Witness(
        Name keeper,
        @Nullable Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        @Nullable BlockState applied,
        @Nullable Name transferredFrom,
        @Nullable Name successor,
        @Nullable BlockState transferredState,
        boolean retired,
        @Nullable Name observedBuilder,
        @Nullable BlockState settled,
        boolean handedOn) {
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
          settled,
          handedOn,
          null);
    }

    /// A standalone observation does not establish a later handover.
    Witness(
        Name keeper,
        @Nullable Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        @Nullable BlockState applied,
        @Nullable Name transferredFrom,
        @Nullable Name successor,
        @Nullable BlockState transferredState,
        boolean retired,
        @Nullable Name observedBuilder,
        @Nullable BlockState settled) {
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
          settled,
          false);
    }

    /// An observed builder belongs only to the exact witnessed or verified settled state.
    Witness(
        Name keeper,
        @Nullable Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        @Nullable BlockState applied,
        @Nullable Name transferredFrom,
        @Nullable Name successor,
        @Nullable BlockState transferredState,
        boolean retired,
        @Nullable Name observedBuilder) {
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
        @Nullable Name writer,
        BlockState original,
        BlockState target,
        BlockState witnessed,
        @Nullable BlockState applied,
        @Nullable Name transferredFrom,
        @Nullable Name successor,
        @Nullable BlockState transferredState,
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
