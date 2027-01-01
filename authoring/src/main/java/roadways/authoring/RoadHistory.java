package roadways.authoring;

import static roadways.authoring.GroundWire.column;
import static roadways.authoring.GroundWire.require;

import earthworks.authoring.Formation;
import earthworks.authoring.GroundHistory;
import earthworks.authoring.NaturalGround;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.JunctionDetail;
import roadways.RoadDetail;
import roadways.authoring.GroundCatalog.Entry;
import roadways.authoring.RoadDeck.Refusal;

/// The accepted component store and one participant's working view. The full history answers ground
/// and guard queries. Only the selected history may retire cells or publish claims.
final class RoadHistory {
  private static final StoreName CATALOG = StoreName.parse("ground.aer");
  private static final StoreName GROUND = StoreName.parse("ground.aeground");
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");

  /// The first bearing height and water observation for a station or outline column.
  record Survey(int height, boolean water) {}

  /// A peer junction can ask about original ground before the road has elected its participants.
  /// Read the same verified store without reopening the road or following its junctions again.
  record Saved(GroundCatalog catalog, @Nullable GroundFile ground, Optional<ByteBuffer> bytes) {
    static Saved read(Problem problem) throws LoweringRefusal {
      var index = problem.storeFile(CATALOG);
      var bytes = problem.storeFile(GROUND);
      require(
          index.isPresent() == bytes.isPresent(),
          "missing " + (index.isEmpty() ? CATALOG.path() : GROUND.path()));
      var catalog =
          index.isEmpty()
              ? new GroundCatalog()
              : GroundCatalog.read(index.get(), bytes.orElseThrow());
      var accepted = bytes.isEmpty() ? null : GroundFile.read(bytes.get(), catalog.anchor);
      if (accepted != null) {
        catalog.verify(accepted);
      }
      return new Saved(catalog, accepted, bytes);
    }

    BlockState original(Problem problem, Position at) {
      var current =
          problem
              .world()
              .blockState(
                  Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
      return ground != null && ground.hasColumn(at) ? ground.original(at) : current;
    }
  }

  /// The target and the member-only inputs used for history, handover and inspection.
  record Participants(
      Name target,
      boolean junction,
      RoadPeers.Neighborhood neighbors,
      List<Element> junctionTypes) {
    Participants(
        Name target,
        boolean junction,
        List<Element> roads,
        List<Element> junctions,
        List<Element> junctionTypes) {
      this(target, junction, new RoadPeers.Neighborhood(roads, junctions), junctionTypes);
    }

    List<Element> roads() {
      return neighbors.roads();
    }

    List<Element> junctions() {
      return neighbors.junctions();
    }

    /// The keeper of a column under the new deck may have moved away before this road arrived.
    /// Include that keeper and the writer even though neither line need be in the neighborhood.
    static Participants read(
        Problem problem,
        boolean junction,
        GroundCatalog catalog,
        @Nullable RoadDeck bare,
        @Nullable JunctionOutline outline) {
      return read(problem, junction, catalog, bare, outline, () -> false);
    }

    static Participants read(
        Problem problem,
        boolean junction,
        GroundCatalog catalog,
        @Nullable RoadDeck bare,
        @Nullable JunctionOutline outline,
        BooleanSupplier cancelled) {
      var target = problem.element().name();
      var previous = catalog.formerCells(target);
      var names = new TreeSet<String>();
      var columns = new HashSet<Position>();
      if (!catalog.entries.isEmpty()) {
        previous.forEach(at -> columns.addAll(RoadLanes.neighbors(at)));
        if (bare != null) {
          bare.columns()
              .forEach(cell -> {
                columns.add(column(cell.at()));
                columns.addAll(RoadLanes.neighbors(cell.at()));
              });
        }
      }
      if (outline != null && !catalog.entries.isEmpty()) {
        outline
            .columns()
            .forEach(cell -> {
              var plan = column(cell.at());
              columns.add(plan);
              columns.addAll(JunctionOutline.sides(plan));
            });
      }
      catalog.entries.forEach((at, entry) -> {
        if (previous.contains(at) || columns.contains(column(at))) {
          var builder = catalog.observed.get(at);
          if (builder != null) {
            names.add(builder.text());
          }
          names.add(entry.keeper().text());
          if (entry.writer() != null) {
            names.add(entry.writer().text());
          }
          var transfer = entry.transfer();
          if (transfer != null) {
            names.add(transfer.builder().text());
            names.add(transfer.successor().text());
          }
        }
      });
      var neighbors =
          RoadPeers.nearby(
              problem,
              junction,
              List.copyOf(previous),
              names.stream().map(Name::new).toList(),
              outline,
              cancelled);
      var junctions = neighbors.junctions();
      var types =
          junctions.isEmpty() ? List.<Element>of() : problem.peers(new Name("junction_type"));
      return new Participants(problem.element().name(), junction, neighbors, types);
    }
  }

  private final Problem problem;
  private final Element road;
  private final Element type;
  private final @Nullable RoadDeck bare;
  private final boolean junction;
  private final Name primary;
  private final Participants participants;
  private final Collection<String> replaceable;
  private final GroundCatalog catalog;
  private final @Nullable GroundFile ground;
  private final GroundHistory full;
  private final List<RoadDetail.Cell> acceptedCells;
  private final Map<Position, BlockState> acceptedClears;
  private final Set<Position> previousPlaces = new TreeSet<>(GroundWire.ORDER);
  private final RoadEvidence.PlantHistory plants;
  private final Map<Position, RoadEvidence.Restoration> restorations;
  private final Map<Position, RoadMeeting.Witness> releasedSoil = new TreeMap<>(GroundWire.ORDER);
  private final Map<Position, String> unclaimedClears = new TreeMap<>(GroundWire.ORDER);
  private final Set<Position> coveredReturns = new TreeSet<>(GroundWire.ORDER);
  private final Set<Position> fittedSoil = new TreeSet<>(GroundWire.ORDER);
  private final Set<Position> verifiedSoil = new TreeSet<>(GroundWire.ORDER);
  private final Set<Position> selection = new TreeSet<>(GroundWire.ORDER);
  private final TreeSet<Position> writes = new TreeSet<>(GroundWire.ORDER);
  private final Map<Position, Integer> holdings = new TreeMap<>(GroundWire.ORDER);
  private @Nullable RoadHandover handover;
  private final Map<Position, Entry> updates = new TreeMap<>(GroundWire.ORDER);
  private final Map<Position, BlockState> firstBlocks = new TreeMap<>(GroundWire.ORDER);
  private @Nullable GroundHistory selected;
  private @Nullable ByteBuffer temporary;
  private @Nullable GroundFile proposal;

  /// Validate the accepted chain even when today's design has made the answer stale.
  static RoadHistory open(Problem problem, Element type, Collection<String> replaceable) {
    return open(problem, type, replaceable, null);
  }

  /// Match historical participants against the bare deck before tapering and election.
  static RoadHistory open(
      Problem problem, Element type, Collection<String> replaceable, @Nullable RoadDeck bare) {
    return open(problem, type, replaceable, bare, () -> false);
  }

  static RoadHistory open(
      Problem problem,
      Element type,
      Collection<String> replaceable,
      @Nullable RoadDeck bare,
      BooleanSupplier cancelled) {
    return open(problem, type, replaceable, false, bare, null, cancelled);
  }

