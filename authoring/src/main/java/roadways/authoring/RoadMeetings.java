package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// The settled road and the member-only decks visible to an independent check. Peer files,
/// including kits, never enter the calculation.
record RoadMeetings(
    @Nullable RoadDeck deck, List<RoadDeck> others, Map<Name, JunctionOutline> junctions) {
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");
  private static final Name LINE = new Name("line");
  private static final Name JUNCTION_TYPE = new Name("junction_type");

  RoadMeetings {
    junctions = Collections.unmodifiableMap(new LinkedHashMap<>(junctions));
  }

  RoadMeetings(@Nullable RoadDeck deck, List<RoadDeck> others) {
    this(deck, others, Map.of());
  }

  /// The active junctions, including the target when this is a junction solve.
  Set<Name> activeJunctions() {
    return junctions.keySet();
  }

  /// A junction has no road stations. Its actual outline selects every historical elevation in the
  /// corresponding horizontal columns, including raised layers and vegetation clears.
  Set<Position> junctionColumns(Name target) {
    var outline = junctions.get(target);
    if (outline == null) {
      return Set.of();
    }
    var columns = new LinkedHashSet<Position>();
    outline.columns().forEach(column -> columns.add(GroundWire.column(column.at())));
    return Collections.unmodifiableSet(columns);
  }

  record Decision(Name winner, boolean crossed) {}

  /// A tentative point has the same strip ordering and walk rules as a laid deck.
  interface Surface {
    Name name();

    long rank();

    List<RoadDeck.Strip> strips();

    Set<WalkRules.End> ends();

    /// A single point has no fitted merge lead.
    default boolean slantedLead(Position at) {
      return false;
    }
  }

  /// A member-only drawing can show a single gap. Stacked alternatives have no unique reference.
  record Contact(Surface deck, Column column) {}

  /// Keep the winning road and its deck height alongside the mark, whose lower end can be raised.
  record Meeting(
      OverlayColumn mark, Name peer, long base, long height, long separation, boolean joins) {
    String outcome() {
      if (mark.style() == OverlayStyle.WARNING) {
        return "clash";
      }
      return joins ? "join" : "pass over";
    }
  }

  static Optional<Meeting> contact(
      Surface draft,
      Column column,
      List<Contact> peers,
      int clearance,
      Function<Position, List<Contact>> nearby) {
    if (peers.isEmpty()) {
      return Optional.empty();
    }
    var candidates = new ArrayList<Candidate>();
    long base = peers.getFirst().column().at().y();
    for (var peer : peers) {
      if (peer.column().at().y() != base) {
        return Optional.empty();
      }
      candidates.add(new Candidate(peer.deck(), peer.column()));
    }

    var other = winner(candidates);
    var own = new Candidate(draft, column);
    candidates.add(own);
    var lower = own.height() <= base ? own : other;
    var upper = lower == own ? other : own;
    long first = lower.height();
    if (upper.height() - lower.height() > 1) {
      first = contactTop(lower, nearby, clearance);
      if (first != lower.top()) {
        var stepped =
            new Candidate(
                lower.owner(), lower.deck(), lower.at(), lower.use(), first, lower.priority());
        candidates.set(candidates.indexOf(lower), stepped);
        if (lower == own) {
          own = stepped;
        }
      }
    }
    var style = OverlayStyle.GUIDE;
    try {
      decide(own, candidates, clearance);
    } catch (Refusal conflict) {
      style = OverlayStyle.WARNING;
    }

    long last = upper.height();
    var mark =
        new OverlayColumn(
            own.at().x(), own.at().z(), Math.min(first, last), Math.max(first, last), style);
    return Optional.of(
        new Meeting(mark, other.owner(), base, own.height(), last - first, joins(lower, upper)));
  }

  /// A seam step can only depend on the winning walks at this column and its four faces.
  private static long contactTop(
      Candidate lower, Function<Position, List<Contact>> nearby, int clearance) {
    if (lower.use() != Use.WALK) {
      return lower.top();
    }
    var center = plan(lower.at());
    var walks = new ArrayList<WalkRules.Walk>();
    var faces = new ArrayList<>(RoadLanes.neighbors(center));
    faces.add(center);
    for (var face : faces) {
      var contacts = nearby.apply(face);
      var group = contacts.stream().map(c -> new Candidate(c.deck(), c.column())).toList();
      for (var contact : contacts) {
        var column = contact.column();
        if (column.strip().use() == Use.WALK
            && wins(new Candidate(contact.deck(), column), group)) {
          walks.add(walk(contact.deck(), column, group, clearance));
        }
      }
    }
    var steps = WalkRules.steps(walks).getOrDefault(lower.owner(), Map.of());
    return steps.containsKey(lower.at()) ? Math.addExact(lower.top(), 1) : lower.top();
  }

  /// A winning drive, or the walking surface of a road without driving lanes.
  record Clearance(Name road, Use use) {
    String surface() {
      return use == Use.DRIVE ? "lane" : "walk";
    }
  }

  /// A junction uses its source road to distinguish a walk-only arm from a sidewalk. Its name and
  /// final layers come from the outline, including changes that replaced an original strip.
  private record Candidate(Name owner, Surface deck, Position at, Use use, long top, int priority) {
    Candidate(Surface deck, Column column) {
      this(
          deck.name(),
          deck,
          column.at(),
          column.strip().use(),
          column.top(),
          column.strip().priority());
    }

    Candidate(Name owner, JunctionOutline.Column column) {
      this(
          owner,
          column.road(),
          column.at(),
          column.strip().use(),
          column.top(),
          column.strip().priority());
    }

    boolean needsClearance() {
      return use == Use.DRIVE
          || use == Use.WALK && deck.strips().stream().noneMatch(strip -> strip.use() == Use.DRIVE);
    }

    long height() {
      return at.y();
    }
  }

  private static final Comparator<Candidate> STRENGTH =
      Comparator.comparingInt(Candidate::priority)
          .thenComparing(Comparator.comparingLong((Candidate c) -> c.deck.rank()).reversed())
          .thenComparing(c -> c.deck.name().text());

  /// Validate neighbors with the same member and assembly rules as the target. Only an unreadable
  /// neighbor is skipped. A conflict between readable roads must reach the solver.
  static RoadMeetings read(
      Problem problem, @Nullable RoadDeck bare, List<Element> types, int clearance) {
    return read(problem, bare, types, clearance, () -> false);
  }

  static RoadMeetings read(
      Problem problem,
      @Nullable RoadDeck bare,
      List<Element> types,
      int clearance,
      BooleanSupplier cancelled) {
    return read(
        problem,
        bare,
        types,
        clearance,
        null,
        cancelled,
        RoadPeers.nearby(problem, false, cancelled));
  }

  /// A junction has its own surface, so its target is never included as a road deck.
  static RoadMeetings readJunction(Problem problem, List<Element> types, int clearance) {
    return readJunction(problem, types, clearance, () -> false);
  }

  static RoadMeetings readJunction(
      Problem problem, List<Element> types, int clearance, BooleanSupplier cancelled) {
    return read(
        problem,
        null,
        types,
        clearance,
        problem.element(),
        cancelled,
        RoadPeers.nearby(problem, true, cancelled));
  }

  static RoadMeetings read(
      Problem problem,
      @Nullable RoadDeck bare,
      List<Element> types,
      int clearance,
      @Nullable Element junction,
      BooleanSupplier cancelled,
      RoadPeers.Neighborhood neighbors) {
    var roads = roads(problem, bare, types, neighbors, junction);
    var outlines = outlines(problem, roads, junction, neighbors, cancelled);
    JunctionOutline.validate(
        problem.element().name(),
        roads.target(),
        roads.peers(),
        outlines,
        neighbors.faces(),
        clearance,
        cancelled);
    return settle(roads, outlines, clearance, problem);
  }

  /// Build the full bare index once per layout. A continuation used only for its written end
  /// supplies strips and a footprint but has no vote of its own.
  record Roads(
      @Nullable RoadDeck target,
      List<RoadDeck> peers,
      RoadTapers tapers,
      Map<Name, Refusal> failures) {}

  static Roads roads(
      Problem problem,
      @Nullable RoadDeck bare,
      List<Element> types,
      RoadPeers.Neighborhood neighbors) {
    return roads(problem, bare, types, neighbors, null);
  }

  private static Roads roads(
      Problem problem,
      @Nullable RoadDeck bare,
      List<Element> types,
      RoadPeers.Neighborhood neighbors,
      @Nullable Element junction) {
    var byName = new HashMap<Name, Element>();
    for (Element type : types) {
      byName.put(type.name(), type);
    }
    var others = new ArrayList<RoadDeck>();
    var failures = new LinkedHashMap<Name, Refusal>();
    var arms =
        junction != null && !JunctionSpec.removed(junction)
            ? JunctionSpec.roads(junction)
            : List.<Name>of();
    for (Element peer : neighbors.inputs()) {
      var deck =
          deck(problem, peer, byName, failures, arms.contains(peer.name()) ? junction : null);
      if (deck != null) {
        others.add(deck);
      }
    }
    return taper(bare, others, neighbors.ends(), failures);
  }

  static @Nullable RoadDeck deck(Problem problem, Element peer, Map<Name, Element> types) {
    return deck(problem, peer, types, new LinkedHashMap<>(), null);
  }

  private static @Nullable RoadDeck deck(
      Problem problem,
      Element peer,
      Map<Name, Element> types,
      Map<Name, Refusal> failures,
      @Nullable Element heightOwner) {
    try {
      if (peer.has(REMOVE) && peer.choice(REMOVE) == 1) {
        return null;
      }
      Element type = types.get(peer.element(TYPE));
      return type == null ? null : RoadSolver.deck(peer, type, problem.bounds(), heightOwner);
    } catch (Refusal invalid) {
      failures.put(peer.name(), invalid);
      return null;
    } catch (IllegalArgumentException | IllegalStateException | ArithmeticException bad) {
      // The peer's own solve reports its member and place. Its invalid deck has no vote.
      return null;
    }
  }

  /// Fit the named arms before checking any contact with other roads or junctions.
  static Map<Name, JunctionOutline> outlines(
      Problem problem,
      Roads roads,
      @Nullable Element junction,
      RoadPeers.Neighborhood neighbors,
      BooleanSupplier cancelled) {
    var typesOfJunctions = problem.peers(JUNCTION_TYPE);
    var junctions = new ArrayList<>(neighbors.junctions());
    if (junction != null) {
      junctions.add(junction);
    }
    var specs = new ArrayList<JunctionSpec>();
    for (var peer : junctions) {
      if (!JunctionSpec.removed(peer)) {
        specs.add(
            JunctionSpec.read(
                peer,
                typesOfJunctions,
                problem.bounds(),
                () -> problem.element().setting(new Name("drive_on")).choiceOrDefault(),
                peer == junction ? peer : null));
      }
    }
    var active = new ArrayList<>(roads.peers());
    if (roads.target() != null) {
      active.add(roads.target());
    }
    var result = new LinkedHashMap<Name, JunctionOutline>();
    for (var spec : specs.stream().sorted(Comparator.comparing(s -> s.name().text())).toList()) {
      var outline =
          JunctionOutline.design(
              spec,
              active,
              roads.failures(),
              problem.bounds(),
              cancelled,
              trial -> checkTrial(problem, roads, neighbors, junction, spec, trial, cancelled));
      result.put(spec.name(), outline);
    }
    return result;
  }

  /// Ask at the proposed footprint, since a move may reach a road or meeting outside the original
  /// neighborhood. Trial peers use the ordinary fit without suggesting further moves.
  private static void checkTrial(
      Problem problem,
      Roads roads,
      RoadPeers.Neighborhood neighbors,
      @Nullable Element junction,
      JunctionSpec spec,
      JunctionOutline trial,
      BooleanSupplier cancelled) {
    var cells = new LinkedHashSet<Position>();
    for (var column : trial.columns()) {
      cells.add(column.at());
      cells.addAll(JunctionOutline.sides(column.at()));
    }
    boolean target = problem.element().name().equals(spec.name());
    var nearby = RoadPeers.atClears(problem, roads.target() == null, cells, neighbors);
    var types = problem.peers(new Name("road_type"));
    var layout = roads(problem, roads.target(), types, nearby, junction);
    var active = new ArrayList<>(layout.peers());
    if (layout.target() != null) {
      active.add(layout.target());
    }
    var outlines = new LinkedHashMap<Name, JunctionOutline>();
    var moved =
        new JunctionSpec(spec.name(), trial.center(), spec.roads(), spec.corner(), spec.style());
    var fitted = JunctionOutline.fit(moved, active, problem.bounds(), cancelled);
    outlines.put(spec.name(), fitted);
    var peers = new ArrayList<>(nearby.junctions());
    // Peer queries omit the active target, which can itself occupy the proposed crossing.
    if (junction != null && !target) {
      peers.add(junction);
    }
    for (var peer : peers) {
      if (!peer.name().equals(spec.name()) && !JunctionSpec.removed(peer)) {
        var other =
            JunctionSpec.read(
                peer,
                problem.peers(JUNCTION_TYPE),
                problem.bounds(),
                () -> problem.element().setting(new Name("drive_on")).choiceOrDefault(),
                peer == junction ? peer : null);
        outlines.put(other.name(), JunctionOutline.fit(other, active, problem.bounds(), cancelled));
      }
    }
    int clearance = Math.toIntExact(RoadCheck.clearance(problem));
    JunctionOutline.validate(
        spec.name(),
        layout.target(),
        layout.peers(),
        outlines,
        nearby.faces(),
        clearance,
        cancelled);
    var limit = new JunctionLimit(spec.name(), fitted.center(), cancelled);
    if (target) {
      var placement = JunctionSurface.paint(problem.element(), fitted, types, cancelled);
      var meetings = new RoadMeetings(null, layout.peers(), outlines);
      JunctionFit.check(problem, meetings, placement, clearance, cancelled);
      var type =
          JunctionSpec.type(problem.element(), problem.peers(JUNCTION_TYPE), problem.bounds());
      var history =
          RoadHistory.openJunction(
              problem, problem.named(type.name()), NaturalGround.vegetation(), fitted);
      history.peerGround().checkJunction(placement.columns(), limit);
      var handover =
          history.meetings(meetings, types, clearance, placement.fittings().keySet(), cancelled);
      new RoadChanges(problem, history, placement, handover, new Name("at"))
          .checkJunctionRoom(clearance, limit);
    } else {
      RoadGround.checkPeerJunction(problem, fitted, clearance, limit);
    }
  }

  /// Read all terminal directions before clipping any road. In particular, a third road crossing
  /// the taper must see its actual columns and strips on every solve.
  static RoadMeetings join(@Nullable RoadDeck bare, List<RoadDeck> peers, int clearance) {
    return settle(taper(bare, peers, List.of(), new LinkedHashMap<>()), Map.of(), clearance, null);
  }

  private static Roads taper(
      @Nullable RoadDeck bare,
      List<RoadDeck> peers,
      List<Element> ends,
      Map<Name, Refusal> failures) {
    var bareOnly = new java.util.HashSet<Name>();
    ends.forEach(e -> bareOnly.add(e.name()));
    var tapers = new RoadTapers(bare, peers);
    RoadDeck target = bare == null ? null : tapers.apply(bare);
    var others = new ArrayList<RoadDeck>();
    for (RoadDeck peer : peers) {
      if (!bareOnly.contains(peer.name()) && (bare == null || !peer.name().equals(bare.name()))) {
        try {
          others.add(tapers.apply(peer));
        } catch (Refusal invalid) {
          failures.put(peer.name(), invalid);
        }
      }
    }
    return new Roads(target, List.copyOf(others), tapers, failures);
  }

  private static RoadMeetings settle(
      Roads roads, Map<Name, JunctionOutline> outlines, int clearance, @Nullable Problem problem) {
    var target = roads.target();
    var others = new ArrayList<>(roads.peers());
    var steps = meetingSteps(target, others, outlines, clearance, problem);
    if (target != null) {
      target = target.withWalkSteps(steps.getOrDefault(target.name(), Map.of()));
    }
    others.replaceAll(peer -> peer.withWalkSteps(steps.getOrDefault(peer.name(), Map.of())));
    var settled =
        target == null ? null : target.settled(settle(target, others, outlines, clearance));
    return new RoadMeetings(settled, List.copyOf(others), outlines);
  }

  /// A kit may rule out a tentative step. Resolve only the local paint and the already verified
  /// peer surfaces. Keep the full reservation for a peer with no known paint.
  RoadMeetings painted(
      Element road, Element type, RoadHistory history, List<Element> types, List<Element> roads) {
    var local = deck;
    if (local != null && !local.walkSteps().isEmpty()) {
      var states = new LinkedHashMap<Position, BlockState>();
      for (var cell : RoadSurface.paint(road, type, local)) {
        states.put(cell.at(), cell.block());
      }
      local = local.validSteps(states);
    }
    if (others.stream().allMatch(peer -> peer.walkSteps().isEmpty())) {
      return new RoadMeetings(local, others, junctions);
    }

    var names = new LinkedHashSet<Name>();
    others.forEach(peer -> names.add(peer.name()));
    var surfaces = history.surfaces(names, types, roads);
    var peers = others.stream().map(peer -> peer.validSteps(surfaces.get(peer.name()))).toList();
    return new RoadMeetings(local, peers, junctions);
  }

  /// Find the winning walks on both sides of every face before changing any top. Include peers so
  /// coverage and railings see the same steps as the builder.
  private static Map<Name, Map<Position, List<Position>>> meetingSteps(
      @Nullable RoadDeck target,
      List<RoadDeck> others,
      Map<Name, JunctionOutline> outlines,
      int clearance,
      @Nullable Problem problem) {
    var roads = new ArrayList<>(others);
    if (target != null) {
      roads.add(target);
    }
    if (roads.stream()
            .filter(road -> road.strips().stream().anyMatch(s -> s.use() == Use.WALK))
            .limit(2)
            .count()
        < 2) {
      return Map.of();
    }
    var groups = new LinkedHashMap<Position, List<Candidate>>();
    for (var road : roads) {
      for (var column : road.columns()) {
        if (junctionAt(outlines, column.at()) == null) {
          groups
              .computeIfAbsent(plan(column.at()), _ -> new ArrayList<>())
              .add(new Candidate(road, column));
        }
      }
    }
    var walks = new ArrayList<WalkRules.Walk>();
    for (var road : roads) {
      for (var column : road.columns()) {
        if (column.strip().use() == Use.WALK
            && junctionAt(outlines, column.at()) == null
            && wins(
                new Candidate(road, column),
                Objects.requireNonNull(groups.get(plan(column.at()))))) {
          walks.add(
              walk(road, column, Objects.requireNonNull(groups.get(plan(column.at()))), clearance));
        }
      }
    }
    var candidates = WalkRules.steps(walks);
    // Only the owner can establish whether its own earthwork can cut the added headroom.
    if (target != null && candidates.containsKey(target.name())) {
      var local = candidates.get(target.name());
      local.keySet().removeIf(base -> !WalkRules.room(problem, base, 1, clearance));
    }
    return candidates;
  }

  private static WalkRules.Walk walk(
      Surface road, Column column, List<Candidate> group, int clearance) {
    boolean adjustable =
        column.strip().adjustable()
            && column.step().isEmpty()
            && roomForStep(column, group, clearance);
    return new WalkRules.Walk(
        road.name(), column.at(), column.top(), column.strip().actual(), adjustable, road.ends());
  }

  /// Leave the written surface if an overhead deck needs all the clear space.
  private static boolean roomForStep(Column low, List<Candidate> nearby, int clearance) {
    long end = WalkRules.clearanceEnd(low.at(), 1, clearance);
    for (var other : nearby) {
      if (other.height() > low.at().y() + 1 && other.height() <= end) {
        return false;
      }
    }
    return true;
  }

  /// Match the exact deck height. A road passing above or below the outline keeps its own column.
  private static @Nullable Name junctionAt(Map<Name, JunctionOutline> outlines, Position at) {
    for (var outline : outlines.values()) {
      if (outline.owns(at)) {
        return outline.name();
      }
    }
    return null;
  }

  /// A road can move away from a column it still keeps in trust. Elect the current winner there
  /// from all active members, including heights that no longer meet the target's new line.
  Map<Position, Name> coverage(
      Set<Position> positions, int clearance, Map<Position, Clearance> clearances) {
    var plans = new java.util.HashSet<Position>();
    positions.forEach(at -> plans.add(plan(at)));
    var candidates = candidates(plans);
    var result = new HashMap<Position, Name>();
    for (var at : positions) {
      var column = candidates.get(plan(at));
      if (column == null) {
        continue;
      }
      for (var candidate : List.copyOf(column)) {
        if (at.y() < candidate.height() || at.y() > candidate.top() + clearance) {
          continue;
        }
        var decision = decide(candidate, column, clearance);
        if (candidate.owner().equals(decision.winner())) {
          if (at.y() <= candidate.top()) {
            result.put(at, decision.winner());
          } else if (candidate.needsClearance()) {
            clearances.put(at, new Clearance(decision.winner(), candidate.use()));
          }
        }
      }
    }
    return result;
  }

  /// Peer decks retain their full bands. Reuse the meeting election to find which stations actually
  /// have a winning column, including columns away from the target's contact.
  BitSet winningStations(RoadDeck peer) {
    var plans = new LinkedHashSet<Position>();
    for (var column : peer.columns()) {
      plans.add(plan(column.at()));
    }
    var groups = candidates(plans);
    var winning = new BitSet();
    for (var column : peer.columns()) {
      var group = groups.get(plan(column.at()));
      if (group != null
          && junctionAt(junctions, column.at()) == null
          && wins(new Candidate(peer, column), group)) {
        winning.set(column.station());
      }
    }
    return winning;
  }

  /// Index only the current layers. A replaced curb can be lower than a former sidewalk at the same
  /// plan position, and a rounded corner may have no original road underneath it.
  private Map<Position, List<Candidate>> candidates(Set<Position> plans) {
    var result = new LinkedHashMap<Position, List<Candidate>>();
    for (var peer : others) {
      index(peer, plans, result);
    }
    if (deck != null) {
      index(deck, plans, result);
    }
    for (var outline : junctions.values()) {
      for (var column : outline.columns()) {
        var key = plan(column.at());
        if (plans.contains(key)) {
          result
              .computeIfAbsent(key, _ -> new ArrayList<>())
              .add(new Candidate(outline.name(), column));
        }
      }
    }
    return result;
  }

  private void index(
      RoadDeck deck, Set<Position> plans, Map<Position, List<Candidate>> candidates) {
    for (var column : deck.columns()) {
      Position plan = plan(column.at());
      if (plans.contains(plan) && junctionAt(junctions, column.at()) == null) {
        candidates.computeIfAbsent(plan, _ -> new ArrayList<>()).add(new Candidate(deck, column));
      }
    }
  }

  /// A road's occupied columns and the vegetation touching its required clearance.
  record VegetationRoom(Set<Position> columns, List<Position> triggers) {
    boolean owns(Position at) {
      return columns.contains(plan(at));
    }
  }

  /// Find every winning room that might require the same removals as this road. Restrict the
  /// election to the affected columns so a separate conflict elsewhere stays with its participants.
  Map<Name, VegetationRoom> vegetationRooms(List<Position> vegetation, int clearance) {
    var affected = new HashMap<Position, List<Position>>();
    for (var at : vegetation) {
      affected.computeIfAbsent(plan(at), _ -> new ArrayList<>()).add(at);
    }
    var nearby = candidates(affected.keySet());
    var rooms = new LinkedHashMap<Name, VegetationRoom>();
    nearby.forEach((key, candidates) -> {
      for (var candidate : candidates) {
        if (wins(candidate, candidates)) {
          var room =
              rooms.computeIfAbsent(
                  candidate.owner(),
                  _ -> new VegetationRoom(new LinkedHashSet<>(), new ArrayList<>()));
          room.columns().add(key);
          for (var at : Objects.requireNonNull(affected.get(key))) {
            if (at.y() >= candidate.height() && at.y() <= candidate.top() + clearance) {
              room.triggers().add(at);
            }
          }
        }
      }
    });
    return rooms;
  }

  /// A shared face needs both meeting decks and reachable finished layers.
  record Face(long base, long top, boolean slantedLead) {
    Face(long base, long top) {
      this(base, top, false);
    }

    boolean meets(Column column) {
      return Math.abs(base - column.at().y()) <= 1 && Math.abs(top - column.top()) <= 1;
    }
  }

  /// For an opening, a losing deck cannot make up the height difference to the next road. Index all
  /// winning heights once, including a junction's replacement columns.
  Map<Position, List<Face>> winningFaces() {
    var plans = new LinkedHashSet<Position>();
    for (var peer : others) {
      for (var column : peer.columns()) {
        plans.add(plan(column.at()));
      }
    }
    if (deck != null) {
      deck.columns().forEach(column -> plans.add(plan(column.at())));
    }
    for (var outline : junctions.values()) {
      outline.columns().forEach(column -> plans.add(plan(column.at())));
    }
    var result = new LinkedHashMap<Position, List<Face>>();
    candidates(plans)
        .forEach((key, group) -> {
          for (var candidate : group) {
            if (wins(candidate, group)) {
              result
                  .computeIfAbsent(key, _ -> new ArrayList<>())
                  .add(
                      new Face(
                          candidate.height(), candidate.top(), candidate.deck().slantedLead(key)));
            }
          }
        });
    return result;
  }

  /// Only a winning deck can require clearance or reserve a block in the meeting.
  private static boolean wins(Candidate candidate, List<Candidate> candidates) {
    for (var other : candidates) {
      if (Math.abs(candidate.height() - other.height()) <= 1
          && STRENGTH.compare(other, candidate) < 0) {
        return false;
      }
    }
    return true;
  }

  /// Index the target once. Keep only peer columns at the same plan positions. Resolve each group
  /// in the target's walked order, independently of the order in which peers were read.
  private static Map<Position, Decision> settle(
      RoadDeck target, List<RoadDeck> peers, Map<Name, JunctionOutline> outlines, int clearance) {
    if (clearance < 0 || clearance > 64) {
      throw new IllegalArgumentException("Set clear_over_road from 0 to 64 blocks.");
    }
    if (peers.isEmpty() && outlines.isEmpty()) {
      return Map.of();
    }
    var plan = new HashMap<Position, Column>();
    for (Column column : target.columns()) {
      plan.put(plan(column.at()), column);
    }
    var meetings = new HashMap<Position, List<Candidate>>();
    for (RoadDeck peer : peers) {
      if (peer.name().equals(target.name())) {
        continue;
      }
      for (Column column : peer.columns()) {
        Column own = plan.get(plan(column.at()));
        if (own != null && junctionAt(outlines, column.at()) == null) {
          meetings
              .computeIfAbsent(own.at(), _ -> new ArrayList<>())
              .add(new Candidate(peer, column));
        }
      }
    }

    var result = new HashMap<Position, Decision>();
    for (Column column : target.columns()) {
      var owner = junctionAt(outlines, column.at());
      if (owner != null) {
        result.put(column.at(), new Decision(owner, false));
        continue;
      }
      var candidates = meetings.get(column.at());
      if (candidates != null) {
        var own = new Candidate(target, column);
        candidates.add(own);
        result.put(column.at(), decide(own, candidates, clearance));
      }
    }
    return result;
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  /// Group consecutive deck heights and check the winning strips and steps. The survey and kit
  /// still have to determine railings. MeetingCheck checks their finished heights.
  private static Decision decide(Candidate own, List<Candidate> candidates, int clearance) {
    candidates.sort(
        Comparator.comparingLong(Candidate::height).thenComparing(c -> c.deck.name().text()));
    var groups = new ArrayList<List<Candidate>>();
    List<Candidate> joined = List.of();
    int start = 0;
    while (start < candidates.size()) {
      int end = start + 1;
      while (end < candidates.size() && joins(candidates.get(end - 1), candidates.get(end))) {
        end++;
      }
      var group = candidates.subList(start, end);
      if (group.contains(own)) {
        joined = group;
      } else {
        groups.add(group);
      }
      start = end;
    }

    if (!joins(joined.getFirst(), joined.getLast())) {
      throw conflict(own, joined.getFirst(), joined.getLast(), clearance, 0);
    }
    var winner = winner(joined);
    for (var other : groups) {
      if (other.getFirst().height() < own.height()) {
        checkPassage(own, other, joined, clearance);
      } else {
        checkPassage(own, joined, other, clearance);
      }
    }
    boolean crossed = joined.stream().anyMatch(c -> c != own && c.use() == Use.DRIVE);
    return new Decision(winner.owner(), crossed);
  }

  private static Candidate winner(List<Candidate> group) {
    return group.stream().min(STRENGTH).orElseThrow();
  }

  /// A chain elsewhere is judged by its own participants. Check the nearest deck heights first,
  /// then the clearance from the winning lower surface to the winning upper road's first block.
  private static void checkPassage(
      Candidate own, List<Candidate> below, List<Candidate> above, int clearance) {
    Candidate low = below.getLast();
    Candidate high = above.getFirst();
    if (high.height() - low.height() <= clearance) {
      long required = winner(below).top() + clearance + 1 - high.height();
      throw conflict(own, low, high, clearance, required);
    }
    if (!joins(below.getFirst(), low) || !joins(high, above.getLast())) {
      return;
    }

    low = winner(below);
    high = winner(above);
    long needed = low.top() + clearance + 1 - high.height();
    if (needed > 0) {
      String reason =
          "Road "
              + high.deck.name().text()
              + " needs room over "
              + low.deck.name().text()
              + " at "
              + Refusal.coordinates(own.at())
              + ". Raise "
              + high.deck.name().text()
              + " by "
              + distance(needed)
              + " to clear the lower road's top at "
              + low.top()
              + ".";
      throw new Refusal(new StopSubject(own.deck.name(), LINE), own.at(), reason);
    }
  }

  private static boolean joins(Candidate low, Candidate high) {
    return low.height() == high.height() || low.height() + 1 == high.height();
  }

  /// Give the shortest change toward a join and, for a clearance conflict, the change away.
  private static Refusal conflict(
      Candidate own, Candidate first, Candidate second, int clearance, long required) {
    Candidate low = first.height() < second.height() ? first : second;
    Candidate high = low == first ? second : first;
    long gap = high.height() - low.height();
    String a = low.deck.name().text();
    String b = high.deck.name().text();
    String reason =
        "Roads "
            + a
            + " and "
            + b
            + " are "
            + gap
            + " blocks apart at "
            + Refusal.coordinates(own.at())
            + ". Raise "
            + a
            + " or lower "
            + b
            + " by "
            + distance(gap - 1)
            + " to join.";
    if (gap <= clearance) {
      reason +=
          " To pass over, raise "
              + b
              + " or lower "
              + a
              + " by "
              + distance(Math.max(required, clearance + 1 - gap))
              + ".";
    } else {
      reason +=
          " The joining roads span both heights. Separate the decks or bring them to one height.";
    }
    return new Refusal(new StopSubject(own.deck.name(), LINE), own.at(), reason);
  }

  private static String distance(long blocks) {
    return blocks + (blocks == 1 ? " block" : " blocks");
  }
}
