package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.BiPredicate;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;

/// Cross-check one road's finished blocks against verified history and the current election.
/// History identifies the old participants. Only the Engine can identify a live builder.
final class HandoverCheck {
  private final Problem problem;
  private final NaturalGround ground;
  private final Name road;
  private final MeetingCheck meeting;
  private final Map<Position, RoadMeeting.Witness> witnesses;
  private final Map<Name, Map<Position, BlockState>> peerSurfaces;
  private final Map<Position, RoadMeeting.Witness> openingRails;
  private final Map<Position, BlockState> acceptedClears;
  private final Function<Position, @Nullable BlockState> savedSoil;
  private final RoadEvidence.PlantHistory plants;
  private final Map<Position, RoadEvidence.SoilRelease> soilReleases;
  private final Map<Position, BlockState> guardedPlants;
  private final Map<Position, LoweredCell> cells;
  private final Function<Position, Formation.@Nullable Claim> claims;
  private final BiPredicate<Position, Position> fittedPlantRelease;

  HandoverCheck(
      Problem problem,
      MeetingCheck meeting,
      RoadMeeting evidence,
      Map<Position, LoweredCell> cells,
      Function<Position, Formation.@Nullable Claim> claims,
      BiPredicate<Position, Position> fittedPlantRelease) {
    this.problem = problem;
    this.ground = NaturalGround.read(problem);
    this.road = problem.element().name();
    this.meeting = meeting;
    this.witnesses = evidence.witnesses();
    this.peerSurfaces = evidence.decks().surfaces();
    this.openingRails = evidence.openingRails();
    this.acceptedClears = evidence.acceptedClears();
    this.savedSoil = evidence.savedSoil();
    this.plants = evidence.plants();
    this.soilReleases = evidence.soilReleases();
    this.guardedPlants = evidence.guardedPlants();
    this.cells = cells;
    this.claims = claims;
    this.fittedPlantRelease = fittedPlantRelease;
  }

  /// A keeper keeps the original when a different road wins. Only a departing keeper may pass that
  /// claim to the new winner. A retired layer must be outside every current winning deck.
  @Nullable Stop custody() {
    var remove = new Name("remove");
    boolean departing = problem.element().has(remove) && problem.element().choice(remove) == 1;
    for (var entry : new TreeMap<>(witnesses).entrySet()) {
      var at = entry.getKey();
      var witness = entry.getValue();
      var claim = claims.apply(at);
      boolean covered = meeting.covers(at);
      if (witness.retired() && covered && !pendingRail(at, witness)) {
        return stop(
            at,
            "The ground record would give back a covered cell. Solve the winning road "
                + "again before restoring this layer.");
      }
      if (claim != null && !claim.original().equals(witness.original())) {
        return stop(
            at,
            "The ground record has a different original block here. Restore its "
                + "matching saved history and solve again.");
      }
      var failure =
          road.equals(witness.keeper())
              ? keeperFailure(at, witness, claim, covered, departing)
              : foreignCustody(at, witness, claim);
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// The keeper must account for each covered original, transferred clear and retirement.
  private @Nullable Stop keeperFailure(
      Position at,
      RoadMeeting.Witness witness,
      Formation.@Nullable Claim claim,
      boolean covered,
      boolean departing) {
    if (covered && !departing && claim == null) {
      return stop(
          at,
          "The road has lost its claim under a covered cell. Restore the ground "
              + "record and solve the keeper again.");
    }
    if (unverifiedClearTransfer(at, witness) || unverifiedCover(at, witness, departing)) {
      return stop(
          at,
          "The road needs the indexed deck below this plant clear. Check the saved roads and ownership index.");
    }
    if (!witness.retired()
        && RoadEvidence.PlantHistory.raisedClear(witness)
        && !verifiedRaise(at, witness)) {
      return stop(
          at,
          "Cannot verify the raised plant clear here. Check the saved guards and ownership index.");
    }
    return witness.retired() ? retirementFailure(at, witness, claim) : null;
  }

  /// A matching upper block counts as installed only with the live builder. A still vacant clear
  /// can be reused only over the exact indexed predecessor of the proposed lower placement.
  private boolean verifiedRaise(Position at, RoadMeeting.Witness upper) {
    var before = captured(at);
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (!road.equals(upper.writer())) {
      return verifiedPeerRaise(at, upper, below, lower);
    }
    if (before.equals(upper.target())) {
      return plants.installedRaise(road, at, upper, below, lower, ground)
          && heldClaim(at, upper)
          && road.equals(indexedBuilder(at))
          && (lower == null
              || lower.retired()
              || heldClaim(below, lower)
                  && lower.target().equals(captured(below))
                  && road.equals(indexedBuilder(below)));
    }
    var cell = cells.get(at);
    if (!before.equals(upper.witnessed()) || cell == null) {
      return false;
    }
    if (!RoadCheck.air(cell.state())) {
      return true;
    }
    return cell.part().isEmpty()
        && meeting.guardedClear(at)
        && canceledRaise(at, upper, below, lower);
  }

  /// The keeper has no local writes here. The peer's current footprint must attest both targets.
  /// Before apply the keeper's indexed paving still stands below the unclaimed clear.
  private boolean verifiedPeerRaise(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.@Nullable Witness lower) {
    var writer = upper.writer();
    if (writer == null
        || lower == null
        || !upper.raisedByPeer(lower, ground)
        || !heldPeerLayer(at, upper)
        || !heldPeerLayer(below, lower)) {
      return false;
    }
    if (upper.target().equals(captured(at))) {
      return writer.equals(indexedBuilder(at))
          && lower.target().equals(captured(below))
          && writer.equals(indexedBuilder(below));
    }
    return upper.witnessed().equals(captured(at))
        && unclaimedPlant(at)
        && lower.witnessed().equals(captured(below))
        && road.equals(indexedBuilder(below));
  }

  /// The keeper holds the original while the accepted peer supplies the occupied layer.
  private boolean heldPeerLayer(Position at, RoadMeeting.Witness witness) {
    var surfaces = peerSurfaces.get(witness.writer());
    return surfaces != null
        && witness.target().equals(surfaces.get(at))
        && heldClaim(at, witness)
        && meeting.covers(at)
        && !cells.containsKey(at);
  }

  /// Keep the original plant above the original soil when the earlier raise never ran.
  private boolean canceledRaise(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.@Nullable Witness lower) {
    return lower != null
        && plants.pendingRaise(road, at, upper, below, lower, ground)
        && upper.witnessed().equals(captured(at))
        && unclaimedPlant(at)
        && heldClaim(at, upper)
        && heldClaim(below, lower)
        && solidPlacement(below)
        && lower.witnessed().equals(captured(below))
        && lower.witnessed().equals(Objects.requireNonNull(cells.get(below)).state())
        && road.equals(indexedBuilder(below));
  }

  /// A standing plant can pass to a fitted cut when the earlier placement never ran. Otherwise the
  /// keeper must continue to account for the original.
  private @Nullable Stop retirementFailure(
      Position at, RoadMeeting.Witness witness, Formation.@Nullable Claim claim) {
    if (standingPlantRelease(at, witness, claim)) {
      if (standingOverCut(at)) {
        return null;
      }
      return stop(
          at,
          "The road must give back the recorded original here. Fit an earthwork to cut "
              + "the soil beneath the plant or adjust the road to leave it in place.");
    }
    if (validRetirement(at, witness, claim)) {
      return null;
    }
    return stop(
        at,
        "The road must give back the recorded original here. Check the ground "
            + "record and solve the keeper again.");
  }

  private boolean validRetirement(
      Position at, RoadMeeting.Witness witness, Formation.@Nullable Claim claim) {
    var cell = cells.get(at);
    if (rememberedWalk(witness) && meeting.covers(pairBase(at, witness.original()))) {
      return cell != null
          && claim != null
          && RoadCheck.air(cell.state())
          && holdsClearance(at, witness, claim, cell);
    }
    return cell == null
        || restores(at, cell)
        || continuesPlantClear(at, witness, claim)
        || witness.owedPlantBy(road, witness.original()) && holdsFittedPlant(at, witness.original())
        || holdsAboveReturnedSoil(at, witness, claim, cell);
  }

  /// On descent, the lower claim may have been released after the soil was restored. The new
  /// placement must hold that exact soil. Only the keeper's indexed former paving can be cleared.
  private boolean holdsAboveReturnedSoil(
      Position at, RoadMeeting.Witness upper, Formation.@Nullable Claim claim, LoweredCell cell) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    if (claim == null
        || claim.holding() != Formation.Holding.HELD
        || !directWrite(upper)
        || !RoadMaterials.growsOnSoil(upper.original())
        || !RoadLanes.bearing(upper.target())
        || !upper.target().equals(captured(at))
        || !RoadCheck.air(cell.state())
        || cell.part().isPresent()
        || !meeting.guardedClear(at)
        || !holdsReturnedSoil(below, upper.original())) {
      return false;
    }

    var positions = List.of(at, below);
    var own = problem.ownBlocks(positions);
    return own.contains(at) && problem.builders(positions).isEmpty();
  }

  private boolean holdsReturnedSoil(Position below, BlockState plant) {
    var base = claims.apply(below);
    if (!solidPlacement(below)
        || base == null
        || base.holding() != Formation.Holding.HELD
        || !base.original().equals(savedSoil.apply(below))
        || !RoadMaterials.rootedPlant(ground, plant, base.original())) {
      return false;
    }
    var lower = witnesses.get(below);
    var before = captured(below);
    return lower == null
        ? base.original().equals(before)
        : lower.restoredBy(road) && base.original().equals(before)
            || lower.holdsReturnedSoil(road, base.original(), before)
                && (road.equals(indexedBuilder(below)) || verifiedCover(below, lower, before));
  }

  /// When an unbuilt deck drops below its former plant clear, the original can still stand in the
  /// road's room. Only a fitted cut can take over its restoration.
  private boolean standingPlantRelease(
      Position at, RoadMeeting.Witness witness, Formation.@Nullable Claim claim) {
    var original = witness.original();
    var below = new Position(at.x(), at.y() - 1, at.z());
    return claim == null
        && !cells.containsKey(at)
        && RoadCheck.air(witness.target())
        && RoadMaterials.simplePlant(original)
        && original.equals(captured(at))
        && !meeting.covers(below)
        && meeting.roadRoomBase(at) != null;
  }

  /// The road leaves the original in the capture. Only the actual earthwork can decide whether its
  /// area reaches this pin. Do not count a claimed or built plant as ordinary vegetation.
  boolean standingOverCut(Position at) {
    var base = meeting.localRoomBase(at);
    var witness = witnesses.get(at);
    return base != null
        && claims.apply(at) == null
        && !cells.containsKey(at)
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())
        && (witness == null
            || unbuilt(witness)
                && unclaimed(at)
                && meeting.guardedVegetation(at, witness.original()))
        && fittedPlantRelease.test(at, base);
  }