  /// A junction binds the same store to its primary solved member.
  static RoadHistory openJunction(Problem problem, Element type, Collection<String> replaceable) {
    return openJunction(problem, type, replaceable, null);
  }

  /// A new outline can meet a prior keeper that has already moved out of the neighborhood.
  static RoadHistory openJunction(
      Problem problem,
      Element type,
      Collection<String> replaceable,
      @Nullable JunctionOutline outline) {
    return open(problem, type, replaceable, true, null, outline, () -> false);
  }

  private static RoadHistory open(
      Problem problem,
      Element type,
      Collection<String> replaceable,
      boolean junction,
      @Nullable RoadDeck bare,
      @Nullable JunctionOutline outline,
      BooleanSupplier cancelled) {
    var road = problem.element();
    try {
      return new RoadHistory(problem, type, replaceable, junction, bare, outline, cancelled);
    } catch (LoweringRefusal | IllegalArgumentException bad) {
      throw new IllegalArgumentException(
          (junction ? "Saved junction " : "Saved road ")
              + road.name().text()
              + ", ground.aer or ground.aeground: "
              + bad.getMessage(),
          bad);
    }
  }

  private RoadHistory(
      Problem problem,
      Element type,
      Collection<String> replaceable,
      boolean junction,
      @Nullable RoadDeck bare,
      @Nullable JunctionOutline outline,
      BooleanSupplier cancelled)
      throws LoweringRefusal {
    this.problem = problem;
    road = problem.element();
    this.type = type;
    this.bare = bare;
    this.junction = junction;
    primary = junction ? JunctionDetail.SOLVED : RoadDetail.DETAIL;
    this.replaceable = List.copyOf(replaceable);

    var saved = Saved.read(problem);
    catalog = saved.catalog();
    var bytes = saved.bytes();
    var accepted = saved.ground();
    var prior = verifyMembers(accepted);
    acceptedCells = prior == null ? List.of() : prior.cells();
    acceptedClears = prior == null ? Map.of() : RoadEvidence.guardedClears(prior.cells());
    plants =
        RoadEvidence.PlantHistory.of(
            prior, RoadEvidence.restorations(prior), dormantReturns(accepted));
    restorations = plants.withdrawn() ? plants.priorReturns() : Map.of();
    participants = Participants.read(problem, junction, catalog, bare, outline, cancelled);
    checkPeers();
    ground = releaseCompletedReturns(accepted);
    if (recoverGround(accepted, prior)) {
      bytes = Optional.of(savedGround().encode(catalog.anchor));
    }
    catalog.members.forEach((name, member) -> {
      if (!name.equals(road.name().text())) {
        for (var at : member.footprint()) {
          if (!catalog.entries.containsKey(at)) {
            unclaimedClears.put(at, name);
          }
        }
      }
    });
    full = history(catalog.anchor, bytes);
    checkPriorCapture();
  }

  /// A fixture can hide an unapplied return from the accepted detail. Only an outstanding dormant
  /// row belonging to this road can preserve the original and its guard.
  private Map<Position, RoadEvidence.Restoration> dormantReturns(@Nullable GroundFile accepted) {
    var result = new TreeMap<Position, RoadEvidence.Restoration>(GroundWire.ORDER);
    if (accepted == null || junction) {
      return result;
    }
    catalog.entries.forEach((at, entry) -> {
      if (entry.holding() == GroundCatalog.DORMANT && entry.keeper().equals(road.name())) {
        var write = accepted.requiredWrite(at);
        if (write.target().equals(accepted.original(at))
            && (RoadMaterials.growsOnSoil(write.target())
                || RoadMaterials.soilPlantHalf(write.target()))) {
          result.put(at, new RoadEvidence.Restoration(write.target(), write.witness()));
        }
      }
    });
    return result;
  }

  /// Reopen the working view only if it differs from the accepted files.
  private boolean recoverGround(@Nullable GroundFile accepted, @Nullable SavedParticipant prior) {
    boolean recovered = prior != null && !junction && recoverClears(prior);
    boolean turned = recoverTurnedSoil();
    return ground != accepted || recovered || turned;
  }

  /// Only indexed ground has a saved column. A first solve has neither file.
  private GroundFile savedGround() {
    return Objects.requireNonNull(ground);
  }

  /// Only an actual soil return can give the road a claim on dirt. A column survey alone cannot
  /// distinguish grass that turned under an entirely new placement.
  private boolean recoverTurnedSoil() {
    if (ground == null) {
      return false;
    }
    var candidates = new TreeSet<Position>(GroundWire.ORDER);
    var pending = new TreeSet<Position>(GroundWire.ORDER);
    catalog.entries.forEach((at, entry) -> {
      if (!returnedDirt(at, entry)) {
        return;
      }
      var write = savedGround().requiredWrite(at);
      if (write.target().equals(savedGround().original(at))
          && write.witness().equals(captured(at))) {
        pending.add(at);
      } else if (write.target().equals(savedGround().original(at))
          || write.target().equals(write.witness())) {
        candidates.add(CoveredGround.above(at));
      }
    });
    verifyPendingSoil(pending);
    return recoverCoveredSoil(candidates);
  }

  /// Match the exact recorded original and the plain dirt observed in its place.
  private boolean returnedDirt(Position at, Entry entry) {
    var original = savedGround().original(at);
    return (entry.holding() == 1 || entry.holding() == GroundCatalog.DORMANT)
        && road.name().equals(entry.keeper())
        && CoveredGround.changesUnderCover(original)
        && CoveredGround.temporary(original, captured(at))
        && (entry.target().equals(original) || CoveredGround.temporary(original, entry.target()));
  }

  /// Accept a turned return only under an indexed placement, a verified transfer or a fitted fill.
  private boolean recoverCoveredSoil(Set<Position> candidates) {
    if (candidates.isEmpty()) {
      return false;
    }
    boolean recovered = false;
    var inspected = new TreeSet<>(candidates);
    candidates.forEach(above -> inspected.add(new Position(above.x(), above.y() - 1, above.z())));
    var positions = List.copyOf(inspected);
    var support = RoadEvidence.SoilSupport.inspect(problem, positions);
    for (var above : candidates) {
      var placement = catalog.entries.get(above);
      var builder = support.builders().get(above);
      var soil = new Position(above.x(), above.y() - 1, above.z());
      if (support.own().contains(soil)
          && savedGround().requiredWrite(soil).target().equals(captured(soil))) {
        continue;
      }
      if (fittedReturns(soil, above, support)) {
        continue;
      }
      if (builder != null && fittedSupport(soil, above, support)) {
        keepUnderFill(soil);
        recovered = true;
        continue;
      }
      require(
          !support.builders().containsKey(soil)
              && placement != null
              && installedCover(above, placement, support.own().contains(above), builder),
          "Cannot verify the placement above the returned soil at "
              + Refusal.coordinates(above)
              + ". Check the ownership index and the saved ground, then solve again.");
      if (savedGround().requiredWrite(soil).target().equals(savedGround().original(soil))) {
        savedGround().cover(soil);
        recovered = true;
      }
      verifiedSoil.add(soil);
    }
    return recovered;
  }

