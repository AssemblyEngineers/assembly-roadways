package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.Refusal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.authoring.Host;
import urban_infrastructure.authoring.StructureLine;
import urban_infrastructure.authoring.StructureType;
import urban_infrastructure.authoring.Supports;
import urban_infrastructure.authoring.TypeDeck;
import urban_infrastructure.authoring.TypeSupports;

/// Read existing carriers and crossings from the captured design. Use the finished deck and
/// formation for a new bridge, including a line that this solve proposes to change.
final class BridgeReview {
  private static final Name STRUCTURES = new Name("structures");
  private static final Name TYPE = new Name("bridge_type");

  private final Problem problem;
  private final Element target;
  private final @Nullable RoadDeck deck;
  private final RoadMeetings meetings;
  private final List<RoadDeck> peers;
  private final RoadGround ground;
  private final BridgeReferences references;
  private final StringBuilder summary = new StringBuilder();
  private final List<DesignEdit.NewElement> edits = new ArrayList<>();
  private final BitSet offered = new BitSet();
  private Set<Position> trialDeck = Set.of();

  private final List<RoadCrossings> lowerRoads = new ArrayList<>();
  private final BitSet occupied = new BitSet();
  private final BitSet reserved = new BitSet();
  private final BridgeAdvice advice = new BridgeAdvice();
  private final BitSet owned = new BitSet();
  private final Set<Name> observedBridges = new LinkedHashSet<>();
  private final Map<Name, Supports.Below> surfaces = new HashMap<>();
  private final Map<Name, TypeSupports.Supply> supplies = new HashMap<>();

  /// A completed trial may produce an edit or explain why the builder needs to place it.
  interface Trial {
    void review(BridgeProposal candidate, StructureType type);
  }

  private BridgeReview(Problem problem, Element target, RoadMeetings meetings, RoadGround ground) {
    this.problem = problem;
    this.target = target;
    this.deck = meetings.deck();
    this.meetings = meetings;
    this.peers = meetings.others();
    this.ground = ground;
    this.references = new BridgeReferences(problem);
  }

  /// A refusal to place a bridge leaves the road's own deck available to accept.
  static BridgeReview read(
      Problem problem,
      Element target,
      RoadMeetings meetings,
      List<RoadCrossings> crossings,
      RoadGround ground,
      List<Formation.Claim> claims) {
    var review = new BridgeReview(problem, target, meetings, ground);
    var candidates = new ArrayList<BridgeProposal>();
    var types = new ArrayList<StructureType>();
    review.inspect(
        crossings,
        claims,
        (candidate, type) -> {
          if (review.references.readable(candidate, review.summary)) {
            candidates.add(candidate);
            types.add(type);
          }
        });
    if (!review.references.needsEdit()) {
      for (int i = 0; i < candidates.size(); i++) {
        review.place(candidates.get(i), types.get(i));
      }
    }
    return review;
  }

  /// Inspect the same candidate geometry independently of placement.
  static BridgeReview read(
      Problem problem,
      Element target,
      RoadMeetings meetings,
      RoadGround ground,
      List<Formation.Claim> claims,
      Trial trial) {
    var review = new BridgeReview(problem, target, meetings, ground);
    review.inspect(RoadCrossings.read(problem, target, meetings), claims, trial);
    return review;
  }

  private void inspect(List<RoadCrossings> crossings, List<Formation.Claim> claims, Trial trial) {
    if (deck != null) {
      crossings(crossings);
      boolean enabled =
          target.has(TYPE) && (!target.has(STRUCTURES) || target.choice(STRUCTURES) == 0);
      for (var column : deck.ownedColumns()) {
        int support = ground.support(column.station());
        if (support == 1 || support == 2) {
          owned.set(column.station());
        }
      }
      if (!owned.isEmpty() || !lowerRoads.isEmpty()) {
        var link = BridgeCover.link(problem.element());
        occupied.or(covers(link, target, lowerRoads));
        if (!owned.isEmpty() && target.has(BridgeProposal.FOLLOWS)) {
          var unblocked = new BitSet();
          advice.check(spans(needed(unblocked), unblocked), owned, occupied, reserved, summary);
        }
        if (enabled && !owned.isEmpty()) {
          propose(claims, trial);
        }
      }
    }
  }

