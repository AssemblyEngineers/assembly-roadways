package roadways.authoring;

import earthworks.authoring.GroundHistory;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import earthworks.authoring.VegetationClearing;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.RoadDetail;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.Fixtures;
import urban_infrastructure.StructureMembers;

/// The road's full edit, including clears and returns. A clear beyond the deck that belongs to a
/// felled tree has no original to restore. A plant taken by the deck needs both halves recorded.
final class RoadChanges {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final String VINE = "minecraft:vine";
  private final Problem problem;
  private final RoadHistory history;
  private final RoadPlacement placement;
  private final Name name;
  private final Name subject;
  private final String kind;
  private final RoadHandover handover;
  private final GroundHistory full;
  private final NaturalGround ground;
  private final List<Name> fits;
  private final Map<Position, Write> writes = new TreeMap<>(RoadSolver.ORDER);
  private final Map<Position, BlockState> targets = new TreeMap<>(RoadSolver.ORDER);
  private final Set<Position> clears = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> room = new TreeSet<>(RoadSolver.ORDER);
  private final Map<Position, Builder> decorations = new TreeMap<>(RoadSolver.ORDER);
  private final Set<Position> independent = new TreeSet<>(RoadSolver.ORDER);
  private @Nullable List<DesignRow> fixtures;
  private @Nullable List<Name> attachedParts;
  private final Set<Position> previous = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> built;
  private final Set<Position> byPeer = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> felled = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> cut = new TreeSet<>(RoadSolver.ORDER);

  RoadChanges(
      Problem problem,
      RoadHistory history,
      RoadPlacement placement,
      RoadHandover handover,
      Name subject) {
    this.problem = problem;
    this.history = history;
    this.placement = placement;
    name = problem.element().name();
    this.subject = subject;
    kind = subject.text().equals("at") ? "junction" : "road";
    full = history.full();
    ground = NaturalGround.read(problem);
    fits = problem.namedBy(new Name("fits"));
    this.handover = handover;
    built = new TreeSet<>(RoadSolver.ORDER);
    previous.addAll(history.previousPositions());
    previous.addAll(handover.witnesses().keySet());
    var positions = List.copyOf(previous);
    var own = problem.ownBlocks(positions);
    built.addAll(own);
    for (var at : previous) {
      if (own.contains(at) && handover.witnesses().containsKey(at)) {
        handover.verifies(at, problem.element().name(), history.captured(at));
      }
    }
    problem
        .builders(positions)
        .forEach((at, builder) -> {
          if (handover.verifies(at, builder.element(), history.captured(at))) {
            built.add(at);
          }
        });
  }

  /// Plan a single edit, then independently check the exact guard and permission at every cell.
  Map<Position, Write> finish(RoadMeetings meetings, int clearance) {
    prepareRoom(meetings.deck(), clearance, null);
    handover.keepClearance(targets, AIR);

    while (true) {
      clearVegetation(clearance);
      record();
      if (!expandRoom()) {
        verify();
        return writes;
      }
      history.retrySelection();
      writes.clear();
      clears.clear();
    }
  }

  /// Every attempt finishes its own selection. A larger clearance needs a new one so Earthworks can
  /// account for the additional removals when it decides restorations.
  private void record() {
    GroundHistory selected = history.select(List.copyOf(targets.keySet()));
    for (Position at : clears) {
      selected.noteRemoval(at);
    }
    try {
      targets.forEach(selected::write);
    } catch (earthworks.authoring.Refusal refusal) {
      throw explainPlacement(refusal);
    }
    var changes = selected.finish();
    for (var guard : changes.sourceGuards()) {
      Position at = guard.cell();
      var target = Objects.requireNonNull(targets.get(at));
      boolean clear = target.equals(AIR);
      writes.put(
          at,
          new Write(
              clear ? 1 : 0,
              clear ? "clear" : Objects.requireNonNull(placement.parts().get(at)).tag(),
              guard.predecessor(),
              target));
    }
    for (var restore : changes.restorations()) {
      var at = restore.cell();
      var target = restore.original();
      var above = targets.get(CoveredGround.above(at));
      if (CoveredGround.changesUnderCover(target)) {
        if (above != null && !RoadCheck.air(above)) {
          target = history.cover(at);
        } else if (keepsPeerCover(at, target, restore.predecessor())) {
          continue;
        }
      }
      if (writes.put(at, new Write(2, "restore", restore.predecessor(), target)) != null) {
        throw stop(
            at, "The " + kind + " would both write and restore " + Refusal.coordinates(at) + ".");
      }
    }
  }

  /// Keep the ground refusal intact unless a new placement met a live follower. A prior claim, a
  /// changed predecessor or a protected cell still needs its own ground check.
  private RuntimeException explainPlacement(earthworks.authoring.Refusal refusal) {
    var failure = refusal.stopped().stops().getFirst();
    var member = new StopSubject(name, RoadDetail.DETAIL);
    var at = failure.box().min();
    var target = targets.get(at);
    if (!kind.equals("road")
        || !member.equals(failure.subject().orElse(null))
        || !failure.box().equals(new Box(at, at))
        || target == null
        || target.equals(AIR)
        || previous.contains(at)
        || full.fillAllows(history.captured(at).block())
        || hasBlockEntity(at)) {
      return refusal;
    }

    var builder = problem.builders(List.of(at)).get(at);
    String advice = RoadFollowers.placementAdvice(problem, at, builder);
    if (advice.isEmpty()) {
      return refusal;
    }
    return new Refusal(member, at, failure.reason() + advice);
  }

  /// A peer's accepted placement can retain dirt already in place. Only the local deck can
  /// authorize a new dirt write in this detail.
  private boolean keepsPeerCover(Position at, BlockState original, BlockState before) {
    var above = CoveredGround.above(at);
    var peer = handover.peerCover(above);
    if (peer == null) {
      return false;
    }
    if (!handover.holdsCover(above, peer)) {
      throw stop(at, "Solve " + peer.text() + " first to check the placement above this ground.");
    }
    var prior = handover.witnesses().get(at);
    if (prior == null
        || !prior.target().equals(before)
        || !CoveredGround.temporary(original, before)) {
      throw stop(
          at,
          "The ground under "
              + peer.text()
              + " needs a return before its placement. "
              + "Move the covering road away, solve and build the return, then bring the road back.");
    }
    history.cover(at);
    return true;
  }

  /// Include the occupied layers, the railing above a finished step and the requested clearance.
  private Set<Position> collectRoom(@Nullable RoadDeck deck, int clearance) {
    var borders = new TreeSet<Position>(RoadSolver.ORDER);
    boolean drives =
        deck != null
            && deck.columns().stream().anyMatch(c -> c.strip().use() == RoadDeck.Use.DRIVE);
    for (var column : placement.columns()) {
      Position at = column.at();
      long top = placement.formationTop(column);
      if (targets.containsKey(new Position(at.x(), top + 1, at.z()))) {
        top++;
      }
      long highest = Math.min(problem.bounds().max().y(), top + clearance);
      boolean border =
          column instanceof RoadDeck.Column road
              && road.strip().use() != RoadDeck.Use.DRIVE
              && (drives || road.strip().use() == RoadDeck.Use.EDGE);
      // Even with no headroom requested, the burial check reads the first block above a border.
      long inspected =
          border && clearance == 0 ? Math.min(problem.bounds().max().y(), top + 1) : highest;
      for (long y = at.y(); y <= inspected; y++) {
        var cell = new Position(at.x(), y, at.z());
        if (y <= highest) {
          room.add(cell);
        }
        if (border && y > top && !previous.contains(cell)) {
          borders.add(cell);
        }
      }
    }
    return borders;
  }

