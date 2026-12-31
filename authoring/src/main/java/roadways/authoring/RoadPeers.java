package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Ask about the subject, then about the faces its actual contacts require. Only a direct contact
/// can extend the work. A contender supplies its design and bare ends only.
final class RoadPeers {
  private static final Name ROAD = new Name("road");
  private static final Name LINE = new Name("line");
  private static final Name JUNCTION = new Name("junction");
  private final Problem problem;
  private final Element target;
  private final boolean junction;
  private final BooleanSupplier cancelled;
  private final Map<String, Element> roads = new LinkedHashMap<>();
  private final Map<String, Element> junctions = new TreeMap<>();
  private final Map<String, Element> ends = new TreeMap<>();
  private final Set<Name> queried = new LinkedHashSet<>();
  private final Set<Position> faces = new LinkedHashSet<>();

  private RoadPeers(Problem problem, boolean junction) {
    this(problem, junction, () -> false);
  }

  private RoadPeers(Problem problem, boolean junction, BooleanSupplier cancelled) {
    this.problem = problem;
    target = problem.element();
    this.junction = junction;
    this.cancelled = cancelled;
  }

  /// Bare end inputs help determine a taper but never enter an election. The scope is horizontal
  /// because a different deck height may still affect clearance.
  record Neighborhood(
      List<Element> roads,
      List<Element> junctions,
      List<Element> ends,
      @Nullable Set<Position> faces) {
    Neighborhood(List<Element> roads, List<Element> junctions) {
      this(roads, junctions, List.of(), null);
    }

    List<Element> inputs() {
      var result = new ArrayList<>(roads);
      result.addAll(ends);
      return result;
    }
  }

  static List<Element> read(Problem problem, boolean junction) {
    return nearby(problem, junction).inputs();
  }

  static List<Element> read(
      Problem problem, boolean junction, List<Position> previous, List<Name> participants) {
    return nearby(problem, junction, previous, participants).inputs();
  }

  static Neighborhood nearby(Problem problem, boolean junction) {
    return nearby(problem, junction, List.of(), List.of());
  }

  static Neighborhood nearby(Problem problem, boolean junction, BooleanSupplier cancelled) {
    return new RoadPeers(problem, junction, cancelled).select(List.of(), List.of(), null);
  }

  /// A spreading crown can reach another band. Ask just at its cells and reconstruct the contenders
  /// there, including named arms and bare continuations. Do not follow their routes.
  static Neighborhood atClears(
      Problem problem, boolean junction, Set<Position> cells, Neighborhood initial) {
    var lookup = new RoadPeers(problem, junction);
    var types = new LinkedHashMap<Name, Element>();
    problem.peers(new Name("road_type")).forEach(type -> types.put(type.name(), type));
    // A historical road added by name may never have supplied its ends. Resolve the actual
    // contenders first, then retain the earlier inputs without following distant keepers.
    var contacts = new LinkedHashSet<Position>();
    cells.forEach(at -> includeSides(at, contacts));
    lookup.askFaces(contacts, types);
    lookup.add(lookup.roads, initial.roads());
    lookup.add(lookup.junctions, initial.junctions());
    lookup.add(lookup.ends, initial.ends());
    lookup.roads.keySet().forEach(lookup.ends::remove);
    contacts.forEach(at -> lookup.faces.add(GroundWire.column(at)));
    return lookup.result();
  }

  /// Include former columns and name participants even when their new geometry is elsewhere. The
  /// Engine alone expands the questions by the registered reaches.
  static Neighborhood nearby(
      Problem problem, boolean junction, List<Position> previous, List<Name> participants) {
    return nearby(problem, junction, previous, participants, null, () -> false);
  }

  /// The current outline already supplies the target's faces, including during a relocation trial.
  /// Its location may differ from the original design's at.
  static Neighborhood nearby(
      Problem problem,
      boolean junction,
      List<Position> previous,
      List<Name> participants,
      @Nullable JunctionOutline outline,
      BooleanSupplier cancelled) {
    return new RoadPeers(problem, junction, cancelled).select(previous, participants, outline);
  }