  /// Keep the survey's standing and hanging runs intact. Only owned columns need a carrier.
  String need(int first, int end) {
    int station = owned.nextSetBit(first);
    if (station < 0 || station >= end) {
      return ". This road holds no columns here.";
    }
    while (station >= 0 && station < end) {
      if (!occupied.get(station)) {
        return ". Needs a bridge.";
      }
      station = owned.nextSetBit(station + 1);
    }
    return ". Covered by an existing bridge.";
  }

  String notice() {
    return summary.toString();
  }

  List<DesignEdit.NewElement> edits() {
    return List.copyOf(edits);
  }

  Optional<DesignEdit.Members> referenceEdit(boolean available) {
    return references.edit(available, summary);
  }

  /// Only a successful trial reserves a name and extends the road's railing.
  BitSet offeredStations() {
    return offered;
  }

  /// A span that already has rails needs no second placement.
  boolean addsRails() {
    var added = (BitSet) offered.clone();
    added.andNot(ground.railed());
    return !added.isEmpty();
  }

  /// The second placement must still supply the deck used to check the supports.
  BridgeReview verifyOffer(List<Formation.Claim> claims) {
    if (!trialDeck.equals(CarrierLine.held(claims, Host.read(problem, target)))) {
      throw new IllegalArgumentException(
          "The bridge trial changed when the railings were added. Write the bridge by hand.");
    }
    return this;
  }

  /// A lower road also checks the bridges of the upper road, even when neither requests proposals.
  private void crossings(List<RoadCrossings> crossings) {
    var active = Objects.requireNonNull(deck);
    for (var crossing : crossings) {
      if (crossing.upper().name().equals(active.name())) {
        lowerRoads.add(crossing);
      } else {
        var subject = crossing.upper();
        covers(BridgeCover.link(subject), subject, List.of(crossing));
      }
    }
  }

  /// A bridge in any file already owns its inclusive stretch. Missing crossings are advice for the
  /// builder, never changes to that bridge.
  private BitSet covers(DesignLink link, Element host, List<RoadCrossings> crossings) {
    var occupied = new BitSet();
    for (var row : problem.incoming(link)) {
      if (BridgeCover.removed(row)) {
        continue;
      }
      try {
        var bridge = BridgeCover.read(problem, host, row);
        int first = bridge.line().first();
        int last = bridge.line().last();
        occupied.set(first, last + 1);
        if (host.name().equals(target.name())) {
          observedBridges.add(bridge.name());
          if (target.has(BridgeProposal.FOLLOWS)) {
            advice.resolved(bridge, row);
          }
        }
        for (var crossing : crossings) {
          int at = crossing.upperStations().nextSetBit(first);
          var lower = crossing.lower().name();
          if (at < 0 || at > last) {
            continue;
          }
          observedBridges.add(bridge.name());
          if (!bridge.crosses().contains(lower)) {
            summary
                .append(" Add ")
                .append(lower.text())
                .append(" to crosses of bridge ")
                .append(bridge.name().text())
                .append(".");
          }
        }
      } catch (Refusal refused) {
        if (host.name().equals(target.name()) && target.has(BridgeProposal.FOLLOWS)) {
          advice.refused(row, Objects.requireNonNull(deck).stations().size() - 1, refused);
        }
        summary
            .append(" Check bridge ")
            .append(row.name().text())
            .append(". ")
            .append(refused.getMessage());
      }
    }
    return occupied;
  }

