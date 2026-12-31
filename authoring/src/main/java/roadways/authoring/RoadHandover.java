package roadways.authoring;

import earthworks.authoring.GroundHistory;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.JunctionDetail;
import roadways.RoadDetail;
import roadways.authoring.GroundCatalog.Entry;
import roadways.authoring.GroundCatalog.Transfer;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadHistory.Participants;

/// Resolve only the elevations in the accepted ground file. The design decides who can supply each
/// layer. A live builder answer and an exact earlier state decide what may be replaced.
final class RoadHandover {
  private static final Name REMOVE = new Name("remove");
  private static final Name TYPE = new Name("type");
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());

  private final Name road;
  private final String kind;
  private final Name subject;
  private final BooleanSupplier cancelled;
  private final GroundCatalog catalog;
  private final @Nullable GroundFile ground;
  private final GroundHistory full;
  private final NaturalGround natural;
  private final Set<Position> verifiedReturns = new TreeSet<>(GroundWire.ORDER);
  private final Set<Position> peerRails;
  private final Map<Position, Name> coverage;
  private final Set<Position> placements = new TreeSet<>(GroundWire.ORDER);
  private final Map<Position, RoadMeetings.Clearance> clearances = new HashMap<>();
  private final Map<Name, JunctionDetail> priorJunctions = new HashMap<>();
  private final Map<Name, Element> peers = new HashMap<>();
  private final Map<Name, Element> peerTypes = new HashMap<>();
  private final Set<Name> junctions = new HashSet<>();
  private final Set<Name> removed = new HashSet<>();
  private final Set<Name> active = new HashSet<>();
  private final Map<Position, Observation> builders = new TreeMap<>(GroundWire.ORDER);
  private final Map<Position, RoadMeeting.Witness> witnesses = new TreeMap<>(GroundWire.ORDER);
  private final Map<Position, RoadMeeting.Witness> sideWitnesses = new TreeMap<>(GroundWire.ORDER);
  private final Set<String> followUp = new TreeSet<>();
  private final @Nullable RoadFollower following;
  private final RoadHistory history;

  /// A live ownership answer for the exact block checked during this solve.
  private record Observation(Name builder, BlockState state) {}

  RoadHandover(
      Participants participants,
      GroundCatalog catalog,
      @Nullable GroundFile ground,
      RoadHistory history,
      RoadMeetings meetings,
      List<Element> types,
      int clearance,
      Set<Position> placed,
      BooleanSupplier cancelled,
      @Nullable RoadFollower following) {
    this.cancelled = cancelled;
    this.catalog = catalog;
    this.following = following;
    this.history = history;
    this.ground = ground;
    full = history.full();
    natural = history.natural();
    road = participants.target();
    kind = participants.junction() ? "junction" : "road";
    subject = new Name(participants.junction() ? "at" : "line");
    var relevant = relevantPositions(meetings);
    var inspected = new TreeSet<>(relevant);
    for (var at : relevant) {
      if (road.equals(Objects.requireNonNull(catalog.entries.get(at)).keeper())
          && CoveredGround.changesUnderCover(savedGround().original(at))) {
        inspected.add(CoveredGround.above(at));
      }
    }
    RoadRailings.includePeerBases(meetings, relevant, inspected);
    coverage = meetings.coverage(inspected, clearance, clearances);
    active.addAll(meetings.activeJunctions());
    if (meetings.deck() != null) {
      active.add(road);
    } else if (!active.contains(road)) {
      removed.add(road);
    }
    meetings.others().forEach(peer -> active.add(peer.name()));
    participants.junctions().forEach(peer -> junctions.add(peer.name()));
    index(participants.roads(), types);
    index(participants.junctions(), participants.junctionTypes());
    retainUpperLayers(meetings, relevant, placed, following);
    peerRails = RoadRailings.reservePeers(meetings, peerTypes, history, relevant, coverage);
    // The next pass adds retained vegetation clears to coverage. Only the elected layers
    // above are placements, even when their previous writer left air.
    placements.addAll(coverage.keySet());
    retainPlantClears(relevant, history, pairRooms(meetings, relevant, clearance));

    for (var at : relevant) {
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      if (road.equals(entry.keeper())
          || road.equals(entry.writer())
          || road.equals(coverage.get(at))) {
        verifyParticipant(at, entry.keeper());
        if (entry.writer() != null) {
          verifyParticipant(at, entry.writer());
        }
        if (coverage.containsKey(at)) {
          verifyParticipant(at, coverage.get(at));
        }
      }
      witnesses.put(at, witness(at, entry, !coverage.containsKey(at)));
    }
    if (participants.junction()) {
      observeNeighbors(meetings.junctionColumns(road));
    }
  }

  /// Only a saved catalog entry can supply a ground witness.
  private GroundFile savedGround() {
    return Objects.requireNonNull(ground);
  }

  /// A prior writer can explain a missing approach layer just beyond a junction. Keep these
  /// observations outside the working history so they cannot change the selected edit.
  private void observeNeighbors(Set<Position> columns) {
    if (columns.isEmpty()) {
      return;
    }
    var sides = new HashSet<Position>();
    columns.forEach(column -> sides.addAll(JunctionOutline.sides(column)));
    sides.removeAll(columns);
    catalog.entries.forEach((at, entry) -> {
      if (sides.contains(GroundWire.column(at)) && !witnesses.containsKey(at)) {
        sideWitnesses.put(at, witness(at, entry, false));
      }
    });
  }

  /// Resolve peer type names only among the types of the same kind.
  private void index(List<Element> participants, List<Element> types) {
    var byName = new HashMap<Name, Element>();
    types.forEach(type -> byName.put(type.name(), type));
    for (var peer : participants) {
      peers.put(peer.name(), peer);
      peerTypes.put(peer.name(), byName.get(peer.element(TYPE)));
      if (peer.has(REMOVE) && peer.choice(REMOVE) == 1) {
        removed.add(peer.name());
      }
    }
  }

  /// Only the junction itself knows its new model. A road can see the current support and retain an
  /// earlier guarded fitting attached to that same request. A raised walk is not a fitting.
  private void retainUpperLayers(
      RoadMeetings meetings,
      Set<Position> relevant,
      Set<Position> placed,
      @Nullable RoadFollower following) {
    var returns = new TreeSet<Position>(GroundWire.ORDER);
    for (var at : relevant) {
      if (placed.contains(at)) {
        var prior = Objects.requireNonNull(catalog.entries.get(at));
        if (!road.equals(prior.keeper())
            && (prior.holding() == 1 || prior.holding() == 3)
            && !prior.target().equals(savedGround().requiredWrite(at).witness())) {
          returns.add(at);
        }
        coverage.put(at, road);
        clearances.remove(at);
      }
    }
    checkReturns(returns, following);
    checkRepeatedReturns(placed, following);
    if (relevant.isEmpty()) {
      return;
    }
    for (var outline : meetings.junctions().values()) {
      if (!outline.name().equals(road) && outline.style().hasParts()) {
        var limit = new JunctionLimit(outline.name(), outline.center(), cancelled);
        var affected = new TreeSet<Position>(GroundWire.ORDER);
        for (var at : relevant) {
          limit.poll();
          if (at.y() > outline.center().y()
              && outline.owns(new Position(at.x(), outline.center().y(), at.z()))) {
            affected.add(at);
          }
        }
        if (!affected.isEmpty()) {
          retainPeerFittings(outline, affected, limit);
        }
      }
    }
  }

  /// A followed turn cannot run before its mains. A sibling can likewise have moved first.
  /// Supersede only an unambiguous return of air over the keeper's own still-standing deck.
  private void checkReturns(Set<Position> returns, @Nullable RoadFollower following) {
    if (returns.isEmpty()) {
      return;
    }
    if (following == null || following.interchange() == null) {
      throw pendingReturn(returns.iterator().next());
    }
    var positions = List.copyOf(returns);
    var problem = following.problem();
    var own = problem.ownBlocks(positions);
    var builders = problem.builders(positions);
    for (var at : positions) {
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      var keeper = entry.keeper();
      var builder = builders.get(at);
      var before = savedGround().requiredWrite(at).witness();
      if (own.contains(at)
          || builder == null
          || !keeper.equals(builder.element())
          || !before.equals(
              problem
                  .world()
                  .blockState(
                      Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z())))
          || entry.holding() != 1
          || !witness(at, entry, false).returnedAirBy(keeper, before)
          || catalog.hasPending(at)
          || !currentInput(keeper, following)) {
        throw pendingReturn(at);
      }
      verifiedReturns.add(at);
      followUp.add(keeper.text());
    }
  }

  /// Once the keeper has accepted its held claim, the writer can repeat the same guarded pair. A
  /// footprint or a still-pending return alone cannot establish either predecessor.
  private void checkRepeatedReturns(Set<Position> placed, @Nullable RoadFollower following) {
    if (following == null || following.interchange() == null || placed.isEmpty()) {
      return;
    }
    var guarded = new HashSet<Position>();
    for (var cell : history.currentCells()) {
      var at = cell.at();
      var entry = catalog.entries.get(at);
      if (placed.contains(at) && entry != null && repeatsPlacement(cell, entry)) {
        guarded.add(at);
      }
    }

    for (var at : guarded) {
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      var keeper = entry.keeper();
      var upper = witness(at, entry, false);
      if (!road.equals(keeper)
          && guarded.contains(below(at))
          && currentInput(keeper, following)
          && upper.takesReturnedAir(keeper, road, upper.witnessed(), null)) {
        verifiedReturns.add(at);
      }
    }
  }

  /// A footprint is insufficient without the exact accepted guard and target in the detail.
  private boolean repeatsPlacement(RoadDetail.Cell cell, Entry entry) {
    var at = cell.at();
    return cell.action() == 0
        && road.equals(entry.writer())
        && road.equals(coverage.get(at))
        && catalog.lists(road, at)
        && !catalog.hasPending(at)
        && cell.target().equals(entry.target())
        && cell.predecessor().equals(savedGround().requiredWrite(at).witness());
  }

  /// The keeper's accepted design and type must still match its current, active road.
  private boolean currentInput(Name keeper, RoadFollower following) {
    var peer = peers.get(keeper);
    var type = peerTypes.get(keeper);
    var member = catalog.members.get(keeper.text());
    return peer != null
        && type != null
        && member != null
        && !member.junction()
        && !member.removed()
        && !removed.contains(keeper)
        && active.contains(keeper)
        && ByteBuffer.wrap(member.road()).equals(peer.digest())
        && ByteBuffer.wrap(member.type()).equals(type.digest())
        && following.sharesInterchange(peer);
  }

  private Refusal pendingReturn(Position at) {
    var keeper = Objects.requireNonNull(catalog.entries.get(at)).keeper();
    return stop(
        at,
        keeper.text()
            + " already proposes a restoration here. Restore the matching files from before "
            + "that proposal, solve "
            + kind
            + " "
            + road.text()
            + " first, then solve "
            + keeper.text()
            + " again.");
  }

  /// An origin is guaranteed to be occupied even when it replaces a former raised strip. Any other
  /// cell requires the earlier accepted instance and its exact current writer.
  private void retainPeerFittings(
      JunctionOutline outline, Set<Position> relevant, JunctionLimit limit) {
    var requests = new HashMap<Position, JunctionFittings.Request>();
    for (var request : JunctionFittings.requests(outline, limit)) {
      requests.put(request.origin(), request);
      if (relevant.contains(request.origin())) {
        coverage.putIfAbsent(request.origin(), outline.name());
      }
    }
    var previous = priorJunctions.computeIfAbsent(outline.name(), catalog::previousJunction);
    if (previous == null) {
      verifyLegacyLayers(outline, relevant, requests.keySet(), limit);
      return;
    }
    for (var at : relevant) {
      limit.poll();
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      if (!possibleFitting(at, entry)) {
        continue;
      }
      if (!outline.name().equals(entry.writer())) {
        continue;
      }
      var fitting = previous.part(at);
      if (fitting != null
          && requests.containsKey(fitting.origin())
          && requests.get(fitting.origin()).matches(fitting)) {
        coverage.put(at, outline.name());
        clearances.remove(at);
      }
    }
  }

  /// A missing historical model is ambiguous where a raised layer is now open or the junction
  /// supplied the former block. Elsewhere a road can already retire its own former surface.
  private void verifyLegacyLayers(
      JunctionOutline outline, Set<Position> relevant, Set<Position> origins, JunctionLimit limit) {
    var opened = new HashSet<Position>();
    for (var column : outline.columns()) {
      limit.poll();
      if (column.original().isPresent() && column.rise() < column.strip().up()) {
        opened.add(GroundWire.column(column.at()));
      }
    }
    boolean openedSupport = origins.stream().map(GroundWire::column).anyMatch(opened::contains);
    for (var at : relevant) {
      limit.poll();
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      if (possibleFitting(at, entry)
          && (outline.name().equals(entry.writer())
              || openedSupport && opened.contains(GroundWire.column(at)))) {
        throw stop(
            at,
            "Solve junction "
                + outline.name().text()
                + " first to check its fittings above the old deck, then solve "
                + road.text()
                + ".");
      }
    }
  }

  private boolean possibleFitting(Position at, Entry entry) {
    return !coverage.containsKey(at)
        && !entry.target().block().equals("minecraft:air")
        && !clearances.containsKey(at);
  }

  /// Vegetation can be cleared over an edge or sidewalk even where travel needs no headroom. Index
  /// just the two-block clears that could change hands.
  private Map<Name, Set<Position>> pairRooms(
      RoadMeetings meetings, Set<Position> relevant, int clearance) {
    var plants =
        relevant.stream()
            .filter(at -> passing(Objects.requireNonNull(catalog.entries.get(at))))
            .filter(at -> savedGround().original(at).properties().containsKey("half"))
            .toList();
    var rooms = new HashMap<Name, Set<Position>>();
    meetings
        .vegetationRooms(plants, clearance)
        .forEach((name, room) -> rooms.put(name, new HashSet<>(room.triggers())));
    return rooms;
  }

  /// Check a pending raise before passing ordinary single-plant clears. Both grass and petals need
  /// the same held soil and dry deck when the keeper returns to the lower placement.
  private void retainPlantClears(
      Set<Position> relevant, RoadHistory history, Map<Name, Set<Position>> rooms) {
    for (var at : relevant) {
      var entry = Objects.requireNonNull(catalog.entries.get(at));
      var original = savedGround().original(at);
      if (entry.holding() != 0) {
        continue;
      }
      var below = below(at);
      var winner = coverage.get(below);
      if (winner == null) {
        continue;
      }
      if (retainsCover(at, entry, winner, history)) {
        coverage.putIfAbsent(at, winner);
        continue;
      }
      if (RoadMaterials.simplePlant(original)) {
        if (passing(entry)) {
          coverage.putIfAbsent(at, winner);
        }
        continue;
      }
      if (original.property("half", "").equals("lower") && passing(entry)) {
        retainRaisedPair(at, entry, winner, rooms.getOrDefault(winner, Set.of()));
      }
      if (original.property("half", "").equals("upper")
          && retainsPair(at, entry, winner, history)) {
        coverage.putIfAbsent(at, winner);
      }
    }
  }

  /// A walk can leave both halves vacant above a lane. Pass them together and only through the same
  /// winner's vegetation room, with no intervening placement at either elevation.
  private void retainRaisedPair(Position at, Entry entry, Name winner, Set<Position> room) {
    var above = new Position(at.x(), at.y() + 1, at.z());
    var upper = catalog.entries.get(above);
    if (upper == null
        || upper.holding() != 0
        || !passing(upper)
        || coverage.containsKey(at)
        || coverage.containsKey(above)
        || !room.contains(at)
        || !room.contains(above)) {
      return;
    }
    if (heldPair(
        witness(at, entry, false),
        witness(above, upper, false),
        removed.contains(entry.writer()))) {
      coverage.put(at, winner);
      coverage.put(above, winner);
    }
  }

  private boolean passing(Entry entry) {
    return entry.target().block().equals("minecraft:air")
        && (removed.contains(entry.keeper()) || removed.contains(entry.writer()));
  }

  /// Once the winner has written both cells, its verified clear must survive the next solve too.
  private boolean retainsCover(Position at, Entry entry, Name winner, RoadHistory history) {
    var below = below(at);
    var base = catalog.entries.get(below);
    if (base == null || base.holding() != 0) {
      return false;
    }
    var upper = witness(at, entry, false);
    var lower = witness(below, base, false);
    var guard = history.acceptedClears().get(at);
    return passing(entry)
            && (upper.passesCover(lower, natural)
                || upper.passesAdoptedCover(lower, natural) && acceptedAdoption(at, upper, guard))
        || road.equals(winner)
            && (upper.holdsCover(road, lower, guard, natural)
                || upper.adoptedCover(road, lower, guard, natural)
                || history.plants().pendingRaise(road, at, upper, below, lower, natural));
  }

  /// A keeper-first withdrawal drops the writer's footprint before the winner takes the clear. The
  /// remaining exact guards and transfer must still belong to that withdrawn writer.
  private boolean acceptedAdoption(
      Position at, RoadMeeting.Witness upper, @Nullable BlockState guard) {
    var writer = Objects.requireNonNull(upper.writer());
    if (road.equals(writer)) {
      return upper.target().equals(guard);
    }
    return withdrawnMember(writer) || catalog.lists(writer, at) && catalog.lists(writer, below(at));
  }

  /// An empty footprint only counts as withdrawal when the member still has the accepted removal.
  private boolean withdrawnMember(Name name) {
    var member = catalog.members.get(name.text());
    return member != null
        && member.removed()
        && member.footprint().isEmpty()
        && removed.contains(name)
        && peers.containsKey(name)
        && ByteBuffer.wrap(member.road()).equals(peers.get(name).digest());
  }

  /// The former builder's observation leaves with its name. The verified transfer stays with this
  /// position. A live answer must still agree with the original builder or successor.
  boolean verifiedAdoption(Position at, RoadMeeting.Witness lower, BlockState before) {
    if (!lower.target().equals(before)) {
      return false;
    }
    var answer = builders.get(at);
    if (answer == null) {
      return transferred(at, before)
          && (road.equals(lower.writer())
              || removed.contains(lower.writer()) && road.equals(coverage.get(at)));
    }
    return before.equals(answer.state())
        && (answer.builder().equals(lower.writer())
            || answer.builder().equals(lower.transferredFrom()));
  }

  /// A proposed raise over a standing pair has yet to displace the plant. The winning lower
  /// placement must clear the matching top in the same guarded edit.
  private boolean retainsPair(Position at, Entry entry, Name winner, RoadHistory history) {
    var original = savedGround().original(at);
    var below = below(at);
    var guard = savedGround().requiredWrite(at).witness();
    boolean standingPair =
        guard.equals(original)
            && original.equals(history.captured(at))
            && savedGround().requiredWrite(below).witness().equals(savedGround().original(below))
            && plantPair(original, savedGround().original(below))
            && savedGround().original(below).equals(history.captured(below));
    boolean clear = entry.target().block().equals("minecraft:air");
    var partner = catalog.entries.get(below);
    boolean raising =
        clear
            && partner != null
            && partner.target().equals(entry.target())
            && partner.keeper().equals(entry.keeper())
            && partner.writer() != null
            && partner.writer().equals(entry.writer())
            && plantPair(original, savedGround().original(below));
    // A repeated air guard is still the same clear. Its writer must not change just because
    // a subsequent solve saw the result of applying it.
    return standingPair || raising || clear && (winner.equals(entry.writer()) || passing(entry));
  }

  RoadMeetings.@Nullable Clearance clearanceAt(Position at) {
    return clearances.get(at);
  }

  /// A keeper losing a raised layer keeps its plant in trust and clears the old paving. The winning
  /// deck owns the layer below, so it must leave this clear to the keeper.
  void keepClearance(Map<Position, BlockState> targets, BlockState air) {
    witnesses.forEach((at, witness) -> {
      if (road.equals(witness.keeper())
          && coverage.containsKey(below(at))
          && !coverage.containsKey(at)) {
        if (clearancePlant(witness.original(), witnesses.get(below(at)))) {
          targets.putIfAbsent(at, air);
        }
        var above = new Position(at.x(), at.y() + 1, at.z());
        if (!coverage.containsKey(above) && heldPair(witness, witnesses.get(above))) {
          targets.putIfAbsent(at, air);
          targets.putIfAbsent(above, air);
        }
      }
    });
  }

  private static Position below(Position at) {
    return new Position(at.x(), at.y() - 1, at.z());
  }

  /// The winning deck can be an edge without travel clearance. Both halves must still be the other
  /// keeper's own unapplied writes above that deck.
  boolean leavesStandingPair(Position low, Position high, RoadHistory history) {
    var lower = witnesses.get(low);
    var upper = witnesses.get(high);
    return lower != null
        && upper != null
        && road.equals(coverage.get(below(low)))
        && heldPair(lower, upper)
        && lower.retired()
        && upper.retired()
        && !road.equals(lower.keeper())
        && active.contains(lower.keeper())
        && lower.unbuiltBy(lower.keeper())
        && upper.unbuiltBy(lower.keeper())
        && lower.original().equals(history.captured(low))
        && upper.original().equals(history.captured(high));
  }

  /// Only dry, clearable plants may stay under a lane. A two-block plant needs the matching lower
  /// half under the continuing deck.
  static boolean clearancePlant(BlockState original, RoadMeeting.@Nullable Witness lower) {
    if (lower == null || lower.retired() || RoadCheck.waterLevel(original) != null) {
      return false;
    }
    return RoadMaterials.simplePlant(original) || plantPair(original, lower.original());
  }

  /// A raised walk can have covered the bottom of a plant standing entirely above the deck. Its
  /// original top must still belong to the same accepted clear.
  static boolean heldPair(
      RoadMeeting.@Nullable Witness lower, RoadMeeting.@Nullable Witness upper) {
    return heldPair(lower, upper, false);
  }

  /// On a keeper-only change the departing writer can still supply the guard for its walk.
  static boolean heldPair(
      RoadMeeting.@Nullable Witness lower,
      RoadMeeting.@Nullable Witness upper,
      boolean departingWriter) {
    return lower != null
        && upper != null
        && lower.writer() != null
        && lower.writer().equals(upper.writer())
        && lower.keeper().equals(upper.keeper())
        && plantPair(upper.original(), lower.original())
        && vacantClear(upper, false)
        && (vacantClear(lower, departingWriter)
            || clearedWalk(lower, departingWriter)
            || RoadMaterials.bearsLane(lower.target())
                && RoadCheck.waterLevel(lower.target()) == null);
  }

  /// The keeper cleared a walk built by another road. The observation describes that exact
  /// predecessor, not a builder of the resulting air. Use it only with the matching upper half.
  private static boolean clearedWalk(RoadMeeting.Witness lower, boolean departingWriter) {
    return lower.observedBuilder() != null
        && !lower.observedBuilder().equals(lower.writer())
        && (lower.keeper().equals(lower.writer()) || departingWriter)
        && lower.settled() == null
        && lower.applied() == null
        && lower.transferredFrom() == null
        && lower.successor() == null
        && lower.transferredState() == null
        && lower.target().block().equals("minecraft:air")
        && lower.target().properties().isEmpty()
        && RoadMaterials.bearsLane(lower.witnessed())
        && RoadCheck.waterLevel(lower.witnessed()) == null;
  }

  /// A disjoint meeting need not settle on this road's solve. Include historical elevations in the
  /// target's actual band and all positions it kept or wrote, even where it moved away.
  private Set<Position> relevantPositions(RoadMeetings meetings) {
    var plans = new HashSet<>(meetings.junctionColumns(road));
    var deck = meetings.deck();
    if (deck != null) {
      deck.columns().forEach(column -> plans.add(GroundWire.column(column.at())));
    }
    var relevant = new TreeSet<Position>(GroundWire.ORDER);
    var former = catalog.formerCells(road);
    catalog.entries.forEach((at, entry) -> {
      if (former.contains(at) || plans.contains(GroundWire.column(at))) {
        relevant.add(at);
        if (road.equals(entry.keeper())
            && CoveredGround.changesUnderCover(savedGround().original(at))) {
          var above = CoveredGround.above(at);
          if (catalog.entries.containsKey(above)) {
            relevant.add(above);
          }
        }
      }
    });
    return relevant;
  }

  /// A broken, previously accepted peer has no usable geometry. Do not treat its failed read as a
  /// withdrawal. Compare only peer member digests, since a peer supplies no files.
  private void verifyParticipant(Position at, Name name) {
    if (name.equals(road)) {
      return;
    }
    var peer = peers.get(name);
    boolean junction = junctions.contains(name);
    if (peer == null || !active.contains(name) && !removed.contains(name)) {
      throw stop(
          at,
          junction
              ? "Junction " + name.text() + " has no usable outline. Check its roads and type."
              : "Road "
                  + name.text()
                  + " has no usable deck. Check its line and type and solve it first.");
    }
    var type = peerTypes.get(name);
    if (type == null) {
      throw stop(
          at,
          "Restore the "
              + (junction ? "junction" : "road")
              + " type of "
              + name.text()
              + " and solve it first.");
    }
    var member = catalog.members.get(name.text());
    if (member == null
        || !ByteBuffer.wrap(member.road()).equals(peer.digest())
        || !ByteBuffer.wrap(member.type()).equals(type.digest())
        || member.removed() != removed.contains(name)) {
      followUp.add(name.text());
    }
  }

  private RoadMeeting.Witness witness(Position at, Entry entry, boolean retired) {
    var write = savedGround().requiredWrite(at);
    var transfer = entry.transfer();
    return new RoadMeeting.Witness(
        entry.keeper(),
        entry.writer(),
        savedGround().original(at),
        write.target(),
        write.witness(),
        write.applied(),
        transfer == null ? null : transfer.builder(),
        transfer == null ? null : transfer.successor(),
        transfer == null ? null : transfer.state(),
        retired,
        catalog.observed.get(at),
        null,
        handedOn(at, entry),
        verifiedReturns.contains(at) ? at : null);
  }

  /// The catalog already checked the transfer digest for a listed position. After withdrawal the
  /// successor's empty row preserves that earlier digest. Require the new keeper's own footprint.
  private boolean handedOn(Position at, Entry entry) {
    var transfer = entry.transfer();
    if (transfer == null
        || !entry.keeper().equals(entry.writer())
        || transfer.successor().equals(entry.writer())
        || !removed.contains(transfer.successor())
        || !catalog.lists(entry.keeper(), at)) {
      return false;
    }
    return withdrawnMember(transfer.successor()) || catalog.lists(transfer.successor(), at);
  }

  /// Observe a neighbor's old upper layer without adding it to the selection, clearance, or
  /// ownership table. The checker still needs the current rim and live builder.
  RoadMeeting.@Nullable Witness openingRail(Position at, Name owner) {
    var entry = catalog.entries.get(at);
    if (entry == null
        || !owner.equals(entry.keeper())
        || (entry.writer() == null
            ? entry.holding() != 1
            : !owner.equals(entry.writer()) || !catalog.lists(owner, at))) {
      return null;
    }
    var prior = witness(at, entry, true);
    if (prior.equals(witnesses.get(at))
        && prior.unbuiltBy(owner)
        && RoadCheck.air(prior.original())
        && prior.original().equals(history.captured(at))) {
      if (following == null
          || following.interchange() == null
          || !owner.equals(coverage.get(below(at)))
          || catalog.hasPending(at)
          || !currentInput(owner, following)) {
        return null;
      }
      followUp.add(owner.text());
    }
    return prior;
  }

  Map<Position, RoadMeeting.Witness> witnesses() {
    return witnesses;
  }

  /// Include side observations only in the independent check. Use the latest working witnesses
  /// after predecessor verification or the release of a dormant original.
  Map<Position, RoadMeeting.Witness> reviewWitnesses() {
    if (sideWitnesses.isEmpty()) {
      return witnesses;
    }
    var review = new TreeMap<Position, RoadMeeting.Witness>(GroundWire.ORDER);
    review.putAll(sideWitnesses);
    review.putAll(witnesses);
    return review;
  }

  /// The lower layer's keeper may be the first to solve a removed post. An upper block of that post
  /// is due for a separate restoration by the junction. Require its accepted model, an exact
  /// indexed builder and original air before letting the junction retire it in the same plan.
  boolean retiringFitting(Position at, BlockState before) {
    var witness = witnesses.get(at);
    if (witness == null
        || !witness.retired()
        || road.equals(witness.keeper())
        || witness.writer() == null
        || !witness.keeper().equals(witness.writer())
        || !junctions.contains(witness.writer())
        || !witness.original().block().equals("minecraft:air")
        || !before.equals(witness.target())
        || !new Observation(witness.writer(), before).equals(builders.get(at))) {
      return false;
    }
    var detail = priorJunctions.computeIfAbsent(witness.writer(), catalog::previousJunction);
    if (detail == null || detail.part(at) == null) {
      return false;
    }
    followUp.add(witness.keeper().text());
    return true;
  }

  /// A vacated wall and the paving below can have different keepers. The road that painted both
  /// keeps the wall while the other road keeps the paving. Only project their paired withdrawal for
  /// the support check. The two keepers still have to return their own original cells.
  boolean retiringRim(Position rail) {
    var base = below(rail);
    var lower = witnesses.get(base);
    var upper = witnesses.get(rail);
    if (lower == null || upper == null || !retiringKeepers(lower, upper)) {
      return false;
    }
    var writer = upper.keeper();
    var paving = history.captured(base);
    var wall = history.captured(rail);
    if (!new Observation(writer, wall).equals(builders.get(rail))
        || !RoadLanes.bearing(paving)
        || !wall.block().endsWith("_wall")
        || RoadCheck.waterLevel(paving) != null
        || RoadCheck.waterLevel(wall) != null
        || !retiringRail(rail, upper, wall)
        || !retiringPaving(base, lower, writer, paving)) {
      return false;
    }
    full.verifyPermission(base);
    full.verifyPermission(rail);
    return true;
  }

  private boolean retiringKeepers(RoadMeeting.Witness lower, RoadMeeting.Witness upper) {
    return lower.retired()
        && upper.retired()
        && lower.original().equals(AIR)
        && upper.original().equals(AIR)
        && !lower.keeper().equals(upper.keeper())
        && (road.equals(lower.keeper()) || road.equals(upper.keeper()))
        && active.contains(upper.keeper())
        && active.contains(lower.keeper());
  }

  /// The rail's keeper can already have accepted a return. Its guarded restoration must still name
  /// the live wall, and the keeper's accepted footprint can no longer list that layer.
  private boolean retiringRail(Position rail, RoadMeeting.Witness upper, BlockState wall) {
    var writer = upper.keeper();
    if (catalog.hasPending(rail)) {
      return false;
    }
    if (writer.equals(upper.writer())) {
      return catalog.lists(writer, rail)
          && upper.transferredFrom() == null
          && upper.successor() == null
          && upper.transferredState() == null
          && HandoverCheck.installedRail(upper, wall, writer);
    }
    return !catalog.lists(writer, rail)
        && !catalog.lists(writer, below(rail))
        && upper.direct()
        && returningRim(rail, upper, wall);
  }

  /// The other keeper's return still has its writer's pending footprint until that road solves. An
  /// unchanged adoption can leave the first keeper indexed instead of the new writer.
  private boolean retiringPaving(
      Position base, RoadMeeting.Witness lower, Name writer, BlockState paving) {
    if (!paving.equals(lower.witnessed())) {
      return false;
    }
    boolean adopted = adoptedPaving(base, lower, writer, paving);
    boolean built = new Observation(writer, paving).equals(builders.get(base));
    boolean listed = catalog.lists(writer, base);
    if (listed != catalog.lists(writer, CoveredGround.above(base))) {
      return false;
    }
    if (writer.equals(lower.writer())) {
      return !catalog.hasPending(base)
          && paving.equals(lower.target())
          && (built && lower.direct() || adopted);
    }
    // Once the wall writer solves, its old footprint and superseded paving row both disappear.
    // The exact return and live builder still have to account for the block until it is removed.
    return catalog.hasPending(base) == listed
        && returningRim(base, lower, paving)
        && (built && returnedByWriter(lower, writer) || adopted);
  }

  private static boolean returnedByWriter(RoadMeeting.Witness lower, Name writer) {
    return writer.equals(lower.observedBuilder())
        && lower.transferredFrom() == null
        && lower.successor() == null
        && lower.transferredState() == null;
  }

  private boolean adoptedPaving(
      Position base, RoadMeeting.Witness lower, Name writer, BlockState paving) {
    return lower.keeper().equals(lower.transferredFrom())
        && writer.equals(lower.successor())
        && paving.equals(lower.transferredState())
        && lower.applied() == null
        && lower.observedBuilder() == null
        && lower.settled() == null
        && new Observation(lower.keeper(), paving).equals(builders.get(base));
  }

  /// A pending withdrawal must still be a guarded return to the exact recorded air.
  private boolean returningRim(Position at, RoadMeeting.Witness prior, BlockState before) {
    return prior.writer() == null
        && prior.target().equals(prior.original())
        && prior.witnessed().equals(before)
        && prior.applied() == null
        && prior.settled() == null
        && Objects.requireNonNull(catalog.entries.get(at)).holding() == 1;
  }

  /// A moved deck can strand the rim it still keeps for the next road. Check both predecessors even
  /// where one cell still touches a pier and the physical query only reports its neighbors.
  Set<Position> vacatedRims(RoadHistory history, List<Position> stranded) {
    var result = new TreeSet<Position>(GroundWire.ORDER);
    for (var rail : peerRails) {
      var base = below(rail);
      var peer = coverage.get(rail);
      if (peer == null || !peer.equals(coverage.get(base)) || !oldRim(history, base, rail)) {
        continue;
      }
      if (!stranded.contains(base)
          && !stranded.contains(rail)
          && !road.equals(Objects.requireNonNull(witnesses.get(base)).writer())) {
        continue;
      }
      verifyRimLayer(history, base, peer, false);
      verifyRimLayer(history, rail, peer, true);
      result.add(base);
    }
    return result;
  }

  /// Only a built wall and its dry paving, both over the road's own original air, form a pair.
  private boolean oldRim(RoadHistory history, Position base, Position rail) {
    var lower = witnesses.get(base);
    var upper = witnesses.get(rail);
    if (lower == null
        || upper == null
        || !road.equals(lower.keeper())
        || !road.equals(upper.keeper())) {
      return false;
    }
    var paving = history.captured(base);
    var wall = history.captured(rail);
    return RoadLanes.bearing(paving)
        && RoadCheck.waterLevel(paving) == null
        && wall.block().endsWith("_wall")
        && RoadCheck.waterLevel(wall) == null;
  }

  /// A peer's election cannot stand for a live builder. The next road must still verify its own
  /// placement and rim independently before it can use this original.
  private void verifyRimLayer(RoadHistory history, Position at, Name peer, boolean rail) {
    var prior = Objects.requireNonNull(witnesses.get(at));
    var before = history.captured(at);
    var entry = Objects.requireNonNull(catalog.entries.get(at));
    if (entry.holding() != 0
        || !entry.keeper().equals(road)
        || !prior.original().equals(AIR)
        || !new Observation(road, before).equals(builders.get(at))
        || prior.applied() != null
        || road.equals(prior.writer()) && prior.transferredFrom() != null
        || !holdsRimLayer(at, peer, prior, before, rail)) {
      throw stop(
          at,
          "Cannot verify the old rim for "
              + peer.text()
              + ". Check both builders and the saved guards.");
    }
    full.verifyPermission(at);
  }

  /// An accepted transfer can leave the original keeper indexed for an unchanged block. Require the
  /// exact volume and state that the successor recorded for this layer.
  private boolean holdsRimLayer(
      Position at, Name peer, RoadMeeting.Witness prior, BlockState before, boolean rail) {
    if (road.equals(prior.writer())) {
      // The accepted detail has already verified the keeper's held claim against the ground
      // record. After withdrawal the last writer stays recorded without a footprint entry.
      return !catalog.hasPending(at)
          && (catalog.lists(road, at) || prior.direct())
          && (rail
              ? HandoverCheck.installedRail(prior, before, road)
              : before.equals(prior.target()));
    }
    return peer.equals(prior.writer())
        && catalog.permitsRimTransfer(at, road, before)
        && catalog.lists(peer, at)
        && prior.observedBuilder() == null
        && prior.settled() == null
        && before.equals(prior.witnessed())
        && (rail && prior.direct() && HandoverCheck.connectedWall(prior.target(), before)
            || unchangedTransfer(peer, prior, before));
  }

  /// A transfer must supply every part of the former builder's exact placement.
  private boolean unchangedTransfer(Name peer, RoadMeeting.Witness prior, BlockState before) {
    return peer.equals(prior.successor())
        && road.equals(prior.transferredFrom())
        && before.equals(prior.transferredState())
        && before.equals(prior.target());
  }

  /// A continuing winner can be the keeper's successor or a different writer. A first solve never
  /// guesses its paint. A departing keeper waits for the successor's first accepted row.
  Name keeper(Position at, Entry entry) {
    if (entry.holding() == GroundCatalog.RETURNED_PLANT) {
      return entry.keeper();
    }
    var winner = coverage.get(at);
    if (winner != null
        && removed.contains(entry.keeper())
        && (road.equals(entry.keeper()) || road.equals(winner))) {
      if (!winner.equals(road) && !catalog.members.containsKey(winner.text())) {
        throw stop(
            at,
            "Solve "
                + winner.text()
                + " first to take the ground from "
                + entry.keeper().text()
                + ", then solve "
                + road.text()
                + " again.");
      }
      return winner;
    }
    return entry.keeper();
  }

  /// A follower has already taken a pending return. The keeper's selection excludes both layers.
  /// Only the exact pair can justify counting the old paving as a withdrawal in the support check.
  boolean withdrawsPavingForRail(Position at, BlockState before, BlockState base) {
    if (!peerRails.contains(at) || !road.equals(observedBuilder(at))) {
      return false;
    }
    var peer = coverage.get(at);
    var below = below(at);
    var upper = witnesses.get(at);
    var lower = witnesses.get(below);
    var prior = history.plants().priorReturns().get(at);
    if (peer == null
        || upper == null
        || lower == null
        || !peer.equals(coverage.get(below))
        || !upper.takesReturnedAir(road, peer, before, prior)
        || catalog.hasPending(at) != (prior != null)
        || catalog.hasPending(below)
        || !supportsRail(lower, peer, base)) {
      return false;
    }
    var follower = peers.get(peer);
    return follower != null
        && follower.has(new Name("follows"))
        && follower.has(new Name("move"))
        && holdsCover(at, peer)
        && holdsCover(below, peer);
  }

  /// The follower's lower layer must still have its original vacant guard and dry bearing paint.
  static boolean supportsRail(RoadMeeting.Witness lower, Name peer, BlockState base) {
    return lower.unbuiltBy(peer)
        && lower.original().equals(base)
        && RoadCheck.air(base)
        && RoadLanes.bearing(lower.target())
        && RoadCheck.waterLevel(lower.target()) == null;
  }

  /// Only a current, accepted peer can keep a returned original under its placement.
  @Nullable Name peerCover(Position at) {
    var winner = coverage.get(at);
    return winner != null && !winner.equals(road) && places(at) ? winner : null;
  }

  boolean holdsCover(Position at, Name winner) {
    verifyParticipant(at, winner);
    var entry = catalog.entries.get(at);
    return entry != null
        && entry.holding() == 0
        && winner.equals(entry.writer())
        && !followUp.contains(winner.text())
        && catalog.lists(winner, at)
        && !RoadCheck.air(entry.target());
  }

  boolean covered(Position at) {
    return coverage.containsKey(at);
  }

  boolean places(Position at) {
    return placements.contains(at);
  }

  /// During a departure the clear travels with the continuing base. Both solve orders need the
  /// exact lower builder, including when the old keeper has already passed its claim.
  boolean passingClear(Position at, RoadMeeting.Witness upper) {
    var winner = coverage.get(at);
    return !upper.retired()
        && winner != null
        && winner.equals(coverage.get(below(at)))
        && (RoadMaterials.simplePlant(upper.original())
            || upper.passesCover(witnesses.get(below(at)), natural)
            || upper.passesAdoptedCover(witnesses.get(below(at)), natural)
            || upper.original().property("half", "").equals("upper")
            || upper.original().property("half", "").equals("lower"))
        && upper.target().block().equals("minecraft:air")
        && (removed.contains(upper.keeper()) || removed.contains(upper.writer()));
  }

  /// A repeated clear after the mouth returns needs the same live evidence as a handover. Before
  /// apply the old walk still stands and the ordinary predecessor check verifies its builder.
  boolean checkingClearedWalk(Position at, RoadMeeting.Witness lower) {
    var above = new Position(at.x(), at.y() + 1, at.z());
    return road.equals(lower.keeper())
        && lower.retired()
        && coverage.containsKey(below(at))
        && !coverage.containsKey(above)
        && clearedWalkPair(at, lower);
  }

  private boolean clearedWalkPair(Position at, RoadMeeting.Witness lower) {
    var above = new Position(at.x(), at.y() + 1, at.z());
    return lower.observedBuilder() != null
        && lower.target().block().equals("minecraft:air")
        && heldPair(lower, witnesses.get(above), departingPair(lower));
  }

  /// The departing keeper may have passed its claim before the winning walk supplies its paint.
  private boolean departingPair(RoadMeeting.Witness lower) {
    return road.equals(lower.keeper()) && removed.contains(lower.writer());
  }

  /// An upper clear depends on the covered lower half. A pair cleared above a walk needs both
  /// vacant halves and the positive builder answer one layer farther down.
  boolean verifiedClear(Position at, BlockState before) {
    var clear = Objects.requireNonNull(witnesses.get(at));
    if (!before.equals(clear.target())
        || !(heldClear(clear, removed.contains(clear.writer())) || clearedWalkPair(at, clear))) {
      return false;
    }
    var below = below(at);
    var deck = witnesses.get(below);
    if (clear.passesAdoptedCover(deck, natural)) {
      return verifiedAdoption(below, Objects.requireNonNull(deck), deck.target());
    }
    boolean single =
        RoadMaterials.simplePlant(clear.original())
            || clear.passesCover(witnesses.get(below), natural);
    var base = single ? below : pairBase(at, clear);
    if (base == null) {
      return false;
    }
    var lower = witnesses.get(base);
    var answer = builders.get(base);
    return lower != null
        && !lower.retired()
        && lower.keeper().equals(clear.keeper())
        && answer != null
        && RoadMaterials.bearsLane(lower.target())
        && (lower.target().equals(answer.state())
            || removed.contains(answer.builder())
                && pendingRepaint(
                    clear, lower, coverage.get(at), answer.builder(), answer.state()));
  }

  /// The departing keeper's indexed paving can still stand under the winner's pending paint. Only
  /// the lower half of this exact pair can supply that predecessor.
  static boolean pendingRepaint(
      RoadMeeting.Witness upper,
      RoadMeeting.Witness lower,
      @Nullable Name winner,
      Name builder,
      BlockState before) {
    return upper.original().property("half", "").equals("upper")
        && plantPair(upper.original(), lower.original())
        && winner != null
        && winner.equals(lower.writer())
        && RoadMaterials.bearsLane(lower.target())
        && RoadCheck.waterLevel(lower.target()) == null
        && (builder.equals(lower.keeper())
            || builder.equals(upper.writer()) && builder.equals(lower.observedBuilder()))
        && lower.witnessed().equals(before)
        && RoadMaterials.bearsLane(before)
        && RoadCheck.waterLevel(before) == null;
  }

  /// Both halves must be clear together unless the lower one is under the actual deck.
  private @Nullable Position pairBase(Position at, RoadMeeting.Witness clear) {
    var low = clear.original().property("half", "").equals("lower") ? at : below(at);
    var lower = witnesses.get(low);
    var upper = witnesses.get(new Position(low.x(), low.y() + 1, low.z()));
    if (lower == null
        || upper == null
        || !upper.keeper().equals(lower.keeper())
        || !upper.witnessed().equals(upper.original()) && !upper.witnessed().equals(upper.target())
        || !plantPair(upper.original(), lower.original())) {
      return null;
    }
    if (lower.target().block().equals("minecraft:air")) {
      return heldPair(lower, upper, removed.contains(lower.writer())) ? below(low) : null;
    }
    if (at.equals(low) || RoadCheck.waterLevel(lower.target()) != null) {
      return null;
    }
    boolean matchingWriter = Objects.requireNonNull(upper.writer()).equals(lower.writer());
    boolean newWriter =
        removed.contains(upper.writer())
            && Objects.requireNonNull(coverage.get(low)).equals(lower.writer());
    return matchingWriter || newWriter ? low : null;
  }

  /// The original is visible, but a different member still has a proposal at this elevation.
  void awaitWithdrawal(Position at) {
    catalog.members.forEach((name, member) -> {
      if (!name.equals(road.text()) && catalog.lists(new Name(name), at)) {
        followUp.add(name);
      }
    });
  }

  /// When a road drops an upper layer that another road keeps, that keeper alone can retire it.
  void withdrawn(Position at, Entry entry) {
    var winner = coverage.get(at);
    if (winner != null && !winner.equals(road) && !catalog.lists(winner, at)) {
      followUp.add(winner.text());
    }
    if (winner == null && !entry.keeper().equals(road)) {
      followUp.add(entry.keeper().text());
    }
  }

  String notice() {
    if (followUp.isEmpty()) {
      return "";
    }
    return " Check the handover with "
        + String.join(", ", followUp)
        + ". Solve any outstanding writer first, then its keeper before planning.";
  }

  /// Record a positive answer only for a matching captured state. An earlier proposal can explain
  /// the witness but cannot substitute for the answer.
  boolean verifies(Position at, Name builder, BlockState before) {
    var entry = catalog.entries.get(at);
    if (entry == null || !active.contains(builder) && !removed.contains(builder)) {
      return false;
    }
    var saved = savedGround().requiredWrite(at);
    // Even a wall that now looks like the proposed target cannot be adopted from the keeper
    // when its indexed predecessor has changed. The writer's own applied rail is checked normally.
    if (verifiedReturns.contains(at)
        && builder.equals(entry.keeper())
        && !before.equals(saved.witness())) {
      throw stop(at, "The keeper's block changed since the accepted handover. Check the capture.");
    }
    boolean matched =
        before.equals(saved.target())
            || before.equals(saved.witness())
            || before.equals(saved.applied());
    if (!matched
        && builder.equals(entry.writer())
        && before.block().equals(saved.target().block())) {
      verifySettlement(at, builder, before);
      matched = true;
    }
    if (matched && knownBuilder(at, entry, builder, before)) {
      builders.put(at, new Observation(builder, before));
      return true;
    }
    return false;
  }

  private boolean knownBuilder(Position at, Entry entry, Name builder, BlockState before) {
    var transfer = entry.transfer();
    return builder.equals(entry.keeper())
        || builder.equals(entry.writer())
        || builder.equals(catalog.observed.get(at))
            && before.equals(savedGround().requiredWrite(at).witness())
        || transfer != null
            && builder.equals(transfer.builder())
            && before.equals(transfer.state());
  }

  /// Only a verified observation can identify the builder of an adopted placement.
  @Nullable Name observedBuilder(Position at) {
    var answer = builders.get(at);
    return answer == null ? null : answer.builder();
  }

  /// Both layers must belong to the road submitting this edit.
  boolean winsBoth(Position at, Position below) {
    return road.equals(coverage.get(at)) && road.equals(coverage.get(below));
  }

  /// A solid upper layer can replace an earlier paired clear only while the same deck continues
  /// below. The builder must verify the exact lower block still standing, even for an adoption.
  boolean coversPlantClear(
      Position at, Position below, RoadWriter.@Nullable Write base, Name builder) {
    if (!winsBoth(at, below)) {
      return false;
    }
    var upper = witnesses.get(at);
    var lower = witnesses.get(below);
    var above = witnesses.get(new Position(at.x(), at.y() + 1, at.z()));
    if (upper == null || lower == null || base == null || upper.writer() == null) {
      return false;
    }
    boolean paired =
        pairedClear(upper, lower, base)
            || heldPair(upper, above, departingPair(upper))
                && (upper.writer().equals(upper.keeper()) || departingPair(upper))
                && !upper.retired()
                && continuingBase(upper, lower, base);
    return paired && verifies(below, builder, base.predecessor());
  }

  /// A paired clear belongs to the same accepted change, unless the keeper cleared the raised layer
  /// while another road laid the base. The lower placement must still stand.
  static boolean pairedClear(
      RoadMeeting.Witness upper, RoadMeeting.Witness lower, RoadWriter.Write base) {
    return upper.writer() != null
        && heldClear(upper, false)
        && continuingBase(upper, lower, base)
        && (upper.writer().equals(lower.writer()) && plantPair(upper.original(), lower.original())
            || upper.writer().equals(upper.keeper()) && clearancePlant(upper.original(), lower));
  }

  private static boolean continuingBase(
      RoadMeeting.Witness upper, RoadMeeting.Witness lower, RoadWriter.Write base) {
    return lower != null
        && !lower.retired()
        && upper.keeper().equals(lower.keeper())
        && base != null
        && base.action() == 0
        && RoadMaterials.bearsLane(base.target())
        && RoadMaterials.bearsLane(base.predecessor())
        && base.predecessor().equals(lower.target());
  }

  /// A held clear has no debt, transfer or observed builder. A keeper can also have just cleared
  /// its own raised layer. The next solve can see air before a second solve records that guard.
  private static boolean heldClear(RoadMeeting.Witness upper, boolean departingWriter) {
    return upper != null && !upper.retired() && vacantClear(upper, departingWriter);
  }

  private static boolean vacantClear(RoadMeeting.Witness upper, boolean departingWriter) {
    return upper.writer() != null
        && upper.observedBuilder() == null
        && upper.successor() == null
        && upper.applied() == null
        && upper.target().block().equals("minecraft:air")
        && upper.target().properties().isEmpty()
        && (upper.target().equals(upper.witnessed())
            || upper.original().equals(upper.witnessed())
            || (departingWriter || upper.writer().equals(upper.keeper()))
                && RoadMaterials.bearsLane(upper.witnessed())
                && RoadCheck.waterLevel(upper.witnessed()) == null);
  }

  static boolean plantPair(BlockState upper, BlockState lower) {
    if (!VanillaTraits.foliage().contains(upper.block())
        || !upper.block().equals(lower.block())
        || !upper.property("half", "").equals("upper")
        || !lower.property("half", "").equals("lower")
        || RoadCheck.waterLevel(upper) != null
        || RoadCheck.waterLevel(lower) != null) {
      return false;
    }
    var properties = new TreeMap<>(upper.properties());
    properties.put("half", "lower");
    return properties.equals(lower.properties());
  }

  /// A wall can acquire connections after placement. Earthworks checks that this exact capture
  /// differs only by settlement. This evidence is local to a live answer for the accepted writer.
  private void verifySettlement(Position at, Name builder, BlockState before) {
    full.verifyPredecessor(at);
    var prior = Objects.requireNonNull(witnesses.get(at));
    witnesses.put(
        at,
        new RoadMeeting.Witness(
            prior.keeper(),
            prior.writer(),
            prior.original(),
            prior.target(),
            prior.witnessed(),
            prior.applied(),
            prior.transferredFrom(),
            prior.successor(),
            prior.transferredState(),
            prior.retired(),
            builder,
            before));
  }

  /// A transferred, unchanged block may outlive the builder's name. Its recorded successor must
  /// still be part of this meeting. A contradictory live answer takes precedence.
  boolean transferred(Position at, BlockState before) {
    var entry = catalog.entries.get(at);
    if (entry == null || entry.transfer() == null) {
      return false;
    }
    var transfer = entry.transfer();
    return before.equals(transfer.state())
        && (active.contains(transfer.successor()) || removed.contains(transfer.successor()));
  }

  /// Changing the keeper alone can leave the former keeper's paint standing under another writer's
  /// unapplied proposal. Retain its name only for the exact saved predecessor.
  void preserveBuilder(Position at, Entry entry) {
    var answer = builders.get(at);
    if (answer == null) {
      return;
    }
    catalog.observed.remove(at);
    if (!answer.builder().equals(entry.keeper())
        && !answer.builder().equals(entry.writer())
        && answer.state().equals(savedGround().requiredWrite(at).witness())) {
      catalog.observed.put(at, answer.builder());
    }
  }

  /// Keep only the live builder of the exact predecessor. A verified adoption binds to the
  /// successor's own detail. A changed proposal preserves an existing transfer until applied.
  Entry evidence(Position at, Entry entry, GroundFile.Write write, byte[] digest) {
    var answer = builders.get(at);
    var builder = answer == null ? null : answer.builder();
    var transfer = retainedTransfer(entry.transfer(), builder, write);
    catalog.observed.remove(at);
    if (builder != null && !builder.equals(entry.keeper()) && !builder.equals(entry.writer())) {
      catalog.observed.put(at, builder);
    }
    if (road.equals(entry.writer())) {
      if (builder != null && !builder.equals(road) && write.target().equals(write.witness())) {
        transfer = new Transfer(builder, road, digest, write.witness());
      } else if (transfer != null
          && road.equals(builder)
          && road.equals(transfer.builder())
          && write.target().equals(write.witness())) {
        // The original builder has resumed the unchanged block. The former successor can leave.
        transfer = null;
      } else if (transfer != null && road.equals(transfer.successor())) {
        transfer = new Transfer(transfer.builder(), road, digest, transfer.state());
      }
    }
    return new Entry(entry.keeper(), entry.writer(), entry.target(), entry.holding(), transfer);
  }

  /// A changed witness or a positive answer for another builder ends the earlier adoption.
  private static @Nullable Transfer retainedTransfer(
      @Nullable Transfer transfer, @Nullable Name builder, GroundFile.Write write) {
    if (transfer == null || !write.witness().equals(transfer.state())) {
      return null;
    }
    return builder == null || builder.equals(transfer.builder()) ? transfer : null;
  }

  private Refusal stop(Position at, String reason) {
    return new Refusal(new StopSubject(road, subject), at, reason);
  }
}