  private Neighborhood select(
      List<Position> previous, List<Name> participants, @Nullable JunctionOutline outline) {
    var boxes = junction ? junctionBox(target) : segments(target.positions(LINE));
    if (outline != null) {
      boxes.clear();
      boxes.add(new Box(outline.center(), outline.center()));
    }
    includePrevious(previous, boxes);
    add(roads, problem.peersNear(ROAD, boxes));
    add(junctions, problem.peersNear(JUNCTION, boxes));
    var types = problem.peers(new Name("road_type"));
    var byName = new LinkedHashMap<Name, Element>();
    types.forEach(type -> byName.put(type.name(), type));
    var bare = junction || types.isEmpty() ? null : RoadMeetings.deck(problem, target, byName);
    if (bare != null) {
      directContacts(bare, byName);
    }
    // A moved keeper still needs its current outline, even when all its arms moved with it.
    addNamed(junctions, JUNCTION, participants);
    if (junction && !JunctionSpec.removed(target)) {
      includeArms(target);
    }
    junctions.values().forEach(this::includeArms);
    askEnds();
    contactFaces(bare, types, byName, outline);
    addNamed(roads, ROAD, participants);
    roads.keySet().forEach(ends::remove);
    return result();
  }

  /// An election considers all layers at a column. Ask for its full height once so a new step or
  /// raised strip in the saved footprint cannot change the question on an identical solve.
  private void includePrevious(List<Position> previous, List<Box> boxes) {
    if (previous.isEmpty()) {
      return;
    }
    var bounds = problem.bounds();
    var columns = new HashSet<Position>();
    for (var at : previous) {
      var column = GroundWire.column(at);
      if (columns.add(column)) {
        var low = new Position(at.x(), bounds.min().y(), at.z());
        var high = new Position(at.x(), bounds.max().y(), at.z());
        boxes.add(new Box(low, high));
        faces.add(column);
        faces.addAll(RoadLanes.neighbors(at));
      }
      if (at.y() < bounds.min().y() || at.y() > bounds.max().y()) {
        boxes.add(new Box(at, at));
      }
    }
  }

  /// Narrow the geometry only after recording the complete conservative answer. A taper can discard
  /// columns but cannot add to the bare band. Named arms are added separately.
  private void directContacts(RoadDeck bare, Map<Name, Element> types) {
    var band = new HashSet<>(faces);
    for (var column : bare.columns()) {
      var at = GroundWire.column(column.at());
      band.add(at);
      band.addAll(RoadLanes.neighbors(at));
    }
    roads
        .values()
        .removeIf(peer -> {
          var deck = RoadMeetings.deck(problem, peer, types);
          return deck != null
              && deck.columns().stream().noneMatch(c -> band.contains(GroundWire.column(c.at())));
        });
  }

  private Neighborhood result() {
    return new Neighborhood(
        List.copyOf(roads.values()),
        List.copyOf(junctions.values()),
        List.copyOf(ends.values()),
        faces);
  }

  /// A malformed meeting has unknown reach. Leave its usual member diagnostic to the outline.
  private static ArrayList<Box> junctionBox(Element junction) {
    var boxes = new ArrayList<Box>();
    var at = junction.integers(new Name("at"));
    if (at.size() == 3) {
      var center = new Position(at.get(0), at.get(1), at.get(2));
      boxes.add(new Box(center, center));
    }
    return boxes;
  }

  private void includeArms(Element crossing) {
    if (!JunctionSpec.removed(crossing)) {
      addNamed(roads, ROAD, JunctionSpec.roads(crossing));
    }
  }

  private void add(Map<String, Element> seen, List<Element> peers) {
    for (var peer : peers) {
      if (!peer.name().equals(target.name())) {
        seen.putIfAbsent(peer.name().text(), peer);
      }
    }
  }