  /// Filter complete uncovered runs, keeping losing stations within a stretch that has a winner.
  private BitSet needed(BitSet blocked) {
    var spans = new BitSet();
    int count = Objects.requireNonNull(deck).stations().size();
    for (int i = 0; i < count; i++) {
      if (ground.support(i) == 1 || ground.support(i) == 2) {
        spans.set(i);
      }
    }
    spans.andNot(blocked);
    var needed = new BitSet();
    for (int start = spans.nextSetBit(0); start >= 0; start = spans.nextSetBit(start + 1)) {
      int end = spans.nextClearBit(start);
      int winner = owned.nextSetBit(start);
      if (winner >= 0 && winner < end) {
        needed.set(start, end);
      }
      start = end;
    }
    return needed;
  }

  /// The link must use the captured subject. The line and the held cells come from this answer.
  private void propose(List<Formation.Claim> claims, Trial trial) {
    var blocked = (BitSet) occupied.clone();
    blocked.or(reserved);
    var needed = needed(blocked);
    if (needed.isEmpty()) {
      return;
    }

    var type = target.element(TYPE);
    try {
      var bridgeType = StructureType.read(problem, type, StructureType.Kind.BRIDGE);
      var host = Host.read(problem, target);
      var cells = CarrierLine.held(claims, host);
      for (var span : spans(needed, blocked)) {
        int first = span.first();
        int last = span.last();
        if (first == last) {
          summary
              .append(" A bridge at station ")
              .append(first)
              .append(" needs at least two stations.");
        } else {
          beside(first, last)
              .ifPresent(neighbors ->
                  trial.review(candidate(host, type, cells, first, last, neighbors), bridgeType));
        }
      }
    } catch (Refusal refused) {
      summary
          .append(" Cannot propose bridge ")
          .append(type.text())
          .append(". ")
          .append(refused.getMessage());
    }
  }

  /// A layout refusal belongs to this stretch. Continue checking the next one.
  private void place(BridgeProposal candidate, StructureType type) {
    try {
      var trial = candidate.settle(problem, target, type);
      var answer = trial.answer();
      if (!trial.designOnly().isEmpty()) {
        summary
            .append(" The support check at stations ")
            .append(candidate.line().first())
            .append(" to ")
            .append(candidate.line().last())
            .append(" is provisional. It uses only the design of ")
            .append(String.join(", ", trial.designOnly().stream().map(Name::text).toList()))
            .append(". The bridge's own solve may move the supports or reach a different answer.");
      }
      candidate
          .offer(problem, target, answer, summary)
          .ifPresent(edit -> {
            edits.add(edit);
            offered.set(candidate.line().first(), candidate.line().last() + 1);
            trialDeck = candidate.carriedCells();
          });
    } catch (Refusal refused) {
      summary
          .append(" Cannot propose bridge ")
          .append(type.name().text())
          .append(" at stations ")
          .append(candidate.line().first())
          .append(" to ")
          .append(candidate.line().last())
          .append(". ")
          .append(refused.getMessage());
    }
  }

  /// Use the same inclusive ends for repair advice and for a new support trial.
  private List<BridgeAdvice.Span> spans(BitSet needed, BitSet blocked) {
    var spans = new ArrayList<BridgeAdvice.Span>();
    for (int start = needed.nextSetBit(0); start >= 0; start = needed.nextSetBit(start + 1)) {
      int end = needed.nextClearBit(start) - 1;
      // Two stretches sharing one bank must take it only once. Its pin remains in the formation.
      while (bank(end + 1, blocked) && needed.get(end + 2)) {
        end = needed.nextClearBit(end + 2) - 1;
      }
      int first = bank(start - 1, blocked) ? start - 1 : start;
      int last = bank(end + 1, blocked) ? end + 1 : end;
      spans.add(new BridgeAdvice.Span(first, last));
      start = end;
    }
    return spans;
  }

  /// Include a standing station for the abutment, without extending into another carrier.
  private boolean bank(int station, BitSet blocked) {
    return station >= 0
        && station < Objects.requireNonNull(deck).stations().size()
        && ground.support(station) == 0
        && !Objects.requireNonNull(deck).widerAt(station)
        && !blocked.get(station);
  }