  /// The fit owns the dirt above. Record the observed dirt here, retaining the exact original
  /// across the next solve even if the fit has already released the upper return.
  private void keepUnderFill(Position soil) {
    fittedSoil.add(soil);
    if (savedGround().requiredWrite(soil).target().equals(savedGround().original(soil))) {
      savedGround().cover(soil);
    }
    savedGround().retainDirt(soil);
    catalog.entries.put(
        soil, new Entry(road.name(), null, savedGround().requiredWrite(soil).target(), 1));
  }

  /// A fitted fill can replace the upper paving while the road gives back the soil beneath it. The
  /// fill's first block must agree with the saved column and the soil must still be unclaimed.
  private boolean fittedSupport(Position soil, Position above, RoadEvidence.SoilSupport evidence) {
    var original = savedGround().original(soil);
    var support = savedGround().original(above);
    var entry = catalog.entries.get(above);
    return evidence.fittedCover(soil, original, support, captured(above), natural())
        && (entry == null
            || priorReturn(above)
            || exactReturn(above)
                && RoadCheck.air(savedGround().requiredWrite(above).witness())
                && RoadMaterials.rootedPlant(natural(), support, original));
  }

  /// The live placement or fitted fill explains why the recorded soil now shows dirt.
  boolean verifiedSoil(Position at) {
    return verifiedSoil.contains(at) || fittedSoil.contains(at);
  }

  /// The fit can rebuild the column as dirt and a grass surface when a road moves away. Leave its
  /// two guarded returns to Earthworks when the same fitted builder owns both cells.
  private boolean fittedReturns(Position soil, Position above, RoadEvidence.SoilSupport support) {
    var builder = support.builders().get(soil);
    var owner = support.builders().get(above);
    return builder != null
        && builder.equals(owner)
        && builder.followsTarget()
        && problem.namedBy(new Name("fits")).contains(builder.element())
        && !support.own().contains(soil)
        && !support.own().contains(above)
        && RoadCheck.air(savedGround().original(above))
        && (savedGround().original(soil).equals(captured(above))
            || captured(soil).equals(captured(above)))
        && priorReturn(soil)
        && verifiedFittedSurface(above, support);
  }

  /// The upper return can already have been released. Require its original air in the fit's receipt
  /// before leaving the pair to the fit.
  private boolean verifiedFittedSurface(Position above, RoadEvidence.SoilSupport support) {
    if (catalog.entries.containsKey(above)) {
      return priorReturn(above);
    }
    return savedGround().original(above).equals(support.first().get(above));
  }

  /// Both previous writes must be the keeper's exact, still recorded returns over its paving.
  private boolean priorReturn(Position at) {
    var saved = savedGround().requiredWrite(at);
    return exactReturn(at)
        && RoadMaterials.bearsLane(saved.witness())
        && RoadCheck.waterLevel(saved.witness()) == null;
  }

  /// An earlier return must still match the keeper's own detail and complete saved state.
  private boolean exactReturn(Position at) {
    var entry = Objects.requireNonNull(catalog.entries.get(at));
    var saved = savedGround().requiredWrite(at);
    var prior = plants.priorReturns().get(at);
    return entry.holding() == 1
        && road.name().equals(entry.keeper())
        && entry.transfer() == null
        && prior != null
        && prior.original().equals(savedGround().original(at))
        && prior.predecessor().equals(saved.witness())
        && saved.applied() == null;
  }

  /// A pending return already names dirt as its predecessor. Keep that guard intact when the keeper
  /// repeats or cancels the edit. If the grass receipt no longer matches, verify the placement
  /// above against the keeper's pending return, a transfer or an indexed fitted fill.
  private void verifyPendingSoil(Set<Position> pending) {
    if (pending.isEmpty()) {
      return;
    }
    var inspected = new TreeSet<>(pending);
    pending.forEach(at -> inspected.add(CoveredGround.above(at)));
    var positions = List.copyOf(inspected);
    var support = RoadEvidence.SoilSupport.inspect(problem, positions);
    var own = support.own();
    var builders = support.builders();
    for (var at : pending) {
      var above = CoveredGround.above(at);
      var cover = catalog.entries.get(above);
      boolean covered = !own.contains(at) && pendingCover(above, cover, support);
      boolean fitted = !own.contains(at) && !covered && fittedSupport(at, above, support);
      require(
          (own.contains(at) || covered || fitted) && !builders.containsKey(at) && exactReturn(at),
          "Cannot verify the returned soil at "
              + Refusal.coordinates(at)
              + ". Check the ownership index and the saved ground, then solve again.");
      if (fitted) {
        fittedSoil.add(at);
      } else if (covered) {
        verifiedSoil.add(at);
      }
    }
  }

  /// A still-standing placement can be the keeper's own pending return or a transferred one.
  private boolean pendingCover(
      Position above, @Nullable Entry cover, RoadEvidence.SoilSupport support) {
    if (cover == null || cover.holding() != 1) {
      return false;
    }
    var builder = support.builders().get(above);
    boolean own = support.own().contains(above);
    return installedCover(above, cover, own, builder)
        || own
            && builder == null
            && priorReturn(above)
            && savedGround().requiredWrite(above).witness().equals(captured(above));
  }

  /// An unchanged adoption can still have the former writer's receipt.
  private boolean installedCover(
      Position at, Entry placement, boolean own, @Nullable Builder builder) {
    var owner = builder == null ? own ? road.name() : null : builder.element();
    var standing = captured(at);
    if (owner == null || own && !road.name().equals(owner) || RoadCheck.air(standing)) {
      return false;
    }
    if (placement.holding() == 0) {
      var transfer = placement.transfer();
      var writer = Objects.requireNonNull(placement.writer());
      return placement.target().equals(standing)
          && catalog.lists(writer, at)
          && (writer.equals(owner)
              || transfer != null
                  && transfer.builder().equals(owner)
                  && transfer.state().equals(standing)
                  && transfer.successor().equals(placement.writer()));
    }
    // The successor has solved its withdrawal, but the former builder's paving still stands.
    var keeper = Objects.requireNonNull(catalog.members.get(placement.keeper().text()));
    return keeper.removed()
        && placement.pendingCover(
            owner, standing, savedGround().original(at), savedGround().requiredWrite(at));
  }

  /// A completed return is private evidence, not a standing clear. Drop it before opening the
  /// working history or forming handover witnesses, even when a peer covers the departing road.
  private @Nullable GroundFile releaseCompletedReturns(@Nullable GroundFile accepted) {
    if (accepted == null || junction) {
      return accepted;
    }
    boolean withdrawing = road.has(REMOVE) && road.choice(REMOVE) == 1;
    var expired = new TreeSet<Position>(GroundWire.ORDER);
    catalog.entries.forEach((at, entry) -> {
      if (entry.holding() == GroundCatalog.RETURNED_PLANT
          && entry.keeper().equals(road.name())
          && (withdrawing || !standingReturn(at, accepted))) {
        expired.add(at);
      }
    });
    if (expired.isEmpty()) {
      return accepted;
    }
    expired.forEach(at -> catalog.release(at, road.name(), null, accepted));
    return accepted.subset(expired, false);
  }

  /// Only the exact returning fit and its live support can keep the completed proof.
  private boolean standingReturn(Position at, GroundFile saved) {
    var plant = saved.original(at);
    if (!plant.equals(captured(at))) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var soil = captured(below);
    return RoadMaterials.rootedPlant(natural(), plant, soil)
        && RoadEvidence.PlantHistory.returnedPlantSupport(problem, at, soil, saved.original(below));
  }

