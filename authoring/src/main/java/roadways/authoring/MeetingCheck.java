package roadways.authoring;

import earthworks.authoring.Formation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadConnections.Passage;

/// Reconstruct the election from road members and the walked strips. A peer contributes its bare
/// deck heights, never a saved decision. Accepted blocks can establish physical contact only.
final class MeetingCheck {
  private static final Name LINE = new Name("line");

  /// Junction precedence applies only at a joining height. The selected strip still determines the
  /// required clear height and which surface can carry an approach.
  record Deck(
      Name road,
      long rank,
      Position base,
      RoadLanes.Strip strip,
      boolean step,
      boolean junction,
      boolean travel) {
    Deck(Name road, long rank, Position base, RoadLanes.Strip strip, boolean step) {
      this(road, rank, base, strip, step, false, false);
    }

    Position top() {
      return new Position(base.x(), base.y() + strip.raise() + (step ? 1 : 0), base.z());
    }

    boolean outranks(Deck other) {
      if (junction != other.junction) {
        return junction;
      }
      if (strip.priority() != other.strip.priority()) {
        return strip.priority() < other.strip.priority();
      }
      if (rank != other.rank) {
        return rank > other.rank;
      }
      return road.text().compareTo(other.road.text()) < 0;
    }
  }

  private final Problem problem;
  private final Name road;
  private final RoadLanes lanes;
  private final WalkWarnings walkWarnings;
  private final RoadMeeting evidence;
  private final RoadEvidence.Decks decks;
  private final CheckedJunctions junctions;
  private final Map<Position, Deck> ownJunction = new LinkedHashMap<>();
  private final Set<Position> localFittings = new HashSet<>();
  private final Set<Deck> opened = new HashSet<>();
  private final Map<Position, Long> fittingPeaks = new LinkedHashMap<>();
  private final Set<Position> localSteps = new HashSet<>();
  private final Set<Position> meetingSteps = new HashSet<>();
  private final Set<Deck> peerMeetingSteps = new HashSet<>();
  private final Map<StripRaise, Boolean> raiseRoom = new HashMap<>();
  private final Map<Position, LoweredCell> cells;
  private final Function<Position, @Nullable BlockState> capture;
  private final BiPredicate<Position, @Nullable LoweredCell> restoration;
  private final BiPredicate<Position, @Nullable BlockState> vegetation;
  private final Function<Position, RoadCheck.@Nullable WalkingSurface> localSurface;
  private final BiPredicate<Position, Boolean> standingSeamClear;
  private final Map<Position, RoadMeeting.Column> records = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> peers = new LinkedHashMap<>();
  private final Map<Position, List<Position>> writes = new LinkedHashMap<>();
  private final Map<Position, Deck> winners = new LinkedHashMap<>();
  private final Map<Position, Position> rails = new LinkedHashMap<>();
  private final Set<Position> connectedWalks = new LinkedHashSet<>();
  private final Set<Position> guardedBases = new HashSet<>();
  private final Map<Name, Map<Position, Deck>> approaches = new LinkedHashMap<>();
  private final Map<Position, List<Deck>> joins = new LinkedHashMap<>();
  private final Map<Name, Element> roadPeers = new LinkedHashMap<>();
  private final Set<Name> driveRoads = new HashSet<>();
  private final Set<Name> taperPartners = new HashSet<>();
  private final Set<String> pendingApproaches = new LinkedHashSet<>();
  private final long clear;

  MeetingCheck(
      Problem problem,
      Map<Position, LoweredCell> cells,
      RoadLanes lanes,
      RoadMeeting evidence,
      RoadEvidence.Decks decks,
      CheckedJunctions junctions,
      Function<Position, @Nullable BlockState> capture,
      BiPredicate<Position, @Nullable LoweredCell> restoration,
      BiPredicate<Position, @Nullable BlockState> vegetation,
      Function<Position, RoadCheck.@Nullable WalkingSurface> localSurface,
      BiPredicate<Position, Boolean> standingSeamClear) {
    this.problem = problem;
    this.road = problem.element().name();
    this.cells = cells;
    this.lanes = lanes;
    walkWarnings = new WalkWarnings(lanes, this::gradeStep, this::roomForRaise);
    this.evidence = evidence;
    this.decks = decks;
    this.junctions = junctions;
    this.capture = capture;
    this.restoration = restoration;
    this.vegetation = vegetation;
    this.localSurface = localSurface;
    this.standingSeamClear = standingSeamClear;
    if (lanes.footprint().values().stream().anyMatch(RoadLanes.Strip::drive)) {
      driveRoads.add(road);
    }
    clear = RoadCheck.clearance(problem);
    indexJunctions();
  }

  /// Include the junction's winning strips in the same elevation index as the ordinary roads. An
  /// exterior walk next to a drive is different from a walk-only road's travel surface.
  private void indexJunctions() {
    for (var member : junctions.peers()) {
      roadPeers.put(member.name(), member);
    }
    for (var outline : junctions.outlines()) {
      var drives = new HashSet<Name>();
      for (var arm : outline.arms()) {
        if (arm.road().strips().stream().anyMatch(s -> s.use() == RoadDeck.Use.DRIVE)) {
          drives.add(arm.road().name());
        }
      }
      for (var column : outline.columns()) {
        var strip = column.strip();
        var source = column.road();
        var lane =
            new RoadLanes.Strip(
                strip.use().ordinal(),
                0,
                column.rise(),
                column.paint().orElse(strip.paint()).text(),
                source.stepRole().text(),
                null);
        boolean travel = lane.drive() || lane.walk() && !drives.contains(source.name());
        var deck =
            new Deck(
                outline.name(),
                source.rank(),
                column.at(),
                lane,
                column.step().isPresent(),
                true,
                travel);
        var plan = plan(column.at());
        if (column.opened()) {
          opened.add(deck);
        }
        if (road.equals(outline.name())) {
          ownJunction.put(plan, deck);
        } else {
          peers.computeIfAbsent(plan, _ -> new ArrayList<>()).add(deck);
        }
      }
    }
  }

  /// The election reads only columns it has already checked against a member's band.
  private Map<Position, Deck> approachColumns(Name name) {
    return Objects.requireNonNull(approaches.get(name));
  }

  /// A column table has exactly one entry per designed column, including every loss.
  @Nullable Stop check() {
    var columnFailure = readColumns();
    if (columnFailure != null) {
      return columnFailure;
    }
    var peerFailure = readPeers();
    if (peerFailure != null) {
      return peerFailure;
    }
    deriveMeetingSteps();
    var writeFailure = indexWrites();
    if (writeFailure != null || records.isEmpty()) {
      return writeFailure;
    }
    for (var entry : records.entrySet()) {
      var column = entry.getKey();
      var target =
          junctions.target()
              ? Objects.requireNonNull(ownJunction.get(column))
              : new Deck(
                  road,
                  lanes.requiredBand(road).rank(),
                  entry.getValue().at(),
                  Objects.requireNonNull(lanes.footprint().get(column)),
                  localSteps.contains(column));
      var failure = elect(column, target, clear);
      if (failure != null) {
        return failure;
      }
    }

    for (var entry : winners.entrySet()) {
      var failure = checkBlocks(entry.getKey(), entry.getValue(), clear);
      if (failure != null) {
        return failure;
      }
    }
    var failure = junctions.target() ? null : connections();
    if (failure == null && junctions.active()) {
      failure = new JunctionTravel(this, junctions, road).check();
    }
    return failure;
  }