  private BridgeProposal candidate(
      Host host, Name type, Set<Position> cells, int first, int last, Neighborhood neighbors) {
    var active = Objects.requireNonNull(deck);
    var whole = host.line();
    var line =
        new StructureLine(
            whole.corners(),
            whole.radii(),
            whole.line(),
            whole.stations(),
            first,
            last,
            whole.source());
    var below = new ArrayList<Supports.Below>();
    var design = new LinkedHashMap<Name, TypeSupports.Supply>();
    var bridges = new LinkedHashSet<>(observedBridges);
    bridges.addAll(neighbors.builders());
    for (var crossing : lowerRoads) {
      int at = crossing.upperStations().nextSetBit(first);
      if (at >= 0 && at <= last) {
        var peer = crossing.lower();
        design.put(peer.name(), supplies.computeIfAbsent(peer.name(), this::supply));
        // A carried bridge is a known builder here. Only the road supplies a crossing surface.
        for (var row : problem.incoming(BridgeCover.link(peer))) {
          bridges.add(row.name());
        }
        below.add(
            surfaces.computeIfAbsent(
                peer.name(),
                name ->
                    new Supports.Below(
                        name, Supports.Below.Kind.ROADWAY, Host.read(problem, peer).surface())));
      }
    }
    boolean water = false;
    for (int i = first; i <= last; i++) {
      water |= ground.support(i) == 2;
    }
    return new BridgeProposal(
        active.name(),
        type,
        line,
        TypeDeck.carried(host.width(), 1),
        cells,
        List.copyOf(below),
        design,
        neighbors.beside(),
        bridges,
        BridgeProposal.grade(active, first, last),
        water);
  }

  /// The peer has no solved file here. Reserve the full written band as well as the tapered
  /// columns, including raised strips and steps. The kit, ground returns and clearances are
  /// unknown. The trial uses the capture for any cells outside the supplied footprint.
  private TypeSupports.Supply supply(Name name) {
    var peer = peers.stream().filter(road -> road.name().equals(name)).findFirst().orElseThrow();
    var taken = new LinkedHashSet<Position>();
    reserve(taken, peer.fullColumns());
    if (peer.columns() != peer.fullColumns()) {
      reserve(taken, peer.columns());
    }
    return new TypeSupports.Supply(taken, Map.of());
  }

  private static void reserve(Set<Position> taken, List<RoadDeck.Column> columns) {
    for (var column : columns) {
      var at = column.at();
      for (long y = at.y(); y <= column.top(); y++) {
        taken.add(new Position(at.x(), y, at.z()));
      }
    }
  }

  /// Keep the builder list local to the stretch. Only the greater neighbors become dependencies.
  private record Neighborhood(Map<String, Name> greater, Set<Name> builders) {
    List<Name> beside() {
      return List.copyOf(greater.values());
    }
  }

  /// Use the written decks, including losses at a merge. Built blocks belong to the support trial
  /// and cannot establish a permanent relationship between these proposals.
  private Optional<Neighborhood> beside(int first, int last) {
    var active = Objects.requireNonNull(deck);
    var stretch = new HashMap<Position, Integer>();
    for (var column : active.fullColumns()) {
      if (column.station() >= first && column.station() <= last) {
        stretch.put(column.at(), column.station());
      }
    }

    var neighbors = new Neighborhood(new TreeMap<>(), new LinkedHashSet<>());
    for (var peer : peers) {
      var here = new BitSet();
      var there = new BitSet();
      for (var column : peer.fullColumns()) {
        markContact(stretch, column.at(), column.station(), here, there);
        for (var side : JunctionOutline.sides(column.at())) {
          markContact(stretch, side, column.station(), here, there);
        }
      }
      if (!there.isEmpty() && !neighbor(peer, here, there, first, last, neighbors)) {
        return Optional.empty();
      }
    }
    return Optional.of(neighbors);
  }

  private static void markContact(
      Map<Position, Integer> stretch, Position at, int station, BitSet here, BitSet there) {
    var own = stretch.get(at);
    if (own != null) {
      here.set(own);
      there.set(station);
    }
  }