  /// A missing or wrong-kind arm stays missing for the outline's usual diagnostic.
  private void addNamed(Map<String, Element> seen, Name kind, List<Name> names) {
    for (var name : names) {
      if (!target.name().equals(name) && !seen.containsKey(name.text())) {
        problem.peer(kind, name).ifPresent(peer -> seen.put(name.text(), peer));
      }
    }
  }

  /// Only contenders and arms returned by this problem supply end questions. The Engine matches
  /// written ends in all three coordinates. A bare continuation never starts another question.
  private void askEnds() {
    for (var road : roads.values()) {
      if (queried.add(road.name())) {
        add(ends, problem.peersAtEnds(road, LINE));
      }
    }
    roads.keySet().forEach(ends::remove);
  }

  /// Construct the first shapes before deciding how far their travel and rail checks reach. A
  /// removed target still needs the elections at its former positions.
  private void contactFaces(
      @Nullable RoadDeck bare,
      List<Element> types,
      Map<Name, Element> byName,
      @Nullable JunctionOutline known) {
    boolean active = junction ? !JunctionSpec.removed(target) : bare != null;
    if (types.isEmpty() || !active && faces.isEmpty()) {
      return;
    }

    var layout = RoadMeetings.roads(problem, bare, types, result());
    var extra = new LinkedHashSet<Position>();
    if (active) {
      if (junction) {
        var outline = known;
        if (outline == null) {
          var outlines = RoadMeetings.outlines(problem, layout, target, result(), cancelled);
          outline = Objects.requireNonNull(outlines.get(target.name()));
        }
        outline.columns().forEach(column -> faces.add(GroundWire.column(column.at())));
        includeOutline(outline, extra);
        extra.forEach(at -> faces.add(GroundWire.column(at)));
        extra.clear();
      } else {
        var outlines = RoadMeetings.outlines(problem, layout, null, result(), cancelled);
        contacts(layout, outlines, extra);
      }
    }

    for (var peer : layout.peers()) {
      includeRims(peer, extra);
    }
    if (!extra.isEmpty()) {
      askFaces(extra, byName);
      faces.addAll(extra.stream().map(GroundWire::column).toList());
    }
  }

  /// The independent outside face can turn through an adjoining rim cell. A proposed railing also
  /// tests the opening on that adjacent rim. Follow only these two steps, even for a mixed street
  /// or a successor covering a former claim.
  private void includeRims(RoadDeck peer, Set<Position> extra) {
    var rim = new HashSet<Position>();
    rim.addAll(peer.rim(-peer.width() / 2));
    rim.addAll(peer.rim(peer.width() / 2));
    for (var column : peer.columns()) {
      var at = column.at();
      var plan = GroundWire.column(at);
      if (!faces.contains(plan) || !rim.contains(plan)) {
        continue;
      }
      for (var side : JunctionOutline.sides(at)) {
        if (rim.contains(GroundWire.column(side))) {
          includeSides(side, extra);
        } else {
          extra.add(side);
        }
      }
    }
  }

  /// Each named junction checks all of its travel contacts. Include every cut face instead of
  /// guessing the last station from the direction of the written leg.
  private void contacts(
      RoadMeetings.Roads layout, Map<Name, JunctionOutline> outlines, Set<Position> extra) {
    var own = java.util.Objects.requireNonNull(layout.target());
    var contact = new HashSet<Position>();
    for (var column : own.columns()) {
      var at = GroundWire.column(column.at());
      contact.add(at);
      contact.addAll(RoadLanes.neighbors(at));
    }
    faces.addAll(contact);
    for (var outline : outlines.values()) {
      if (outline.arms().stream().anyMatch(arm -> target.name().equals(arm.road().name()))) {
        outline.columns().forEach(column -> faces.add(GroundWire.column(column.at())));
        includeOutline(outline, extra);
      }
    }
    for (var peer : layout.peers()) {
      if (peer.columns().stream().anyMatch(c -> contact.contains(GroundWire.column(c.at())))) {
        includeWalk(peer, contact, extra);
      }
      includeTaper(layout.tapers(), own, peer, extra);
      includeTaper(layout.tapers(), peer, own, extra);
    }
  }

