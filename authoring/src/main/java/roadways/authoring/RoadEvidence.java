package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.RoadDetail;

/// Supply the independent check with the accepted column table, peer positions and exact prior
/// states. Even a withdrawal needs witnesses for every restoration.
final class RoadEvidence {
  private RoadEvidence() {}

  /// Inspect a soil return and the block immediately above it together. A fit can own the cover
  /// without owning the soil. Only the indexed fill and its exact first block can prove that case.
  record SoilSupport(
      Set<Position> own, Map<Position, Builder> builders, Map<Position, BlockState> first) {
    static SoilSupport inspect(Problem problem, List<Position> positions) {
      var own = problem.ownBlocks(positions);
      var builders = problem.builders(positions);
      var fits = problem.namedBy(new Name("fits"));
      var fills =
          positions.stream()
              .filter(at ->
                  builders.containsKey(at)
                      && builders.get(at).followsTarget()
                      && fits.contains(builders.get(at).element()))
              .toList();
      return new SoilSupport(
          own, builders, fills.isEmpty() ? Map.of() : problem.firstBlocks(fills));
    }

    /// The fill may have started over a cleared plant or a former fill before the road returned it.
    boolean fittedCover(
        Position soil,
        BlockState original,
        @Nullable BlockState support,
        BlockState standing,
        NaturalGround ground) {
      var above = CoveredGround.above(soil);
      var firstBlock = first.get(above);
      return firstBlock != null
          && support != null
          && !own.contains(soil)
          && !own.contains(above)
          && !builders.containsKey(soil)
          && CoveredGround.temporary(original, standing)
          && (support.equals(firstBlock)
              || RoadCheck.air(firstBlock)
                  && (CoveredGround.temporary(original, support)
                      || RoadMaterials.rootedPlant(ground, support, original)));
    }
  }

  /// A verified giving-back write can be superseded when the fitted earthwork takes its fill away.
  record Restoration(BlockState original, BlockState predecessor) {
    /// A repeat must still describe the same accepted restoration and its exact captured guard.
    boolean repeats(
        Name road, RoadMeeting.@Nullable Witness witness, RoadWriter.@Nullable Write write) {
      return write != null
          && write.action() == 2
          && repeats(road, witness, write.predecessor(), write.target());
    }

    boolean repeats(
        Name road, RoadMeeting.@Nullable Witness witness, BlockState before, BlockState target) {
      return witness != null
          && witness.retired()
          && witness.restoredBy(road)
          && original.equals(witness.original())
          && original.equals(target)
          && predecessor.equals(witness.witnessed())
          && predecessor.equals(before);
    }

    /// The fitted earthwork returned a plant where the road had given back original air.
    boolean matchesAir(RoadMeeting.@Nullable Witness witness, Name road) {
      return witness != null
          && original.equals(witness.original())
          && witness.returnedAirBy(road, predecessor);
    }