  /// Only a greater bridge belongs in beside. The support trial still recognizes every written
  /// neighbor as a builder, including a lesser one already on the assembly.
  private boolean neighbor(
      RoadDeck peer, BitSet here, BitSet there, int first, int last, Neighborhood neighbors) {
    var active = Objects.requireNonNull(deck);
    int order = BridgeOrder.compare(active, here, peer, there);
    var host = problem.peer(new Name("road"), peer.name()).orElseThrow();
    var covered = new BitSet();
    boolean written = false;
    for (var row : references.carriers(host)) {
      if (BridgeCover.removed(row)) {
        continue;
      }
      try {
        var line = CarrierLine.read(problem, host, row.name(), row.written());
        covered.set(line.first(), line.last() + 1);
        int at = there.nextSetBit(line.first());
        if (at >= 0 && at <= line.last()) {
          written = true;
          neighbors.builders().add(row.name());
          if (order < 0) {
            neighbors.greater().put(row.name().text(), row.name());
          }
        }
      } catch (Refusal refused) {
        return defer(
            first,
            last,
            "Check neighboring bridge " + row.name().text() + ". " + refused.getMessage());
      }
    }

    if (order > 0) {
      return true;
    }
    // A through crossing has no shared approach to build first. Keep written carriers in the
    // support check, and still let the trial reject any unknown blocks under the deck.
    if (!written && BridgeOrder.perpendicularCrossing(active, here, peer, there, first, last)) {
      return true;
    }
    boolean missing = needsBridge(peer, there, covered);
    if (order == 0 && (written || missing)) {
      return defer(
          first,
          last,
          "The bridge order with "
              + peer.name().text()
              + " is unclear. Set the road ranks or write the bridges and beside by hand.");
    }
    if (missing) {
      return defer(
          first,
          last,
          "Write the adjoining bridge on "
              + peer.name().text()
              + " first, then solve this road again.");
    }
    return true;
  }

  /// A standing bank belongs to the same proposal as its adjacent hanging run. A run already
  /// covered by a written carrier will not acquire a new bank in a later road solve.
  private boolean needsBridge(RoadDeck peer, BitSet shared, BitSet covered) {
    var winning = meetings.winningStations(peer);
    if (winning.isEmpty()) {
      return false;
    }
    var checked = new BitSet();
    for (int at = shared.nextSetBit(0); at >= 0; at = shared.nextSetBit(at + 1)) {
      if (covered.get(at) || checked.get(at)) {
        continue;
      }
      int support = ground.peerSupport(peer.stations().get(at));
      if (support == 1 || support == 2) {
        if (ownsRun(peer, at, covered, winning, checked)) {
          return true;
        }
      } else if (support == 0
          && (ownsRun(peer, at - 1, covered, winning, checked)
              || ownsRun(peer, at + 1, covered, winning, checked))) {
        return true;
      }
    }
    return false;
  }

  /// A losing station can belong to a run with winners elsewhere. Check each run once, stopping at
  /// a bank or a written carrier.
  private boolean ownsRun(
      RoadDeck peer, int station, BitSet covered, BitSet winning, BitSet checked) {
    if (station < 0 || checked.get(station) || !hanging(peer, station, covered)) {
      return false;
    }
    int first = station;
    while (hanging(peer, first - 1, covered)) {
      first--;
    }
    int end = station + 1;
    while (hanging(peer, end, covered)) {
      end++;
    }
    checked.set(first, end);
    int winner = winning.nextSetBit(first);
    return winner >= 0 && winner < end;
  }

  private boolean hanging(RoadDeck peer, int station, BitSet covered) {
    if (station < 0 || station >= peer.stations().size() || covered.get(station)) {
      return false;
    }
    int support = ground.peerSupport(peer.stations().get(station));
    return support == 1 || support == 2;
  }

  private boolean defer(int first, int last, String advice) {
    summary
        .append(" Cannot propose a bridge at stations ")
        .append(first)
        .append(" to ")
        .append(last)
        .append(". ")
        .append(advice);
    return false;
  }
}