  /// A walk-only road needs its whole route for openings. On a mixed street, a raise affects every
  /// column of each adjoining walk strip, including distant crossings over that strip.
  private static void includeWalk(RoadDeck peer, Set<Position> contact, Set<Position> extra) {
    boolean mixed = peer.strips().stream().anyMatch(s -> s.use() == RoadDeck.Use.DRIVE);
    var walks = new HashSet<Name>();
    if (mixed) {
      for (var column : peer.columns()) {
        if (column.strip().use() == RoadDeck.Use.WALK
            && contact.contains(GroundWire.column(column.at()))) {
          walks.add(column.strip().name());
        }
      }
    }
    for (var column : peer.columns()) {
      if (!mixed || walks.contains(column.strip().name())) {
        includeSides(column.at(), extra);
      }
    }
  }

  /// A selected taper extends onto its partner up to the first full-width station, including the
  /// adjacent faces that can open a lane or close a railing there.
  private static void includeTaper(
      RoadTapers tapers, RoadDeck source, RoadDeck partner, Set<Position> extra) {
    for (var approach : tapers.approaches(source)) {
      if (!approach.partner().equals(partner.name())) {
        continue;
      }
      var joint = approach.first() ? source.corners().getFirst() : source.corners().getLast();
      boolean first = joint.equals(partner.corners().getFirst());
      for (var column : source.columns()) {
        if (approach.includes(column.station(), source.stations().size() - 1)) {
          includeSides(column.at(), extra);
        }
      }
      int last = partner.stations().size() - 1;
      for (var column : partner.columns()) {
        if ((first ? column.station() : last - column.station()) <= approach.length()) {
          includeSides(column.at(), extra);
        }
      }
    }
  }

  private static void includeOutline(JunctionOutline outline, Set<Position> extra) {
    for (var column : outline.columns()) {
      extra.add(column.at());
      for (var side : JunctionOutline.sides(column.at())) {
        if (!outline.owns(side)) {
          extra.add(side);
        }
      }
    }
  }

  private static void includeSides(Position at, Set<Position> extra) {
    extra.add(at);
    extra.addAll(JunctionOutline.sides(at));
  }

  /// A secondary answer is a contender at a needed face. Reconstruct its outline from named arms
  /// and end inputs, then stop. Never ask for the full place of a fetched junction.
  private void askFaces(Set<Position> extra, Map<Name, Element> types) {
    var boxes = extra.stream().map(at -> new Box(at, at)).toList();
    var plans = new HashSet<Position>();
    extra.forEach(at -> plans.add(GroundWire.column(at)));
    for (var peer : problem.peersNear(ROAD, boxes)) {
      if (target.name().equals(peer.name()) || roads.containsKey(peer.name().text())) {
        continue;
      }
      var deck = RoadMeetings.deck(problem, peer, types);
      if (deck != null
          && deck.columns().stream().anyMatch(c -> plans.contains(GroundWire.column(c.at())))) {
        roads.put(peer.name().text(), peer);
      }
    }
    add(junctions, problem.peersNear(JUNCTION, boxes));
    junctions.values().forEach(this::includeArms);
    askEnds();
  }

  /// Each leg gets its own inclusive box. Keep a single point for a withdrawn short line.
  private static ArrayList<Box> segments(List<Position> line) {
    var boxes = new ArrayList<Box>();
    if (line.size() == 1) {
      boxes.add(new Box(line.getFirst(), line.getFirst()));
    }
    for (int i = 1; i < line.size(); i++) {
      boxes.add(RoadLine.between(line.get(i - 1), line.get(i)));
    }
    return boxes;
  }
}