    boolean matchesSoil(RoadMeeting.@Nullable Witness witness, Name road, NaturalGround ground) {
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
      Map<Position, BlockState> returnedPetals,
      Map<Position, BlockState> placementGuards,
      Map<Position, Restoration> priorReturns,
      Map<Position, Restoration> dormantReturns) {
    PlantHistory(boolean withdrawn, Map<Position, BlockState> guards) {
      this(withdrawn, guards, Map.of());
    }

    PlantHistory(
        boolean withdrawn,
        Map<Position, BlockState> guards,
        Map<Position, BlockState> returnedPetals) {
      this(withdrawn, guards, returnedPetals, Map.of());
    }

    PlantHistory(
        boolean withdrawn,
        Map<Position, BlockState> guards,
        Map<Position, BlockState> returnedPetals,
        Map<Position, BlockState> placementGuards) {
      this(withdrawn, guards, returnedPetals, placementGuards, Map.of(), Map.of());
    }

    static PlantHistory of(
        @Nullable SavedParticipant prior,
        Map<Position, Restoration> restorations,
        Map<Position, Restoration> dormantReturns) {
      if (prior == null) {
        return new PlantHistory(false, Map.of());
      }
      return new PlantHistory(
          prior.removed(),
          plantGuards(prior.cells()),
          prior.removed() ? returnedPetals(restorations) : Map.of(),
          placementGuards(prior),
          restorations,
          dormantReturns);
    }

    /// A fixture can occupy the road's clear while the soil is returned. Its release leaves air
    /// without a builder. Require the exact outstanding return and the keeper's indexed soil.
    boolean returnsOverRestoredSoil(
        Problem problem,
        NaturalGround ground,
        Position at,
        RoadMeeting.@Nullable Witness upper,
        BlockState before,
        BlockState target,
        @Nullable BlockState savedSoil) {
      var prior = priorReturns.getOrDefault(at, dormantReturns.get(at));
      if (prior == null
          || !before.equals(new BlockState("minecraft:air", Map.of()))
          || !prior.repeats(problem.element().name(), upper, before, target)
          || !RoadMaterials.rootedPlant(ground, target, savedSoil)) {
        return false;
      }

      var below = new Position(at.x(), at.y() - 1, at.z());
      return indexedSoil(problem, below, savedSoil, List.of(at, below));
    }

    /// A fixture can hide both returns. Require the two saved air guards, both proposed
    /// restorations and the original soil already given back by this road.
    boolean returnsPair(
        Problem problem,
        NaturalGround ground,
        Position lower,
        @Nullable BlockState savedSoil,
        Function<Position, RoadMeeting.@Nullable Witness> witnesses,
        Predicate<Position> restores) {
      var upper = new Position(lower.x(), lower.y() + 1, lower.z());
      var below = new Position(lower.x(), lower.y() - 1, lower.z());
      var low = witnesses.apply(lower);
      var high = witnesses.apply(upper);
      return low != null
          && high != null
          && RoadMaterials.soilPlantHalf(low.original())
          && RoadHandover.plantPair(high.original(), low.original())
          && repeatsVacantReturn(problem, lower, low)
          && repeatsVacantReturn(problem, upper, high)
          && restores.test(lower)
          && restores.test(upper)
          && witnesses.apply(below) == null
          && RoadMaterials.rootedInSoil(ground, low.original(), savedSoil)
          && indexedSoil(problem, below, savedSoil, List.of(lower, upper, below));
    }

    private boolean repeatsVacantReturn(Problem problem, Position at, RoadMeeting.Witness witness) {
      var prior = priorReturns.getOrDefault(at, dormantReturns.get(at));
      var before = problem.world().blockState((int) at.x(), (int) at.y(), (int) at.z());
      return prior != null
          && before.equals(new BlockState("minecraft:air", Map.of()))
          && prior.repeats(problem.element().name(), witness, before, witness.original());
    }

    /// The receipt for the restored soil is the only live ownership in this column.
    private static boolean indexedSoil(
        Problem problem, Position below, @Nullable BlockState savedSoil, List<Position> positions) {
      var soil = problem.world().blockState((int) below.x(), (int) below.y(), (int) below.z());
      return savedSoil != null
          && soil.equals(savedSoil)
          && problem.ownBlocks(positions).equals(Set.of(below))
          && savedSoil.equals(problem.firstBlocks(List.of(below)).get(below))
          && problem.builders(positions).isEmpty();
    }

    /// An accepted raise has two held placements. The new upper guard is air, so it no longer
    /// appears among the clear guards. Keep the exact predecessors from the verified detail.
    private static Map<Position, BlockState> placementGuards(SavedParticipant prior) {
      if (prior.removed() || prior.junction()) {
        return Map.of();
      }
      var candidates = new HashSet<Position>();
      for (var claim : prior.claims()) {
        if (claim.holding() == 0 && RoadMaterials.growsOnSoil(claim.original())) {
          var at = claim.at();
          candidates.add(at);
          candidates.add(new Position(at.x(), at.y() - 1, at.z()));
        }
      }
      if (candidates.isEmpty()) {
        return Map.of();
      }

      var held = new HashSet<Position>();
      for (var claim : prior.claims()) {
        if (claim.holding() == 0 && candidates.contains(claim.at())) {
          held.add(claim.at());
        }
      }
      var result = new LinkedHashMap<Position, BlockState>();
      for (var cell : prior.cells()) {
        if (cell.action() == 0 && held.contains(cell.at())) {
          result.put(cell.at(), cell.predecessor());
        }
      }
      return result;
    }

    /// A placement over a vacant plant clear needs proof even if the capture now matches its paint.
    static boolean raisedClear(RoadMeeting.@Nullable Witness upper) {
      return upper != null
          && RoadMaterials.growsOnSoil(upper.original())
          && RoadCheck.air(upper.witnessed())
          && !RoadCheck.air(upper.target());
    }

    /// A rise can instead have returned the soil below. That earlier edit has no lower placement
    /// guard. A two-layer raise must still have the complete pair of accepted guards.
    boolean installedRaise(
        Name road,
        Position at,
        RoadMeeting.@Nullable Witness upper,
        Position below,
        RoadMeeting.@Nullable Witness lower,
        NaturalGround ground) {
      if (upper == null) {
        return false;
      }
      if (lower == null || lower.retired()) {
        return !withdrawn
            && !placementGuards.containsKey(below)
            && upper.pendingPavingBy(road, placementGuards.get(at));
      }
      return guardedRaise(road, at, upper, below, lower, ground);
    }

    /// Match both accepted guards to their ground witnesses. The caller must still check the new
    /// placements, the live lower builder and the vacancy of the upper cell.
    boolean pendingRaise(
        Name road,
        Position at,
        RoadMeeting.@Nullable Witness upper,
        Position below,
        RoadMeeting.@Nullable Witness lower,
        NaturalGround ground) {
      return lower != null
          && guardedRaise(road, at, upper, below, lower, ground)
          && lower.observedBuilder() == null;
    }

    /// The exact pair survives an applied repaint even if the lower guard still names the former
    /// builder. Only the current road's indexed targets can establish installation.
    private boolean guardedRaise(
        Name road,
        Position at,
        RoadMeeting.@Nullable Witness upper,
        Position below,
        RoadMeeting.@Nullable Witness lower,
        NaturalGround ground) {
      return !withdrawn
          && upper != null
          && upper.pendingPavingBy(road, placementGuards.get(at))
          && upper.witnessed().equals(new BlockState("minecraft:air", Map.of()))
          && lower != null
          && lower.guardedPavingBy(road, placementGuards.get(below))
          && RoadMaterials.bearsLane(lower.witnessed())
          && RoadCheck.waterLevel(lower.witnessed()) == null
          && RoadMaterials.rootedPlant(ground, upper.original(), lower.original());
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

    boolean permits(
        Position at,
        BlockState plant,
        RoadMeeting.@Nullable Witness witness,
        Name road,
        Problem problem,
        BlockState soil,
        @Nullable BlockState savedSoil) {
      if (witness == null) {
        return withdrawn;
      }
      if (witness.owedPlantBy(road, plant)) {
        return returnedPlantSupport(problem, at, soil, savedSoil);
      }
      return unbuiltPlant(at, plant, witness, road);
    }

    /// A follower cannot settle a plant debt held for a fitted grade.
    boolean permitsFollower(
        Position at, BlockState plant, RoadMeeting.@Nullable Witness witness, Name road) {
      return witness == null || unbuiltPlant(at, plant, witness, road);
    }

    private boolean unbuiltPlant(
        Position at, BlockState plant, RoadMeeting.Witness witness, Name road) {
      return witness.unbuiltBy(road)
          && plant.equals(witness.original())
          && plant.equals(guards.get(at));
    }

    /// A cut can remove the original soil before the road widens over air. In that case the same
    /// fitted earthwork must have returned both the plant and its supporting block.
    static boolean returnedPlantSupport(
        Problem problem, Position at, BlockState soil, @Nullable BlockState savedSoil) {
      var below = new Position(at.x(), at.y() - 1, at.z());
      var builders = problem.builders(List.of(at, below));
      var builder = builders.get(at);
      return builder != null
          && builder.followsTarget()
          && problem.namedBy(new Name("fits")).contains(builder.element())
          && !problem.ownBlocks(List.of(at)).contains(at)
          && (soil.equals(savedSoil)
              || new BlockState("minecraft:air", Map.of()).equals(savedSoil)
                  && builder.equals(builders.get(below)));
    }
  }

  /// Include a plant under a new placement as well as a clear above the deck. Exclude restorations.
  static Map<Position, BlockState> plantGuards(List<RoadDetail.Cell> cells) {
    var guards = new LinkedHashMap<Position, BlockState>();
    for (var cell : cells) {
      if (cell.action() != 2
          && (RoadMaterials.growsOnSoil(cell.predecessor())
              || RoadMaterials.soilPlantHalf(cell.predecessor()))) {
        guards.put(cell.at(), cell.predecessor());
      }
    }
    return guards;
  }

  /// Match each verified action-2 guard to its giving-back claim.
  static Map<Position, Restoration> restorations(@Nullable SavedParticipant prior) {
    if (prior == null) {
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

  /// A former keeper can have a different taper at a fresh clear than in its historical role.
  record Decks(
      Map<Name, List<Position>> peers,
      Map<Name, List<Position>> steps,
      Map<Name, Map<Position, BlockState>> surfaces) {}

  static RoadMeeting meeting(
      List<RoadMeeting.Column> columns,
      List<RoadDetail.Cell> cells,
      RoadMeetings meetings,
      RoadHistory history,
      List<Element> types,
      RoadHandover handover,
      boolean hangingRoute) {
    var decks = indexDecks(meetings.others(), history, types, history.neighbors());
    var clears = guardedClears(cells);
    var clearDecks = clearEvidence(columns, clears.keySet(), history, types, decks);
    var rims = new LinkedHashMap<Name, Set<Position>>();
    var openings = new LinkedHashMap<Position, RoadMeeting.Witness>();
    var hanging =
        hangingContacts(meetings, history, decks.surfaces(), rims, types, handover, openings);
    return new RoadMeeting(
        columns,
        decks,
        clearDecks,
        clears,
        handover.reviewWitnesses(),
        history.acceptedClears(),
        history::savedSoil,
        history.firstBlocks(),
        history.plants(),
        plantGuards(cells),
        history.soilReleases(cells),
        hanging,
        hangingRoute,
        rims,
        openings);
  }

  /// Index extra decks only after collecting the original route and handover evidence.
  private static Decks clearEvidence(
      List<RoadMeeting.Column> columns,
      Set<Position> clears,
      RoadHistory history,
      List<Element> types,
      Decks initial) {
    var band = new HashSet<Position>();
    columns.forEach(column -> band.add(GroundWire.column(column.at())));
    var outside = new LinkedHashSet<Position>();
    for (var at : clears) {
      if (!band.contains(GroundWire.column(at))) {
        outside.add(at);
      }
    }
    if (outside.isEmpty()) {
      return initial;
    }
    var neighbors = history.clearPeers(outside);
    return indexDecks(history.clearMeetings(neighbors, types).others(), history, types, neighbors);
  }

  private static Decks indexDecks(
      List<RoadDeck> decks,
      RoadHistory history,
      List<Element> types,
      RoadPeers.Neighborhood neighbors) {
    var peers = new LinkedHashMap<Name, List<Position>>();
    var steps = new LinkedHashMap<Name, List<Position>>();
    for (var peer : decks) {
      peers.put(peer.name(), peer.columns().stream().map(RoadDeck.Column::at).toList());
      // The checker derives meeting steps from the elected walks, including at a junction.
      steps.put(
          peer.name(), peer.graded().stream().flatMap(column -> column.step().stream()).toList());
    }
    return new Decks(peers, steps, history.surfaces(peers.keySet(), types, neighbors.roads()));
  }

  /// An accepted hanging winner can supply a standing walk. Keep all contacts, including standing
  /// borders of a walk whose only hanging stations lost their columns.
  private static Map<Name, Set<Position>> hangingContacts(
      RoadMeetings meetings,
      RoadHistory history,
      Map<Name, Map<Position, BlockState>> surfaces,
      Map<Name, Set<Position>> rims,
      List<Element> types,
      RoadHandover handover,
      Map<Position, RoadMeeting.Witness> openings) {
    var result = new LinkedHashMap<Name, Set<Position>>();
    if (meetings.deck() == null || surfaces.isEmpty()) {
      return result;
    }
    var contacts = new HashSet<Position>();
    for (var column : meetings.deck().columns()) {
      var at = GroundWire.column(column.at());
      contacts.add(at);
      contacts.addAll(RoadLanes.neighbors(at));
    }
    var ground = history.peerGround();
    var tunnels = new HashSet<Name>();
    var tunnel = new Name("tunnel_railings");
    for (var type : types) {
      if (type.has(tunnel) && type.choice(tunnel) == 1) {
        tunnels.add(type.name());
      }
    }
    for (var peer : meetings.others()) {
      var states = surfaces.get(peer.name());
      if (states == null) {
        continue;
      }
      var shared = new HashSet<Position>();
      for (var column : peer.columns()) {
        if (contacts.contains(GroundWire.column(column.at()))) {
          shared.add(column.at());
        }
      }
      if (shared.isEmpty()) {
        continue;
      }
      var banks = ground.peerBanks(peer);
      if (!banks.isEmpty()
          || peer.stations().stream().anyMatch(at -> ground.peerSupport(at) != 0)) {
        result.put(peer.name(), shared);
        rims.put(
            peer.name(), rimLayers(peer, ground, states, tunnels.contains(peer.typeName()), banks));
        observeRails(peer, shared, handover, openings);
      }
    }
    return result;
  }

  /// Observe the exact layer above a neighboring deck without including it in the edit.
  private static void observeRails(
      RoadDeck peer,
      Set<Position> shared,
      RoadHandover handover,
      Map<Position, RoadMeeting.Witness> openings) {
    for (var column : peer.columns()) {
      if (shared.contains(column.at()) && column.strip().use() != RoadDeck.Use.DRIVE) {
        var at = column.at();
        var rail = new Position(at.x(), column.top() + 1, at.z());
        var witness = handover.openingRail(rail, peer.name());
        if (witness != null) {
          openings.put(rail, witness);
        }
      }
    }
  }

  /// A current peer can have a rail on a hanging base or a standing bridge bank. The checker
  /// independently tests the outer offset and exposure before excluding that cell.
  private static Set<Position> rimLayers(
      RoadDeck peer,
      RoadGround ground,
      Map<Position, BlockState> states,
      boolean tunnels,
      BitSet banks) {
    var result = new HashSet<Position>();
    var supports = new LinkedHashMap<Position, Integer>();
    for (var column : peer.columns()) {
      var at = column.at();
      var upper = new Position(at.x(), column.top() + 1, at.z());
      if (column.strip().use() == RoadDeck.Use.DRIVE || !states.containsKey(upper)) {
        continue;
      }
      int support =
          supports.computeIfAbsent(peer.stations().get(column.station()), ground::peerSupport);
      if (RoadRailings.needsRail(support, tunnels, banks.get(column.station()))) {
        result.add(at);
      }
    }
    return result;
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