  /// Require every outstanding position of this member, including a covered claim with no new
  /// write. The current meeting and the final guards check new contacts when they use them.
  private void checkPriorCapture() {
    var name = road.name();
    catalog.entries.forEach((at, entry) -> {
      if (catalog.involves(name, at, entry)) {
        captured(at);
      }
    });
  }

  /// The anchor can name another participant. Only this target can supply its full solution.
  private @Nullable SavedParticipant verifyMembers(@Nullable GroundFile accepted)
      throws LoweringRefusal {
    var member = catalog.members.get(road.name().text());
    boolean saved = member != null;
    require(member == null || member.junction() == junction, "changed participant kind");
    var files =
        junction
            ? List.of(JunctionDetail.SOLVED, JunctionDetail.FORMATION)
            : List.of(RoadDetail.DETAIL, RoadDetail.SOLVED, RoadDetail.FORMATION);
    for (var name : files) {
      require(
          road.has(name) == saved,
          saved ? "missing " + name.text() : "saved " + name.text() + " has no ground record");
    }
    if (member == null) {
      return null;
    }

    ByteBuffer payload = road.dataFile(primary);
    var detail = verifySolution(payload);
    require(detail.name().equals(road.name()), "wrong participant in saved solution");
    catalog.verifyDetail(detail, payload, Objects.requireNonNull(accepted));
    if (ByteBuffer.wrap(detail.namedType()).equals(road.digestOf(TYPE))) {
      require(Arrays.equals(member.type(), ownType()), "type digest mismatch");
    }
    return detail;
  }

  /// Earlier details could clear a plant above a deck without holding its original. Only the
  /// verified writer can recover that clear, and only over its own still indexed placement.
  private boolean recoverClears(SavedParticipant detail) {
    boolean recovered = false;
    var cells = new TreeMap<Position, RoadDetail.Cell>(GroundWire.ORDER);
    for (var cell : detail.cells()) {
      cells.put(cell.at(), cell);
    }
    for (var cell : detail.cells()) {
      var at = cell.at();
      if (cell.action() != 1 || catalog.entries.containsKey(at)) {
        continue;
      }
      var below = new Position(at.x(), at.y() - 1, at.z());
      var deck = cells.get(below);
      if (deck == null || deck.action() != 0) {
        continue;
      }
      if (cell.predecessor().property("half", "").equals("lower")) {
        recovered |= recoverPair(cell, cells, below);
      } else if (RoadMaterials.simplePlant(cell.predecessor())
          && !cell.predecessor().equals(captured(at))) {
        verifyClear(cell, below);
        recoverClear(cell);
        recovered = true;
      }
    }
    return recovered;
  }

  /// The legacy detail and column must independently confirm both halves. Validate the entire pair
  /// before adding either clear to the working history.
  private boolean recoverPair(
      RoadDetail.Cell lower, Map<Position, RoadDetail.Cell> cells, Position below) {
    var at = lower.at();
    var above = new Position(at.x(), at.y() + 1, at.z());
    var upper = cells.get(above);
    if (upper == null
        || upper.action() != 1
        || catalog.entries.containsKey(above)
        || !RoadHandover.plantPair(upper.predecessor(), lower.predecessor())) {
      throw new IllegalArgumentException(
          "Cannot verify both halves of the earlier plant clear at "
              + Refusal.coordinates(at)
              + ". Check the saved roads and ground record.");
    }
    if (lower.predecessor().equals(captured(at)) && upper.predecessor().equals(captured(above))) {
      return false;
    }
    verifyClear(lower, below);
    verifyClear(upper, below);
    recoverClear(lower);
    recoverClear(upper);
    return true;
  }

  private void recoverClear(RoadDetail.Cell cell) {
    var at = cell.at();
    savedGround().recoverClear(at, cell.predecessor(), cell.target());
    catalog.entries.put(at, new Entry(road.name(), road.name(), cell.target(), 0));
  }

  /// The saved predecessor must match the column, and the clear must still sit over its builder.
  private void verifyClear(RoadDetail.Cell cell, Position below) {
    var at = cell.at();
    var base = catalog.entries.get(below);
    var positions = List.of(below, at);
    var own = problem.ownBlocks(positions);
    require(
        ground != null
            && ground.hasColumn(at)
            && ground.original(at).equals(cell.predecessor())
            && base != null
            && road.name().equals(base.writer())
            && base.target().equals(captured(below))
            && RoadMaterials.bearsLane(base.target())
            && own.contains(below)
            && !own.contains(at)
            && !problem.builders(positions).containsKey(at)
            && cell.target().equals(captured(at)),
        "Cannot verify the earlier plant clear at "
            + Refusal.coordinates(at)
            + ". Check the capture, receipts and ground record.");
  }

  /// Check historical companions against the saved digests even when the design has moved.
  private SavedParticipant verifySolution(ByteBuffer payload) throws LoweringRefusal {
    if (junction) {
      var detail = JunctionDetail.read(payload);
      require(
          ByteBuffer.wrap(detail.formationDigest())
              .equals(road.dataFileDigest(JunctionDetail.FORMATION)),
          "formation digest mismatch");
      JunctionFiles.verifyHistory(detail, road.dataFile(JunctionDetail.FORMATION));
      return SavedParticipant.of(detail);
    }

    var detail = RoadDetail.read(payload);
    require(
        ByteBuffer.wrap(detail.solvedDigest()).equals(road.dataFileDigest(RoadDetail.SOLVED)),
        "solved digest mismatch");
    require(
        ByteBuffer.wrap(detail.formationDigest()).equals(road.dataFileDigest(RoadDetail.FORMATION)),
        "formation digest mismatch");
    RoadFiles.verifyHistory(
        detail, road.dataFile(RoadDetail.SOLVED), road.dataFile(RoadDetail.FORMATION));
    if (ByteBuffer.wrap(detail.typeDigest()).equals(road.digestOf(TYPE))) {
      RoadStrips.requireSlots(detail, type);
    }
    for (var slot : detail.slots()) {
      for (var point : slot.points()) {
        previousPlaces.add(point.at());
      }
    }
    return SavedParticipant.of(detail);
  }

  /// The prior host and ground bindings have been checked before any slot can serve as evidence.
  boolean previousPlace(Position at) {
    return previousPlaces.contains(at);
  }

  /// An active member cannot simply disappear from the design. A retired member is safe to drop
  /// once its last restoration or debt has settled, even if it supplied the previous anchor.
  private void checkPeers() {
    var present = new TreeMap<String, Boolean>();
    present.put(road.name().text(), junction);
    problem.peerNames(new Name("road")).forEach(name -> present.put(name.text(), false));
    problem.peerNames(new Name("junction")).forEach(name -> present.put(name.text(), true));
    var keepers = new TreeSet<String>();
    catalog
        .entries
        .values()
        .forEach(entry -> {
          keepers.add(entry.keeper().text());
          if (entry.writer() != null) {
            keepers.add(entry.writer().text());
          }
          if (entry.transfer() != null) {
            keepers.add(entry.transfer().successor().text());
          }
        });
    catalog
        .observed
        .entrySet()
        .removeIf(observation -> {
          var builder = observation.getValue();
          if (present.containsKey(builder.text())) {
            return false;
          }
          var entry = Objects.requireNonNull(catalog.entries.get(observation.getKey()));
          var transfer = entry.transfer();
          require(
              transfer != null && builder.equals(transfer.builder()),
              "Road "
                  + builder.text()
                  + " is missing at "
                  + Refusal.coordinates(observation.getKey())
                  + ". Restore the element and complete the handover first.");
          return true;
        });
    catalog
        .members
        .entrySet()
        .removeIf(row -> {
          var name = row.getKey();
          var member = row.getValue();
          if (present.containsKey(name)) {
            require(member.junction() == present.get(name), "changed kind for " + name);
            return false;
          }
          require(
              member.removed() && member.footprint().isEmpty() && !keepers.contains(name),
              (member.junction() ? "Junction " : "Road ")
                  + name
                  + " is missing. Restore the element and use removal first.");
          return true;
        });
  }