  /// Rebuild a separate index for the actual lowered clears. The extra candidates cannot alter the
  /// road's approaches, the junction's outline, or the prior participants in a handover.
  @Nullable Stop checkClearances(RoadPeers.Neighborhood initial, BooleanSupplier cancelled) {
    var outside = new LinkedHashSet<Position>();
    for (var entry : cells.entrySet()) {
      var at = entry.getKey();
      var cell = entry.getValue();
      if (!records.containsKey(plan(at))
          && cell.part().isEmpty()
          && RoadCheck.air(cell.state())
          && evidence.guardedClears().containsKey(at)) {
        outside.add(at);
      }
    }
    if (outside.isEmpty()) {
      return null;
    }
    boolean target = junctions.target();
    var neighbors = RoadPeers.atClears(problem, target, outside, initial);
    var clears =
        new MeetingCheck(
            problem,
            cells,
            new RoadLanes(problem, cells, target, neighbors),
            evidence,
            evidence.clearDecks(),
            new CheckedJunctions(problem, target, cancelled, neighbors),
            capture,
            restoration,
            vegetation,
            localSurface,
            standingSeamClear);
    // The subject can supply the higher walk beside a clear even though it cannot own the clear.
    clears.records.putAll(records);
    var failure = clears.readPeers();
    if (failure != null) {
      return failure;
    }
    clears.deriveMeetingSteps();
    for (var at : outside) {
      failure = clears.checkOutsideClear(plan(at), at);
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// Reconstruct the seam from the checked bands, before checking any proposed placement. A losing
  /// walk or a junction replacement cannot ask for a step.
  private void deriveMeetingSteps() {
    if (approaches.isEmpty()) {
      return;
    }
    var steps = WalkRules.steps(electedWalks());
    if (steps.containsKey(road) && !junctions.active()) {
      gradeSteps();
    }
    steps.getOrDefault(road, Map.of()).forEach(this::localMeetingStep);
    for (var entry : steps.entrySet()) {
      if (!entry.getKey().equals(road)) {
        entry.getValue().forEach((base, toward) -> addMeetingStep(entry.getKey(), base, toward));
      }
    }
  }

  /// The local kit is available even when a proposed step was omitted. Reject missing and
  /// superfluous meeting layers against the independently measured base.
  private void localMeetingStep(Position base, List<Position> toward) {
    var at = plan(base);
    var cell = cells.get(base);
    var strip = Objects.requireNonNull(lanes.footprint().get(at));
    var role = new Name(strip.step());
    var state = problem.element().kitOrDefault(RoadSurface.KIT).role(role);
    meetingSteps.add(at);
    if (cell != null
        && WalkHeights.canStep(base, toward, cell.state(), state)
        && roomBelowDeck(base, 1)
        && WalkRules.room(problem, base, 1, clear)) {
      localSteps.add(at);
    }
  }

  /// Recover native grades from the checked band, including rises between adjacent lanes.
  private void gradeSteps() {
    var bases = new LinkedHashMap<Position, Long>();
    records.forEach((column, record) -> bases.put(column, record.at().y()));
    for (var column : bases.keySet()) {
      if (RoadLanes.stepLayers(column, lanes.footprint(), bases) > 0) {
        localSteps.add(column);
      }
    }
  }

  /// Find all winning walk columns, including a face supplied by a third road.
  private List<WalkRules.Walk> electedWalks() {
    var walks = new ArrayList<WalkRules.Walk>();
    for (var entry : records.entrySet()) {
      var at = entry.getKey();
      var strip = lanes.footprint().get(at);
      if (!junctions.target() && strip != null && strip.walk()) {
        var base = entry.getValue().at();
        boolean grade = localSteps.contains(at) || risesBeside(base);
        var local = new Deck(road, lanes.requiredBand(road).rank(), base, strip, grade);
        if (winsAmongPeers(local, peers.getOrDefault(at, List.of()))) {
          walks.add(walk(local));
        }
      }
    }
    for (var entry : peers.entrySet()) {
      for (var peer : entry.getValue()) {
        if (!peer.junction()
            && peer.strip().walk()
            && winsAmongPeers(peer, entry.getValue())
            && !localWins(peer, entry.getKey())) {
          walks.add(walk(peer));
        }
      }
    }

    return walks;
  }

  private boolean risesBeside(Position base) {
    for (var at : RoadLanes.neighbors(plan(base))) {
      var other = records.get(at);
      if (other != null && other.at().y() == base.y() + 1) {
        return true;
      }
    }
    return false;
  }

  private WalkRules.Walk walk(Deck deck) {
    return new WalkRules.Walk(
        deck.road(),
        deck.base(),
        deck.top().y(),
        deck.strip().height(),
        deck.strip().adjustable() && !deck.step(),
        lanes.requiredBand(deck.road()).walkEnds());
  }

  private record StripRaise(Name road, String strip, long up) {}

  /// A strip edit changes every column of that strip, including any beneath an overpass.
  private boolean roomForRaise(Deck low, long up) {
    if (up <= low.strip().raise()) {
      return true;
    }
    var edit = new StripRaise(low.road(), low.strip().name(), up);
    return raiseRoom.computeIfAbsent(edit, _ -> stripHasRoom(low, up));
  }

  private boolean stripHasRoom(Deck low, long up) {
    if (low.road().equals(road)) {
      for (var column : winners.values()) {
        if (sameStrip(low, column) && !roomForRaiseAt(column, up)) {
          return false;
        }
      }
    } else {
      for (var column : approachColumns(low.road()).values()) {
        if (sameStrip(low, column)
            && projected(plan(column.base()), column).equals(column)
            && !roomForRaiseAt(column, up)) {
          return false;
        }
      }
    }
    return true;
  }

  private boolean sameStrip(Deck first, Deck second) {
    return first.road().equals(second.road()) && first.strip().name().equals(second.strip().name());
  }

  /// A native grade step remains above the raised paint. An optional meeting step disappears.
  private boolean roomForRaiseAt(Deck column, long up) {
    boolean nativeStep = column.step() && !isMeetingStep(column);
    long rise = up + (nativeStep ? 1 : 0);
    if (!roomBelowDeck(column.base(), rise)) {
      return false;
    }
    long current = column.top().y() - column.base().y();
    for (long layer = current + 1; layer <= rise; layer++) {
      if (!WalkRules.room(problem, column.base(), layer, clear)) {
        return false;
      }
    }
    return true;
  }

  /// A separate deck above the low side may already use the last clear layer.
  private boolean roomBelowDeck(Position low, long rise) {
    var at = plan(low);
    var local = records.get(at);
    if (local != null && tooNearAbove(low, local.at(), rise)) {
      return false;
    }
    for (var peer : peers.getOrDefault(at, List.of())) {
      if (tooNearAbove(low, peer.base(), rise)) {
        return false;
      }
    }
    return true;
  }

  private boolean tooNearAbove(Position low, Position other, long rise) {
    return other.y() > low.y() + 1 && other.y() <= WalkRules.clearanceEnd(low, rise, clear);
  }

  private boolean localWins(Deck peer, Position at) {
    var local = records.get(at);
    if (local == null || Math.abs(local.at().y() - peer.base().y()) > 1) {
      return false;
    }
    return junctions.target()
        || new Deck(
                road,
                lanes.requiredBand(road).rank(),
                local.at(),
                Objects.requireNonNull(lanes.footprint().get(at)),
                false)
            .outranks(peer);
  }

  private boolean isMeetingStep(Deck deck) {
    return deck.road().equals(road)
        ? meetingSteps.contains(plan(deck.base()))
        : peerMeetingSteps.contains(deck);
  }

  private void addMeetingStep(Name name, Position base, List<Position> toward) {
    var states = decks.surfaces().get(name);
    var upper = new Position(base.x(), base.y() + 1, base.z());
    // The accepted step carries its owner's clearance decision. A different road cannot
    // establish the owner's fit with its own earthwork or reject the step for lack of a fit.
    if (states != null && !WalkHeights.canStep(base, toward, states.get(base), states.get(upper))
        || !roomBelowDeck(base, 1)) {
      return;
    }
    var at = plan(base);
    var columns = approachColumns(name);
    var bare = Objects.requireNonNull(columns.get(at));
    var stepped = new Deck(name, bare.rank(), bare.base(), bare.strip(), true);
    columns.put(at, stepped);
    peerMeetingSteps.add(stepped);
    var nearby = Objects.requireNonNull(peers.get(at));
    nearby.set(nearby.indexOf(bare), stepped);
  }

  /// Index every reported column, including losses, before considering any writes.
  private @Nullable Stop readColumns() {
    for (var record : evidence.columns()) {
      var column = plan(record.at());
      if (!(junctions.target()
              ? ownJunction.containsKey(column)
              : lanes.footprint().containsKey(column))
          || records.put(column, record) != null) {
        return stop(
            record.at(), "The road has an extra or duplicate column. Check the line and width.");
      }
    }
    if (!junctions.target() && records.size() != lanes.footprint().size()) {
      var first = problem.element().positions(LINE).getFirst();
      for (var column : lanes.footprint().keySet()) {
        if (!records.containsKey(column)) {
          var at = new Position(column.x(), first.y(), column.z());
          return stop(at, "The road omits a column. Check the line and width and solve again.");
        }
      }
    }
    return null;
  }

  boolean hasMeetingStep() {
    return !meetingSteps.isEmpty();
  }

  /// Lost columns have no pin, even where the road keeps its original ground. Recompute the full
  /// headroom from the winning strip and the actual low-side step.
  @Nullable Stop roadPins(Formation.Decoded formation, Set<Position> hanging) {
    var expected = new LinkedHashSet<Formation.Row>();
    for (var winner : winners.values()) {
      if (road.equals(winner.road()) && !hanging.contains(winner.base())) {
        long top = winner.top().y() + (guardedBases.contains(winner.base()) ? 1 : 0);
        expected.add(RoadFiles.pin(winner.base(), top, Math.toIntExact(clear)));
      }
    }
    for (var row : formation.rows()) {
      if (!expected.remove(row)) {
        return stop(
            new Position(row.x(), row.topY(), row.z()),
            "The road has an extra or wrong pin at a junction.");
      }
    }
    if (!expected.isEmpty()) {
      var row = expected.getFirst();
      return stop(
          new Position(row.x(), row.topY(), row.z()), "The road omits a pin at a junction.");
    }
    if (!formation.openings().isEmpty()) {
      return stop(problem.bounds().min(), "The road formation has an unexpected opening.");
    }
    return null;
  }

  /// In addition to ordinary travel, check every opened curb and walk, and every sparse fitting
  /// column. An untouched verge has no independent headroom requirement.
  Map<Position, Position> clearanceTops() {
    var tops = new LinkedHashMap<Position, Position>();
    winners.forEach((column, winner) -> {
      if (winner.travel() || opened.contains(winner) || fittingPeaks.containsKey(column)) {
        tops.put(column, winner.top());
      }
    });
    return tops;
  }

  long clearanceEnd(Position column, Position top) {
    var winner = Objects.requireNonNull(winners.get(column));
    long room = opened.contains(winner) ? Math.max(1, clear) : winner.travel() ? clear : 0;
    return Math.max(top.y() + room, fittingPeaks.getOrDefault(column, top.y()));
  }

  boolean fitting(Position at) {
    return localFittings.contains(at);
  }

  /// The surface must end at the tapered band. Clears and restorations can still lie outside it.
  private @Nullable Stop indexWrites() {
    boolean tapered =
        !junctions.target() && !records.isEmpty() && lanes.requiredBand(road).tapered();
    for (var at : cells.keySet()) {
      var column = plan(at);
      var part = cells.get(at).part().orElse(null);
      if (!records.containsKey(column)
          && part == null
          && RoadCheck.air(cells.get(at).state())
          && !evidence.guardedClears().containsKey(at)) {
        var failure = checkOutsideClear(column, at);
        if (failure != null) {
          return failure;
        }
      }
      if ((tapered || junctions.active())
          && !records.containsKey(column)
          && part != null
          && (part.role().spatialClass() == SpatialClass.SURFACE
              || part.role().spatialClass() == SpatialClass.EDGE)) {
        return stop(at, "The road places a surface outside its taper. Check the line and width.");
      }
      writes.computeIfAbsent(column, _ -> new ArrayList<>()).add(at);
    }
    return null;
  }

  /// A whole tree can reach a peer without any meeting column on this road. Check the clear against
  /// each winning height there, without adding the peer's surface to the local route.
  private @Nullable Stop checkOutsideClear(Position column, Position at) {
    var nearby = peers.getOrDefault(column, List.of());
    for (var peer : nearby) {
      if (winsAmongPeers(peer, nearby)
          && reserved(peer, at.y(), clear)
          && !restoresHeadroom(at, peer)) {
        return stop(
            at,
            "The road writes a column owned by "
                + peer.road().text()
                + ". Leave the winning road's column open and solve again.");
      }
    }
    if (!vegetation.test(at, evidence.guardedClears().get(at)) && !returnsAir(at)) {
      return stop(
          at, "The clear outside the road needs the exact guard of the captured vegetation.");
    }
    return null;
  }

  /// Action-2 restorations have no action-1 clear guard. A keeper can return original air or leave
  /// an owed layer clear. A standing original still needs the exact vegetation guard.
  private boolean returnsAir(Position at) {
    var witness = evidence.witnesses().get(at);
    var cell = cells.get(at);
    if (witness == null || cell == null || !restoration.test(at, cell)) {
      return false;
    }
    if (evidence.guardedClears().containsKey(at) && !guardedClear(at)) {
      return false;
    }
    var before = capture.apply(at);
    if (before == null) {
      return false;
    }
    // A log can be a built deck block. Require the exact former placement and live ownership
    // before treating its removal as a return to original air.
    if (vegetation.test(at, before)) {
      return witness.original().equals(cell.state())
          && (before.equals(witness.witnessed()) || before.equals(witness.target()))
          && problem.ownBlocks(List.of(at)).contains(at);
    }
    return witness.original().equals(cell.state())
        || !before.equals(witness.original()) && before.equals(witness.target());
  }

  /// Zero clearance still protects the deck, an accepted extra layer and a possible low-side step.
  /// Only a verified return to original air or an already clear plant debt can leave the space
  /// open.
  private boolean restoresHeadroom(Position at, Deck peer) {
    var witness = evidence.witnesses().get(at);
    var cell = cells.get(at);
    if (witness == null
        || cell == null
        || reserved(peer, at.y(), 0)
        || !restoration.test(at, cell)) {
      return false;
    }
    if (witness.original().equals(cell.state())) {
      return true;
    }
    return RoadMaterials.simplePlant(witness.original())
        && cell.state().equals(witness.target())
        && cell.state().equals(evidence.guardedClears().get(at))
        && witness.matchesClearGuard(evidence.guardedClears().get(at))
        && guardedClear(at);
  }

  /// Match the supplied active decks to the peer members. A removed or unreadable peer has no place
  /// in this election. Neither a peer's kit nor any of its saved files is available here.
  private @Nullable Stop readPeers() {
    for (var peer : lanes.peers()) {
      roadPeers.put(peer.name(), peer);
      var band = lanes.band(peer.name());
      if (band == null || band.invalid() != null) {
        if (junctions.road(peer.name()) != null) {
          return stop(
              peer.positions(LINE).getFirst(),
              "The road " + peer.name().text() + " has no checked band.");
        }
        continue;
      }
      var positions = decks.peers().get(peer.name());
      if (positions == null) {
        return stop(
            peer.positions(LINE).getFirst(),
            "The road omits the deck of "
                + peer.name().text()
                + ". Check both lines and solve again.");
      }
      if (junctions.active()) {
        var failure =
            matchWalk(peer.name(), positions, decks.steps().getOrDefault(peer.name(), List.of()));
        if (failure != null) {
          return failure;
        }
      }
      var failure = indexPeer(peer, band, positions);
      if (failure != null) {
        return failure;
      }
    }
    if (junctions.active() && !junctions.target() && !records.isEmpty()) {
      return matchWalk(
          road, evidence.columns().stream().map(RoadMeeting.Column::at).toList(), null);
    }
    return null;
  }

  /// The bare height and any step must agree with the walked deck even if a saved surface exists.
  private @Nullable Stop matchWalk(
      Name name, List<Position> positions, @Nullable List<Position> steps) {
    var deck = junctions.road(name);
    var actual = new HashSet<>(positions);
    var rises = steps == null ? null : new HashSet<>(steps);
    if (deck == null) {
      return stop(
          positions.isEmpty() ? problem.bounds().min() : positions.getFirst(),
          "The deck of " + name.text() + " has no matching road.");
    }
    for (var column : deck.columns()) {
      if (steps == null && column.step().isPresent()) {
        localSteps.add(plan(column.at()));
      }
      if (!actual.remove(column.at())
          || rises != null && column.step().isPresent() && !rises.remove(column.step().get())) {
        return stop(
            column.at(), "The deck or step of " + name.text() + " does not match its line.");
      }
    }
    if (!actual.isEmpty() || rises != null && !rises.isEmpty()) {
      return stop(deck.corners().getFirst(), "The deck of " + name.text() + " has an extra layer.");
    }
    return null;
  }

  /// Match the peer's bare heights to the independently walked band, then index its full deck.
  private @Nullable Stop indexPeer(Element peer, RoadBand band, List<Position> positions) {
    var footprint = band.footprint();
    var columns = new LinkedHashMap<Position, Deck>();
    long rank = band.rank();
    for (var at : positions) {
      var column = plan(at);
      var strip = footprint.get(column);
      if (strip == null || columns.containsKey(column)) {
        return stop(
            at,
            "The deck of "
                + peer.name().text()
                + " has an extra or duplicate column. Check the lines and solve again.");
      }
      columns.put(column, new Deck(peer.name(), rank, at, strip, false));
    }
    for (var column : footprint.keySet()) {
      if (!columns.containsKey(column)) {
        var at = new Position(column.x(), peer.positions(LINE).getFirst().y(), column.z());
        return stop(
            at,
            "The deck of "
                + peer.name().text()
                + " omits a column. Check the lines and solve again.");
      }
    }
    var stepFailure = addSteps(peer.name(), columns);
    if (stepFailure != null) {
      return stepFailure;
    }
    approaches.put(peer.name(), columns);
    if (footprint.values().stream().anyMatch(RoadLanes.Strip::drive)) {
      driveRoads.add(peer.name());
    }
    for (var entry : columns.entrySet()) {
      peers.computeIfAbsent(entry.getKey(), _ -> new ArrayList<>()).add(entry.getValue());
    }
    return null;
  }

  /// Only the one extra layer above the raised strip can be a peer's climbing step.
  private @Nullable Stop addSteps(Name name, Map<Position, Deck> columns) {
    for (var at : decks.steps().getOrDefault(name, List.of())) {
      var column = plan(at);
      var deck = columns.get(column);
      if (deck == null || deck.step() || at.y() != deck.top().y() + 1) {
        return stop(
            at,
            "The step of "
                + name.text()
                + " does not match its deck. "
                + "Check the line and strip raises and solve again.");
      }
      columns.put(column, new Deck(name, deck.rank(), deck.base(), deck.strip(), true));
    }
    return null;
  }

  /// First judge the separation of the bare decks. Then compare only the elected surfaces. A raised
  /// curb that lost to a lane contributes no height to a pass-over.
  private @Nullable Stop elect(Position column, Deck target, long clear) {
    var winner = target;
    for (var peer : peers.getOrDefault(column, List.of())) {
      long difference = Math.abs(target.base().y() - peer.base().y());
      if (difference > 1) {
        if (difference <= clear) {
          return tooClose(target, peer, clear + 1 - difference);
        }
        continue;
      }
      joins.computeIfAbsent(column, _ -> new ArrayList<>()).add(peer);
      if (peer.outranks(winner)) {
        winner = peer;
      }
    }
    if (!winner.road().equals(Objects.requireNonNull(records.get(column)).winner())) {
      return stop(
          target.base(),
          "The wrong road owns this column. Check the strip uses and ranks "
              + "and solve again. The owner should be "
              + winner.road().text()
              + ".");
    }
    winners.put(column, winner);
    return passOver(column, target, winner, clear);
  }

  /// The upper or lower road can itself be in a meeting. Take its winner before checking clearance.
  /// The earlier member-only check can measure strips and steps. Here the lower road's finished
  /// paint can also supply a rail.
  private @Nullable Stop passOver(Position column, Deck target, Deck winner, long clear) {
    var nearby = peers.getOrDefault(column, List.of());
    for (var peer : nearby) {
      if (Math.abs(peer.base().y() - target.base().y()) <= 1 || !winsAmongPeers(peer, nearby)) {
        continue;
      }
      var lower = winner.base().y() < peer.base().y() ? winner : peer;
      var upper = lower == winner ? peer : winner;
      var lowerTop = lower == winner ? top(column) : lower.top();
      var rail = railAbove(lower, lowerTop);
      if (rail != null && rail.y() + clear >= upper.base().y()) {
        long needed = rail.y() + clear + 1 - upper.base().y();
        return stop(
            rail,
            "Raise "
                + upper.road().text()
                + " by "
                + needed
                + (needed == 1 ? " block" : " blocks")
                + " to clear the railing of "
                + lower.road().text()
                + " at "
                + RoadDeck.Refusal.coordinates(rail)
                + ".");
      }
      long needed = lowerTop.y() + clear + 1 - upper.base().y();
      if (needed > 0) {
        return tooClose(target, peer, needed);
      }
    }
    return null;
  }

  /// A local body must still pass the full rail check. For a peer, require its matching upper layer
  /// and an exposed rim at this meeting. A nominal edge alone takes no space.
  private @Nullable Position railAbove(Deck lower, Position top) {
    if (lower.junction() || lower.strip().drive()) {
      return null;
    }
    var at = new Position(top.x(), top.y() + 1, top.z());
    if (road.equals(lower.road())) {
      var cell = cells.get(at);
      return cell != null
              && cell.part().isPresent()
              && cell.part().orElseThrow().role().spatialClass() == SpatialClass.BODY
          ? at
          : null;
    }
    if (!evidence.peerRims().getOrDefault(lower.road(), Set.of()).contains(lower.base())
        || !peerLayer(at, lower)
        || !exposed(lower)) {
      return null;
    }
    return at;
  }

  private static boolean winsAmongPeers(Deck candidate, List<Deck> nearby) {
    for (var other : nearby) {
      if (Math.abs(other.base().y() - candidate.base().y()) <= 1 && other.outranks(candidate)) {
        return false;
      }
    }
    return true;
  }

  private Stop tooClose(Deck target, Deck peer, long needed) {
    var unit = needed == 1 ? " block" : " blocks";
    return stop(
        target.base(),
        "The road is too close to "
            + peer.road().text()
            + ". Move it at least "
            + needed
            + unit
            + " farther away in height to pass over.");
  }

  /// A winner must supply all the layers of its strip. The losing road can give back an old upper
  /// layer, but it cannot set or clear a cell of the winning deck.
  private @Nullable Stop checkBlocks(Position column, Deck winner, long clear) {
    if (!winner.road().equals(road)) {
      return checkLoss(column, winner, clear);
    }
    if (junctions.target()) {
      return null;
    }
    if (!joins.containsKey(column)
        && !lanes.requiredBand(road).checksPaint()
        && !junctions.active()
        && !meetingSteps.contains(column)) {
      return null;
    }
    if (junctions.active() || meetingSteps.contains(column)) {
      var failure = checkLayers(column, winner);
      if (failure != null) {
        return failure;
      }
    }
    return checkSurface(column, winner);
  }

  /// Require each occupied layer, including the marked paint below a step.
  private @Nullable Stop checkSurface(Position column, Deck winner) {
    boolean crossing =
        joins.getOrDefault(column, List.of()).stream().anyMatch(peer -> peer.strip().drive());
    for (long y = winner.base().y(); y <= winner.top().y(); y++) {
      var at = new Position(column.x(), y, column.z());
      var strip = winner.strip();
      var cell = cells.get(at);
      if (cell == null
          || !surface(cell, strip, crossing)
          || lanes.requiredBand(road).checksPaint()
              && !crossing
              && y == winner.base().y() + strip.raise()
              && strip.marking() != null
              && !strip.marking().equals(cell.part().orElseThrow().tag())) {
        return stop(
            at,
            "The winning road has a gap or the wrong surface here. Check the strip "
                + "paint and leave the meeting open, then solve again.");
      }
    }
    return null;
  }

  /// A losing road can restore only a vacated layer. A guarded tree clear must also be outside
  /// every winning surface and its clearance.
  private @Nullable Stop checkLoss(Position column, Deck winner, long clear) {
    for (var at : writes.getOrDefault(column, List.of())) {
      var cell = Objects.requireNonNull(cells.get(at));
      if (covers(at)
          || !(restoration.test(at, cell) || vegetationClear(column, at, cell, winner, clear))) {
        return stop(
            at,
            "The road writes a column owned by "
                + winner.road().text()
                + ". Leave the winning road's column open and solve again.");
      }
    }
    lanes.join(column, winner.top());
    return null;
  }

  /// A junction meeting must not let an extra placement impersonate a low-side step or hide a
  /// missing layer. Other elevations can carry only clears and restorations.
  private @Nullable Stop checkLayers(Position column, Deck winner) {
    for (var at : writes.getOrDefault(column, List.of())) {
      var cell = Objects.requireNonNull(cells.get(at));
      var part = cell.part().orElse(null);
      if (part != null
          && part.role().spatialClass() == SpatialClass.BODY
          && at.y() == winner.top().y() + 1) {
        continue;
      }
      if (part != null
          && part.role().spatialClass() != SpatialClass.EARTH
          && (at.y() < winner.base().y() || at.y() > winner.top().y())) {
        return stop(at, "The road places a surface outside its winning layers.");
      }
    }
    if (winner.step()) {
      var cell = cells.get(winner.top());
      if (cell == null
          || cell.part().isEmpty()
          || !cell.part().get().tag().equals(winner.strip().step())) {
        return stop(winner.top(), "The road omits its step at this meeting.");
      }
    }
    return null;
  }

  /// A tree can extend through this column from a different road's clearance. Only a guarded
  /// removal outside the winner's full envelope and every separate pass-over can be shared.
  private boolean vegetationClear(
      Position column, Position at, LoweredCell cell, Deck winner, long clear) {
    if (cell.part().isPresent()
        || !RoadCheck.air(cell.state())
        || reserved(winner, at.y(), clear)
        || !vegetation.test(at, evidence.guardedClears().get(at))) {
      return false;
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var peer : nearby) {
      if (!joins.getOrDefault(column, List.of()).contains(peer)
          && winsAmongPeers(peer, nearby)
          && reserved(peer, at.y(), clear)) {
        return false;
      }
    }
    return true;
  }

  /// Reserve an extra layer only for a confirmed step or a possible low side of a rise when the
  /// first solve has no accepted blocks at this column.
  private boolean reserved(Deck deck, long y, long clear) {
    if (y < deck.base().y()) {
      return false;
    }
    var top = deck.top();
    var states = decks.surfaces().get(deck.road());
    var step = new Position(top.x(), top.y() + 1, top.z());
    if (states != null && states.containsKey(new Position(top.x(), y, top.z()))) {
      return true;
    }
    // A checked junction walk already verified the full step list, including an empty list.
    boolean extra =
        states == null || !states.containsKey(top)
            ? junctions.road(deck.road()) == null && couldStep(deck)
            : states.containsKey(step);
    return y - top.y() <= clear + (extra ? 1 : 0);
  }

  private static boolean surface(
      @Nullable LoweredCell cell, RoadLanes.Strip strip, boolean crossing) {
    if (cell == null
        || cell.part().isEmpty()
        || strip.drive() && !RoadLanes.bearing(cell.state())
        || RoadCheck.air(cell.state())
        || RoadCheck.openWater(cell.state())
        || cell.state().block().equals("minecraft:lava")) {
      return false;
    }
    var part = cell.part().orElseThrow();
    var expected = strip.drive() ? SpatialClass.SURFACE : SpatialClass.EDGE;
    return part.role().spatialClass() == expected
        && strip.accepts(part.tag())
        && (!crossing || strip.paint().equals(part.tag()) || strip.step().equals(part.tag()));
  }

  /// The travel tops omit curbs and sidewalks beside a drive. Check their low-side steps against
  /// the neighboring bare heights and the lowered parts before counting them as occupied layers.
  Position top(Position column) {
    var winner = Objects.requireNonNull(winners.get(column));
    if (!winner.road().equals(road) || winner.junction()) {
      return winner.top();
    }
    var travel = lanes.tops().get(column);
    if (travel != null) {
      return travel;
    }
    var top = winner.top();
    if (winner.step()
        || winner.strip().drive()
        || !surface(cells.get(top), winner.strip(), false)) {
      return top;
    }
    for (var side : RoadLanes.neighbors(column)) {
      var beside = records.get(side);
      if (beside != null && beside.at().y() == winner.base().y() + 1) {
        return stepTop(winner, top);
      }
    }
    return top;
  }

  /// The independent junction check has verified these additional cells against the actual kit.
  void fittings(roadways.@Nullable JunctionDetail detail) {
    if (detail == null) {
      return;
    }
    for (var cell : detail.cells()) {
      if (detail.part(cell.at()) != null) {
        localFittings.add(cell.at());
        fittingPeaks.merge(plan(cell.at()), cell.at().y(), Math::max);
      }
    }
  }

  /// Only the elected deck occupies its layers. A separate pass-over can cover another height in
  /// the same column. A moved or removed road may have no current column at a former meeting.
  boolean covers(Position at) {
    return coversDeck(at) || peerLayer(at, winners.get(plan(at)));
  }

  /// A peer's saved upper paint is separate from the elected layers, including a pass-over.
  private boolean coversDeck(Position at) {
    if (localFittings.contains(at) || rails.containsKey(at)) {
      return true;
    }
    var column = plan(at);
    var winner = winners.get(column);
    if (winner != null && at.y() >= winner.base().y() && at.y() <= top(column).y()) {
      return true;
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var candidate : nearby) {
      if (joins.getOrDefault(column, List.of()).contains(candidate)) {
        continue;
      }
      if (at.y() >= candidate.base().y()
          && at.y() <= candidate.top().y()
          && winsAmongPeers(candidate, nearby)) {
        return true;
      }
    }
    return false;
  }

  /// The saved rail is above the current winner, but an adjoining deck now closes the rim. A step,
  /// fitting, local rail or separate crossing at this height still counts as coverage.
  boolean openedPeerRail(Position at, Name owner) {
    var winner = winners.get(plan(at));
    return winner != null
        && owner.equals(winner.road())
        && !winner.junction()
        && !winner.strip().drive()
        && winner.top().equals(winner.base())
        && peerLayer(at, winner)
        && !coversDeck(at)
        && evidence.peerRims().getOrDefault(owner, Set.of()).contains(winner.base())
        && lanes.requiredBand(owner).rim(plan(at))
        && !exposed(winner);
  }

  boolean writesDeck(Position at) {
    if (localFittings.contains(at)) {
      return true;
    }
    var column = plan(at);
    var winner = winners.get(column);
    return winner != null
        && road.equals(winner.road())
        && at.y() >= winner.base().y()
        && at.y() <= top(column).y();
  }

  /// A keeper can return ground immediately above a peer's winning border.
  Map<Position, Deck> borderTops() {
    var tops = new LinkedHashMap<Position, Deck>();
    winners.forEach((column, winner) -> {
      if (!winner.junction() && !needsClearance(winner)) {
        tops.put(top(column), winner);
      }
    });
    return tops;
  }

  /// The road clears above every strip it lays, including curbs and walks beside a drive. Require
  /// the actual winning surface and its step before counting the room above it.
  @Nullable Position roadRoomBase(Position at) {
    return junctions.target() ? null : localRoomBase(at);
  }

  /// A fresh plant clear can belong to the winner of either kind of deck.
  @Nullable Position localRoomBase(Position at) {
    var column = plan(at);
    var winner = winners.get(column);
    if (winner == null || !road.equals(winner.road())) {
      return null;
    }
    var top = top(column);
    return at.y() > top.y()
            && at.y() - top.y() <= clear
            && surface(cells.get(top), winner.strip(), false)
        ? winner.base()
        : null;
  }

  /// Only actual layers supplied by the elected peer can retain the keeper's original above its
  /// strip. A peer's bare footprint alone proves nothing about the next cell.
  private boolean peerLayer(Position at, @Nullable Deck winner) {
    if (winner == null || road.equals(winner.road()) || at.y() != winner.top().y() + 1) {
      return false;
    }
    var states = decks.surfaces().get(winner.road());
    return states != null && states.containsKey(winner.top()) && states.containsKey(at);
  }

  /// A railing is an extra layer above a verified winning strip. Do not extend deck ownership to
  /// other blocks above that strip or across a road that opens the side.
  boolean acceptRail(Position at, RoadGround.Bases bases) {
    var column = plan(at);
    var winner = winners.get(column);
    if (winner == null
        || !road.equals(winner.road())
        || winner.junction()
        || winner.strip().drive()
        || !bases.canRail(winner.base())) {
      return false;
    }
    var top = clearanceTop(winner);
    if (at.y() != top.y() + 1 || !exposed(winner)) {
      return false;
    }
    for (long y = winner.base().y(); y <= top.y(); y++) {
      var layer = cells.get(new Position(at.x(), y, at.z()));
      if (layer == null
          || !surface(layer, winner.strip(), false)
          || !RoadLanes.bearing(layer.state())) {
        return false;
      }
    }
    rails.put(at, winner.base());
    guardedBases.add(winner.base());
    return true;
  }

  @Nullable Position railBase(Position at) {
    return rails.get(at);
  }

  /// Only a fully checked peer deck can rule out both its paving and its rail at this column. The
  /// local winner must have an accepted rail directly over its own bare rim.
  boolean takesVacatedRim(Position at, Position below, Name former) {
    var column = plan(below);
    var deck = approaches.get(former);
    var winner = winners.get(column);
    return deck != null
        && !deck.containsKey(column)
        && !peers.containsKey(column)
        && winner != null
        && road.equals(winner.road())
        && below.equals(railBase(at))
        && lanes.requiredBand(road).rim(column);
  }

  /// Look beyond the lateral face. Only the elected neighbor at the joining height can close it.
  private boolean exposed(Deck deck) {
    var band = lanes.requiredBand(deck.road());
    var footprint = deck.road().equals(road) ? lanes.footprint() : approachColumns(deck.road());
    var column = plan(deck.base());
    var faces = band.outside(column);
    if (!faces.isEmpty() && slantedFace(deck, column)) {
      faces.addAll(RoadLanes.neighbors(column));
    }
    for (var outside : faces) {
      if (footprint.containsKey(outside)) {
        continue;
      }
      var local = winners.get(outside);
      boolean open = local == null || !joinedFace(deck, local);
      for (var peer : peers.getOrDefault(outside, List.of())) {
        if (winsAmongPeers(peer, Objects.requireNonNull(peers.get(outside)))
            && joinedFace(deck, peer)) {
          open = false;
          break;
        }
      }
      if (open) {
        return true;
      }
    }
    return false;
  }

  /// At a diagonal merge one side can join while another remains exposed. Check the elected
  /// neighboring surface independently of the solver's rim walk.
  private boolean slantedFace(Deck deck, Position column) {
    if (lanes.requiredBand(deck.road()).slantedLead(column)) {
      return true;
    }
    for (var side : RoadLanes.neighbors(column)) {
      var winner = winners.get(side);
      if (winner != null && slantedNeighbor(deck, winner, side)) {
        return true;
      }
      for (var peer : peers.getOrDefault(side, List.of())) {
        if (winsAmongPeers(peer, Objects.requireNonNull(peers.get(side)))
            && slantedNeighbor(deck, peer, side)) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean slantedNeighbor(Deck deck, Deck other, Position side) {
    var band = lanes.band(other.road());
    return band != null && joinedFace(deck, other) && band.slantedLead(side);
  }

  /// A railing opens only at the height of a reachable neighboring surface.
  private boolean joinedFace(Deck first, Deck second) {
    return Math.abs(first.base().y() - second.base().y()) <= 1
        && Math.abs(faceTop(first).y() - faceTop(second).y()) <= 1;
  }

  private Position faceTop(Deck deck) {
    return deck.road().equals(road) ? top(plan(deck.base())) : deck.top();
  }

  /// A crossing can use a flush, bearing border. An upper layer is an obstruction, even if its
  /// material would bear a lower surface. A peer with no paint supplies geometry only.
  RoadCheck.@Nullable WalkingSurface peerWalk(Position column) {
    return peerWalk(winners.get(column));
  }

  private RoadCheck.@Nullable WalkingSurface peerWalk(@Nullable Deck winner) {
    if (winner == null || !walkableCrossing(winner)) {
      return null;
    }
    return peerSurface(winner);
  }

  private RoadCheck.@Nullable WalkingSurface peerSurface(Deck winner) {
    return peerSurface(winner, false);
  }

  private RoadCheck.@Nullable WalkingSurface peerSurface(Deck winner, boolean retiringRail) {
    var top = winner.top();
    var states = decks.surfaces().get(winner.road());
    if (states == null) {
      return RoadCheck.WalkingSurface.pending(top);
    }
    var state = states.get(top);
    if (state == null
        || !RoadConnections.walkableBlock(state)
        || occupiedAbove(top, states, retiringRail)) {
      return null;
    }
    return travelSurface(winner);
  }

  private boolean occupiedAbove(Position top, Map<Position, BlockState> states, boolean retiring) {
    for (long y = top.y() + (retiring ? 2 : 1); y <= top.y() + Math.max(1, clear); y++) {
      if (states.containsKey(new Position(top.x(), y, top.z()))) {
        return true;
      }
    }
    return false;
  }

  private boolean walkableCrossing(Deck winner) {
    return RoadConnections.walkableCrossing(
        needsClearance(winner),
        winner.junction(),
        winner.strip().walk(),
        winner.strip().raise() != 0 || winner.step());
  }

  /// A standing walk still has to cross a hanging winner on its own route.
  boolean hangingRoute() {
    if (evidence.hangingRoute()) {
      return true;
    }
    for (var entry : winners.entrySet()) {
      var winner = entry.getValue();
      if (!winner.road().equals(road)
          && Objects.requireNonNull(lanes.footprint().get(entry.getKey())).walk()
          && evidence.peerHanging().getOrDefault(winner.road(), Set.of()).contains(winner.base())) {
        return true;
      }
    }
    return false;
  }

  /// The sole exception to a required crossing face is a verified, exposed rail.
  boolean guardedPeer(Position column, BiPredicate<Position, BlockState> clearAbove) {
    return guardedPeer(winners.get(column), clearAbove);
  }

  private boolean guardedPeer(@Nullable Deck winner, BiPredicate<Position, BlockState> clearAbove) {
    if (winner == null
        || !evidence.peerRims().getOrDefault(winner.road(), Set.of()).contains(winner.base())
        || !exposed(winner)) {
      return false;
    }
    var top = winner.top();
    var states = decks.surfaces().get(winner.road());
    if (states == null) {
      return false;
    }
    var state = states.get(top);
    if (state == null || !RoadConnections.walkableBlock(state)) {
      return false;
    }
    var rail = new Position(top.x(), top.y() + 1, top.z());
    if (!states.containsKey(rail) || !clearAbove.test(rail, states.get(rail))) {
      return false;
    }
    for (long y = top.y() + 2; y <= top.y() + clear; y++) {
      if (states.containsKey(new Position(top.x(), y, top.z()))) {
        return false;
      }
    }
    return true;
  }

  /// The peer's grade evidence excludes optional seam steps. For the local road use the actual top,
  /// since ordinary grades can be checked without a junction outline.
  private boolean gradeStep(Deck deck, RoadCheck.WalkingSurface surface) {
    if (!deck.road().equals(road)) {
      return deck.step() && !isMeetingStep(deck) && surface.at().equals(deck.top());
    }
    return !meetingSteps.contains(plan(deck.base()))
        && surface.at().y() == deck.base().y() + deck.strip().raise() + 1;
  }

  List<Stop> warnings() {
    return walkWarnings.warnings();
  }

  /// The finished plan must keep the winning sidewalk clear at every open walk face.
  Set<Position> connectedWalks() {
    return new LinkedHashSet<>(connectedWalks);
  }

  /// The actual sidewalk seam can lie inside either footprint after an overlap. Compare elected
  /// surfaces on both sides of each open face, never the losing strip underneath.
  @Nullable Stop walkFaces(
      Predicate<Position> clearAbove,
      BiPredicate<Position, BlockState> clearRail,
      BiPredicate<Position, Name> openingRail,
      BooleanSupplier cancelled) {
    for (var entry : winners.entrySet()) {
      var local = entry.getValue();
      if (!local.road().equals(road) || local.junction()) {
        continue;
      }
      if (cancelled.getAsBoolean()) {
        return stop(local.base(), "The road solve was canceled.");
      }
      if (meetingSteps.contains(entry.getKey())) {
        checkStepEntrance(local);
      }
      for (var side : RoadLanes.neighbors(entry.getKey())) {
        var nearby = adjacent(side);
        for (var peer : nearby) {
          if (walkSeam(local, peer, nearby)) {
            var failure = checkWalkSeam(local, peer, clearAbove, clearRail, openingRail);
            if (failure != null) {
              return failure;
            }
            continue;
          }
          if (!needsCrossing(local, peer, nearby, clearRail)) {
            continue;
          }
          if (!joinsWalk(local, peer, clearAbove, openingRail)) {
            return stop(
                faceTop(local),
                "The walk cannot meet "
                    + peer.road().text()
                    + " across this face. Check the sidewalk height, paint and headroom.");
          }
        }
      }
    }
    return null;
  }

  private boolean needsCrossing(
      Deck local, Deck peer, List<Deck> nearby, BiPredicate<Position, BlockState> clearRail) {
    return walkContact(local, peer, nearby)
        && !guardedPeer(peer, clearRail)
        && (!guardedWalk(local) || !joinedFace(local, peer));
  }

  private List<Deck> adjacent(Position side) {
    var winner = winners.get(side);
    return winner == null ? peers.getOrDefault(side, List.of()) : List.of(winner);
  }

  /// A step can reach a raised walk but leave a jump from the preceding surface. Inspect that
  /// approach too, especially with a stair facing the wrong way.
  private void checkStepEntrance(Deck step) {
    for (var side : RoadLanes.neighbors(plan(step.base()))) {
      var other = winners.get(side);
      if (other != null
          && other.road().equals(road)
          && other.strip().walk()
          && (!meetingSteps.contains(side) || step.base().compareTo(other.base()) < 0)
          && !walk(other).endsAt(walk(step))
          && !guardedWalk(other)
          && !guardedWalk(step)) {
        walkWarnings.compare(other, travelSurface(other), step, travelSurface(step));
      }
    }
  }

  /// A walk-to-walk face is a seam even outside a hanging span. An edge or a lane still has to
  /// supply a safe crossing under the existing travel rules.
  private boolean walkSeam(Deck local, Deck peer, List<Deck> nearby) {
    return !peer.junction()
        && local.strip().walk()
        && peer.strip().walk()
        && !peer.road().equals(road)
        && Math.abs(local.base().y() - peer.base().y()) <= 1
        && winsAmongPeers(peer, nearby);
  }

  private @Nullable Stop checkWalkSeam(
      Deck local,
      Deck peer,
      Predicate<Position> clearAbove,
      BiPredicate<Position, BlockState> clearRail,
      BiPredicate<Position, Name> openingRail) {
    if (guardedPeer(peer, clearRail) || guardedWalk(local)) {
      if (!joinedFace(local, peer) && !walk(local).endsAt(walk(peer))) {
        walkWarnings.compare(local, travelSurface(local), peer, travelSurface(peer));
      }
      return null;
    }
    boolean retiring = retiringRail(peer, openingRail);
    var here = travelSurface(local);
    var there = peerSurface(peer, retiring);
    boolean hanging = hangingContact(peer);
    boolean blocked = blockedPeerSeam(peer, there, retiring, clearAbove);
    if (blocked && there == null && here != null) {
      there = withoutOldStep(local, peer, here);
      blocked = there == null;
    }
    if (here == null
        || !clearCrossing(local, hanging ? clearAbove : top -> standingSeamClear.test(top, true))
        || blocked) {
      return stop(
          faceTop(local),
          "The walk cannot meet " + peer.road().text() + " here. Check the paint and headroom.");
    }
    if (!walkOnly(local)) {
      connectedWalks.add(local.base());
    }
    if (!walk(local).endsAt(walk(peer))) {
      walkWarnings.compare(local, here, peer, there);
    }
    return null;
  }

  /// A lower sidewalk can make an accepted meeting step redundant. The peer's checked deck still
  /// includes native grades and any steps needed by other faces. Use the bare walk only when its
  /// old tread fits this face and the new surfaces already meet.
  private RoadCheck.@Nullable WalkingSurface withoutOldStep(
      Deck local, Deck peer, RoadCheck.WalkingSurface here) {
    var states = decks.surfaces().get(peer.road());
    var low = walk(peer);
    if (states == null
        || hangingContact(peer)
        || !low.adjustable()
        || !peer.top().equals(peer.base())
        || local.base().y() != peer.base().y()
        || local.top().y() != peer.base().y() + 1
        || walk(local).endsAt(low)) {
      return null;
    }
    var base = peer.base();
    var upper = new Position(base.x(), base.y() + 1, base.z());
    var step = states.get(upper);
    if (step == null
        || occupiedAbove(upper, states, false)
        || !WalkHeights.canStep(base, List.of(local.base()), states.get(base), step)) {
      return null;
    }
    var bare = travelSurface(peer);
    if (bare == null || !WalkHeights.passable(here.height(), bare.height())) {
      return null;
    }
    return acceptedTread(peer.road(), upper, step) && standingSeamClear.test(upper, false)
        ? bare
        : null;
  }

  /// The peer will withdraw the tread in its own solve. Its accepted placement can still be
  /// pending, or the indexed builder must own the exact block in the capture.
  private boolean acceptedTread(Name peer, Position upper, BlockState step) {
    if (cells.containsKey(upper)
        || problem.world().hasBlockEntity((int) upper.x(), (int) upper.y(), (int) upper.z())) {
      return false;
    }
    var before = capture.apply(upper);
    var positions = List.of(upper);
    var builder = problem.builders(positions).get(upper);
    return builder == null
        ? before != null && RoadCheck.air(before) && !problem.ownBlocks(positions).contains(upper)
        : peer.equals(builder.element()) && step.equals(before);
  }

  /// A matching peer can still lack a top here, for example after the local line moved away. Defer
  /// its shape, but never excuse known paint or a blocked roof.
  private boolean blockedPeerSeam(
      Deck peer,
      RoadCheck.@Nullable WalkingSurface surface,
      boolean retiring,
      Predicate<Position> clearAbove) {
    var states = decks.surfaces().get(peer.road());
    if (surface == null) {
      return hangingContact(peer)
          || states != null
              && (states.containsKey(peer.top()) || occupiedAbove(peer.top(), states, retiring));
    }
    if (retiring) {
      return false;
    }
    if (hangingContact(peer)) {
      return !clearAbove.test(surface.at());
    }
    return surface.state() != null && !standingSeamClear.test(surface.at(), false);
  }

  private boolean hangingContact(Deck peer) {
    return evidence.hangingRoute()
        || evidence.peerHanging().getOrDefault(peer.road(), Set.of()).contains(peer.base());
  }

  private boolean walkContact(Deck local, Deck peer, List<Deck> nearby) {
    return !peer.junction()
        && !peer.road().equals(road)
        && Math.abs(local.base().y() - peer.base().y()) <= 1
        && winsAmongPeers(peer, nearby)
        && walkingFace(local, peer)
        && hangingContact(peer);
  }

  /// Sidewalks on mixed roads meet wherever their owners change. Other approaches inside a shared
  /// footprint are checked as crossings by the walk-only road.
  private boolean walkingFace(Deck local, Deck peer) {
    boolean sidewalks =
        local.strip().walk() && peer.strip().walk() && !walkOnly(local) && !walkOnly(peer);
    boolean separate =
        !winners.containsKey(plan(peer.base()))
            && !approachColumns(peer.road()).containsKey(plan(local.base()));
    return RoadConnections.walkingFace(
        sidewalks, guardedWalk(local), walkOnly(local) || walkOnly(peer), separate);
  }

  private boolean walkOnly(Deck deck) {
    return deck.strip().walk() && !driveRoads.contains(deck.road());
  }

  private boolean joinsWalk(
      Deck local,
      Deck peer,
      Predicate<Position> clearAbove,
      BiPredicate<Position, Name> openingRail) {
    if (!joinedFace(local, peer) || !clearCrossing(local, clearAbove)) {
      return false;
    }
    var here = travelSurface(local);
    boolean retiring = retiringRail(peer, openingRail);
    var there = peerSurface(peer, retiring);
    return here != null
        && there != null
        && here.meets(there)
        && (retiring || clearAbove.test(there.at()));
  }

  private boolean retiringRail(Deck peer, BiPredicate<Position, Name> openingRail) {
    var top = peer.top();
    var rail = new Position(top.x(), top.y() + 1, top.z());
    return evidence.openingRails().containsKey(rail)
        && (evidence.openingRails().get(rail).writer() == null
            || evidence.peerRims().getOrDefault(peer.road(), Set.of()).contains(peer.base()))
        && lanes.requiredBand(peer.road()).rim(plan(peer.base()))
        && !exposed(peer)
        && openingRail.test(rail, peer.road());
  }

  /// The road supplying the crossing can solve second. Check its actual paint and headroom then,
  /// and compare the accepted approach at each side of the crossing.
  @Nullable Stop walkCrossings(
      Map<Position, Integer> hanging,
      Predicate<Position> clearAbove,
      BiPredicate<Position, BlockState> clearRail,
      BooleanSupplier cancelled) {
    var guarded = new LinkedHashSet<Name>();
    for (var entry : joins.entrySet()) {
      var winner = Objects.requireNonNull(winners.get(entry.getKey()));
      if (!winner.road().equals(road)) {
        continue;
      }
      for (var peer : entry.getValue()) {
        if (!checksWalk(winner, peer, hanging)) {
          continue;
        }
        if (guardedWalk(winner)) {
          guarded.add(peer.road());
          continue;
        }
        if (!walkableCrossing(winner)
            || !clearCrossing(winner, clearAbove)
            || !meetsApproach(winner, peer, clearAbove, clearRail)) {
          return stop(
              top(entry.getKey()),
              "The crossing blocks the walk. Check the border, headroom and step heights.");
        }
      }
    }
    for (var name : guarded) {
      var gap = guardedPassage(name, cancelled);
      if (gap != null) {
        return stop(gap, "The shared railing blocks the walk. Widen the path or adjust its line.");
      }
    }
    return null;
  }

  private boolean checksWalk(Deck winner, Deck peer, Map<Position, Integer> hanging) {
    return !peer.junction()
        && peer.strip().walk()
        && !driveRoads.contains(peer.road())
        && decks.surfaces().containsKey(peer.road())
        && (evidence.hangingRoute()
            || hanging.containsKey(winner.base())
            || evidence.peerHanging().getOrDefault(peer.road(), Set.of()).contains(peer.base()));
  }

  /// A verified rail closes its own column. The remaining walk must still connect both ends.
  private boolean guardedWalk(Deck winner) {
    return winner.road().equals(road) && guardedBases.contains(winner.base());
  }

  private @Nullable Position guardedPassage(Name name, BooleanSupplier cancelled) {
    var band = lanes.requiredBand(name);
    var footprint = new LinkedHashMap<Position, RoadLanes.Strip>();
    var open = new LinkedHashMap<Position, RoadCheck.WalkingSurface>();
    var losses = new HashSet<Position>();
    for (var entry : approachColumns(name).entrySet()) {
      var column = entry.getKey();
      var original = entry.getValue();
      if (!original.strip().walk()) {
        continue;
      }
      footprint.put(column, original.strip());
      var winner = projected(column, original);
      if (!winner.road().equals(name)) {
        losses.add(column);
      }
      if (guardedWalk(winner)) {
        continue;
      }
      var surface = winner.road().equals(road) ? travelSurface(winner) : peerWalk(winner);
      if (surface != null) {
        open.put(column, surface);
      }
    }
    return RoadLanes.walkGap(band, footprint, open, losses::contains, cancelled);
  }

  private boolean clearCrossing(Deck winner, Predicate<Position> clearAbove) {
    var top = top(plan(winner.base()));
    var cell = cells.get(top);
    return cell != null && RoadConnections.walkableBlock(cell.state()) && clearAbove.test(top);
  }

  private boolean meetsApproach(
      Deck winner,
      Deck peer,
      Predicate<Position> clearAbove,
      BiPredicate<Position, BlockState> clearRail) {
    var neighbors = approachColumns(peer.road());
    return RoadConnections.meetsApproach(
        plan(winner.base()),
        travelSurface(winner),
        next -> {
          var neighbor = neighbors.get(next);
          return neighbor != null
              && neighbor.strip().walk()
              && neighbor.strip().group() == peer.strip().group();
        },
        next -> {
          var approach = projected(next, Objects.requireNonNull(neighbors.get(next)));
          return guardedWalk(approach) || guardedPeer(approach, clearRail);
        },
        next -> {
          var approach = projected(next, Objects.requireNonNull(neighbors.get(next)));
          if (approach.road().equals(road)) {
            return travelSurface(approach);
          }
          var other = peerWalk(approach);
          return other != null && clearAbove.test(other.at()) ? other : null;
        });
  }

  /// Find the route whose headroom contains this layer, including a separate passing deck or a peer
  /// that remains after this road moves away. Count the actual step above a raised strip.
  @Nullable Position clearanceBase(Position at) {
    var column = plan(at);
    var winner = winners.get(column);
    if (winner != null && reserved(at, winner, clearanceTop(winner))) {
      return winner.base();
    }
    var nearby = peers.getOrDefault(column, List.of());
    for (var candidate : nearby) {
      if (!joins.getOrDefault(column, List.of()).contains(candidate)
          && winsAmongPeers(candidate, nearby)
          && reserved(at, candidate, candidate.top())) {
        return candidate.base();
      }
    }
    return null;
  }

  private boolean reserved(Position at, Deck deck, Position top) {
    if (deck.junction() && road.equals(deck.road())) {
      return at.y() > top.y()
          && at.y() <= clearanceEnd(plan(at), top)
          && !localFittings.contains(at);
    }
    return (needsClearance(deck) || opened.contains(deck))
        && at.y() > top.y()
        && at.y() - top.y() <= (opened.contains(deck) ? Math.max(1, clear) : clear);
  }

  /// Where there is no drive strip, the walk itself is the route. A curb or a sidewalk beside a
  /// drive does not reserve the lane's headroom.
  private boolean needsClearance(Deck deck) {
    return deck.junction()
        ? deck.travel()
        : deck.strip().drive() || deck.strip().walk() && !driveRoads.contains(deck.road());
  }

  /// A local walk can have its own step even though the drive tops omit this strip.
  private Position clearanceTop(Deck deck) {
    var top = top(plan(deck.base()));
    if (!road.equals(deck.road())
        || deck.junction()
        || deck.strip().drive()
        || !top.equals(deck.top())) {
      return top;
    }
    return stepTop(deck, top);
  }

  private Position stepTop(Deck deck, Position top) {
    var step = new Position(top.x(), top.y() + 1, top.z());
    var cell = cells.get(step);
    return cell != null
            && surface(cell, deck.strip(), false)
            && cell.part().orElseThrow().tag().equals(deck.strip().step())
        ? step
        : top;
  }

  /// A continued plant clear needs the same captured vegetation and any explicit guard.
  boolean guardedVegetation(Position at, BlockState original) {
    return original.equals(evidence.guardedClears().getOrDefault(at, original))
        && vegetation.test(at, original);
  }

  /// A held clear can retire paving. Its guard must still describe the exact captured state.
  boolean guardedClear(Position at) {
    var guard = evidence.guardedClears().get(at);
    return guard != null && guard.equals(capture.apply(at)) && RoadCheck.waterLevel(guard) == null;
  }

  boolean joins(Position at, Name name) {
    for (var peer : joins.getOrDefault(plan(at), List.of())) {
      if (peer.road().equals(name) && at.y() >= peer.base().y() && at.y() <= peer.top().y()) {
        return true;
      }
    }
    return false;
  }

  boolean roadExists(@Nullable Name name) {
    return road.equals(name) || roadPeers.containsKey(name);
  }

  boolean departing(@Nullable Name name) {
    var peer = roadPeers.get(name);
    var remove = new Name("remove");
    return peer != null && peer.has(remove) && peer.choice(remove) == 1;
  }

  /// The winning top has to meet each peer's drive approaches within one step. Where the approach
  /// is itself shared, use its winner. An intervening median is never a lane.
  private @Nullable Stop connections() {
    var contacts = new LinkedHashMap<Name, Map<Position, Deck>>();
    for (var entry : joins.entrySet()) {
      var column = entry.getKey();
      var winner = Objects.requireNonNull(winners.get(column));
      if (winner.junction()) {
        continue;
      }
      if (winner.strip().drive()
          && (lanes.lost(column)
              || !Objects.requireNonNull(lanes.footprint().get(column)).drive())) {
        var failure = approachSteps(column, winner, road);
        if (failure != null) {
          return failure;
        }
      }
      for (var peer : entry.getValue()) {
        contacts.computeIfAbsent(peer.road(), _ -> new LinkedHashMap<>()).put(column, peer);
        if (!winner.strip().drive()) {
          continue;
        }
        var failure = approachSteps(column, winner, peer.road());
        if (failure != null) {
          return failure;
        }
      }
    }
    var failure = mouths(contacts);
    if (failure != null) {
      return failure;
    }
    var zones = lanes.requiredBand(road).approaches();
    for (var zone : zones) {
      taperPartners.add(zone.partner());
    }
    for (var zone : zones) {
      if (walkTaper(zone)) {
        continue;
      }
      failure = driveOpening(zone, Set.of());
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// A sidewalk alongside a drive remains part of a street. Only a continuation with a walk and no
  /// drive can end a lane at a walking face.
  private boolean walkTaper(RoadBand.Approach zone) {
    if (lanes.hasDrive()) {
      return !driveRoads.contains(zone.partner())
          && approachColumns(zone.partner()).values().stream().anyMatch(this::walkOnly);
    }
    return driveRoads.contains(zone.partner())
        && lanes.footprint().values().stream().anyMatch(RoadLanes.Strip::walk);
  }

  /// The completed travel pass knows which railings close a walk. Check the mixed approaches then,
  /// with the same drive flood as an ordinary taper.
  @Nullable Stop walkTapers(
      Predicate<Position> clearAbove,
      BiPredicate<Position, Name> openingRail,
      BooleanSupplier cancelled) {
    if (taperPartners.isEmpty()) {
      return null;
    }
    for (var zone : lanes.requiredBand(road).approaches()) {
      if (!walkTaper(zone)) {
        continue;
      }
      var openings = new HashSet<Position>();
      var failure = walkOpenings(zone, openings, clearAbove, openingRail, cancelled);
      if (failure == null) {
        failure = driveOpening(zone, openings);
      }
      if (failure != null) {
        return failure;
      }
    }
    return null;
  }

  /// Work from the path's own walk strips in either solve order. At a shared column the drive wins,
  /// so the first usable walk may be one face farther along the path.
  private @Nullable Stop walkOpenings(
      RoadBand.Approach zone,
      Set<Position> openings,
      Predicate<Position> clearAbove,
      BiPredicate<Position, Name> openingRail,
      BooleanSupplier cancelled) {
    var path = lanes.hasDrive() ? zone.partner() : road;
    var lane = lanes.hasDrive() ? road : zone.partner();
    var walks = lanes.hasDrive() ? zone.continuation() : zone.local();
    var drives = lanes.hasDrive() ? zone.local() : zone.continuation();
    Position first = zone.joint();
    for (var at : walks) {
      var walk = namedWinner(path, at);
      if (walk == null || !walk.strip().walk()) {
        continue;
      }
      if (cancelled.getAsBoolean()) {
        return stop(walk.base(), "The road solve was canceled.");
      }
      for (var next : RoadLanes.neighbors(at)) {
        if (!drives.contains(next)) {
          continue;
        }
        var drive = namedWinner(lane, next);
        if (drive == null || !drive.strip().drive()) {
          continue;
        }
        first = walk.top();
        if (walkableFace(walk, drive, clearAbove, openingRail)) {
          openings.add(next);
        }
      }
    }
    if (!openings.isEmpty()) {
      return null;
    }
    return stop(
        first,
        "The walk cannot meet the lane at the taper. Check the border, headroom and step heights.");
  }

  /// A third road can cover a column of the approach without extending either participating strip.
  private @Nullable Deck namedWinner(Name name, Position at) {
    var winner = armColumn(name, at);
    return winner != null && name.equals(winner.road()) ? winner : null;
  }

  /// Use lowered paint for the target and the accepted or provisional surface of its partner.
  private boolean walkableFace(
      Deck walk,
      Deck drive,
      Predicate<Position> clearAbove,
      BiPredicate<Position, Name> openingRail) {
    return lanes.hasDrive()
        ? joinsWalk(drive, walk, clearAbove, openingRail)
        : joinsWalk(walk, drive, clearAbove, openingRail);
  }

  /// Start at each designed drive in this approach, then follow actual winners. A road through a
  /// median can open a route, but neighboring sealed strips cannot supply one for each other.
  private @Nullable Stop driveOpening(RoadBand.Approach zone, Set<Position> openings) {
    var sealed =
        RoadConnections.sealedDrive(
            zone.local(),
            at ->
                lanes.footprint().containsKey(at)
                    && Objects.requireNonNull(lanes.footprint().get(at)).drive(),
            (at, next) -> passage(zone, at, next),
            openings);
    if (sealed == null) {
      return null;
    }
    return stop(
        top(sealed),
        "A drive strip ends inside the taper without an opening. "
            + "Open the median or adjust the strips so the lane can reach another drive surface.");
  }

  /// A side road through the continuation's median must still reach a designed lane of the
  /// continuation or leave both road footprints.
  private Passage passage(RoadBand.Approach zone, Position at, Position next) {
    var surface = winners.get(at);
    if (surface == null) {
      surface = projected(at, Objects.requireNonNull(approachColumns(zone.partner()).get(at)));
    }
    var neighbor = winners.get(next);
    if (neighbor != null) {
      return zone.local().contains(next) && neighbor.strip().drive() && meets(surface, neighbor)
          ? Passage.DRIVE
          : Passage.BLOCKED;
    }
    var member = approachColumns(zone.partner()).get(next);
    if (member == null || Math.abs(member.base().y() - surface.base().y()) > 1) {
      return leavesRoad(surface, next) ? Passage.EXIT : Passage.BLOCKED;
    }
    if (!zone.continuation().contains(next)) {
      return Passage.BLOCKED;
    }
    var actual = projected(next, member);
    if (!meets(surface, actual)) {
      return Passage.BLOCKED;
    }
    if (member.strip().drive()) {
      return Passage.EXIT;
    }
    return actual.strip().drive() ? Passage.DRIVE : Passage.BLOCKED;
  }

  /// A separate pass-over or a raised border cannot carry a drive out. Use the elected approach at
  /// the neighboring column and the same physical step test as at a shared surface.
  private boolean leavesRoad(Deck surface, Position next) {
    Deck side = null;
    for (var peer : peers.getOrDefault(next, List.of())) {
      if (Math.abs(surface.base().y() - peer.base().y()) > 1) {
        continue;
      }
      // A side road drawn over the opposite continuation is still inside that continuation.
      if (taperPartners.contains(peer.road())) {
        return false;
      }
      if (peer.strip().drive() && (side == null || peer.outranks(side))) {
        side = peer;
      }
    }
    return side != null && meets(surface, projected(next, side));
  }

  /// A lane that ends on a sidewalk must reach another drive surface. Check each connected overlap
  /// separately so a crossing elsewhere cannot excuse a short approach.
  private @Nullable Stop mouths(Map<Name, Map<Position, Deck>> contacts) {
    if (lanes.footprint().values().stream().noneMatch(RoadLanes.Strip::drive)) {
      return null;
    }
    for (var entry : contacts.entrySet()) {
      var peer = entry.getKey();
      if (approachColumns(peer).values().stream().noneMatch(deck -> deck.strip().drive())) {
        continue;
      }
      var overlap = entry.getValue();
      var end =
          RoadConnections.shortMouth(
              overlap.keySet(),
              at -> Objects.requireNonNull(lanes.footprint().get(at)).drive(),
              at -> Objects.requireNonNull(overlap.get(at)).strip().drive(),
              (at, local) -> touchesDrive(at, local ? peer : road),
              (at, local) -> throughTaper(at, local ? road : peer, local ? peer : road));
      if (end != null) {
        var entering = end.local() ? road : peer;
        var other = end.local() ? peer : road;
        return stop(
            top(end.at()),
            "The lane of "
                + entering.text()
                + " ends short of the lanes of "
                + other.text()
                + ". Extend the lane"
                + direction(end.at(), entering, overlap)
                + " until the drive surfaces meet.");
      }
    }
    return null;
  }

  /// A jagged end can split the shared columns even while the wider drive continues along a column
  /// of its own. Follow only the entering lane's selected taper to a real drive contact.
  private boolean throughTaper(Position first, Name entering, Name other) {
    var band = lanes.requiredBand(entering);
    if (!band.tapersInto(first, other)) {
      return false;
    }
    var queue = new ArrayDeque<Position>();
    var visited = new HashSet<Position>();
    visited.add(first);
    queue.add(first);
    while (!queue.isEmpty()) {
      var at = queue.remove();
      var surface = Objects.requireNonNull(approach(at, entering));
      for (var next : RoadLanes.neighbors(at)) {
        var across = approach(next, other);
        if (across != null && meets(surface, across)) {
          return true;
        }
        if (!band.tapersInto(next, other) || visited.contains(next)) {
          continue;
        }
        var along = approach(next, entering);
        if (along != null && meets(surface, along)) {
          visited.add(next);
          queue.add(next);
        }
      }
    }
    return false;
  }

  /// Use known walking heights and the same low-side step allowance as ordinary approaches.
  private boolean meets(Deck a, Deck b) {
    if (Math.abs(a.base().y() - b.base().y()) > 1) {
      return false;
    }
    var first = walkingSurface(a);
    var second = walkingSurface(b);
    if (first == null || second == null) {
      return mayMeet(a, first, b, second);
    }
    return Math.abs(first.height() - second.height()) <= 32;
  }

  private boolean touchesDrive(Position column, Name other) {
    var winner = Objects.requireNonNull(winners.get(column));
    for (var next : RoadLanes.neighbors(column)) {
      var approach = approach(next, other);
      if (approach != null
          && approach.strip().drive()
          && Math.abs(approach.base().y() - winner.base().y()) <= 1) {
        return true;
      }
    }
    return false;
  }

  /// A single incoming side fixes the direction of extension. A bend or a wide mouth may have
  /// several possible approaches, in which case name the two roads without guessing a direction.
  private String direction(Position column, Name entering, Map<Position, Deck> overlap) {
    Position incoming = null;
    for (var next : RoadLanes.neighbors(column)) {
      if (!overlap.containsKey(next) && approach(next, entering) != null) {
        if (incoming != null) {
          return "";
        }
        incoming = next;
      }
    }
    if (incoming == null) {
      return "";
    }
    if (incoming.x() != column.x()) {
      return incoming.x() < column.x() ? " east" : " west";
    }
    return incoming.z() < column.z() ? " south" : " north";
  }

  /// Follow the actual winner at each side of a meeting, including a peer's earlier loss. An
  /// entering lane may end on the curb immediately beside the other road's drive strip.
  private @Nullable Stop approachSteps(Position column, Deck winner, Name entering) {
    for (var neighbor : RoadLanes.neighbors(column)) {
      var approach = approach(neighbor, entering);
      if (approach == null || !approach.strip().drive()) {
        continue;
      }
      var first = walkingSurface(winner);
      var second = walkingSurface(approach);
      if (first != null && second != null) {
        if (Math.abs(first.height() - second.height()) <= 32) {
          continue;
        }
      } else if (mayMeet(winner, first, approach, second)) {
        continue;
      }
      var at = first == null ? winner.top() : first.at();
      if (entering.equals(road)) {
        return stop(
            at,
            "Neighboring lane columns step by more than one block. "
                + "Adjust the heights or strip raises.");
      }
      return stop(
          at,
          "The lane of "
              + entering.text()
              + " cannot meet this surface in one step. Adjust the heights or strip raises.");
    }
    return null;
  }

  /// A missing kit cannot establish an extra layer. Defer a two-cell difference only where the
  /// lower road actually rises beside that column and its step could occupy the intervening cell. A
  /// known low-side step is already part of the occupied height on a first solve.
  private boolean mayMeet(
      Deck first,
      RoadCheck.@Nullable WalkingSurface a,
      Deck second,
      RoadCheck.@Nullable WalkingSurface b) {
    long firstY = a == null ? first.top().y() : a.at().y();
    long secondY = b == null ? second.top().y() : b.at().y();
    long difference = firstY - secondY;
    if (Math.abs(difference) <= 1) {
      return true;
    }
    if (Math.abs(difference) != 2 || (difference < 0 ? a : b) != null) {
      return false;
    }
    return couldStep(difference < 0 ? first : second);
  }

  /// Only two drive strips compare their raised heights. A border follows the bare grade, and a
  /// neighbor's own step cannot create another rise.
  private boolean couldStep(Deck lower) {
    var deck = approaches.get(lower.road());
    if (deck == null || lower.step()) {
      return false;
    }
    for (var neighbor : RoadLanes.neighbors(plan(lower.base()))) {
      var beside = deck.get(neighbor);
      if (beside == null) {
        continue;
      }
      long rise = beside.base().y() - lower.base().y();
      if (lower.strip().drive() && beside.strip().drive()) {
        rise += beside.strip().raise() - lower.strip().raise();
      }
      if (rise == 1) {
        return true;
      }
    }
    return false;
  }

  private @Nullable Deck approach(Position column, Name entering) {
    if (entering.equals(road)) {
      var strip = lanes.footprint().get(column);
      return strip != null && strip.drive() ? winners.get(column) : null;
    }
    var deck = approachColumns(entering).get(column);
    if (deck == null || !deck.strip().drive()) {
      return null;
    }
    return projected(column, deck);
  }

  /// Elect the surface at the member's elevation, including a drive that opens a median.
  private Deck projected(Position column, Deck deck) {
    if (joins.getOrDefault(column, List.of()).contains(deck)) {
      return Objects.requireNonNull(winners.get(column));
    }
    var winner = deck;
    for (var other : peers.getOrDefault(column, List.of())) {
      if (Math.abs(other.base().y() - deck.base().y()) <= 1 && other.outranks(winner)) {
        winner = other;
      }
    }
    return winner;
  }

  /// The first road to solve cannot read the other kit. Until that road has current accepted
  /// states, defer fractional comparisons. An extra bearing layer is the low side of a step.
  private RoadCheck.@Nullable WalkingSurface walkingSurface(Deck deck) {
    var column = plan(deck.base());
    if (deck.road().equals(road)) {
      return localSurface.apply(
          deck.junction() ? deck.top() : lanes.tops().getOrDefault(column, deck.top()));
    }
    if (deck.junction()) {
      return null;
    }
    var states = decks.surfaces().get(deck.road());
    if (states == null) {
      return null;
    }
    var at = deck.top();
    var step = new Position(at.x(), at.y() + 1, at.z());
    var extra = states.get(step);
    if (extra != null && RoadLanes.bearing(extra)) {
      return RoadCheck.walkingSurface(step, extra, states.get(at));
    }
    var state = states.get(at);
    if (state == null || !RoadLanes.bearing(state)) {
      return null;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    return RoadCheck.walkingSurface(at, state, states.get(below));
  }

  /// Return the effective junction column and approach, excluding a separate pass-over at the same
  /// plan position. A drive that wins over a walk still supplies a route.
  @Nullable Deck junctionColumn(Name junction, Position at) {
    var column = plan(at);
    if (road.equals(junction)) {
      return ownJunction.get(column);
    }
    for (var peer : peers.getOrDefault(column, List.of())) {
      if (peer.road().equals(junction)) {
        return peer;
      }
    }
    return null;
  }

  @Nullable Deck armColumn(Name name, Position at) {
    var column = plan(at);
    if (name.equals(road)) {
      return winners.get(column);
    }
    var original = approaches.getOrDefault(name, Map.of()).get(column);
    return original == null ? null : projected(column, original);
  }

  /// A current peer can establish the actual material at its winning layers. A stale surface above
  /// the designed top cannot supply a step. The first solve can only use geometric heights.
  RoadCheck.@Nullable WalkingSurface travelSurface(Deck deck) {
    if (deck.road().equals(road)) {
      return localSurface.apply(top(plan(deck.base())));
    }
    var states = decks.surfaces().get(deck.road());
    if (states == null || deck.junction()) {
      return null;
    }
    var top = deck.top();
    var state = states.get(top);
    if (state == null) {
      return null;
    }
    var below = new Position(top.x(), top.y() - 1, top.z());
    return RoadCheck.walkingSurface(top, state, states.get(below));
  }

  /// Check each bearing layer. Only the local deck can use the current lowered cells.
  @Nullable Stop travelFailure(Deck deck, boolean repairing) {
    if (!needsClearance(deck)) {
      return stop(deck.base(), "A border cuts off this junction approach.");
    }
    if (deck.road().equals(road)) {
      return localTravelFailure(deck);
    }
    return peerTravelFailure(deck, repairing);
  }

  private @Nullable Stop localTravelFailure(Deck deck) {
    for (long y = deck.base().y(); y <= deck.top().y(); y++) {
      var at = new Position(deck.base().x(), y, deck.base().z());
      var layer = cells.get(at);
      if (layer == null || !RoadLanes.bearing(layer.state())) {
        return stop(at, "The junction travel surface has a gap or cannot carry traffic.");
      }
    }
    return null;
  }

  /// A verified previous write at the same elevation can prove that this arm also needed repair.
  boolean repairsApproach(Deck deck) {
    if (!road.equals(deck.road())) {
      return false;
    }
    for (long y = deck.base().y(); y <= deck.top().y(); y++) {
      var at = new Position(deck.base().x(), y, deck.base().z());
      var prior = evidence.witnesses().get(at);
      if (prior != null
          && road.equals(prior.writer())
          && !RoadCheck.air(prior.target())
          && !RoadLanes.bearing(prior.target())) {
        return true;
      }
    }
    return false;
  }

  /// A road can regain a layer that its last election gave away. Two roads may also need to replace
  /// the same bad kit. A junction must still see every accepted layer of both arms.
  private @Nullable Stop peerTravelFailure(Deck deck, boolean repairing) {
    var states = decks.surfaces().get(deck.road());
    if (states == null || deck.junction()) {
      return null;
    }
    for (long y = deck.base().y(); y <= deck.top().y(); y++) {
      var at = new Position(deck.base().x(), y, deck.base().z());
      var state = states.get(at);
      var previous = evidence.witnesses().get(at);
      if (state == null
          && previous != null
          && previous.writer() != null
          && !deck.road().equals(previous.writer())
          && RoadLanes.bearing(previous.target())
          && roadExists(previous.keeper())) {
        continue;
      }
      if (state == null || !RoadLanes.bearing(state)) {
        if (!junctions.target() && (state == null || repairing)) {
          pendingApproaches.add(deck.road().text());
          continue;
        }
        return stop(
            at, "The approach of " + deck.road().text() + " has a missing or impassable layer.");
      }
    }
    return null;
  }

  List<String> pendingApproaches() {
    return List.copyOf(pendingApproaches);
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  Stop stop(Position at, String reason) {
    return new Stop(
        reason, new Box(at, at), new StopSubject(road, junctions.target() ? new Name("at") : LINE));
  }
}