  /// A fresh standing plant can be left to a cut only in the winning room. A prior keeper, live
  /// builder or proposed write needs its own independent evidence.
  @Nullable Position freshCutBase(Position at) {
    var base = meeting.localRoomBase(at);
    if (base == null
        || witnesses.containsKey(at)
        || claims.apply(at) != null
        || cells.containsKey(at)
        || !unclaimed(at)
        || problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
      return null;
    }
    return base;
  }

  /// Only the keeper's own unapplied write can leave the original in place without a restoration.
  boolean unbuilt(RoadMeeting.Witness witness) {
    return witness.unbuiltBy(road);
  }

  /// A losing keeper can leave untouched soil to the winner's fitted cut. The winner checks its
  /// pin. The old walk must never have been built, and the original must still stand unclaimed.
  boolean unbuiltGround(Position at, RoadMeeting.Witness witness) {
    return unbuilt(witness)
        && claims.apply(at) == null
        && !cells.containsKey(at)
        && witness.original().equals(captured(at))
        && unclaimed(at)
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z());
  }

  /// A winning deck can replace the lower half of a standing pair while the original road keeps
  /// both halves. Its old proposal may have cleared the top or paved a raised walk over it.
  boolean clearsKeptPair(Position at, Position below, BlockState plant) {
    var upper = witnesses.get(at);
    var lower = witnesses.get(below);
    return upper != null
        && lower != null
        && upper.original().equals(plant)
        && claims.apply(below) == null
        && solidPlacement(below)
        && keepsStandingPair(at, below, upper, lower)
        && meeting.roadRoomBase(at) != null
        && meeting.guardedClear(at)
        && meeting.guardedVegetation(at, plant)
        && meeting.guardedVegetation(below, lower.original())
        && unclaimedPlant(at)
        && unclaimedPlant(below);
  }

  private boolean keepsStandingPair(
      Position at, Position below, RoadMeeting.Witness upper, RoadMeeting.Witness lower) {
    var keeper = upper.keeper();
    return !road.equals(keeper)
        && !meeting.departing(keeper)
        && meeting.joins(below, keeper)
        && !upper.retired()
        && !lower.retired()
        && plantPair(upper.original(), lower.original())
        && RoadLanes.bearing(lower.target())
        && RoadCheck.waterLevel(lower.target()) == null
        && (keeperProposal(at, upper, lower)
            || upper.unbuiltWrite(keeper, road)
                && lower.unbuiltWrite(keeper, road)
                && lower.target().equals(Objects.requireNonNull(cells.get(below)).state())
                && clearRecord(upper, false));
  }

  private boolean keeperProposal(
      Position at, RoadMeeting.Witness upper, RoadMeeting.Witness lower) {
    var keeper = upper.keeper();
    return upper.unbuiltBy(keeper)
        && lower.unbuiltBy(keeper)
        && (clearRecord(upper, false)
            || meeting.joins(at, keeper)
                && RoadLanes.bearing(upper.target())
                && RoadCheck.waterLevel(upper.target()) == null);
  }

  /// A repeated solve can still need the upper clear while the lower half is under the deck. Keep
  /// this exception separate from restoration so it never authorizes a foreign replacement.
  private boolean continuesPlantClear(
      Position at, RoadMeeting.Witness witness, Formation.@Nullable Claim claim) {
    var cell = cells.get(at);
    var original = witness.original();
    if (cell == null
        || claim == null
        || claim.holding() != Formation.Holding.HELD
        || !road.equals(witness.writer())
        || !cell.state().equals(witness.target())
        || !RoadCheck.air(cell.state())
        || cell.part().isPresent()
        || !"upper".equals(original.properties().get("half"))
        || !meeting.guardedVegetation(at, original)) {
      return false;
    }

    return replacesLowerHalf(new Position(at.x(), at.y() - 1, at.z()), original);
  }

  private static boolean plantPair(BlockState upper, BlockState lower) {
    if (!VanillaTraits.foliage().contains(upper.block())
        || RoadCheck.waterLevel(upper) != null
        || !"upper".equals(upper.properties().get("half"))
        || !lower.block().equals(upper.block())
        || RoadCheck.waterLevel(lower) != null) {
      return false;
    }
    var properties = new TreeMap<>(upper.properties());
    properties.put("half", "lower");
    return properties.equals(lower.properties());
  }

  /// The lower block must still be part of this road's winning deck. Its ground record can belong
  /// to a different keeper when the lower block passed between roads.
  private boolean replacesLowerHalf(Position below, BlockState upper) {
    var placement = cells.get(below);
    var lower = lowerOriginal(below);
    return meeting.writesDeck(below)
        && placement != null
        && placement.part().isPresent()
        && !RoadCheck.air(placement.state())
        && lower != null
        && lower.block().equals(upper.block())
        && "lower".equals(lower.properties().get("half"))
        && meeting.guardedVegetation(below, lower);
  }

  private @Nullable BlockState lowerOriginal(Position below) {
    var claim = claims.apply(below);
    if (claim != null) {
      return claim.holding() == Formation.Holding.HELD ? claim.original() : null;
    }
    var witness = witnesses.get(below);
    return witness != null
            && !witness.retired()
            && !road.equals(witness.keeper())
            && meeting.roadExists(witness.keeper())
        ? witness.original()
        : null;
  }

  /// A new writer can take a departing keeper's claim, but never its retired restoration.
  private @Nullable Stop foreignCustody(
      Position at, RoadMeeting.Witness witness, Formation.@Nullable Claim claim) {
    if (witness.retired() && cells.containsKey(at)) {
      return stop(
          at,
          "Only " + witness.keeper().text() + " can restore this layer. Solve the keeper again.");
    }
    boolean duplicateClear =
        claim == null
            && cells.containsKey(at)
            && plantClear(at, witness)
            && !continuesForeignClear(at, witness);
    if (duplicateClear
        || claim != null
            && !(meeting.departing(witness.keeper())
                && (meeting.writesDeck(at) || takingClear(at, witness) || takingRail(at, witness))
                && claim.holding() == Formation.Holding.HELD)) {
      return stop(
          at,
          (duplicateClear ? "Cannot give back the plant. " : "")
              + "The ground record belongs to "
              + witness.keeper().text()
              + ". Let that road keep its claim and solve both roads again.");
    }
    return vacatedRailFailure(at, witness);
  }

  /// An unchanged wall can be adopted without entering the changed-cell list. Recheck the pair
  /// during custody whenever a foreign writer has moved away from this rim.
  private @Nullable Stop vacatedRailFailure(Position at, RoadMeeting.Witness upper) {
    var writer = upper.writer();
    var below = meeting.railBase(at);
    if (writer == null
        || road.equals(writer)
        || below == null
        || !upper.target().block().endsWith("_wall")
        || meeting.departing(writer)
        || meeting.joins(below, writer)) {
      return null;
    }
    var builder = problem.builders(List.of(at)).get(at);
    if (replacesRail(at, captured(at), upper, builder)) {
      return null;
    }
    return stop(
        at, "Cannot verify the vacated railing and its paving. Check both guards and builders.");
  }

  /// A winner can write the clear while the keeper retains both originals. Distinguish an unapplied
  /// proposal over standing plants from a returning walk over an indexed deck.
  private boolean continuesForeignClear(Position high, RoadMeeting.Witness upper) {
    if (!"upper".equals(upper.original().property("half", ""))
        || meeting.departing(upper.keeper())) {
      return false;
    }
    var low = otherHalf(high, upper.original());
    var lower = witnesses.get(low);
    if (!matchingClear(lower, upper)
        || !upper.witnessed().equals(upper.original()) && !upper.witnessed().equals(upper.target())
        || !heldByKeeper(low, Objects.requireNonNull(lower))) {
      return false;
    }
    if (captured(high).equals(upper.original())) {
      return clearsKeptPair(high, low, upper.original())
          && RoadCheck.waterLevel(Objects.requireNonNull(cells.get(low)).state()) == null
          && Objects.requireNonNull(cells.get(high)).part().isEmpty()
          && Objects.requireNonNull(cells.get(high)).state().equals(upper.target());
    }
    if (!vacantClear(high, upper)) {
      return false;
    }
    if (RoadCheck.air(lower.target())) {
      return coversUpperClear(low, captured(low), lower) && unclaimed(low);
    }
    return road.equals(lower.writer()) && indexedPlacement(low, lower);
  }

  /// A departing keeper passes a rail only above its own continuing, held base. An unbuilt proposal
  /// needs both exact originals. A built pair needs its live builder at each elevation.
  private boolean takingRail(Position at, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (meeting.railBase(at) == null
        || lower == null
        || lower.retired()
        || !upper.keeper().equals(lower.keeper())
        || !solidPlacement(below)
        || !upper.keeper().equals(upper.writer())
        || !upper.keeper().equals(lower.writer())) {
      return false;
    }
    var positions = List.of(at, below);
    var builders = problem.builders(positions);
    var before = problem.world().blockState((int) at.x(), (int) at.y(), (int) at.z());
    if (builders.containsKey(at)) {
      return replacesRail(at, before, upper, builders.get(at));
    }
    return builders.isEmpty()
        && problem.ownBlocks(positions).isEmpty()
        && before.equals(upper.original())
        && problem
            .world()
            .blockState((int) below.x(), (int) below.y(), (int) below.z())
            .equals(lower.original());
  }

  /// A clear can be a restoration of air or an owed plant. A placement needs the restore tag,
  /// yielding earth and the exact original.
  boolean restores(Position at, @Nullable LoweredCell cell) {
    var witness = witnesses.get(at);
    if (cell == null
        || witness == null
        || !witness.retired()
        || !road.equals(witness.keeper())
        || meeting.covers(at)) {
      return false;
    }
    var claim = claims.apply(at);
    if (claim == null || !claim.original().equals(witness.original())) {
      return false;
    }
    if (RoadCheck.air(cell.state())) {
      return holdsClearance(at, witness, claim, cell)
          || claim.holding() == Formation.Holding.OWED
          || claim.holding() == Formation.Holding.GIVING_BACK && RoadCheck.air(witness.original());
    }
    return claim.holding() == Formation.Holding.GIVING_BACK
        && restoredState(at, witness.original(), cell.state())
        && yieldingRestoration(cell);
  }

  /// The placement directly above can keep a covered original under dirt for this solve.
  private boolean restoredState(Position at, BlockState original, BlockState target) {
    var above = CoveredGround.above(at);
    return target.equals(original)
        || CoveredGround.temporary(original, target)
            && RoadCheck.heldPlacement(cells.get(above), claims.apply(above));
  }

  private static boolean yieldingRestoration(LoweredCell cell) {
    return cell.part()
        .filter(part ->
            part.tag().equals("restore")
                && part.role().spatialClass() == SpatialClass.EARTH
                && part.firmness().orElse(null) == Firmness.YIELDING
                && part.payload().isEmpty())
        .isPresent();
  }

  /// A keeper's clear leaves the original held. The election must independently place this
  /// elevation in the headroom above a continued deck, with the exact captured predecessor.
  private boolean holdsClearance(
      Position at, RoadMeeting.Witness witness, Formation.Claim claim, LoweredCell cell) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    if (claim.holding() != Formation.Holding.HELD
        || cell.part().isPresent()
        || !meeting.guardedClear(at)) {
      return false;
    }
    if (supportedPair(at, witness.original())) {
      var other = otherHalf(at, witness.original());
      var otherCell = cells.get(other);
      var otherClaim = claims.apply(other);
      return otherCell != null
          && RoadCheck.air(otherCell.state())
          && otherCell.part().isEmpty()
          && otherClaim != null
          && otherClaim.holding() == Formation.Holding.HELD
          && meeting.guardedClear(other)
          && (!rememberedWalk(witness) || verifiesClearedWalk(at, witness, other));
    }
    return meeting.covers(below) && continuedPlant(at, witness, below);
  }

  /// The lower placement of a held cover must still carry the same keeper's original soil.
  private boolean continuedPlant(Position at, RoadMeeting.Witness witness, Position below) {
    var lower = witnesses.get(below);
    return lower != null
        && (clearancePlant(witness.original(), lower)
            || witness.holdsCover(road, lower, acceptedClears.get(at), ground)
                && solidPlacement(below)
                && heldClaim(below, lower)
            || witness.retiresCoverPaving(road, lower, ground)
                && indexedBase(at, witness)
                && indexedPlacement(below, lower)
                && heldClaim(below, lower)
            || canceledRaise(at, witness, below, lower)
            || restoredPetals(at, witness, below, lower));
  }

  /// A road-owned restoration needs its live index answer, exact new clear and both held originals.
  private boolean restoredPetals(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    if (!upper.restoredPetalsBy(road, lower, plants.returnedPetals().get(at), ground)
        || !meeting.guardedVegetation(at, upper.original())
        || !solidPlacement(below)
        || !heldClaim(below, lower)
        || !lower.original().equals(captured(below))) {
      return false;
    }
    var positions = List.of(at, below);
    return problem.ownBlocks(positions).contains(at) && problem.builders(positions).isEmpty();
  }

  /// An accepted air guard over unchanged paving needs either its own indexed write or an exact
  /// adoption. A direct write with no owner cannot stand in for a missing transfer.
  private boolean unverifiedCover(Position at, RoadMeeting.Witness upper, boolean departing) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (lower == null
        || !road.equals(upper.writer())
        || !upper.settledCover(lower, ground)
        || !road.equals(lower.writer())) {
      return false;
    }
    if (!upper.target().equals(acceptedClears.get(at)) || !unclaimedPlant(at)) {
      return true;
    }
    if (lower != null && upper.passesCover(lower, ground)) {
      return !indexedBase(below, lower);
    }
    if (!upper.passesAdoptedCover(lower, ground)) {
      return true;
    }
    if (departing) {
      return !releasedCover(at, upper, below, lower);
    }
    return !heldClaim(at, upper)
        || !heldClaim(below, lower)
        || !vacantClear(at, upper)
        || !adoptedPlacement(below, lower);
  }

  /// A departing keeper must leave both layers to the successor without writing or claiming them.
  private boolean releasedCover(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    return claims.apply(at) == null
        && claims.apply(below) == null
        && !cells.containsKey(at)
        && !cells.containsKey(below)
        && upper.target().equals(captured(at))
        && adoptedBase(below, lower);
  }

  /// Recheck the exact adopted block independently of the changed-cell list. A missing answer can
  /// rely only on the recorded transfer. A contradictory live answer always takes precedence.
  private boolean adoptedPlacement(Position below, RoadMeeting.Witness lower) {
    return solidPlacement(below)
        && lower.target().equals(Objects.requireNonNull(cells.get(below)).state())
        && adoptedBase(below, lower);
  }

  private boolean adoptedBase(Position below, RoadMeeting.Witness lower) {
    var before = captured(below);
    if (!before.equals(lower.target()) || !transfer(below, before, lower)) {
      return false;
    }
    var positions = List.of(below);
    var builder = problem.builders(positions).get(below);
    if (builder == null && !problem.ownBlocks(positions).contains(below)) {
      return true;
    }
    var name = indexedBuilder(below);
    return name != null && (name.equals(lower.transferredFrom()) || name.equals(lower.writer()));
  }

  /// A departing writer can leave a vacant plant clear only with the still indexed deck below.
  private boolean unverifiedClearTransfer(Position at, RoadMeeting.Witness upper) {
    return plantClear(at, upper)
        && upper.writer() != null
        && !road.equals(upper.writer())
        && meeting.departing(upper.writer())
        && (!heldByKeeper(at, upper) || !takingClear(at, upper));
  }

  private boolean plantClear(Position at, RoadMeeting.Witness witness) {
    var lower = witnesses.get(new Position(at.x(), at.y() - 1, at.z()));
    return !witness.retired()
        && !meeting.covers(at)
        && RoadCheck.air(witness.target())
        && (RoadMaterials.simplePlant(witness.original())
            || witness.passesCover(lower, ground)
            || witness.passesAdoptedCover(lower, ground)
            || VanillaTraits.foliage().contains(witness.original().block())
                && witness.original().properties().containsKey("half"));
  }

  /// The former writer can still appear on the clear after its keeper has changed.
  private boolean takingClear(Position at, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (lower != null && upper.passesAdoptedCover(lower, ground)) {
      return vacantClear(at, upper)
          && unclaimedPlant(at)
          && heldClaim(below, lower)
          && adoptedPlacement(below, lower);
    }
    if (lower != null && upper.passesCover(lower, ground)) {
      return vacantClear(at, upper) && heldClaim(below, lower) && indexedPlacement(below, lower);
    }
    if (!RoadMaterials.simplePlant(upper.original())) {
      return takingPair(at, upper);
    }
    return vacantClear(at, upper)
        && lower != null
        && upper.keeper().equals(lower.keeper())
        && solidPlacement(below)
        && indexedBase(below, lower);
  }

  /// The surviving street takes both originals, covers the lower clear with its raised walk and
  /// keeps the upper cell empty. Check the old deck even when its paint is unchanged.
  private boolean takingRaisedPair(Position at, RoadMeeting.Witness upper) {
    var low = otherHalf(at, upper.original());
    var base = pairBase(at, upper.original());
    var lower = witnesses.get(low);
    var deck = witnesses.get(base);
    if (!matchingClear(lower, upper) || !ownedClear(Objects.requireNonNull(lower))) {
      return false;
    }
    return !meeting.covers(at)
        && deck != null
        && !deck.retired()
        && lower.keeper().equals(deck.keeper())
        && heldClaim(at, upper)
        && heldClaim(low, lower)
        && heldClaim(base, deck)
        && vacantClear(at, upper)
        && heldClear(lower, captured(low), true)
        && unclaimed(low)
        && solidPlacement(low)
        && solidPlacement(base)
        && indexedBase(base, deck);
  }

  /// The winner either covers the lower half itself or holds both clears above its deck. Even when
  /// only the keeper changes, require a claim for each original and an indexed placement.
  private boolean takingPair(Position at, RoadMeeting.Witness witness) {
    var low =
        witness.original().property("half", "").equals("lower")
            ? at
            : otherHalf(at, witness.original());
    var high = new Position(low.x(), low.y() + 1, low.z());
    var lower = witnesses.get(low);
    var upper = witnesses.get(high);
    if (at.equals(high)
        && meeting.writesDeck(low)
        && lower != null
        && RoadCheck.air(lower.target())) {
      return takingRaisedPair(high, witness);
    }
    if (!matchingPair(lower, upper)) {
      return false;
    }
    return takingMatchedPair(
        low, high, Objects.requireNonNull(lower), Objects.requireNonNull(upper));
  }

  /// Both original halves still have the same keeper. Verify the new writer and deck separately.
  private boolean takingMatchedPair(
      Position low, Position high, RoadMeeting.Witness lower, RoadMeeting.Witness upper) {
    if (!passingPair(lower, upper)
        || lower.retired()
        || !heldClaim(low, lower)
        || !vacantUpperHalf(high, upper)) {
      return false;
    }

    if (!RoadCheck.air(lower.target())) {
      // The winner may have repainted the lower half while the first keeper still wrote the clear.
      return (Objects.requireNonNull(upper.writer()).equals(lower.writer())
              || road.equals(lower.writer()))
          && (indexedPlacement(low, lower) || indexedRepaint(low, lower, upper));
    }
    return takingRaisedPair(low, lower, upper);
  }

  /// Only the winning road can take the pair over a still standing predecessor. Check the departing
  /// builder again against this capture and the proposed dry deck.
  private boolean indexedRepaint(
      Position low, RoadMeeting.Witness lower, RoadMeeting.Witness upper) {
    var builder = indexedBuilder(low);
    return builder != null
        && meeting.departing(builder)
        && solidPlacement(low)
        && RoadCheck.waterLevel(Objects.requireNonNull(cells.get(low)).state()) == null
        && RoadHandover.pendingRepaint(upper, lower, road, builder, captured(low));
  }

  /// If the first keeper leaves after a joint build, the winner may already have written both
  /// halves. A different surviving writer cannot supply the clear.
  private boolean passingPair(RoadMeeting.Witness lower, RoadMeeting.Witness upper) {
    return meeting.departing(upper.writer())
        || meeting.departing(upper.keeper())
            && road.equals(upper.writer())
            && road.equals(lower.writer());
  }

  /// Both vacant halves must belong to the same clear over an independently verified deck.
  private boolean takingRaisedPair(
      Position low, RoadMeeting.Witness lower, RoadMeeting.Witness upper) {
    var base = pairBase(low, lower.original());
    var deck = witnesses.get(base);
    return Objects.requireNonNull(upper.writer()).equals(lower.writer())
        && !meeting.covers(low)
        && vacantClear(low, lower)
        && deck != null
        && upper.keeper().equals(deck.keeper())
        && heldClaim(base, deck)
        && indexedPlacement(base, deck);
  }

  /// Only the lower clear can have replaced an earlier raised surface. The upper guard must
  /// describe the original plant or the exact air that remains.
  private boolean vacantUpperHalf(Position high, RoadMeeting.Witness upper) {
    var guard = upper.witnessed();
    return !meeting.covers(high)
        && (guard.equals(upper.original()) || guard.equals(upper.target()))
        && heldClaim(high, upper)
        && vacantClear(high, upper);
  }

  private boolean heldClaim(Position at, RoadMeeting.Witness witness) {
    var claim = claims.apply(at);
    return claim != null
        && claim.holding() == Formation.Holding.HELD
        && claim.original().equals(witness.original());
  }

  /// A vacant clear needs both the previous air write and the new clear's exact capture guard.
  private boolean vacantClear(Position at, RoadMeeting.Witness upper) {
    var cell = cells.get(at);
    var before = captured(at);
    return heldClear(upper, before, true)
        && cell != null
        && before.equals(cell.state())
        && cell.part().isEmpty()
        && meeting.guardedClear(at)
        && unclaimed(at);
  }

  private boolean unclaimed(Position at) {
    var positions = List.of(at);
    return !problem.ownBlocks(positions).contains(at)
        && !problem.builders(positions).containsKey(at);
  }

  /// An accepted deck underneath the clear must still stand, even when the new paint is identical.
  private boolean indexedPlacement(Position at, RoadMeeting.Witness deck) {
    return !deck.retired()
        && deck.writer() != null
        && meeting.roadExists(deck.writer())
        && solidPlacement(at)
        && RoadCheck.waterLevel(Objects.requireNonNull(cells.get(at)).state()) == null
        && RoadCheck.waterLevel(deck.target()) == null
        && indexedBase(at, deck);
  }

  /// A losing keeper must leave this plant held and clear while the winner lays its deck.
  boolean keeperClearsPlant(Position at, BlockState original) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    return solidPlacement(below) && clearancePlant(original, lower)
        || supportedPair(at, original) && solidPlacement(pairBase(at, original));
  }

  /// The two original halves can both be above the new deck. Check their exact saved pair and its
  /// supporting elevation separately from a clear of just the upper half.
  private boolean supportedPair(Position at, BlockState original) {
    String half = original.property("half", "");
    if (!half.equals("lower") && !half.equals("upper")) {
      return false;
    }
    var low = half.equals("lower") ? at : otherHalf(at, original);
    var high = new Position(low.x(), low.y() + 1, low.z());
    var lower = witnesses.get(low);
    var upper = witnesses.get(high);
    var base = pairBase(at, original);
    return meeting.covers(base)
        && !meeting.covers(low)
        && !meeting.covers(high)
        && witnesses.containsKey(base)
        && !witnesses.get(base).retired()
        && matchingClear(lower, upper);
  }

  private boolean matchingClear(
      RoadMeeting.@Nullable Witness lower, RoadMeeting.@Nullable Witness upper) {
    return lower != null
        && upper != null
        && matchingPair(lower, upper)
        && Objects.requireNonNull(lower.writer()).equals(upper.writer());
  }

  /// The keeper and the two originals survive a repaint. A common writer is checked separately.
  private boolean matchingPair(
      RoadMeeting.@Nullable Witness lower, RoadMeeting.@Nullable Witness upper) {
    return lower != null
        && upper != null
        && lower.writer() != null
        && upper.writer() != null
        && lower.keeper().equals(upper.keeper())
        && meeting.roadExists(upper.keeper())
        && plantPair(upper.original(), lower.original())
        && RoadCheck.air(upper.target())
        && (!rememberedWalk(lower)
            || clearRecord(lower, departingPair(lower)) && clearRecord(upper, false))
        && (RoadCheck.air(lower.target())
            || RoadLanes.bearing(lower.target()) && RoadCheck.waterLevel(lower.target()) == null);
  }

  private static boolean rememberedWalk(RoadMeeting.Witness lower) {
    return lower.observedBuilder() != null
        && lower.original().property("half", "").equals("lower")
        && RoadCheck.air(lower.target());
  }

  /// An observed builder belongs to the paved predecessor of the lower clear. It must be a
  /// different participant, and both halves must still be ordinary, dry clears.
  private boolean clearedWalk(RoadMeeting.Witness lower) {
    return rememberedWalk(lower)
        && meeting.roadExists(lower.observedBuilder())
        && lower.writer() != null
        && !lower.writer().equals(lower.observedBuilder())
        && ownedClear(lower)
        && RoadLanes.bearing(lower.witnessed())
        && RoadCheck.waterLevel(lower.witnessed()) == null;
  }

  /// The former walk may still be present before apply. Once it is gone, require two vacant cells
  /// and a positive answer for the exact deck that continues beneath them.
  private boolean verifiesClearedWalk(Position at, RoadMeeting.Witness lower, Position above) {
    var positions = List.of(at, above);
    var own = problem.ownBlocks(positions);
    var builders = problem.builders(positions);
    if (own.contains(at)
        || own.contains(above)
        || builders.containsKey(above)
        || !captured(above).equals(Objects.requireNonNull(witnesses.get(above)).target())) {
      return false;
    }
    var before = captured(at);
    if (before.equals(lower.witnessed())) {
      var builder = builders.get(at);
      return builder != null && builder.element().equals(lower.observedBuilder());
    }
    var base = pairBase(at, lower.original());
    var deck = witnesses.get(base);
    return before.equals(lower.target())
        && !builders.containsKey(at)
        && deck != null
        && deck.keeper().equals(lower.keeper())
        && indexedBase(base, deck);
  }

  private BlockState captured(Position at) {
    return problem.world().blockState((int) at.x(), (int) at.y(), (int) at.z());
  }

  private static Position otherHalf(Position at, BlockState state) {
    long step = state.property("half", "").equals("lower") ? 1 : -1;
    return new Position(at.x(), at.y() + step, at.z());
  }

  private static Position pairBase(Position at, BlockState state) {
    long drop = state.property("half", "").equals("lower") ? 1 : 2;
    return new Position(at.x(), at.y() - drop, at.z());
  }

  /// Before the first build the keeper's own guard can still show the original plant.
  boolean standingPlant(Position at, BlockState before) {
    var witness = witnesses.get(at);
    if (witness == null
        || !witness.retired()
        || road.equals(witness.keeper())
        || !meeting.roadExists(witness.keeper())
        || !before.equals(witness.original())
        || !before.equals(witness.witnessed())
        || !keeperClearsPlant(at, before)) {
      return false;
    }
    if (RoadMaterials.simplePlant(before)) {
      return unclaimedPlant(at);
    }
    if (!supportedPair(at, before) || !witness.keeper().equals(witness.writer())) {
      return false;
    }
    return standingHalf(at) && standingHalf(otherHalf(at, before));
  }

  /// A still standing pair has two exact guards and no evidence of an intervening build. Check the
  /// other half even when the obstruction that prompted the check was only one cell.
  private boolean standingHalf(Position at) {
    var witness = witnesses.get(at);
    return witness != null && witness.retired() && standingOriginal(at, witness);
  }

  /// Only the keeper's unapplied write can leave its original standing without a live owner.
  private boolean standingOriginal(Position at, RoadMeeting.Witness witness) {
    return witness.unbuiltBy(witness.keeper())
        && meeting.guardedVegetation(at, witness.original())
        && unclaimedPlant(at);
  }

  private boolean unclaimedPlant(Position at) {
    return unclaimed(at)
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z());
  }

  /// The original must be a single plant or the exact upper half of the one below.
  private boolean clearancePlant(BlockState original, RoadMeeting.@Nullable Witness lower) {
    return lower != null
        && !lower.retired()
        && meeting.roadExists(lower.keeper())
        && (RoadMaterials.simplePlant(original) || plantPair(original, lower.original()));
  }

  /// An accepted write is not proof of ownership. Without a live answer or transfer, only the
  /// unchanged original may go through the normal natural-ground test.
  boolean conflicts(Position at, BlockState before, boolean own) {
    var witness = witnesses.get(at);
    if (witness == null) {
      return false;
    }
    if (replacingUpperClear(at, witness)) {
      if (witness.original().property("half", "").equals("lower")
          && (meeting.departing(witness.keeper()) || departingPair(witness))) {
        var above = otherHalf(at, witness.original());
        var partner = witnesses.get(above);
        return own || partner == null || !takingRaisedPair(above, partner);
      }
      return own || !coversUpperClear(at, before, witness);
    }
    if (!own && CoveredGround.temporary(witness.original(), before)) {
      if (verifiedCover(at, witness, before)) {
        return false;
      }
    }
    if (own) {
      return at.equals(witness.verifiedReturn())
          || !matches(witness, before) && !settled(witness, before, road);
    }
    return !before.equals(witness.original());
  }

  /// Recheck the actual builder above the returned soil, including an indexed fitted fill.
  private boolean verifiedCover(Position at, RoadMeeting.Witness witness, BlockState before) {
    var above = CoveredGround.above(at);
    return witness.coveredSoilBy(
            road, before, witnesses.get(above), captured(above), indexedBuilder(above))
        || pendingSoilCover(at, witness, before, above)
        || (witness.holdsReturnedSoil(road, witness.original(), before)
                || witness.restoredBy(road) && witness.witnessed().equals(before))
            && RoadEvidence.SoilSupport.inspect(problem, List.of(at, above))
                .fittedCover(
                    at, witness.original(), savedSoil.apply(above), captured(above), ground);
  }

  /// Both pending returns must still carry their own exact guards. Only the keeper's live paving
  /// can explain an unowned dirt predecessor when the earlier grass receipt no longer matches.
  private boolean pendingSoilCover(
      Position at, RoadMeeting.Witness soil, BlockState before, Position above) {
    var lower = plants.priorReturns().get(at);
    var upper = plants.priorReturns().get(above);
    return lower != null
        && upper != null
        && lower.repeats(road, soil, before, soil.original())
        && upper.repeats(road, witnesses.get(above), captured(above), upper.original())
        && RoadMaterials.bearsLane(upper.predecessor())
        && RoadCheck.waterLevel(upper.predecessor()) == null
        && road.equals(indexedBuilder(above));
  }

  /// Check a new held original against the finished deck. A clear above the deck needs its own
  /// placement immediately below, holding the exact soil that still supports the plant.
  boolean holdsFittedPlant(Position at, BlockState before) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    return plants.permits(
            at, before, witnesses.get(at), road, problem, captured(below), savedSoil.apply(below))
        && holdsPlant(at, before, below);
  }

  /// A follower's return can supply a fresh original. Existing witnesses need the same proof as a
  /// fitted plant, including the keeper's earlier unapplied guard.
  boolean holdsReturnedPlant(Position at, BlockState before) {
    if (RoadMaterials.soilPlantHalf(before)) {
      return holdsReturnedPair(RoadMaterials.lowerHalf(at, before));
    }
    return holdsFollowerPlant(at, before);
  }

  /// Recheck the guarded lower placement and both held originals against the finished edit.
  private boolean holdsReturnedPair(Position lower) {
    var upper = new Position(lower.x(), lower.y() + 1, lower.z());
    var high = cells.get(upper);
    var plant = captured(upper);
    return high != null
        && high.part().isEmpty()
        && RoadCheck.air(high.state())
        && meeting.guardedClear(upper)
        && plant.equals(guardedPlants.get(upper))
        && holdsOriginal(upper, plant)
        && plants.permitsFollower(upper, plant, witnesses.get(upper), road)
        && holdsFollowerPlant(lower, captured(lower));
  }

  private boolean holdsFollowerPlant(Position at, BlockState before) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    return plants.permitsFollower(at, before, witnesses.get(at), road)
        && holdsPlant(at, before, below);
  }

  private boolean holdsPlant(Position at, BlockState before, Position below) {
    if (!before.equals(guardedPlants.get(at)) || !holdsOriginal(at, before)) {
      return false;
    }
    if (solidPlacement(at)) {
      return RoadCheck.waterLevel(Objects.requireNonNull(cells.get(at)).state()) == null;
    }
    var cell = cells.get(at);
    return cell != null
        && cell.part().isEmpty()
        && RoadCheck.air(cell.state())
        && meeting.guardedClear(at)
        && meeting.roadRoomBase(at) != null
        && solidPlacement(below)
        && RoadCheck.waterLevel(Objects.requireNonNull(cells.get(below)).state()) == null
        && holdsOriginal(below, captured(below));
  }

  private boolean holdsOriginal(Position at, BlockState original) {
    var claim = claims.apply(at);
    return claim != null
        && claim.holding() == Formation.Holding.HELD
        && claim.original().equals(original);
  }

  boolean releasedSoil(Position at) {
    return soilReleases.containsKey(at);
  }

  /// A released fill still needs its exact earlier restoration and a fresh held original. The new
  /// guard covers either vacant air or a complete plant returned by the fitted earthwork.
  boolean verifiesSoilRelease(
      Position at, BlockState before, boolean own, @Nullable Builder builder) {
    var release = soilReleases.get(at);
    return release != null
        && !own
        && !witnesses.containsKey(at)
        && before.equals(release.guard())
        && release.returned() != null
        && (release.returned().matchesSoil(release.witness(), road, ground)
            || builder != null && release.returned().matchesAir(release.witness(), road))
        && holdsOriginal(at, before)
        && Objects.requireNonNull(cells.get(at)).state().equals(release.target())
        && RoadCheck.waterLevel(release.target()) == null
        && matchesReleasedGround(at, before, builder);
  }

  private boolean matchesReleasedGround(Position at, BlockState before, @Nullable Builder builder) {
    if (builder == null) {
      return before.equals(new BlockState("minecraft:air", Map.of())) && solidPlacement(at);
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    return builder.followsTarget()
        && RoadMaterials.rootedPlant(ground, before, captured(below))
        && holdsFittedPlant(at, before);
  }

  /// A changed foreign block needs the exact accepted state and an applicable live builder.
  boolean permits(Position at, BlockState before, @Nullable Builder builder) {
    var witness = witnesses.get(at);
    if (witness == null) {
      return false;
    }
    if (meeting.writesDeck(at)) {
      // An upper clear has no live builder. Even a matching name or transfer cannot authorize it.
      if (replacingUpperClear(at, witness)) {
        return false;
      }
      return provesBuilder(at, before, witness, builder);
    }
    if (meeting.railBase(at) != null) {
      return replacesRail(at, before, witness, builder);
    }
    return restores(at, cells.get(at))
        && (provesBuilder(at, before, witness, builder)
            || builder == null
                && (priorClear(at, witness, before) || repeatsPlantReturn(at, witness, before)));
  }

  /// The air guard needs either the indexed slab under a paired return or the keeper's already
  /// restored soil with no remaining claim below.
  private boolean repeatsPlantReturn(Position at, RoadMeeting.Witness upper, BlockState before) {
    if (!RoadCheck.air(before)) {
      return false;
    }
    if (RoadMaterials.soilPlantHalf(upper.original())) {
      var lower = RoadMaterials.lowerHalf(at, upper.original());
      var soil = new Position(lower.x(), lower.y() - 1, lower.z());
      return !cells.containsKey(soil)
          && plants.returnsPair(
              problem,
              ground,
              lower,
              savedSoil.apply(soil),
              witnesses::get,
              pos -> cells.containsKey(pos) && restores(pos, cells.get(pos)));
    }
    if (!RoadMaterials.growsOnSoil(upper.original())) {
      return false;
    }

    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    var restoration = cells.get(below);
    var target = Objects.requireNonNull(cells.get(at)).state();
    if (lower == null && restoration == null) {
      return plants.returnsOverRestoredSoil(
          problem, ground, at, upper, before, target, savedSoil.apply(below));
    }
    return repeatsPairedReturn(at, upper, before, below, lower, restoration);
  }

  /// Check the two giving-back claims against the live paving and the exact earlier guards.
  private boolean repeatsPairedReturn(
      Position at,
      RoadMeeting.Witness upper,
      BlockState before,
      Position below,
      RoadMeeting.@Nullable Witness lower,
      @Nullable LoweredCell restoration) {
    var prior = plants.priorReturns().get(at);
    var soil = plants.priorReturns().get(below);
    var positions = List.of(at, below);
    var own = problem.ownBlocks(positions);
    return prior != null
        && prior.repeats(road, upper, before, Objects.requireNonNull(cells.get(at)).state())
        && soil != null
        && restoration != null
        && restores(below, restoration)
        && soil.repeats(road, lower, captured(below), restoration.state())
        && RoadMaterials.rootedPlant(ground, upper.original(), restoration.state())
        && RoadLanes.bearing(soil.predecessor())
        && RoadCheck.waterLevel(soil.predecessor()) == null
        && !own.contains(at)
        && own.contains(below)
        && problem.builders(positions).isEmpty();
  }

  /// A former upper clear is distinct from a restoration. Require its own evidence even if the
  /// ordinary ownership path could match an earlier name or a transfer.
  private boolean replacingUpperClear(Position at, RoadMeeting.Witness witness) {
    return meeting.writesDeck(at)
        && (RoadCheck.air(witness.target())
            || RoadCheck.air(witness.witnessed()) && RoadMaterials.growsOnSoil(witness.original()))
        && VanillaTraits.foliage().contains(witness.original().block())
        && RoadCheck.air(captured(at));
  }

  /// Only a vacant, held plant clear may receive a new upper layer. The lower deck must be present
  /// in this proposal and still indexed in the capture, even when its paint stays.
  private boolean coversUpperClear(Position at, BlockState before, RoadMeeting.Witness upper) {
    if (!RoadCheck.air(upper.target())) {
      return repeatsRaise(at, before, upper);
    }
    if (!heldClear(upper, before, false) || !solidPlacement(at) || !heldByKeeper(at, upper)) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (lower != null && lower.retired()) {
      return raisesOverRestoration(at, upper, below, lower);
    }
    if (lower == null
        || !heldByKeeper(below, lower)
        || !upper.keeper().equals(lower.keeper())
        || !solidPlacement(below)) {
      return false;
    }
    return coversOverPlacement(at, upper, below, lower);
  }

  /// Independently check the lowered layers, the two held originals and the live builder of the
  /// guarded predecessor. An accepted placement alone cannot establish a vacant plant clear.
  private boolean repeatsRaise(Position at, BlockState before, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    return lower != null
        && plants.pendingRaise(road, at, upper, below, lower, ground)
        && before.equals(upper.witnessed())
        && unclaimedPlant(at)
        && heldClaim(at, upper)
        && heldClaim(below, lower)
        && solidPlacement(at)
        && solidPlacement(below)
        && upper.target().equals(Objects.requireNonNull(cells.get(at)).state())
        && lower.target().equals(Objects.requireNonNull(cells.get(below)).state())
        && lower.witnessed().equals(captured(below))
        && road.equals(indexedBuilder(below));
  }

  /// A cover with properties needs the keeper's exact accepted guard and dry paving at both levels.
  private boolean coversOverPlacement(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    if (RoadMaterials.PINK_PETALS.equals(upper.original().block())
        || RoadMaterials.SNOW.equals(upper.original().block())) {
      return upper.coversClear(road, lower, acceptedClears.get(at), ground)
          && RoadCheck.waterLevel(Objects.requireNonNull(cells.get(at)).state()) == null
          && indexedPlacement(below, lower);
    }
    boolean paired =
        Objects.requireNonNull(upper.writer()).equals(lower.writer())
            && plantPair(upper.original(), lower.original());
    boolean held = upper.keeper().equals(upper.writer()) && clearancePlant(upper.original(), lower);
    return (paired || held || coversLowerHalf(at, upper)) && indexedBase(below, lower);
  }

  /// A rising road may replace a single cleared plant while returning the original soil below.
  /// Check the lowered restoration and the live builder of its predecessor independently.
  private boolean raisesOverRestoration(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    var restoration = cells.get(below);
    if (!directWrite(upper)
        || !directWrite(lower)
        || !upper.matchesClearGuard(acceptedClears.get(at))
        || restoration == null
        || RoadCheck.air(restoration.state())
        || !restores(below, restoration)
        || !captured(below).equals(lower.target())
        || !RoadLanes.bearing(lower.target())
        || RoadCheck.waterLevel(lower.target()) != null) {
      return false;
    }

    var positions = List.of(at, below);
    var own = problem.ownBlocks(positions);
    return own.contains(below)
        && !own.contains(at)
        && problem.builders(positions).isEmpty()
        && RoadMaterials.rootedPlant(ground, upper.original(), lower.original());
  }

  /// The owner must have written this layer directly, without a debt or transfer.
  private boolean directWrite(RoadMeeting.Witness witness) {
    return road.equals(witness.keeper())
        && road.equals(witness.writer())
        && witness.applied() == null
        && witness.observedBuilder() == null
        && witness.settled() == null
        && witness.transferredFrom() == null
        && witness.successor() == null
        && witness.transferredState() == null;
  }

  /// A returning walk may cover the lower clear only while the upper remains held and empty.
  private boolean coversLowerHalf(Position at, RoadMeeting.Witness lower) {
    if (!lower.keeper().equals(lower.writer())
        || !lower.original().property("half", "").equals("lower")) {
      return false;
    }
    var above = otherHalf(at, lower.original());
    var upper = witnesses.get(above);
    var cell = cells.get(above);
    var before = captured(above);
    return upper != null
        && matchingClear(lower, upper)
        && heldClear(upper, before, false)
        && heldByKeeper(above, upper)
        && cell != null
        && cell.part().isEmpty()
        && RoadCheck.air(cell.state())
        && meeting.guardedClear(above)
        && unclaimed(above);
  }

  private boolean heldClear(RoadMeeting.Witness upper, BlockState before, boolean passing) {
    return !upper.retired() && before.equals(upper.target()) && clearRecord(upper, passing);
  }

  private boolean clearRecord(RoadMeeting.Witness upper, boolean passing) {
    return upper.writer() != null
        && meeting.roadExists(upper.writer())
        && meeting.roadExists(upper.keeper())
        && upper.applied() == null
        && (upper.observedBuilder() == null || clearedWalk(upper))
        && upper.settled() == null
        && upper.transferredFrom() == null
        && upper.successor() == null
        && upper.transferredState() == null
        && upper.target().block().equals("minecraft:air")
        && upper.target().properties().isEmpty()
        && clearGuard(upper, passing);
  }

  /// After apply, the keeper's guard can still describe the raised layer it just cleared.
  private boolean clearGuard(RoadMeeting.Witness upper, boolean passing) {
    var guard = upper.witnessed();
    return guard.equals(upper.target())
        || guard.equals(upper.original())
        || (upper.keeper().equals(upper.writer()) || passing && meeting.departing(upper.writer()))
            && RoadLanes.bearing(guard)
            && RoadCheck.waterLevel(guard) == null;
  }

  private boolean heldByKeeper(Position at, RoadMeeting.Witness witness) {
    if (!road.equals(witness.keeper())) {
      return claims.apply(at) == null;
    }
    return heldClaim(at, witness);
  }

  private boolean departingPair(RoadMeeting.Witness lower) {
    return road.equals(lower.keeper()) && meeting.departing(lower.writer());
  }

  private boolean ownedClear(RoadMeeting.Witness lower) {
    return lower.keeper().equals(lower.writer()) || departingPair(lower);
  }

  /// A clear, yielding restoration or unrelated part cannot continue a deck.
  private boolean solidPlacement(Position at) {
    var cell = cells.get(at);
    if (cell == null || !meeting.writesDeck(at) || !RoadLanes.bearing(cell.state())) {
      return false;
    }
    var part = cell.part().orElse(null);
    if (part == null) {
      return false;
    }
    var role = part.role().spatialClass();
    return role == SpatialClass.SURFACE || role == SpatialClass.EDGE;
  }

  /// Recheck the live lower block independently of the changed-cell list. A transfer without a
  /// positive builder answer cannot establish that the earlier installation still stands.
  private boolean indexedBase(Position below, RoadMeeting.Witness lower) {
    var before = captured(below);
    if (!before.equals(lower.target()) || !RoadLanes.bearing(before)) {
      return false;
    }
    var name = indexedBuilder(below);
    if (name == null) {
      return false;
    }
    return name.equals(lower.writer())
        || name.equals(lower.keeper())
        || name.equals(lower.observedBuilder()) && before.equals(lower.witnessed())
        || name.equals(lower.transferredFrom()) && transfer(below, before, lower);
  }

  /// Resolve the live owner only when the two index views agree and the road still exists.
  private @Nullable Name indexedBuilder(Position below) {
    var positions = List.of(below);
    var builder = problem.builders(positions).get(below);
    var own = problem.ownBlocks(positions).contains(below);
    if (builder != null && own && !road.equals(builder.element())) {
      return null;
    }
    var name = builder == null ? own ? road : null : builder.element();
    return name != null && meeting.roadExists(name) ? name : null;
  }

  /// The keeper and the indexed writer can differ. Either participant can see the other's installed
  /// paving, even while its replacement is still only a proposal.
  boolean sharedPaving(Position at, BlockState before, RoadMeeting.Witness witness) {
    if (!RoadLanes.bearing(before)) {
      return false;
    }
    var positions = List.of(at);
    var builder = problem.builders(positions).get(at);
    if (builder != null) {
      return provesBuilder(at, before, witness, builder);
    }
    return !road.equals(witness.keeper())
        && road.equals(witness.writer())
        && before.equals(witness.target())
        && problem.ownBlocks(positions).contains(at);
  }

  /// An indexed clear can leave no builder on air. Only its keeper may restore the original over
  /// the exact cleared state. A pending debt may have no current writer.
  private boolean priorClear(Position at, RoadMeeting.Witness witness, BlockState before) {
    return RoadCheck.air(before)
        && before.equals(witness.target())
        && (witness.writer() == null || road.equals(witness.writer()) || pairedClear(at, witness));
  }

  /// The last writer cleared the upper half when it covered the lower one. Only the keeper
  /// returning both originals together can use that writer's clear without a live air builder.
  private boolean pairedClear(Position at, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    var restoration = cells.get(below);
    return upper.writer() != null
        && meeting.roadExists(upper.writer())
        && lower != null
        && Objects.requireNonNull(upper.writer()).equals(lower.writer())
        && plantPair(upper.original(), lower.original())
        && Objects.requireNonNull(cells.get(at)).state().equals(upper.original())
        && restoration != null
        && restoration.state().equals(lower.original())
        && restores(below, restoration);
  }

  /// A moved turn can open a main's rim after the main proposed its rail. Only the main can
  /// withdraw that proposal. Both layers must still be vacant and have their original guards.
  private boolean pendingRail(Position at, RoadMeeting.Witness upper) {
    var owner = upper.keeper();
    if (road.equals(owner)
        || meeting.departing(owner)
        || !upper.equals(witnesses.get(at))
        || !upper.equals(openingRails.get(at))
        || !meeting.openedPeerRail(at, owner)
        || !vacantProposal(at, upper, owner)) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    var surfaces = peerSurfaces.get(owner);
    return lower != null
        && !lower.retired()
        && surfaces != null
        && upper.target().equals(surfaces.get(at))
        && lower.target().equals(surfaces.get(below))
        && RoadConnections.walkableBlock(lower.target())
        && vacantProposal(below, lower, owner);
  }

  private boolean vacantProposal(Position at, RoadMeeting.Witness witness, Name owner) {
    return witness.unbuiltBy(owner)
        && witness.original().equals(new BlockState("minecraft:air", Map.of()))
        && witness.original().equals(captured(at))
        && !RoadCheck.air(witness.target())
        && RoadCheck.waterLevel(witness.target()) == null
        && !cells.containsKey(at)
        && claims.apply(at) == null
        && unclaimed(at)
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z());
  }

  /// Only an exact adjacent rail held by the active owner may retire. A matching block without its
  /// indexed builder, or a different material, is still an obstruction.
  boolean openingRail(Position at, Name owner) {
    var witness = openingRails.get(at);
    if (witness == null
        || !owner.equals(witness.keeper())
        || !witness.retired()
        || !RoadCheck.air(witness.original())
        || witness.writer() != null && !owner.equals(witness.writer())
        || witness.writer() == null && !RoadCheck.air(witness.target())
        || problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
      return false;
    }
    return pendingRail(at, witness) || installedOpening(at, owner, witness);
  }

  /// A built opening still requires its exact indexed owner and a dry rail or withdrawal.
  private boolean installedOpening(Position at, Name owner, RoadMeeting.Witness witness) {
    var builder = problem.builders(List.of(at)).get(at);
    var before = captured(at);
    return builder != null
        && owner.equals(builder.element())
        && !RoadCheck.air(before)
        && RoadCheck.waterLevel(before) == null
        && (witness.writer() == null
            ? before.equals(witness.witnessed())
            : installedRail(witness, before, owner));
  }

  /// Another keeper can take back its old railing after this road solves. The actual owner must
  /// still be known, and the old block must be outside the winning deck at this elevation.
  boolean retiring(Position at, BlockState before) {
    var witness = witnesses.get(at);
    if (witness == null
        || !witness.retired()
        || witness.keeper().equals(road)
        || !meeting.roadExists(witness.keeper())
        || meeting.covers(at)
        || standingHalf(witness, before)
        || RoadCheck.waterLevel(before) != null) {
      return false;
    }
    if (problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
      return false;
    }
    var positions = List.of(at);
    var builder = problem.builders(positions).get(at);
    if (builder == null && problem.ownBlocks(positions).contains(at)) {
      return settled(witness, before, road)
          || matches(witness, before)
              && (road.equals(witness.writer())
                  || road.equals(witness.observedBuilder()) && before.equals(witness.witnessed()));
    }
    return provesBuilder(at, before, witness, builder);
  }

  private static boolean matches(RoadMeeting.Witness witness, BlockState before) {
    return before.equals(witness.target())
        || before.equals(witness.witnessed())
        || before.equals(witness.applied());
  }

  /// A builder for the proposed walk cannot establish that the original plant was installed.
  private static boolean standingHalf(RoadMeeting.Witness witness, BlockState before) {
    return before.equals(witness.original())
        && before.properties().containsKey("half")
        && VanillaTraits.foliage().contains(before.block());
  }

  /// Neighbor updates can change a verified predecessor's properties. Only its live builder can
  /// vouch for the exact settled state. It cannot extend the scope of a transfer.
  private static boolean settled(RoadMeeting.Witness witness, BlockState before, Name builder) {
    return builder.equals(witness.writer())
        && builder.equals(witness.observedBuilder())
        && !builder.equals(witness.transferredFrom())
        && witness.target() != null
        && before.block().equals(witness.target().block())
        && before.equals(witness.settled());
  }

  private boolean provesBuilder(
      Position at, BlockState before, RoadMeeting.Witness witness, @Nullable Builder builder) {
    if (builder == null) {
      return matches(witness, before) && transfer(at, before, witness);
    }
    var name = builder.element();
    if (!meeting.roadExists(name)) {
      return false;
    }
    if (settled(witness, before, name)) {
      return true;
    }
    if (!matches(witness, before)) {
      return false;
    }
    return name.equals(witness.writer())
        || name.equals(witness.keeper())
        || meeting.joins(at, name)
        || name.equals(witness.observedBuilder()) && before.equals(witness.witnessed())
        || name.equals(witness.transferredFrom()) && transfer(at, before, witness);
  }

  /// A transfer is specific to its position and state. A departing successor can still vouch for
  /// the earlier adoption when the current keeper has accepted this exact position.
  private boolean transfer(Position at, BlockState before, RoadMeeting.Witness witness) {
    var successor = witness.successor();
    var from = witness.transferredFrom();
    if (from == null
        || successor == null
        || from.equals(successor)
        || !before.equals(witness.transferredState())
        || !meeting.roadExists(successor)) {
      return false;
    }
    return successor.equals(witness.writer())
        || successor.equals(witness.keeper())
        || witness.handedOn()
            && witness.keeper().equals(witness.writer())
            && meeting.departing(successor)
        || meeting.joins(at, successor)
        || successor.equals(road) && meeting.writesDeck(at);
  }

  private Stop stop(Position at, String reason) {
    return meeting.stop(at, reason);
  }

  /// A standing rail needs its own indexed predecessor and a matching handover of the deck below.
  /// The keeper retains the upper original while the winning road supplies new paint.
  private boolean replacesRail(
      Position at, BlockState before, RoadMeeting.Witness upper, @Nullable Builder builder) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    if (upper.retired()) {
      return false;
    }
    if (builder == null) {
      // An unbuilt proposal has no builder. Both layers must still be vacant.
      var writer = upper.keeper();
      return lower != null
          && upper.target().block().endsWith("_wall")
          && upper.unbuiltBy(writer)
          && lower.unbuiltBy(writer)
          && lower.original().equals(captured(below))
          && acceptedRailBase(below, lower)
          && unclaimed(at)
          && unclaimed(below)
          && vacatedRail(at, before, upper, writer, below, lower);
    }
    if (!provesBuilder(at, before, upper, builder)) {
      return false;
    }
    var name = builder.element();
    if (at.equals(upper.verifiedReturn())) {
      return upper.writer() == null
          ? replacesReturnedPaving(at, before, upper, name)
          : repeatsReturnedPaving(at, before, upper, name);
    }
    if (!installedRail(upper, before, name)) {
      return false;
    }
    return pairedRail(at, before, upper, name, below, lower);
  }

  /// A new rail can take the exact paving a required input is about to return to air. The
  /// independent election must still put a local bearing edge under it. There was no old rail.
  private boolean replacesReturnedPaving(
      Position at, BlockState before, RoadMeeting.Witness upper, Name builder) {
    var base = meeting.railBase(at);
    return !road.equals(builder)
        && !meeting.departing(builder)
        && upper.returnedAirBy(builder, before)
        && heldByKeeper(at, upper)
        && !problem.ownBlocks(List.of(at)).contains(at)
        && base != null
        && solidPlacement(base);
  }

  /// A repeated rail still sees the keeper's paving. Check the new election, both accepted targets
  /// and the live predecessor at each elevation independently of the saved pair.
  private boolean repeatsReturnedPaving(
      Position at, BlockState before, RoadMeeting.Witness upper, Name builder) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    var base = meeting.railBase(at);
    var rail = cells.get(at);
    if (lower == null
        || lower.retired()
        || rail == null
        || !upper.takesReturnedAir(builder, road, before, null)
        || !upper.target().equals(rail.state())
        || !heldByKeeper(at, upper)
        || meeting.departing(builder)
        || base == null
        || !solidPlacement(base)
        || !acceptedRailBase(below, lower)) {
      return false;
    }

    var pair = List.of(at, below);
    if (!problem.ownBlocks(pair).isEmpty()) {
      return false;
    }
    var lowerBuilder = problem.builders(pair).get(below);
    if (lowerBuilder == null) {
      return heldClaim(below, lower) && RoadHandover.supportsRail(lower, road, captured(below));
    }
    return repeatsAdoptedBase(below, lower, builder, lowerBuilder)
        && repeatsConnectedWall(upper, before, builder);
  }

  /// Both kinds of repeat require an independently elected bearing layer with its original air.
  private boolean acceptedRailBase(Position below, RoadMeeting.Witness lower) {
    return !lower.retired()
        && solidPlacement(below)
        && lower.target().equals(Objects.requireNonNull(cells.get(below)).state())
        && lower.original().equals(new BlockState("minecraft:air", Map.of()));
  }

  /// The old keeper can still own both indexed blocks. The base must have a separate unchanged
  /// adoption, while the rail's direct guard may differ only in its connection properties.
  private boolean repeatsAdoptedBase(
      Position below, RoadMeeting.Witness lower, Name keeper, Builder builder) {
    var before = captured(below);
    return keeper.equals(builder.element())
        && keeper.equals(lower.keeper())
        && heldByKeeper(below, lower)
        && lower.applied() == null
        && lower.settled() == null
        && lower.observedBuilder() == null
        && lower.witnessed().equals(before)
        && RoadCheck.waterLevel(before) == null
        && adoptedRail(lower, before, keeper);
  }

  /// The upper layer cannot stand for a different builder's deck. Keep the original claim with its
  /// keeper unless that keeper is explicitly departing.
  private boolean pairedRail(
      Position at,
      BlockState before,
      RoadMeeting.Witness upper,
      Name name,
      Position below,
      RoadMeeting.@Nullable Witness lower) {
    if (road.equals(name)
        || lower == null
        || lower.retired()
        || !indexedBase(below, lower)
        || !meeting.roadExists(upper.keeper())
        || !heldByKeeper(at, upper) && !meeting.departing(upper.keeper())) {
      return false;
    }

    var lowerBuilder = problem.builders(List.of(below)).get(below);
    if (lowerBuilder == null || !name.equals(lowerBuilder.element())) {
      return false;
    }
    return canTakeRail(at, before, upper, name, below, lower);
  }

  /// Both cells belong to the same live builder. Match either its direct placement or an earlier
  /// adoption before changing the railing above it.
  private boolean canTakeRail(
      Position at,
      BlockState before,
      RoadMeeting.Witness upper,
      Name name,
      Position below,
      RoadMeeting.Witness lower) {
    if (name.equals(lower.writer()) && name.equals(upper.writer())) {
      return meeting.joins(below, name)
          || meeting.departing(name)
          || lower.pendingPavingBy(name, captured(below))
              && vacatedRail(at, before, upper, name, below, lower);
    }
    return adoptedRail(lower, captured(below), name)
        && (adoptedRail(upper, before, name)
            || road.equals(upper.writer()) && vacatedRail(at, before, upper, name, below, lower));
  }

  /// The new rail can keep a connected wall's exact guard over either a direct placement or a
  /// separately transferred base. The former road must have vacated both layers.
  private boolean vacatedRail(
      Position at,
      BlockState before,
      RoadMeeting.Witness upper,
      Name builder,
      Position below,
      RoadMeeting.Witness lower) {
    var air = new BlockState("minecraft:air", Map.of());
    return meeting.takesVacatedRim(at, below, builder)
        && builder.equals(upper.keeper())
        && builder.equals(lower.keeper())
        && upper.direct()
        && upper.original().equals(air)
        && lower.original().equals(air)
        && heldByKeeper(below, lower)
        && solidPlacement(below)
        && problem.ownBlocks(List.of(at, below)).isEmpty()
        && before.equals(upper.witnessed())
        && (before.equals(air) || repeatsConnectedWall(upper, before, builder))
        && RoadCheck.waterLevel(before) == null
        && upper.target().equals(Objects.requireNonNull(cells.get(at)).state());
  }

  /// Repainting an adopted rail still sees the original builder. Require a separate transfer to
  /// this road at both elevations, including the exact state of each prior placement.
  private boolean adoptedRail(RoadMeeting.Witness witness, BlockState before, Name builder) {
    return road.equals(witness.writer())
        && road.equals(witness.successor())
        && builder.equals(witness.transferredFrom())
        && before.equals(witness.transferredState())
        && before.equals(witness.target());
  }

  /// Only connection changes on a wall can accompany a separate adoption of the base.
  private static boolean repeatsConnectedWall(
      RoadMeeting.Witness upper, BlockState before, Name builder) {
    return before.block().startsWith("minecraft:")
        && before.block().endsWith("_wall")
        && installedRail(upper, before, builder);
  }

  /// A wall's arms can change on placement. Only the exact witnessed block with the same material
  /// and unchanged non-connection properties can stand for its written state.
  static boolean installedRail(RoadMeeting.Witness upper, BlockState before, Name builder) {
    if (before.equals(upper.target())
        || before.equals(upper.applied())
        || settled(upper, before, builder)) {
      return true;
    }
    var target = upper.target();
    return target != null
        && before.equals(upper.witnessed())
        && before.block().equals(target.block())
        && before.block().startsWith("minecraft:")
        && (before.block().endsWith("_wall") || before.block().endsWith("_fence"))
        && fixedProperties(before).equals(fixedProperties(target));
  }

  /// An exact captured wall may differ from its painted state only in the connections.
  static boolean connectedWall(BlockState target, BlockState before) {
    return target.block().equals(before.block())
        && target.block().startsWith("minecraft:")
        && target.block().endsWith("_wall")
        && RoadCheck.waterLevel(before) == null
        && fixedProperties(target).equals(fixedProperties(before));
  }

  private static Map<String, String> fixedProperties(BlockState state) {
    var properties = new TreeMap<>(state.properties());
    for (var side : List.of("north", "south", "east", "west", "up")) {
      properties.remove(side);
    }
    return properties;
  }
}