  /// Use the same neighborhood for the proposal and its handover, including vacated cells.
  RoadPeers.Neighborhood neighbors() {
    return participants.neighbors();
  }

  /// Additional clear contenders supply only design and current surface evidence. They do not enter
  /// the participant list used for earlier claims and transfers.
  RoadPeers.Neighborhood clearPeers(Set<Position> cells) {
    return RoadPeers.atClears(problem, junction, cells, neighbors());
  }

  /// Include the subject's bare ends when determining another road's taper.
  RoadMeetings clearMeetings(RoadPeers.Neighborhood neighbors, List<Element> types) {
    var meetings =
        RoadMeetings.read(
            problem,
            bare,
            types,
            Math.toIntExact(RoadCheck.clearance(problem)),
            junction ? road : null,
            () -> false,
            neighbors);
    return junction ? meetings : meetings.painted(road, type, this, types, neighbors.roads());
  }

  /// Check the accepted road surfaces against the visible road and type digests. A junction's own
  /// digest can stay unchanged when a named road moves. Peers cannot read those named digests, so
  /// use the current outline for junction geometry and keep its saved blocks only as handover
  /// witnesses.
  Map<Name, Map<Position, BlockState>> surfaces(Set<Name> peers, List<Element> types) {
    return surfaces(peers, types, participants.roads());
  }

  /// Apply the same digest checks to direct clear contenders as to ordinary contacts.
  Map<Name, Map<Position, BlockState>> surfaces(
      Set<Name> peers, List<Element> types, List<Element> roads) {
    var result = new java.util.LinkedHashMap<Name, Map<Position, BlockState>>();
    var byName = new TreeMap<String, Element>();
    types.forEach(element -> byName.put(element.name().text(), element));
    for (var peer : roads) {
      if (!peers.contains(peer.name())) {
        continue;
      }
      var member = catalog.members.get(peer.name().text());
      var peerType = byName.get(peer.element(TYPE).text());
      if (member != null
          && !member.removed()
          && peerType != null
          && Arrays.equals(member.road(), digest(peer))
          && Arrays.equals(member.type(), digest(peerType))) {
        result.put(peer.name(), new TreeMap<>(GroundWire.ORDER));
      }
    }
    catalog.entries.forEach((at, entry) -> {
      if (entry.writer() != null
          && result.containsKey(entry.writer())
          && catalog.lists(entry.writer(), at)
          && !entry.target().block().equals("minecraft:air")) {
        result.get(entry.writer()).put(at, entry.target());
      }
    });
    return result;
  }

  private byte[] ownType() {
    return digest(type);
  }

  private static byte[] digest(Element element) {
    var digest = element.digest().duplicate();
    require(digest.remaining() == 32, "invalid type digest");
    var bytes = new byte[32];
    digest.get(bytes);
    return bytes;
  }

  /// The top of the captured assembly bounds the possible cover above a lining.
  long top() {
    return problem.bounds().max().y();
  }