  /// A live builder identifies the other element. The first block proves a continuous run of writes
  /// and must itself have left room. Only unclaimed cells above a border can hold decoration.
  private Map<Position, Builder> findBuilders(Set<Position> borders) {
    var occupied = new ArrayList<Position>();
    for (var at : room) {
      var state = history.captured(at);
      if (!built.contains(at)
          && !RoadCheck.air(state)
          && (!targets.containsKey(at) || NaturalGround.vegetation().contains(state.block()))) {
        occupied.add(at);
      }
    }
    for (var at : borders) {
      if (!room.contains(at) && !RoadCheck.air(history.captured(at))) {
        occupied.add(at);
      }
    }
    var builders = problem.builders(occupied);
    var candidates =
        builders.keySet().stream()
            .filter(borders::contains)
            .filter(at -> !fitted(Objects.requireNonNull(builders.get(at))))
            .toList();
    if (!candidates.isEmpty()) {
      for (var at : candidates) {
        checkBinding(at, Objects.requireNonNull(builders.get(at)));
      }

      problem
          .firstBlocks(candidates)
          .forEach((at, first) -> {
            // Returned cover in the room must reach vegetation clearing like a fresh plant.
            // A border inspected only for burial still needs its first block.
            if (full.fillAllows(first.block())
                && !(room.contains(at)
                    && returnedPlant(
                        at, history.captured(at), Objects.requireNonNull(builders.get(at))))) {
              decorations.put(at, builders.get(at));
              history.rememberFirst(at, first);
            }
          });
    }
    return builders;
  }

  /// The builder's stale order can run through another host. Only the direct binding answers
  /// whether a part still belongs at a saved point, even with no clearance above the strip.
  private void checkBinding(Position at, Builder builder) {
    var owner = builder.element();
    if (attachedParts == null) {
      attachedParts = problem.namedBy(new Name("on"));
    }
    if (attachedParts.contains(owner) || builder.followsTarget() && fixture(owner, false)) {
      return;
    }
    if (history.previousPlace(at)) {
      throw stop(
          at,
          "The saved slot at "
              + Refusal.coordinates(at)
              + " needs clear space. Move the "
              + history.captured(at).block()
              + " placed by "
              + owner.text()
              + " off this place and build that move before solving the road again.");
    }
    independent.add(at);
  }

  /// A new slot cannot offer an occupied point to a second builder.
  boolean occupiedPlace(Position at) {
    return independent.contains(at) && decorations.containsKey(at);
  }

  /// Check the direct fixture link independently of the indexed dependency chain.
  private boolean fixture(Name owner, boolean requireSlot) {
    if (fixtures == null) {
      fixtures =
          problem.incoming(
              new DesignLink(
                  problem.element(),
                  "urban_infrastructure",
                  Fixtures.KIND,
                  StructureMembers.CARRIES.name(),
                  List.of(Fixtures.SLOT.name())));
    }
    return fixtures.stream()
        .anyMatch(row ->
            row.name().equals(owner)
                && (!requireSlot || row.written().containsKey(Fixtures.SLOT.name())));
  }

  /// A proposed junction must leave the same room as a real placement, including fittings and prior
  /// claims. Stop before selecting writes or updating the ground record.
  void checkJunctionRoom(int clearance, JunctionLimit limit) {
    prepareRoom(null, clearance, limit);
  }

  /// A built obstruction cannot be cut away by an earthwork. The road's own old layer can retire.
  private void prepareRoom(@Nullable RoadDeck deck, int clearance, @Nullable JunctionLimit limit) {
    targets.putAll(placement.paint(problem));
    var builders = findBuilders(collectRoom(deck, clearance));
    for (Position at : room) {
      if (limit != null) {
        limit.poll();
      }
      BlockState current = history.captured(at);
      String original = full.originalBlock(at);
      if (decorations.containsKey(at)) {
        continue;
      }
      var builder = builders.get(at);
      if (obstructsRoom(at, current, builder)) {
        throw blockedRoom(at, current, builder);
      }
      var witness = handover.witnesses().get(at);
      if (retainsUpperClear(at, witness) || keepsPlantAboveReturnedSoil(at, witness, current)) {
        targets.putIfAbsent(at, AIR);
      }
      if (!targets.containsKey(at)
          && witness == null
          && !current.block().equals(original)
          && NaturalGround.vegetation().contains(original)) {
        targets.put(at, AIR);
      }
    }
  }

  /// A built fixture at an old slot must vacate a new driving column before it can move.
  private Refusal blockedRoom(Position at, BlockState current, @Nullable Builder builder) {
    if (history.previousPlace(at)
        && builder != null
        && builder.followsTarget()
        && fixture(builder.element(), true)) {
      return stop(
          at,
          "The new lane needs clear space at "
              + Refusal.coordinates(at)
              + ". A built fixture still stands there. Move the road and fixtures clear of the "
              + "destination first, build that move, then solve the final line.");
    }
    var obstacle = builder == null ? "the " + current.block() : builder.element().text();
    return stop(
        at,
        (kind.equals("road") ? "Road " : "Junction ")
            + name.text()
            + " needs clear space at "
            + Refusal.coordinates(at)
            + ". Move "
            + obstacle
            + " or the "
            + kind
            + "."
            + RoadFollowers.clearanceAdvice(problem, at, builder));
  }

  /// A foreign log or leaf must stop here, before a tree search can mistake it for vegetation. The
  /// later guard check still decides whether an actual fitted write is permitted.
  private boolean obstructsRoom(Position at, BlockState current, @Nullable Builder builder) {
    boolean foreignPlant =
        builder != null
            && NaturalGround.vegetation().contains(current.block())
            && !fitted(builder)
            && !returnedPlant(at, current, builder);
    return (foreignPlant || !targets.containsKey(at) && !full.fillAllows(current.block()))
        && !built.contains(at)
        && !retiring(at, current);
  }

  /// A fresh rooted plant can be the follower's returned original. An earlier road claim still
  /// needs its own exact unapplied guard. Never use the follower to settle a debt.
  private boolean returnedPlant(Position at, BlockState current, Builder builder) {
    return kind.equals("road")
        && RoadFollowers.returnedPlant(problem, ground, history::captured, at, current, builder)
        && history.plants().permitsFollower(at, current, handover.witnesses().get(at), name)
        && current.equals(history.original(at));
  }

  /// A fitted cut must be checked against the live terrain and its own pin.
  private boolean fitted(Builder builder) {
    return builder.followsTarget() && fits.contains(builder.element());
  }

  /// A settled rise can release the soil claim. The original column still binds the plant to that
  /// exact soil. A descending deck can clear its own paving above the new placement.
  private boolean keepsPlantAboveReturnedSoil(
      Position at, RoadMeeting.@Nullable Witness upper, BlockState current) {
    if (!kind.equals("road")
        || upper == null
        || !upper.retired()
        || !directWrite(upper)
        || !RoadMaterials.growsOnSoil(upper.original())
        || !upper.target().equals(current)
        || !RoadMaterials.bearsLane(current)
        || !built.contains(at)) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var placement = targets.get(below);
    if (placement == null || !RoadMaterials.bearsLane(placement)) {
      return false;
    }

    var soil = history.savedSoil(below);
    return soil != null
        && RoadMaterials.rootedPlant(ground, upper.original(), soil)
        && matchesReturnedSoil(below, soil);
  }