  /// SnapshotWorld reports a missing cell by throwing on this read alone.
  BlockState captured(Position at) {
    try {
      return problem
          .world()
          .blockState(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
    } catch (IllegalStateException missing) {
      throw new Refusal(
          new StopSubject(road.name(), new Name(junction ? "at" : "line")),
          at,
          "The capture misses "
              + Refusal.coordinates(at)
              + " for "
              + kind()
              + " "
              + road.name().text()
              + ".");
    }
  }

  private String kind() {
    return junction ? "junction" : "road";
  }

  /// Resolve the full state behind the public history's original ID. An old deck can have different
  /// waterlogging from the block it covered, even with the very same ID.
  BlockState original(Position at) {
    BlockState current = captured(at);
    // A former road edge has no station survey. Its first column still includes the ground
    // beneath its deck, even where an earthwork has since filled or cut an unwritten layer.
    if (junction && ground != null && ground.hasColumn(at)) {
      return ground.original(at);
    }
    String block = full.originalBlock(at);
    var entry = catalog.entries.get(at);
    if (entry != null && savedGround().original(at).block().equals(block)) {
      return savedGround().original(at);
    }
    if (current.block().equals(block)) {
      return current;
    }
    require(block.equals("minecraft:air"), "Missing original state at " + at);
    return new BlockState(block, Map.of());
  }

  /// A held plant preserves its column even after the soil beneath it has been returned.
  @Nullable BlockState savedSoil(Position at) {
    return ground != null && ground.hasColumn(at) ? ground.original(at) : null;
  }

  /// The keeper's verified previous detail, including the paving guard on a recent descent.
  Map<Position, BlockState> acceptedClears() {
    return acceptedClears;
  }

  /// A repeated placement needs the exact accepted detail of the current road and type.
  List<RoadDetail.Cell> currentCells() {
    var member = catalog.members.get(road.name().text());
    if (member == null
        || member.removed()
        || member.junction()
        || !ByteBuffer.wrap(member.road()).equals(road.digest())
        || !ByteBuffer.wrap(member.type()).equals(type.digest())) {
      return List.of();
    }
    return acceptedCells;
  }

  /// Only the verified previous detail can establish a withdrawal or an unapplied plant guard.
  RoadEvidence.PlantHistory plants() {
    return plants;
  }

  /// A repeat must match the accepted detail as well as the current keeper's ground record.
  boolean repeatsReturn(
      Position at, RoadMeeting.@Nullable Witness witness, RoadWriter.@Nullable Write write) {
    var prior = plants.priorReturns().get(at);
    return prior != null && prior.repeats(road.name(), witness, write);
  }

  /// Earthworks has released this giving-back record in the capture, but its old witness remains
  /// until the new claim is checked. Match the precise former paving against the withdrawal.
  boolean returnedAir(Position at, RoadMeeting.@Nullable Witness witness) {
    var entry = catalog.entries.get(at);
    var restoration = restorations.get(at);
    return witness != null
        && entry != null
        && entry.holding() == 1
        && restoration != null
        && restoration.matchesAir(witness, road.name());
  }

  /// The public history released the temporary fill. Match the keeper's prior restoration against
  /// both the original and the exact paving it replaced.
  boolean returnedSoil(Position at, RoadMeeting.@Nullable Witness witness, NaturalGround natural) {
    var restoration = restorations.get(at);
    return restoration != null && restoration.matchesSoil(witness, road.name(), natural);
  }

  /// Carry the old witness into the independent review after the new claim has replaced it.
  Map<Position, RoadEvidence.SoilRelease> soilReleases(List<RoadDetail.Cell> cells) {
    var releases = new TreeMap<Position, RoadEvidence.SoilRelease>(GroundWire.ORDER);
    for (var cell : cells) {
      var at = cell.at();
      var witness = releasedSoil.get(at);
      if (witness != null && (cell.action() == 0 || cell.action() == 1)) {
        releases.put(
            at,
            new RoadEvidence.SoilRelease(
                Objects.requireNonNull(restorations.get(at)),
                witness,
                cell.predecessor(),
                cell.target()));
      }
    }
    require(releases.size() == releasedSoil.size(), "missing placement over released soil");
    return releases;
  }

  /// A pending restoration may still show our old deck before its plan runs. Include these
  /// positions when querying ownership, even though the new footprint has withdrawn them.
  List<Position> previousPositions() {
    var positions = new TreeSet<>(GroundWire.ORDER);
    var member = catalog.members.get(road.name().text());
    if (member != null) {
      positions.addAll(member.footprint());
    }
    positions.addAll(keptPositions());
    return List.copyOf(positions);
  }

  private Set<Position> keptPositions() {
    var kept = new TreeSet<>(GroundWire.ORDER);
    catalog.entries.forEach((at, entry) -> {
      if (entry.keeper().equals(road.name())) {
        kept.add(at);
      }
    });
    return kept;
  }

  GroundHistory full() {
    return full;
  }

  NaturalGround natural() {
    return NaturalGround.read(problem);
  }

  Optional<Survey> survey(Position station) {
    return Optional.ofNullable(catalog.surveys.get(column(station)));
  }

  /// Use the same limits for identifying the continuing rail of a written peer.
  RoadGround peerGround() {
    var settings = RoadSettings.read(problem);
    return new RoadGround(problem, this, settings.fill(), settings.cut());
  }

  /// The review reads the proposed column only after saving the finished history. This does not
  /// authorize writes or change the station survey.
  BlockState firstBlock(Position at) {
    return Objects.requireNonNull(proposal).original(at);
  }

  /// Keep the verified ground beneath a decoration for the independent burial check.
  void rememberFirst(Position at, BlockState first) {
    firstBlocks.put(at, first);
  }

  Map<Position, BlockState> firstBlocks() {
    return firstBlocks;
  }

  /// Use the same meeting decisions as the deck, including the other roads at a withdrawn column.
  RoadHandover meetings(RoadMeetings meetings, List<Element> types, int clearance) {
    return meetings(meetings, types, clearance, Set.of(), () -> false);
  }

  /// Only the participant's own solve knows which upper layers its rails or fittings occupy.
  RoadHandover meetings(
      RoadMeetings meetings,
      List<Element> types,
      int clearance,
      Set<Position> placed,
      BooleanSupplier cancelled) {
    return meetings(meetings, types, clearance, placed, cancelled, null);
  }

  /// Only a checked interchange follower can take over a pending restoration.
  RoadHandover meetings(
      RoadMeetings meetings,
      List<Element> types,
      int clearance,
      Set<Position> placed,
      BooleanSupplier cancelled,
      @Nullable RoadFollower following) {
    handover =
        new RoadHandover(
            participants,
            catalog,
            ground,
            this,
            meetings,
            types,
            clearance,
            placed,
            cancelled,
            following);
    return handover;
  }

  /// Give the keeper's kind even if it no longer has an active deck in the meeting.
  private IllegalArgumentException keeperConflict(Position at, Name keeper) {
    var member = catalog.members.get(keeper.text());
    String owner = member != null && member.junction() ? "junction " : "road ";
    String action = junction ? "Move junction " : "Move or narrow road ";
    return new IllegalArgumentException(
        "The block at ("
            + at.x()
            + ", "
            + at.y()
            + ", "
            + at.z()
            + ") is recorded by "
            + owner
            + keeper.text()
            + ". "
            + action
            + road.name().text()
            + " to leave the block in place.");
  }

  /// Include prior withdrawals and debts even when this road has moved away from the column.
  GroundHistory select(List<Position> positions) {
    require(selected == null, "history already selected");
    for (var at : positions) {
      var entry = catalog.entries.get(at);
      var writer = unclaimedClears.get(at);
      if (writer != null) {
        throw new IllegalArgumentException(
            "Solve "
                + writer
                + " first to check its earlier clear at "
                + Refusal.coordinates(at)
                + ".");
      }
      if (entry != null
          && !entry.keeper().equals(road.name())
          && (entry.holding() == GroundCatalog.RETURNED_PLANT
              || handover == null
              || !handover.covered(at))) {
        throw keeperConflict(at, entry.keeper());
      }
      writes.add(at);
    }
    selection.addAll(writes);
    for (var at : keptPositions()) {
      if (deferFittedSoil(at)) {
        continue;
      }
      if (handover == null || !handover.covered(at)) {
        selection.add(at);
      } else if (!writes.contains(at)) {
        full.verifyPredecessor(at);
      }
    }

    // A completed return must never enter Earthworks as a debt, even if the plant is now gone.
    var writable = new TreeSet<>(selection);
    writable.removeIf(at -> {
      var entry = catalog.entries.get(at);
      return entry != null && entry.holding() == GroundCatalog.RETURNED_PLANT;
    });
    var bytes =
        ground == null
            ? Optional.<ByteBuffer>empty()
            : Optional.of(ground.subset(writable, true).encode(catalog.anchor));
    selected = history(catalog.anchor, bytes);
    return selected;
  }

  /// A giving-back claim would ask the fit to put grass back underneath its own dirt. Keep the
  /// original private until the road no longer needs this fill.
  private boolean deferFittedSoil(Position at) {
    if (!fittedSoil.contains(at) || writes.contains(at) || !coveredByFill(at)) {
      return false;
    }
    var prior = Objects.requireNonNull(catalog.entries.get(at));
    // Canceling a withdrawal must keep the installed dirt, not the unapplied return to grass.
    if (prior.target().equals(savedGround().original(at))) {
      savedGround().cover(at);
    }
    updates.put(
        at,
        new Entry(
            prior.keeper(), null, savedGround().requiredWrite(at).target(), GroundCatalog.DORMANT));
    return true;
  }

  /// A fill stays between this soil and a higher placement in the same column.
  private boolean coveredByFill(Position at) {
    for (var position : writes.tailSet(CoveredGround.above(at))) {
      if (!column(position).equals(column(at))) {
        break;
      }
      if (Objects.requireNonNull(handover).places(position)) {
        return !position.equals(CoveredGround.above(at));
      }
    }
    return false;
  }

  /// Discard a finished attempt before clearing additional stranded vegetation. Reopen the accepted
  /// pair for the larger edit, without carrying forward any tentative writes.
  void retrySelection() {
    require(selected != null && temporary == null, "cannot retry a claimed selection");
    selected = null;
    selection.clear();
    updates.clear();
    coveredReturns.clear();
    writes.clear();
  }

  /// Keep the original in the claim and record what the covered cell will actually hold.
  BlockState cover(Position at) {
    coveredReturns.add(at);
    return new BlockState("minecraft:dirt", Map.of());
  }

  /// Read the public claim runs and check them against the temporary encoding. An encoded write
  /// without a claim must be an existing waiting original, never a new placement.
  List<Formation.Claim> claims() {
    if (selected == null || temporary != null) {
      throw new IllegalArgumentException("expected one finished selection");
    }
    var builder = Formation.builder();
    selected.addClaimsTo(builder);
    var claims = decode(builder);
    temporary = selected.encode(catalog.anchor).data();
    var proposed = GroundFile.read(temporary, catalog.anchor);
    for (var claim : claims) {
      for (long y = claim.fromY(); y <= claim.toY(); y++) {
        var at = new Position(claim.x(), y, claim.z());
        var write = proposed.write(at);
        require(
            write != null
                && proposed.original(at).equals(claim.original())
                && (claim.holding() != Formation.Holding.HELD
                    || claim.cleared() == RoadCheck.air(write.target())),
            "ground claim mismatch at " + at);
        require(
            holdings.put(at, RoadFiles.holding(claim.holding())) == null,
            "duplicate claim at " + at);
      }
    }
    proposed.forEach((at, write) -> {
      require(selection.contains(at), "unexpected ground write at " + at);
      var prior = catalog.entries.get(at);
      require(holdings.containsKey(at) || prior != null, "unclaimed new write at " + at);
      if (prior != null) {
        checkOriginal(at, prior, proposed.original(at));
      }
    });
    for (var at : writes) {
      require(Integer.valueOf(0).equals(holdings.get(at)), "missing held claim at " + at);
    }
    coveredReturns.forEach(proposed::cover);
    deferReleases(proposed);
    proposal = ground == null ? proposed : ground.merge(selection, proposed);
    firstBlocks.forEach((at, first) -> {
      if (ground == null || !ground.hasColumn(at)) {
        proposal.remember(at, first);
      }
    });
    return publishClaims(proposed);
  }

  /// Earthworks may release an unapplied proposal immediately. Keep the exact old write dormant
  /// while a foreign detail still lists it. Its next solve can withdraw the footprint without
  /// claiming the original, and the keeper can then release the remaining record.
  private void deferReleases(GroundFile proposed) {
    if (ground == null) {
      return;
    }
    selection.removeIf(at -> {
      if (proposed.write(at) != null) {
        return false;
      }
      if (retainsCoveredGrass(at, proposed)) {
        return true;
      }
      boolean needed = catalog.neededByOther(at, road.name());
      if (!needed && !retainsReturnedPlant(at)) {
        return false;
      }
      var prior = Objects.requireNonNull(catalog.entries.get(at));
      int holding = needed ? GroundCatalog.DORMANT : GroundCatalog.RETURNED_PLANT;
      updates.put(at, new Entry(prior.keeper(), null, prior.target(), holding, prior.transfer()));
      if (needed && handover != null) {
        handover.awaitWithdrawal(at);
      }
      return true;
    });
  }

  /// An older solve returned grass instead of dirt. While it still shows grass, keep the exact
  /// accepted record and publish its claim without adding a write. If it turns later, the original
  /// remains available to the keeper.
  private boolean retainsCoveredGrass(Position at, GroundFile proposed) {
    var prior = catalog.entries.get(at);
    if (prior == null
        || prior.holding() != 1
        || !road.name().equals(prior.keeper())
        || !CoveredGround.changesUnderCover(prior.target())
        || !prior.target().equals(savedGround().original(at))
        || !prior.target().equals(captured(at))) {
      return false;
    }
    var above = CoveredGround.above(at);
    var meeting = Objects.requireNonNull(handover);
    var peer = meeting.peerCover(above);
    if (peer != null) {
      require(
          meeting.holdsCover(above, peer),
          "Solve " + peer.text() + " first to check the placement above this ground.");
      return true;
    }
    // A second rise can expose the soil before a descent covers it again. Retain the exact
    // return while there is still a placement above it in this column.
    for (var position : writes.tailSet(above)) {
      if (!column(position).equals(column(at))) {
        break;
      }
      var cover = proposed.write(position);
      if (cover != null && !RoadCheck.air(cover.target())) {
        return true;
      }
    }
    return false;
  }

  /// The fitted earthwork restored an owed plant after the road moved. Earthworks now releases its
  /// write. Keep only the verified original as completed evidence while this road is active.
  private boolean retainsReturnedPlant(Position at) {
    if (junction
        || handover == null
        || handover.covered(at)
        || road.has(REMOVE) && road.choice(REMOVE) == 1) {
      return false;
    }
    var prior = Objects.requireNonNull(catalog.entries.get(at));
    if (prior.holding() != 3
        && prior.holding() != GroundCatalog.DORMANT
        && prior.holding() != GroundCatalog.RETURNED_PLANT) {
      return false;
    }
    var witness = handover.witnesses().get(at);
    return witness != null
        && witness.owedPlantBy(road.name(), savedGround().original(at))
        && standingReturn(at, savedGround());
  }

  /// Keep even a claim with no write in this member's new detail. An adopted cell still has its
  /// first keeper. A withdrawn foreign layer waits for that keeper's own solve.
  private List<Formation.Claim> publishClaims(GroundFile proposed) {
    var builder = Formation.builder();
    catalog.entries.forEach((at, entry) -> {
      if (entry.holding() != GroundCatalog.RETURNED_PLANT
          && !selection.contains(at)
          && !updates.containsKey(at)) {
        var keeper = keeper(at, entry);
        if (handover != null
            && (road.name().equals(entry.writer()) || road.name().equals(entry.keeper()))) {
          handover.withdrawn(at, entry);
        }
        if (!entry.keeper().equals(keeper)) {
          updates.put(
              at,
              new Entry(keeper, entry.writer(), entry.target(), entry.holding(), entry.transfer()));
        }
        claim(builder, at, keeper, entry.holding(), retainedClear(at, entry.target()));
      }
    });
    proposed.forEach((at, write) -> {
      var prior = catalog.entries.get(at);
      int holding = holdings.getOrDefault(at, GroundCatalog.DORMANT);
      var keeper = prior == null ? road.name() : keeper(at, prior);
      var writer = holding == 0 ? road.name() : null;
      var transfer = prior == null ? null : prior.transfer();
      updates.put(at, new Entry(keeper, writer, write.target(), holding, transfer));
      claim(builder, at, keeper, holding, RoadCheck.air(write.target()));
    });
    return decode(builder);
  }

  private Name keeper(Position at, Entry entry) {
    return handover == null ? entry.keeper() : handover.keeper(at, entry);
  }

  /// A winner can pave a former clear or clear a former placement. Only an unelected layer keeps
  /// the old target as its answer.
  private boolean retainedClear(Position at, BlockState target) {
    if (handover != null && handover.covered(at)) {
      return !handover.places(at);
    }
    return RoadCheck.air(target);
  }

  private void claim(
      Formation.Builder builder, Position at, Name keeper, int holding, boolean cleared) {
    if (!keeper.equals(road.name())
        || holding == GroundCatalog.DORMANT
        || holding == GroundCatalog.RETURNED_PLANT) {
      return;
    }
    int x = Math.toIntExact(at.x());
    int y = Math.toIntExact(at.y());
    int z = Math.toIntExact(at.z());
    var original = Objects.requireNonNull(proposal).original(at);
    switch (holding) {
      case 0 -> {
        if (cleared) {
          builder.clear(x, z, y, y, original);
        } else {
          builder.hold(x, z, y, y, original);
        }
      }
      case 1 -> builder.giveBack(x, z, y, y, original);
      case 3 -> builder.owe(x, z, y, y, original);
      default -> throw new IllegalArgumentException("invalid claim at " + at);
    }
  }

  /// Check local writes against the merged ground file and retained claims against the election.
  void verifyClaims(Formation.Decoded formation) throws LoweringRefusal {
    for (var claim : formation.claims()) {
      if (claim.holding() != Formation.Holding.HELD) {
        continue;
      }
      for (long y = claim.fromY(); y <= claim.toY(); y++) {
        var at = new Position(claim.x(), y, claim.z());
        var write = Objects.requireNonNull(proposal).write(at);
        if (write == null) {
          throw new LoweringRefusal("The formation has no ground write at " + at + ".");
        }
        boolean cleared =
            selection.contains(at)
                ? RoadCheck.air(write.target())
                : retainedClear(at, write.target());
        if (claim.cleared() != cleared) {
          throw new LoweringRefusal("The formation clear does not match the ground at " + at + ".");
        }
      }
    }
  }

  /// A giving-back record can be released by Earthworks when the capture instead shows ordinary new
  /// ground. Only an exact new original for a fresh write may replace it.
  private void checkOriginal(Position at, GroundCatalog.Entry prior, BlockState original) {
    if (savedGround().original(at).equals(original)) {
      return;
    }
    // A house can hide a pending restoration for one solve. In that case AERG marks it
    // dormant, but AEGS still records the original as target and the old deck as witness.
    var record = savedGround().requiredWrite(at);
    var saved = savedGround().original(at);
    boolean pending =
        (prior.holding() == 1 || prior.holding() == GroundCatalog.DORMANT)
            && record.target().equals(saved)
            && !record.witness().equals(saved)
            && record.applied() == null;
    require(
        pending
            && writes.contains(at)
            && full.cutAllows(original.block())
            && original.equals(captured(at))
            && full.originalBlock(at).equals(original.block())
            && !record.witness().equals(original),
        "lost original at " + at);
    if (handover != null) {
      require(
          prior.keeper().equals(road.name()),
          "Solve "
              + prior.keeper().text()
              + " first to release the old ground at "
              + Refusal.coordinates(at)
              + ".");
      var witness = handover.witnesses().remove(at);
      if (restorations.containsKey(at)
          && (original.equals(new BlockState("minecraft:air", Map.of()))
              || RoadMaterials.growsOnSoil(original))) {
        require(witness != null, "missing withdrawal evidence at " + Refusal.coordinates(at));
        releasedSoil.put(at, Objects.requireNonNull(witness));
      }
    }
  }

  private static List<Formation.Claim> decode(Formation.Builder builder) {
    var bytes = new ByteArrayOutputStream();
    try {
      builder.writeTo(bytes);
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    return Formation.decode(ByteBuffer.wrap(bytes.toByteArray())).claims();
  }

  List<StoreFile> save(ByteBuffer detail, Map<Position, Survey> stations) {
    return save(detail, stations, null);
  }

  /// Use the checked encoding that passed the road writer, including any connected walks.
  List<StoreFile> save(RoadWriter.Detail detail, Map<Position, Survey> stations) {
    return save(detail.bytes(), stations, detail.accepted());
  }

  /// Rebind the same finished selection and merge it into the untouched history. Read back both
  /// files and reopen the exact pair with Earthworks before submitting the upserts.
  private List<StoreFile> save(
      ByteBuffer detail, Map<Position, Survey> stations, @Nullable RoadDetail checkedRoad) {
    if (temporary == null || selected == null || proposal == null) {
      throw new IllegalArgumentException("claim the finished selection first");
    }
    try {
      var accepted =
          junction
              ? SavedParticipant.of(JunctionDetail.read(detail))
              : SavedParticipant.of(checkedRoad == null ? RoadDetail.read(detail) : checkedRoad);
      require(accepted.name().equals(road.name()), "wrong name in new ground anchor");
      var encoded = selected.encode(detail).data();
      var fresh = GroundFile.read(encoded, detail);
      // Only the 32-byte anchor digest and the checksum change between the two encodings.
      require(body(temporary).equals(body(encoded)), "selection changed after claiming it");

      coveredReturns.forEach(fresh::cover);
      var bytes = ground == null && firstBlocks.isEmpty() ? encoded : proposal.encode(detail);
      catalog.replace(detail, accepted, ownType(), stations);
      var digest = RoadFiles.digest(detail);
      release(accepted, fresh);
      updates.forEach((at, entry) -> {
        var current = entry;
        if (handover != null && selection.contains(at)) {
          current = handover.evidence(at, entry, fresh.requiredWrite(at), digest);
        } else if (handover != null
            && !entry.keeper().equals(Objects.requireNonNull(catalog.entries.get(at)).keeper())) {
          handover.preserveBuilder(at, entry);
        }
        catalog.change(road.name(), at, current, Objects.requireNonNull(proposal).original(at));
      });
      var index = catalog.encode(bytes);

      var checked = GroundCatalog.read(index, bytes);
      checked.verify(GroundFile.read(bytes, checked.anchor));
      history(checked.anchor, Optional.of(bytes));
      return List.of(new StoreFile(CATALOG, index), new StoreFile(GROUND, bytes));
    } catch (LoweringRefusal | IllegalArgumentException bad) {
      throw new IllegalArgumentException(
          "Cannot save ground for " + road.name().text() + ". " + bad.getMessage(), bad);
    }
  }

  /// A previously held plant can now be an ordinary clear. Its new footprint still lists the cell,
  /// but the finished history has released the unbuilt placement and its claim.
  private void release(SavedParticipant accepted, GroundFile fresh) {
    var clears = new TreeMap<Position, RoadDetail.Cell>(GroundWire.ORDER);
    for (var cell : accepted.cells()) {
      if (cell.action() == 1 && selection.contains(cell.at())) {
        clears.put(cell.at(), cell);
      }
    }
    for (var at : selection) {
      if (fresh.write(at) == null) {
        catalog.release(at, road.name(), clears.get(at), savedGround());
      }
    }
  }

  private static ByteBuffer body(ByteBuffer file) {
    int offset = 5 + 32;
    return file.slice(offset, file.limit() - offset - Integer.BYTES);
  }

  /// Supply the anchor only to Earthworks. Forward all other methods to the actual solve, including
  /// default methods whose implementation can be specific to the Engine worker.
  private GroundHistory history(ByteBuffer anchor, Optional<ByteBuffer> bytes) {
    return boundHistory(problem, primary, anchor, bytes, replaceable);
  }

  /// Read a verified store through Earthworks without opening a writable road history.
  static GroundHistory boundHistory(
      Problem problem,
      Name primary,
      ByteBuffer anchor,
      Optional<ByteBuffer> bytes,
      Collection<String> replaceable) {
    var element =
        CapturedView.forward(
            Element.class,
            problem.element(),
            (method, args) -> {
              if (args != null && primary.equals(args[0])) {
                if (method.equals("has")) {
                  return bytes.isPresent();
                }
                if (method.equals("dataFile") && bytes.isPresent()) {
                  return anchor.asReadOnlyBuffer();
                }
              }
              return null;
            });
    var view =
        CapturedView.forward(
            Problem.class,
            problem,
            (method, args) -> {
              if (method.equals("element")) {
                return element;
              }
              if (method.equals("storeFile") && args != null && GROUND.equals(args[0])) {
                return bytes.map(ByteBuffer::asReadOnlyBuffer);
              }
              return null;
            });
    return GroundHistory.open(view, primary, GROUND, replaceable);
  }
}