  /// The saved soil can still stand, or the exact placement above can explain its change to dirt.
  private boolean matchesReturnedSoil(Position below, BlockState soil) {
    var before = history.captured(below);
    var lower = handover.witnesses().get(below);
    if (lower == null) {
      return before.equals(soil);
    }
    return lower.restoredBy(name) && before.equals(soil)
        || (built.contains(below) || history.verifiedSoil(below))
            && lower.holdsReturnedSoil(name, soil, before);
  }

  /// Keep a two-block plant's upper half or a held cover over its lower placement.
  private boolean retainsUpperClear(Position at, RoadMeeting.@Nullable Witness witness) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    if (witness == null || !targets.containsKey(below)) {
      return false;
    }
    if (placement.parts().containsKey(below) && keepsCover(at, witness, below)) {
      return true;
    }
    return witness.target().equals(AIR)
        && !witness.retired()
        && (witness.original().property("half", "").equals("upper")
            || handover.passingClear(at, witness));
  }

  /// Both kinds retain a standing clear. Only a road can lower a sidewalk or reclaim returned
  /// petals.
  private boolean keepsCover(Position at, RoadMeeting.Witness upper, Position below) {
    var lower = handover.witnesses().get(below);
    if (lower == null) {
      return false;
    }
    if (upper.adoptedCover(name, lower, history.acceptedClears().get(at), ground)) {
      verifyAdoptedCover(at, below, lower);
      return true;
    }
    if (upper.holdsCover(name, lower, history.acceptedClears().get(at), ground)) {
      if (RoadMaterials.SNOW.equals(upper.original().block())) {
        verifySnowClear(at, upper, below, lower);
      }
      return true;
    }
    if (!kind.equals("road")) {
      return false;
    }
    if (history.plants().pendingRaise(name, at, upper, below, lower, ground)) {
      return true;
    }
    if (upper.retiresCoverPaving(name, lower, ground)) {
      return built.contains(at)
          && built.contains(below)
          && upper.target().equals(history.captured(at))
          && lower.target().equals(history.captured(below))
          && RoadCheck.waterLevel(Objects.requireNonNull(targets.get(below))) == null;
    }
    return upper.restoredPetalsBy(name, lower, history.plants().returnedPetals().get(at), ground)
        && built.contains(at)
        && upper.original().equals(history.captured(at))
        && lower.original().equals(history.captured(below));
  }

  /// An adopted deck must retain the exact paving and vacant, unclaimed air above it.
  private void verifyAdoptedCover(Position at, Position below, RoadMeeting.Witness lower) {
    var positions = List.of(at);
    if (!verifiedAdoptedBase(below, lower)
        || !history.captured(at).equals(AIR)
        || !problem.ownBlocks(positions).isEmpty()
        || !problem.builders(positions).isEmpty()
        || hasBlockEntity(at)) {
      throw missingBuilder(at, history.captured(at));
    }
  }

  /// A departing keeper has no new placement. Its successor must supply the same dry paving.
  private boolean verifiedAdoptedBase(Position below, RoadMeeting.@Nullable Witness lower) {
    var positions = List.of(below);
    var builder = problem.builders(positions).get(below);
    return lower != null
        && handover.verifiedAdoption(below, lower, history.captured(below))
        && (builder == null
            || !problem.ownBlocks(positions).contains(below)
                && (builder.element().equals(lower.transferredFrom())
                    || builder.element().equals(lower.writer())))
        && (!targets.containsKey(below) || lower.target().equals(targets.get(below)));
  }

  /// A snow clear needs the original pair or vacant headroom over indexed paving. A new layer on
  /// the built road can have the same thickness as the first one.
  private void verifySnowClear(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    var before = history.captured(at);
    var base = history.captured(below);
    boolean standing = upper.original().equals(before) && lower.original().equals(base);
    boolean cleared = before.equals(AIR) && lower.target().equals(base) && built.contains(below);
    if (!standing && !cleared) {
      throw missingBuilder(at, before);
    }
  }

  /// A previous raised layer can stand in the new road's clearance until its keeper retires it.
  /// Check this exact cell against the builder and the prior history before treating it as open.
  private boolean retiring(Position at, BlockState before) {
    var witness = handover.witnesses().get(at);
    if (witness == null || !witness.retired()) {
      return false;
    }
    if (problem.builders(List.of(at)).containsKey(at)) {
      return false;
    }
    if (handover.transferred(at, before)) {
      return true;
    }
    if (before.equals(witness.target()) || before.equals(witness.witnessed())) {
      throw stop(
          at,
          "The "
              + kind
              + " needs builder evidence for "
              + before.block()
              + " at "
              + Refusal.coordinates(at)
              + ". Check the index and the saved roads, then solve again.");
    }
    return false;
  }

  /// Earthworks follows connected logs beyond the new room. Its own-block predicate must also
  /// recognize the road being withdrawn, even where that deck is outside the room.
  ///
  /// Only a trunk in the room fells its tree. The other crowns lose what reaches into the room.
  private void clearVegetation(int clearance) {
    if (room.isEmpty()) {
      return;
    }
    var removals = clearing(room);
    noteCutCrowns(removals);
    felled.clear();
    for (var clear : removals) {
      var block = clear.predecessor().block();
      if (VanillaTraits.logs().contains(block) || VanillaTraits.leaves().contains(block)) {
        felled.add(clear.cell());
      }
    }
    byPeer.clear();
    if (!removals.isEmpty()) {
      var vegetation = removals.stream().map(VegetationClearing.Clear::cell).toList();
      var neighbors = history.clearPeers(new LinkedHashSet<>(vegetation));
      var contenders = history.clearMeetings(neighbors, problem.peers(new Name("road_type")));
      assignRemovals(contenders, vegetation, clearance);
    }
    // Earthworks can follow a stem above the room. Use only its captured predecessors there.
    var stems = new TreeMap<Position, BlockState>(RoadSolver.ORDER);
    for (var clear : removals) {
      if (!room.contains(clear.cell())
          && !byPeer.contains(clear.cell())
          && RoadMaterials.upwardFoliage(clear.predecessor())) {
        stems.put(clear.cell(), clear.predecessor());
      }
    }
    for (var clear : removals) {
      if (room.contains(clear.cell()) || !byPeer.contains(clear.cell())) {
        clear(clear, stems);
      }
    }
  }

  /// The old paving leaves with the keeper's withdrawals. Its successor's new deck can wait for its
  /// own support like any other placement. Check what else loses support when the paving goes.
  private Set<Position> stranded(List<Position> gone, Map<Position, BlockState> replacements) {
    var stranded = new TreeSet<>(RoadSolver.ORDER);
    stranded.addAll(problem.stranded(gone, replacements));
    var rims = handover.vacatedRims(history, List.copyOf(stranded));
    var withdrawn = new ArrayList<Position>();
    for (var at : stranded) {
      if (writes.containsKey(at) || !handover.witnesses().containsKey(at)) {
        continue;
      }
      var above = CoveredGround.above(at);
      if (!writes.containsKey(above) && rims.contains(at)) {
        withdrawn.add(at);
        withdrawn.add(above);
        continue;
      }
      var below = new Position(at.x(), at.y() - 1, at.z());
      if (leavesWithOtherKeeper(at, below, above)) {
        withdrawn.add(at);
        continue;
      }
      if (writes.containsKey(below)
          || !handover.witnesses().containsKey(below)
          || !handover.withdrawsPavingForRail(at, history.captured(at), history.captured(below))) {
        continue;
      }
      var pair = List.of(at, below);
      var own = problem.ownBlocks(pair);
      if (!own.contains(at) || own.contains(below) || !problem.builders(pair).isEmpty()) {
        continue;
      }
      full.verifyPermission(at);
      full.verifyPermission(below);
      withdrawn.add(at);
    }

    if (!withdrawn.isEmpty()) {
      var projected = new ArrayList<>(gone);
      projected.addAll(withdrawn);
      stranded.removeAll(withdrawn);
      stranded.addAll(problem.stranded(projected, replacements));
    }
    return stranded;
  }

  /// One keeper is returning its original air. The other must independently account for the
  /// stranded layer before checking the effect of both withdrawals on anything above them.
  private boolean leavesWithOtherKeeper(Position at, Position below, Position above) {
    return (returnsAir(below) && handover.retiringRim(at))
        || (returnsAir(above) && handover.retiringRim(above));
  }

  private boolean returnsAir(Position at) {
    var write = writes.get(at);
    return write != null && write.action() == 2 && write.target().equals(AIR);
  }

  /// A decoration may itself be made of logs or plants. It is invisible to vegetation clearing
  /// alone. Only the road's own verified layers can serve as evidence for a replacement.
  private boolean builtBlock(Position at) {
    return built.contains(at) || decorations.containsKey(at);
  }

  private List<VegetationClearing.Clear> clearing(Collection<Position> cells) {
    return VegetationClearing.plan(problem, cells, this::builtBlock, VegetationClearing.Crowns.CUT);
  }

  /// A tree that stays gets its leaves and vines back when the road leaves, so the road records
  /// them as its own blocks of air. What goes with a felled tree stays gone. Clearing only the
  /// trunks tells the two apart.
  private void noteCutCrowns(List<VegetationClearing.Clear> removals) {
    var trunks =
        room.stream()
            .filter(at -> !builtBlock(at) && VanillaTraits.logs().contains(blockAt(at)))
            .toList();
    var felling = new HashSet<Position>();
    clearing(trunks).forEach(clear -> felling.add(clear.cell()));
    for (var clear : removals) {
      var block = clear.predecessor().block();
      if ((VanillaTraits.leaves().contains(block) || block.equals(VINE))
          && !felling.contains(clear.cell())) {
        cut.add(clear.cell());
      }
    }
  }

  private String blockAt(Position at) {
    return history.captured(at).block();
  }

  /// The winning room has priority. Outside it, an owner that clears a tree keeps its own vertical
  /// columns through the crown. Only a peer that actually needs a cell removed can take it. Equal
  /// claims go to the earlier name, including where neither road covers the column.
  private void assignRemovals(RoadMeetings meetings, List<Position> vegetation, int clearance) {
    var rooms = meetings.vegetationRooms(vegetation, clearance);
    var here = rooms.get(name);
    for (var entry : rooms.entrySet()) {
      var peer = entry.getValue();
      if (entry.getKey().equals(name) || peer.triggers().isEmpty()) {
        continue;
      }
      boolean earlier = entry.getKey().text().compareTo(name.text()) < 0;
      byPeer.addAll(peer.triggers());
      for (var clear : clearing(peer.triggers())) {
        var at = clear.cell();
        boolean ours = here != null && here.owns(at);
        boolean theirs = peer.owns(at);
        if (theirs != ours ? theirs : earlier) {
          byPeer.add(at);
        }
      }
    }
  }

  /// Include every restoration in the simultaneous edit, including on removal. Only the road's new
  /// deck may wait for fill. A restoration must stand on the resulting ground.
  private boolean expandRoom() {
    var gone = new ArrayList<Position>();
    var replacements = new TreeMap<Position, BlockState>(RoadSolver.ORDER);
    writes.forEach((at, write) -> {
      if (write.target().equals(AIR)) {
        gone.add(at);
      } else {
        replacements.put(at, write.target());
      }
    });

    var stranded = stranded(gone, replacements);
    boolean expanded = false;
    for (Position at : stranded) {
      if (targets.containsKey(at) || byPeer.contains(at)) {
        continue;
      }
      if (replacements.containsKey(at)) {
        throw stop(
            at,
            "The restoration of "
                + replacements.get(at).block()
                + " would be unsupported at "
                + Refusal.coordinates(at)
                + ".");
      }
      var before = history.captured(at);
      if (handover.retiringFitting(at, before) || followsSlot(at)) {
        continue;
      }
      String block = before.block();
      if (decorations.containsKey(at)
          || !VanillaTraits.foliage().contains(block) && !block.equals(VINE)
          || !room.add(at)) {
        var builder = problem.builders(List.of(at)).get(at);
        if (builder != null) {
          throw stop(
              at,
              "The "
                  + kind
                  + " would leave "
                  + builder.element().text()
                  + " unsupported at "
                  + Refusal.coordinates(at)
                  + ". Move "
                  + builder.element().text()
                  + " off this support and build before shortening the "
                  + kind
                  + "."
                  + RoadFollowers.supportAdvice(problem, at, builder));
        }
        throw stop(
            at,
            "The "
                + kind
                + " would leave "
                + block
                + " unsupported at "
                + Refusal.coordinates(at)
                + ".");
      }
      expanded = true;
    }
    return expanded;
  }

  /// A directly bound fixture must solve after the road. Its post can leave an old support with the
  /// road. Offset fixtures still need a separate check of the ground beneath them.
  private boolean followsSlot(Position at) {
    if (!kind.equals("road") || writes.containsKey(at) || handover.witnesses().containsKey(at)) {
      return false;
    }
    var builder = problem.builders(List.of(at)).get(at);
    return builder != null && builder.followsTarget() && fixture(builder.element(), true);
  }

  /// Covering the upper half cannot take the lower half of a plant out of a formation pin.
  private void clear(VegetationClearing.Clear clear, Map<Position, BlockState> stems) {
    Position at = clear.cell();
    if (targets.containsKey(at)) {
      return;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var above = new Position(at.x(), at.y() + 1, at.z());
    // Snow on a cut leaf comes back with it.
    if (cut.contains(at)
        || cut.contains(below) && clear.predecessor().block().equals("minecraft:snow")) {
      targets.put(at, AIR);
      return;
    }
    String half = clear.predecessor().property("half", "");
    if (half.equals("lower") && targets.containsKey(above)) {
      throw coversOnlyTop(clear, above);
    }
    boolean pair =
        half.equals("lower")
            && targets.containsKey(below)
            && RoadHandover.plantPair(history.captured(above), clear.predecessor());
    if (targets.containsKey(below)
        && (half.equals("upper") || pair || holdsSinglePlant(clear, below))) {
      var witness = handover.witnesses().get(at);
      if (witness != null && witness.retired() && !name.equals(witness.keeper())) {
        return;
      }
      targets.put(at, AIR);
      if (pair) {
        targets.put(above, AIR);
      }
      return;
    }
    if (leavesStandingPlant(clear, below, above, half, stems)) {
      return;
    }
    clears.add(at);
    writes.put(at, new Write(1, "clear", clear.predecessor(), AIR));
  }

  /// A clear of snow needs the exact standing pair. Snow on built pavement cannot establish a new
  /// original for an earlier clear.
  private boolean holdsSinglePlant(VegetationClearing.Clear clear, Position below) {
    var plant = clear.predecessor();
    if (RoadMaterials.simplePlant(plant)) {
      return true;
    }
    if (!placement.parts().containsKey(below)) {
      return false;
    }
    var soil = history.captured(below);
    return RoadMaterials.rootedPlant(ground, plant, soil)
        || standingSnow(clear.cell(), plant, below, soil);
  }

  /// Compare both captured states to the first ground before recording a new snow clear.
  private boolean standingSnow(Position at, BlockState snow, Position below, BlockState soil) {
    return RoadMaterials.snowOnGrass(ground, snow, soil)
        && snow.equals(history.original(at))
        && soil.equals(history.original(below));
  }

  /// Leave a plant on untouched soil above a border. The finished deck check still requires a cut
  /// if that soil covers the strip or blocks a travel surface.
  private boolean leavesRootedPlant(
      VegetationClearing.Clear clear, Position below, Map<Position, BlockState> stems) {
    var plant = clear.predecessor();
    if (!plant.property("half", "").isEmpty()) {
      var lower = plant.property("half", "").equals("upper") ? below : clear.cell();
      return room.contains(below) && leavesRootedPair(lower);
    }
    if (!RoadMaterials.upwardFoliage(plant)) {
      return false;
    }
    return leavesStandingStack(clear, below, stems);
  }

  /// Check every supporting segment, since cane and other stacked plants need the entire column.
  private boolean leavesStandingStack(
      VegetationClearing.Clear clear, Position below, Map<Position, BlockState> stems) {
    var plant = clear.predecessor();
    var root = below;
    while (room.contains(root) || stems.containsKey(root)) {
      var support =
          room.contains(root) ? history.captured(root) : Objects.requireNonNull(stems.get(root));
      boolean stem = RoadMaterials.upwardFoliage(support);
      if (!stem && (felled.contains(root) || !RoadMaterials.plantSupport(ground, support))) {
        return false;
      }
      if (targets.containsKey(root)) {
        throw cannotReturn(clear.cell(), plant);
      }
      if (!stem) {
        return true;
      }
      root = new Position(root.x(), root.y() - 1, root.z());
    }
    return false;
  }

  /// Both halves must be standing over untouched support, with neither half nor the support taken
  /// by the deck. Check the same three positions whichever half Earthworks visits first.
  private boolean leavesRootedPair(Position lower) {
    var upper = new Position(lower.x(), lower.y() + 1, lower.z());
    var soil = new Position(lower.x(), lower.y() - 1, lower.z());
    return room.contains(soil)
        && !felled.contains(soil)
        && upper.y() <= problem.bounds().max().y()
        && !targets.containsKey(soil)
        && !targets.containsKey(lower)
        && !targets.containsKey(upper)
        && !handover.witnesses().containsKey(lower)
        && !handover.witnesses().containsKey(upper)
        && RoadMaterials.plantSupport(ground, history.captured(soil))
        && RoadHandover.plantPair(history.captured(upper), history.captured(lower));
  }

  /// Leave a plant over intact soil, or let the street that holds both guards clear the pair.
  private boolean leavesStandingPlant(
      VegetationClearing.Clear clear,
      Position below,
      Position above,
      String half,
      Map<Position, BlockState> stems) {
    var at = clear.cell();
    return leavesRootedPlant(clear, below, stems)
        || half.equals("lower") && leavesStandingPair(at, above)
        || half.equals("upper") && leavesStandingPair(below, at);
  }

  /// The lower half must be in our room over an actual placement. The upper half can stand beyond
  /// that room when the keeper has guarded both halves of the same plant.
  private boolean leavesStandingPair(Position lower, Position upper) {
    var base = new Position(lower.x(), lower.y() - 1, lower.z());
    if (!placement.parts().containsKey(base)
        || !room.contains(lower)
        || targets.containsKey(lower)
        || targets.containsKey(upper)
        || !handover.leavesStandingPair(lower, upper, history)) {
      return false;
    }
    var pair = List.of(lower, upper);
    if (!problem.ownBlocks(pair).isEmpty()
        || !problem.builders(pair).isEmpty()
        || hasBlockEntity(lower)
        || hasBlockEntity(upper)) {
      return false;
    }
    byPeer.add(lower);
    byPeer.add(upper);
    return true;
  }

  private boolean hasBlockEntity(Position at) {
    return problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z());
  }

  /// The full accepted record, never a peer's footprint, authorizes the actual predecessor.
  private void verify() {
    var positions = List.copyOf(writes.keySet());
    var own = problem.ownBlocks(positions);
    var builders = problem.builders(positions);
    checkRestoredClearance();
    verifyClearTransfers();
    verifyPendingReturns();
    for (var entry : writes.entrySet()) {
      var at = entry.getKey();
      var write = entry.getValue();
      full.verifyPermission(at);
      var guard = full.requireGuard(at, write.target());
      if (!guard.predecessor().equals(write.predecessor())) {
        throw stop(
            at, "The guard for " + Refusal.coordinates(at) + " differs from the captured block.");
      }
      verifySnow(at, write);
      var builder = builders.get(at);
      if (decorations.containsKey(at)) {
        throw stop(
            at,
            "The "
                + kind
                + " would take a built block at "
                + Refusal.coordinates(at)
                + ". Move "
                + decorations.get(at).element().text()
                + " or adjust the "
                + kind
                + " to leave room.");
      }
      if (replacesClear(at, write)) {
        if (coversPlantClear(at, write, own, builders)) {
          continue;
        }
        throw missingBuilder(at, write.predecessor());
      }
      verifyRaisedClear(at, write, own, builders);
      if (builder != null) {
        if (handover.verifies(at, builder.element(), write.predecessor())) {
          continue;
        }
        if (canTake(at, write, builder, own)) {
          continue;
        }
        String advice =
            kind.equals("road") && write.action() == 0
                ? RoadFollowers.placementAdvice(problem, at, builder)
                : "";
        throw stop(
            at,
            (kind.equals("road") ? "Road " : "Junction ")
                + name.text()
                + " would take "
                + write.predecessor().block()
                + " at ("
                + at.x()
                + ", "
                + at.y()
                + ", "
                + at.z()
                + "), built by "
                + builder.element().text()
                + ". Check its ground record or move the "
                + kind
                + "."
                + advice);
      }
      verifyUnclaimed(at, write, own.contains(at), !fits.isEmpty());
    }
  }

  /// A fit can yield soil or rock. A follower may only yield its own returned, rooted cover.
  private boolean canTake(Position at, Write write, Builder builder, Set<Position> own) {
    if (fitted(builder)) {
      var groundKind = ground.kindOf(write.predecessor());
      return groundKind == NaturalGround.Kind.ROCK
          || groundKind == NaturalGround.Kind.SOIL
          || takesFittedPlant(at, write, own);
    }
    if (own.contains(at) || !returnedPlant(at, write.predecessor(), builder)) {
      return false;
    }
    if (RoadMaterials.soilPlantHalf(write.predecessor())) {
      return clearsReturnedPair(at, write.predecessor());
    }
    return room.contains(at) && dryPlantReplacement(at, write);
  }

  /// A complete pair can extend one cell beyond the requested clearance. Its lower half must still
  /// have the same dry placement and soil guard as a single plant.
  private boolean clearsReturnedPair(Position at, BlockState plant) {
    var lower = RoadMaterials.lowerHalf(at, plant);
    var upper = new Position(lower.x(), lower.y() + 1, lower.z());
    var low = writes.get(lower);
    var high = writes.get(upper);
    return low != null
        && high != null
        && room.contains(lower)
        && high.action() == 1
        && AIR.equals(high.target())
        && RoadHandover.plantPair(high.predecessor(), low.predecessor())
        && dryPlantReplacement(lower, low);
  }

  /// A matching block can be a player's copy of the proposed paving. Require the indexed write
  /// before treating the raise as installed. A canceled raise must still have its original guards.
  private void verifyRaisedClear(
      Position at, Write write, Set<Position> own, Map<Position, Builder> builders) {
    var upper = handover.witnesses().get(at);
    if (upper == null
        || !RoadEvidence.PlantHistory.raisedClear(upper)
        || upper.retired()
        || !name.equals(upper.keeper())) {
      return;
    }
    var before = write.predecessor();
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = handover.witnesses().get(below);
    if (before.equals(AIR)
        && write.action() == 1
        && cancelsRaise(at, upper, below, lower, own, builders)) {
      return;
    }
    if (before.equals(upper.target())
        && history.plants().installedRaise(name, at, upper, below, lower, ground)
        && indexedByRoad(at, own, builders)
        && (lower == null
            || lower.retired()
            || lower.target().equals(history.captured(below))
                && indexedByRoad(below, own, builders))) {
      return;
    }
    throw missingBuilder(at, before);
  }

  /// The lane can keep its original clear only over the exact lower block it already built.
  private boolean cancelsRaise(
      Position at,
      RoadMeeting.Witness upper,
      Position below,
      RoadMeeting.@Nullable Witness lower,
      Set<Position> own,
      Map<Position, Builder> builders) {
    return lower != null
        && !own.contains(at)
        && !builders.containsKey(at)
        && !hasBlockEntity(at)
        && handover.winsBoth(at, below)
        && history.plants().pendingRaise(name, at, upper, below, lower, ground)
        && dryPlacement(below)
        && lower.witnessed().equals(Objects.requireNonNull(writes.get(below)).predecessor())
        && lower.witnessed().equals(Objects.requireNonNull(writes.get(below)).target())
        && indexedByRoad(below, own, builders);
  }

  /// Only the target road's own indexed placement can prove that the proposed paint is installed.
  private boolean indexedByRoad(Position at, Set<Position> own, Map<Position, Builder> builders) {
    var builder = builders.get(at);
    return (builder == null ? own.contains(at) : name.equals(builder.element()))
        && handover.verifies(at, name, history.captured(at));
  }

  /// A raised walk or step can replace snow directly, bypassing the vegetation clear. The lower
  /// deck's builder cannot establish that a layer above it was part of the first ground.
  private void verifySnow(Position at, Write write) {
    var snow = write.predecessor();
    if (!snow.block().equals(RoadMaterials.SNOW) || snow.equals(write.target())) {
      return;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var soil = history.captured(below);
    if (!built.contains(at) && (!snow.equals(history.original(at)) || built.contains(below))) {
      throw missingBuilder(at, snow);
    }
    if (!RoadMaterials.supportsSnow(soil)
        || (soil.block().equals("minecraft:grass_block")
                || history.original(below).block().equals("minecraft:grass_block"))
            && !standingSnow(at, snow, below, soil)) {
      throw cannotReturn(at, snow);
    }
  }

  /// The fitted cut can return a plant whose former clear was unclaimed. A new placement or a held
  /// clear must keep the standing original, even where the old deck stood over air.
  private boolean takesFittedPlant(Position at, Write write, Set<Position> own) {
    if (!kind.equals("road")
        || !room.contains(at)
        || own.contains(at)
        || !RoadMaterials.growsOnSoil(write.predecessor())
        || !write.predecessor().equals(history.original(at))) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var soil = history.captured(below);
    if (!RoadMaterials.rootedPlant(ground, write.predecessor(), soil)) {
      return false;
    }
    var witness = handover.witnesses().get(at);
    if (!dryPlantReplacement(at, write)) {
      return false;
    }
    if (!history
            .plants()
            .permits(
                at, write.predecessor(), witness, name, problem, soil, history.savedSoil(below))
        && !history.returnedAir(at, witness)
        && !history.returnedSoil(at, witness, ground)) {
      if (witness == null && write.action() == 1 && problem.element().has(RoadDetail.DETAIL)) {
        throw missingPlantHistory(at);
      }
      return false;
    }
    return true;
  }

  /// A clear needs a new placement on the captured soil. A solid replacement can take the plant
  /// directly, but still needs a dry deck at its own elevation.
  private boolean dryPlantReplacement(Position at, Write write) {
    if (write.action() == 0) {
      return dryPlacement(at);
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    return write.action() == 1
        && dryPlacement(below)
        && history.original(below).equals(history.captured(below));
  }

  /// An older solve may have released the last proof. Only the built line can be withdrawn safely.
  private Refusal missingPlantHistory(Position at) {
    return stop(
        at,
        "Road "
            + name.text()
            + " has no saved original for the plant at "
            + Refusal.coordinates(at)
            + ". Restore the last built line and set remove = yes. Keep the fitted earthwork, "
            + "solve and build the withdrawal, then set remove = no and solve the new line.");
  }

  private boolean dryPlacement(Position at) {
    var write = writes.get(at);
    return write != null
        && write.action() == 0
        && RoadMaterials.bearsLane(write.target())
        && RoadCheck.waterLevel(write.target()) == null;
  }

  /// Check the live base and the vacant cells when the clear passes to a successor or the keeper
  /// settles a pair it cleared over another road's walk.
  private void verifyClearTransfers() {
    for (var entry : handover.witnesses().entrySet()) {
      var at = entry.getKey();
      var witness = entry.getValue();
      boolean passing = handover.passingClear(at, witness);
      if (!passing && !handover.checkingClearedWalk(at, witness)) {
        continue;
      }
      var before = history.captured(at);
      if (!passing && !before.equals(AIR)) {
        continue;
      }
      var above = new Position(at.x(), at.y() + 1, at.z());
      boolean pair = witness.original().property("half", "").equals("lower");
      var positions = pair ? List.of(at, above) : List.of(at);
      var below = new Position(at.x(), at.y() - 1, at.z());
      var lower = handover.witnesses().get(below);
      if (!problem.ownBlocks(positions).isEmpty()
          || !problem.builders(positions).isEmpty()
          || pair && !AIR.equals(history.captured(above))
          || witness.passesAdoptedCover(lower, ground)
              && (hasBlockEntity(at) || !verifiedAdoptedBase(below, lower))
          || !handover.verifiedClear(at, before)) {
        throw missingBuilder(at, before);
      }
    }
  }

  /// A placement over a logged clear needs more than the ordinary permission to fill air.
  private boolean replacesClear(Position at, Write write) {
    var witness = handover.witnesses().get(at);
    return write.action() == 0
        && write.predecessor().equals(AIR)
        && witness != null
        && (witness.target().equals(AIR)
            || witness.witnessed().equals(AIR) && RoadMaterials.growsOnSoil(witness.original()))
        && !witness.original().equals(AIR);
  }

  /// The cleared cell has no builder. Require a positive answer for the paving below it, whether
  /// the road keeps that layer or gives back the soil as it rises.
  private boolean coversPlantClear(
      Position at, Write write, Set<Position> own, Map<Position, Builder> builders) {
    if (own.contains(at) || builders.containsKey(at) || !RoadMaterials.bearsLane(write.target())) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var builder = builders.get(below);
    if (own.contains(below) == (builder != null)) {
      return false;
    }
    var witness = Objects.requireNonNull(handover.witnesses().get(at));
    var lower = handover.witnesses().get(below);
    if (!witness.target().equals(AIR)) {
      return repeatsRaise(at, witness, below, lower, builder);
    }
    if (lower != null && lower.retired()) {
      return own.contains(below) && restoresPlantSoil(at, witness, below, lower);
    }
    if (RoadMaterials.PINK_PETALS.equals(witness.original().block())
        || RoadMaterials.SNOW.equals(witness.original().block())) {
      return (builder == null || name.equals(builder.element()))
          && coversClear(at, witness, below, lower);
    }
    return keepsOtherHalf(at, witness, own, builders)
        && handover.coversPlantClear(
            at, below, writes.get(below), builder == null ? name : builder.element());
  }

  /// The previous proposal already paved the clear. Reuse its guard only for the same two writes
  /// over the exact lower predecessor still indexed to this road.
  private boolean repeatsRaise(
      Position at,
      RoadMeeting.Witness upper,
      Position below,
      RoadMeeting.@Nullable Witness lower,
      @Nullable Builder builder) {
    return lower != null
        && kind.equals("road")
        && !hasBlockEntity(at)
        && (builder == null || name.equals(builder.element()))
        && handover.winsBoth(at, below)
        && history.plants().pendingRaise(name, at, upper, below, lower, ground)
        && upper.target().equals(Objects.requireNonNull(writes.get(at)).target())
        && dryPlacement(below)
        && lower.target().equals(Objects.requireNonNull(writes.get(below)).target())
        && lower.witnessed().equals(Objects.requireNonNull(writes.get(below)).predecessor())
        && handover.verifies(below, name, lower.witnessed());
  }

  /// Covering the bottom of a pair still requires a guarded, vacant upper half.
  private boolean keepsOtherHalf(
      Position at,
      RoadMeeting.Witness witness,
      Set<Position> own,
      Map<Position, Builder> builders) {
    if (!witness.original().property("half", "").equals("lower")) {
      return true;
    }
    var above = new Position(at.x(), at.y() + 1, at.z());
    var clear = writes.get(above);
    return clear != null
        && clear.action() == 1
        && clear.predecessor().equals(AIR)
        && !own.contains(above)
        && !builders.containsKey(above);
  }

  /// The former clear has no builder. Both new layers must belong to this road, and the indexed
  /// lower predecessor must match the accepted placement even if it will be repainted.
  private boolean coversClear(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.@Nullable Witness lower) {
    return lower != null
        && kind.equals("road")
        && handover.winsBoth(at, below)
        && upper.coversClear(name, lower, history.acceptedClears().get(at), ground)
        && dryPlacement(at)
        && dryPlacement(below)
        && lower.target().equals(Objects.requireNonNull(writes.get(below)).predecessor())
        && handover.verifies(below, name, lower.target());
  }

  /// A rising deck can occupy a saved plant clear as the keeper gives back its soil. The exact
  /// former paving must still stand. A pending restoration or a transfer cannot supply that proof.
  private boolean restoresPlantSoil(
      Position at, RoadMeeting.Witness upper, Position below, RoadMeeting.Witness lower) {
    if (!kind.equals("road")
        || !handover.covered(at)
        || upper.retired()
        || !upper.original().equals(history.original(at))
        || !lower.original().equals(history.original(below))) {
      return false;
    }

    var restore = writes.get(below);
    return directWrite(upper)
        && directWrite(lower)
        && upper.matchesClearGuard(history.acceptedClears().get(at))
        && RoadMaterials.rootedPlant(ground, upper.original(), lower.original())
        && restoresBase(lower, restore);
  }

  private boolean restoresBase(RoadMeeting.Witness lower, @Nullable Write restore) {
    return restore != null
        && restore.action() == 2
        && (restore.target().equals(lower.original())
            || CoveredGround.temporary(lower.original(), restore.target()))
        && restore.predecessor().equals(lower.target())
        && RoadMaterials.bearsLane(lower.target())
        && RoadCheck.waterLevel(lower.target()) == null;
  }

  /// Only the keeper's own direct write can anchor an edit that changes the deck height.
  private boolean directWrite(RoadMeeting.Witness witness) {
    return name.equals(witness.keeper())
        && name.equals(witness.writer())
        && witness.applied() == null
        && witness.transferredFrom() == null
        && witness.successor() == null
        && witness.transferredState() == null
        && witness.observedBuilder() == null
        && witness.settled() == null;
  }

  /// Judge the resulting clearance, including an upper layer another keeper has to restore. A
  /// fitted earthwork may take dry ground within the winning road's formation.
  private void checkRestoredClearance() {
    for (var entry : handover.witnesses().entrySet()) {
      var at = entry.getKey();
      var witness = entry.getValue();
      var clearance = handover.clearanceAt(at);
      if (clearance == null || !witness.retired()) {
        continue;
      }
      var write = writes.get(at);
      if (write == null && !clearance.road().equals(problem.element().name())) {
        continue;
      }
      var state = write == null ? witness.original() : write.target();
      var material = ground.kindOf(state);
      if (state.equals(AIR)
          || material == NaturalGround.Kind.VEGETATION && write == null
          || !fits.isEmpty()
              && (material == NaturalGround.Kind.SOIL || material == NaturalGround.Kind.ROCK)) {
        continue;
      }
      throw stop(
          at,
          "Returning "
              + state.block()
              + " at "
              + at.x()
              + ", "
              + at.y()
              + ", "
              + at.z()
              + " would block the "
              + clearance.surface()
              + " of "
              + clearance.road().text()
              + (kind.equals("junction")
                  ? ". Move the junction or adjust its approaches to leave room for the original block."
                  : ". Fit the " + material + " to an earthwork or adjust the line."));
    }
  }

  /// No indexed foreign builder. An adoption changes nothing. A replacement needs either the
  /// target's own build, a verified transfer or ordinary ground matching the saved original.
  private void verifyUnclaimed(Position at, Write write, boolean own, boolean fitted) {
    var before = write.predecessor();
    if (before.equals(write.target())) {
      return;
    }
    var witness = handover.witnesses().get(at);
    if (own && (witness == null || handover.verifies(at, problem.element().name(), before))) {
      return;
    }
    if (handover.transferred(at, before)) {
      return;
    }
    if (clearedByKeeper(at, write, witness)) {
      return;
    }
    if (!own && acceptsReturn(at, write, witness, fitted)) {
      return;
    }
    if (!full.fillAllows(before.block()) || witness != null && !witness.original().equals(before)) {
      throw missingBuilder(at, before);
    }
  }

  /// An old grass receipt can have lost its owner when the game turned it into dirt.
  private boolean acceptsReturn(
      Position at, Write write, RoadMeeting.@Nullable Witness witness, boolean fitted) {
    var before = write.predecessor();
    if (witness != null && CoveredGround.temporary(witness.original(), before)) {
      var above = CoveredGround.above(at);
      return history.verifiedSoil(at)
          || built.contains(above)
              && witness.coveredSoilBy(
                  name,
                  before,
                  handover.witnesses().get(above),
                  history.captured(above),
                  handover.observedBuilder(above));
    }
    return repeatsPlantReturn(at, write, witness)
        || fitted && reclaimsReturnedSoil(at, write, witness);
  }

  /// A fixture can hide a return before or after the keeper accepts its giving-back claim. After
  /// acceptance the exact guard lives in the detail instead of a dormant row.
  private void verifyPendingReturns() {
    history.plants().dormantReturns().forEach(this::verifyPendingReturn);
    history
        .plants()
        .priorReturns()
        .forEach((at, pending) -> {
          if (AIR.equals(pending.predecessor())
              && pending.repeats(name, handover.witnesses().get(at), AIR, pending.original())
              && (RoadMaterials.soilPlantHalf(pending.original())
                  || RoadMaterials.growsOnSoil(pending.original())
                      && !fittedCutVacancy(at, pending.original()))) {
            verifyPendingReturn(at, pending);
          }
        });
  }

  /// A fitted cut can leave both elevations empty after a paired return. Once the lower claim
  /// settles, require the live fitted surface in this column to explain the missing soil.
  private boolean fittedCutVacancy(Position at, BlockState plant) {
    if (fits.isEmpty() || !AIR.equals(history.captured(at))) {
      return false;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    if (!AIR.equals(history.captured(below)) || writes.containsKey(below)) {
      return false;
    }
    var soil = history.plants().priorReturns().get(below);
    var lower = handover.witnesses().get(below);
    if (soil == null && lower == null) {
      return repeatsFittedCut(at, below, plant);
    }

    var positions = List.of(at, below);
    return soil != null
        && lower != null
        && lower.retired()
        && soil.matchesSoil(lower, name, ground)
        && RoadMaterials.rootedPlant(ground, plant, soil.original())
        && problem.ownBlocks(positions).isEmpty()
        && problem.builders(positions).isEmpty();
  }

  /// A second cut can leave the plant owed after the soil return has dropped out of the detail. The
  /// fit must have moved the saved support down through vacant, unclaimed soil.
  private boolean repeatsFittedCut(Position at, Position below, BlockState plant) {
    var support = history.savedSoil(below);
    if (support == null || !RoadMaterials.rootedPlant(ground, plant, support)) {
      return false;
    }

    var column = new ArrayList<Position>();
    column.add(at);
    for (long y = below.y(); y >= problem.bounds().min().y(); y--) {
      var cell = new Position(at.x(), y, at.z());
      var original = history.savedSoil(cell);
      if (writes.containsKey(cell)
          || handover.witnesses().containsKey(cell)
          || original == null
          || ground.kindOf(original) != NaturalGround.Kind.SOIL) {
        return false;
      }
      column.add(cell);
      var current = history.captured(cell);
      if (!AIR.equals(current)) {
        return support.equals(current) && fittedSurface(column, cell, original);
      }
    }
    return false;
  }

  /// Only the surface itself may have a builder, with the exact first block from the saved column.
  private boolean fittedSurface(List<Position> column, Position surface, BlockState original) {
    var builders = problem.builders(column);
    var builder = builders.get(surface);
    return builder != null
        && builders.size() == 1
        && fitted(builder)
        && problem.ownBlocks(column).isEmpty()
        && original.equals(problem.firstBlocks(List.of(surface)).get(surface));
  }

  /// Earthworks can park or release the original without proposing a write. A different block may
  /// hide the return only with a live builder and the exact first block it covered.
  private void verifyPendingReturn(Position at, RoadEvidence.Restoration pending) {
    if (writes.containsKey(at) || handover.covered(at) || !pending.predecessor().equals(AIR)) {
      return;
    }
    var before = history.captured(at);
    if (before.equals(pending.original())) {
      return;
    }
    var positions = List.of(at);
    if (!problem.builders(positions).containsKey(at)
        || !AIR.equals(problem.firstBlocks(positions).get(at))) {
      throw missingBuilder(at, before);
    }
  }

  /// Repeat the same guarded restoration over indexed paving or its already restored soil.
  private boolean repeatsPlantReturn(
      Position at, Write write, RoadMeeting.@Nullable Witness upper) {
    if (!kind.equals("road") || write.action() != 2 || !write.predecessor().equals(AIR)) {
      return false;
    }
    if (RoadMaterials.soilPlantHalf(write.target())) {
      var lower = RoadMaterials.lowerHalf(at, write.target());
      var soil = new Position(lower.x(), lower.y() - 1, lower.z());
      return !writes.containsKey(soil)
          && history
              .plants()
              .returnsPair(
                  problem,
                  ground,
                  lower,
                  history.savedSoil(soil),
                  handover.witnesses()::get,
                  this::restoresOriginal);
    }
    if (!RoadMaterials.growsOnSoil(write.target())) {
      return false;
    }

    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = handover.witnesses().get(below);
    var soil = writes.get(below);
    if (lower == null && soil == null) {
      return history
          .plants()
          .returnsOverRestoredSoil(
              problem,
              ground,
              at,
              upper,
              write.predecessor(),
              write.target(),
              history.savedSoil(below));
    }
    return repeatsPavingReturn(at, write, upper, below, lower, soil);
  }

  /// A repeated plant restoration needs the same indexed paving below.
  private boolean repeatsPavingReturn(
      Position at,
      Write write,
      RoadMeeting.@Nullable Witness upper,
      Position below,
      RoadMeeting.@Nullable Witness lower,
      @Nullable Write soil) {
    return soil != null
        && history.repeatsReturn(at, upper, write)
        && history.repeatsReturn(below, lower, soil)
        && RoadMaterials.rootedPlant(ground, write.target(), soil.target())
        && RoadMaterials.bearsLane(soil.predecessor())
        && RoadCheck.waterLevel(soil.predecessor()) == null
        && problem.ownBlocks(List.of(below)).contains(below)
        && handover.verifies(below, name, soil.predecessor());
  }

  private boolean restoresOriginal(Position at) {
    var write = writes.get(at);
    return write != null
        && write.action() == 2
        && AIR.equals(write.predecessor())
        && write.target().equals(Objects.requireNonNull(handover.witnesses().get(at)).original());
  }

  /// The fitted earthwork removed its temporary fill during withdrawal. Only a new deck can take
  /// this exact vacant cell after the old giving-back record has been released.
  private boolean reclaimsReturnedSoil(
      Position at, Write write, RoadMeeting.@Nullable Witness witness) {
    return kind.equals("road")
        && write.action() == 0
        && write.predecessor().equals(AIR)
        && history.original(at).equals(AIR)
        && history.returnedSoil(at, witness, ground)
        && dryPlacement(at);
  }

  private Refusal coversOnlyTop(VegetationClearing.Clear lower, Position upper) {
    return stop(lower.cell(), RoadMaterials.coversOnlyTop(kind, upper, lower.predecessor()));
  }

  private Refusal cannotReturn(Position at, BlockState plant) {
    return stop(
        at,
        "The "
            + kind
            + " cannot give back "
            + plant.block()
            + " at "
            + Refusal.coordinates(at)
            + ". Move the "
            + (kind.equals("road") ? "line" : "junction")
            + " to leave its support intact.");
  }

  private Refusal missingBuilder(Position at, BlockState before) {
    return stop(
        at,
        "The "
            + kind
            + " cannot replace "
            + before.block()
            + " at "
            + Refusal.coordinates(at)
            + " without builder evidence. Check the ownership index and the saved roads, then solve again.");
  }

  /// Air carries no build record after a clear. Only its keeper can return the exact original over
  /// that saved clear. A continuing owed clear already matches the target above.
  private boolean clearedByKeeper(Position at, Write write, RoadMeeting.@Nullable Witness witness) {
    return witness != null
        && witness.keeper().equals(problem.element().name())
        && witness.retired()
        && write.action() == 2
        && write.predecessor().equals(AIR)
        && witness.target().equals(AIR)
        && write.target().equals(witness.original())
        && (witness.writer() == null
            || witness.writer().equals(problem.element().name())
            || clearedTogether(at, witness));
  }

  /// A different road can have kept the top half clear while it laid the lower half. Require the
  /// same keeper and last writer at both elevations and the simultaneous paired restoration.
  private boolean clearedTogether(Position at, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = handover.witnesses().get(below);
    var restore = writes.get(below);
    return lower != null
        && lower.retired()
        && upper.keeper().equals(lower.keeper())
        && upper.writer() != null
        && upper.writer().equals(lower.writer())
        && upper.original().block().equals(lower.original().block())
        && upper.original().property("half", "").equals("upper")
        && lower.original().property("half", "").equals("lower")
        && restore != null
        && restore.action() == 2
        && restore.target().equals(lower.original());
  }

  private Refusal stop(Position at, String reason) {
    return new Refusal(new StopSubject(name, subject), at, reason);
  }
}
