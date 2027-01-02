package roadways.authoring;

import earthworks.authoring.Line;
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
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.SteppedHeights;

/// The checker's view of a road. Identify continuations from the written bands before deciding
/// which roads have a buildable taper or which columns they win.
final class RoadBand {
  /// Each host cell costs at least 20 bytes of the 16 MiB payload.
  static final long MAX_HOST_LAYERS = (16L << 20) / 20;

  private static final Name TYPE = new Name("type");
  private static final Name LINE = new Name("line");
  private static final Name WIDTH = new Name("width");
  private static final Name TAPER = new Name("taper");
  private static final Name REMOVE = new Name("remove");

  private record End(RoadBand road, Position at, Position next, boolean first) {
    /// Compare the terminal legs in plan. The common point, including height, is the index key.
    boolean continues(End other) {
      long dx = next.x() - at.x();
      long dz = next.z() - at.z();
      long ox = other.next.x() - at.x();
      long oz = other.next.z() - at.z();
      return dx * oz == dz * ox && dx * ox + dz * oz < 0;
    }

    /// Prefer the smallest width change, then the first name. Both ends use the written widths.
    @Nullable End narrower(List<End> candidates) {
      End best = null;
      for (var other : candidates) {
        if (!continues(other)) {
          continue;
        }
        if (other.road.width != road.width && (road.widened() || other.road.widened())) {
          road.invalid = at;
        }
        if (other.road.width >= road.width) {
          continue;
        }
        if (best == null
            || other.road.width > best.road.width
            || other.road.width == best.road.width
                && other.road.name.text().compareTo(best.road.name.text()) < 0) {
          best = other;
        }
      }
      return best;
    }
  }

  private record Taper(End partner, int length, long[] joint) {}

  /// Both halves of one selected taper, indexed by distance from the shared end.
  record Approach(Name partner, Position joint, Set<Position> local, Set<Position> continuation) {}

  private record EndWindow(End local, End other, int length, Approach approach) {}

  private final Element road;
  private final Element type;
  private final Name name;
  private final long width;
  private final long rank;
  private final long requested;
  private final CheckedStrips strips;
  private final @Nullable RoadDeck widened;
  private final @Nullable SlantedWidth slant;
  private final @Nullable RoadWidth profile;
  private final List<RoadDeck.Strip> through;
  private final Set<WalkRules.End> walkEnds;
  private final Line line;
  private @Nullable Map<Position, Long> bases;
  private final Map<Position, Name> taperPartners = new LinkedHashMap<>();
  private final List<EndWindow> approachZones = new ArrayList<>();
  private final End first;
  private final End last;
  private @Nullable Taper start;
  private @Nullable Taper finish;
  private MergeLead.Ends merges = MergeLead.Ends.NONE;
  private @Nullable Position invalid;
  private @Nullable Position disconnected;
  private @Nullable List<Path.BandCell> full;
  private @Nullable Set<Position> rim;
  private final Map<Position, Set<Position>> outside = new LinkedHashMap<>();
  private final Map<Position, Set<Position>> splitFaces = new LinkedHashMap<>();

  /// Read a band's members before enumerating its columns or selecting continuations.
  RoadBand(Element road, Element type) {
    this(road, type, road);
  }

  private RoadBand(Element road, Element type, @Nullable Element heightOwner) {
    this.road = road;
    this.type = type;
    name = road.name();
    width = road.integer(WIDTH);
    var rankMember = new Name("rank");
    rank = type.has(rankMember) ? type.integer(rankMember) : 0;
    requested = type.has(TAPER) ? type.integer(TAPER) : 8;
    if (width <= 0 || width % 2 == 0 || requested < 1) {
      throw new IllegalArgumentException("Invalid road width or taper");
    }
    var written = RoadWidth.requested(road) ? RoadLine.read(road, type) : null;
    if (written != null && RoadWidth.walkOffsets(written)) {
      widened = null;
      through =
          RoadStrips.read(
              name,
              width,
              type,
              written.corners().getFirst(),
              MAX_HOST_LAYERS / written.walk().size(),
              heightOwner);
      profile =
          Objects.requireNonNull(
              RoadWidth.read(road, type, written, requested, through, heightOwner));
      var base = written.band(width);
      var nearest =
          SteppedHeights.stationsOf(written.walk(), base.stream().map(Path.BandCell::at).toList());
      slant =
          new SlantedWidth(
              written, profile, width, through, base, nearest, RoadSurface.hasLines(type));
    } else {
      widened = written == null ? null : RoadDeck.lay(road, type, Long.MAX_VALUE, heightOwner);
      slant = null;
      profile = null;
      through = List.of();
    }
    strips = CheckedStrips.read(type, width, road, heightOwner);
    walkEnds = WalkRules.ends(road);
    var corners = road.positions(LINE);
    line = RoadLanes.line(road, corners);
    first = new End(this, corners.getFirst(), corners.get(1), true);
    last = new End(this, corners.getLast(), corners.get(corners.size() - 2), false);
  }

  /// A removed road keeps its historical identity but has no ends in the current design.
  static Map<Name, RoadBand> read(Problem problem) {
    return read(problem, false, RoadPeers.read(problem, false));
  }

  /// A junction contributes no line of its own. Only the road members take part in tapering.
  static Map<Name, RoadBand> read(Problem problem, boolean junction, List<Element> peers) {
    var types = new LinkedHashMap<Name, Element>();
    for (var type : problem.peers(new Name("road_type"))) {
      types.put(type.name(), type);
    }
    var roads = new LinkedHashMap<Name, RoadBand>();
    var target = problem.element();
    if (!junction && !removed(target)) {
      var type = problem.named(target.element(TYPE));
      types.put(target.element(TYPE), type);
      var current = new RoadBand(target, type);
      current.checkGrades(problem);
      roads.put(target.name(), current);
    }
    addPeers(problem, junction, peers, types, roads);

    var ends = new LinkedHashMap<Position, List<End>>();
    for (var road : roads.values()) {
      ends.computeIfAbsent(road.first.at(), _ -> new ArrayList<>()).add(road.first);
      ends.computeIfAbsent(road.last.at(), _ -> new ArrayList<>()).add(road.last);
    }
    var leads = roads.values().stream().map(RoadBand::mergeShape).toList();
    for (var road : roads.values()) {
      var shape = road.mergeShape();
      var conflict = MergeLead.wideningConflict(shape, leads);
      if (conflict != null) {
        road.invalid = conflict;
        continue;
      }
      road.resolve(
          road.first.narrower(Objects.requireNonNull(ends.get(road.first.at()))),
          road.last.narrower(Objects.requireNonNull(ends.get(road.last.at()))));
      if (!road.tapered()) {
        road.merges = MergeLead.find(shape, leads);
      }
    }
    for (var road : roads.values()) {
      road.bases = null;
      if (!road.name.equals(target.name())
          && road.tapered()
          && road.checkedBases(problem) == null) {
        road.invalid = road.start == null ? road.last.at() : road.first.at();
      }
    }
    return roads;
  }

  /// A junction provides the kit only for the roads that supply its arms.
  private static void addPeers(
      Problem problem,
      boolean junction,
      List<Element> peers,
      Map<Name, Element> types,
      Map<Name, RoadBand> roads) {
    var target = problem.element();
    var arms = junction && !removed(target) ? JunctionSpec.roads(target) : List.<Name>of();
    for (var peer : peers) {
      var candidate =
          readablePeer(peer, types, problem, arms.contains(peer.name()) ? target : null);
      if (candidate != null) {
        roads.put(peer.name(), candidate);
      }
    }
  }

  private boolean widened() {
    return widened != null || slant != null;
  }

  private MergeLead.Shape mergeShape() {
    return new MergeLead.Shape(
        road.positions(LINE),
        line,
        width,
        rank,
        requested,
        strips.plainShoulders(),
        widened(),
        () -> Objects.requireNonNullElse(bases, Map.of()));
  }

  /// Only readable members can supply a continuation. Check the full walk before narrowing,
  /// including the space needed for a formation pin beneath each deck.
  private static @Nullable RoadBand readablePeer(
      Element peer, Map<Name, Element> types, Problem problem, @Nullable Element heightOwner) {
    try {
      if (removed(peer)) {
        return null;
      }
      var type = types.get(peer.element(TYPE));
      if (type == null || !validCenterline(peer.positions(LINE))) {
        return null;
      }
      var bounds = problem.bounds();
      long span =
          Math.max(bounds.max().x() - bounds.min().x(), bounds.max().z() - bounds.min().z());
      if (peer.integer(WIDTH) > span + 1) {
        return null;
      }
      var candidate = new RoadBand(peer, type, heightOwner);
      if (!fitsWalk(candidate.width, candidate.line.stations().size())) {
        return null;
      }
      var bases = candidate.checkedBases(problem);
      if (bases == null) {
        return null;
      }
      if (candidate.road.positions(LINE).stream()
          .anyMatch(at -> at.y() != candidate.first.at().y())) {
        candidate.bases = bases;
      }
      return candidate;
    } catch (RoadDeck.Refusal | IllegalArgumentException | IllegalStateException unreadable) {
      return null;
    }
  }

  /// Apply the centerline limits before constructing a walked path. Check each coordinate before
  /// taking differences, so even malformed long coordinates cannot overflow the sum.
  static boolean validCenterline(List<Position> corners) {
    if (corners.size() < 2 || corners.size() > 1024) {
      return false;
    }
    long length = 0;
    Position previous = null;
    for (var at : corners) {
      if (at.x() < -33_554_432
          || at.x() > 33_554_432
          || at.z() < -33_554_432
          || at.z() > 33_554_432) {
        return false;
      }
      if (previous != null) {
        long leg = Math.abs(at.x() - previous.x()) + Math.abs(at.z() - previous.z());
        length += leg;
        if (leg == 0 || length >= 1_048_576) {
          return false;
        }
      }
      previous = at;
    }
    return true;
  }

  /// Bound the walk before expanding any offsets. Division avoids overflowing the product.
  static boolean fitsWalk(long width, int stations) {
    return stations <= MAX_HOST_LAYERS / width;
  }

  /// The target is checked separately. Only a graded deck needs a height index for a merge.
  private void checkGrades(Problem problem) {
    if (road.positions(LINE).stream().anyMatch(at -> at.y() != first.at().y())) {
      bases = checkedBases(problem);
    }
  }

  private @Nullable Map<Position, Long> checkedBases(Problem problem) {
    // Only the written through band participates in placing the stepped centerline. The larger
    // footprint is still checked for height, clearance and every neighboring step.
    return RoadLanes.checkedBases(
        road,
        type,
        problem.bounds(),
        line,
        slant == null ? full() : line.cells(width),
        footprint());
  }

  private static boolean removed(Element road) {
    return road.has(REMOVE) && road.choice(REMOVE) == 1;
  }

  /// The two ends can share their full-width station. Keep each minimum when splitting the run.
  private void resolve(@Nullable End left, @Nullable End right) {
    if (left == null && right == null) {
      return;
    }
    if (invalid != null) {
      return;
    }

    int steps = line.stations().size() - 1;
    int length = (int) Math.min(requested, steps);
    int startMinimum = minimum(left);
    int endMinimum = minimum(right);
    if (length < startMinimum || length < endMinimum || steps < startMinimum + endMinimum) {
      invalid = length < startMinimum ? first.at() : last.at();
      return;
    }

    int a = left == null ? 0 : length;
    int b = right == null ? 0 : length;
    if (a + b > steps) {
      a = Math.clamp((steps + 1) / 2, startMinimum, steps - endMinimum);
      b = steps - a;
    }
    start = taper(first, left, a);
    finish = taper(last, right, b);
  }

  private int minimum(@Nullable End partner) {
    return partner == null ? 0 : (int) ((width - partner.road.width) / 2);
  }

  private @Nullable Taper taper(End end, @Nullable End partner, int length) {
    if (partner == null) {
      return null;
    }
    var joint = strips.joint(partner.road.strips, end.first == partner.first);
    var local = new LinkedHashSet<Position>();
    var other = new LinkedHashSet<Position>();
    approachZones.add(
        new EndWindow(end, partner, length, new Approach(partner.road.name, end.at, local, other)));
    partner.road.approachZones.add(
        new EndWindow(partner, end, length, new Approach(name, end.at, other, local)));
    return new Taper(partner, length, joint);
  }

  Position end(boolean finish) {
    return finish ? last.at() : first.at();
  }

  RoadLine.Terminals terminals() {
    return RoadLine.terminals(line, width);
  }

  Name typeName() {
    return type.name();
  }

  long rank() {
    return rank;
  }

  Set<WalkRules.End> walkEnds() {
    return walkEnds;
  }

  @Nullable Position invalid() {
    return invalid == null ? disconnected : invalid;
  }

  @Nullable Position disconnected() {
    return disconnected;
  }

  boolean tapered() {
    return start != null || finish != null;
  }

  /// Check each moving stripe against its selected strip, even away from meetings.
  boolean checksPaint() {
    return tapered() || widened() && strips.hasMarkings();
  }

  /// Include the first full station so a group that disappears immediately is still checked.
  List<Approach> approaches() {
    return approachZones.stream()
        .filter(zone -> zone.other.road.invalid() == null)
        .map(EndWindow::approach)
        .toList();
  }

  /// A continuation can bridge a break in the overlap only at its own tapered stations.
  boolean tapersInto(Position column, Name partner) {
    return partner.equals(taperPartners.get(column));
  }

  boolean slantedLead(Position at) {
    return merges.slantedLead(at);
  }

  /// Independently check the actual outside offsets of the written line. A hanging station is
  /// always outside a taper, so it uses the full width.
  boolean rim(Position plan) {
    if (rim == null) {
      widerRim();
    }
    if (rim == null) {
      rim = new HashSet<>();
      for (long offset : List.of(-width / 2, width / 2)) {
        var walk = line.path().cells(offset);
        for (var cell : walk) {
          var lead = merges.at(cell.at());
          if (lead != null && lead.clipped(cell.at(), offset)) {
            continue;
          }
          rim.add(cell.at());
          var at = cell.at();
          long side = Long.signum(offset);
          addOutside(at, side, cell.facing());
          addSplitFaces(at, offset, walk, lead);
        }
      }
      if (merges.present()) {
        for (var cell : full()) {
          var at = cell.at();
          var lead = merges.at(at);
          if (lead != null && lead.shoulder(at, cell.across())) {
            rim.add(at);
            var faces = outside.computeIfAbsent(at, _ -> new LinkedHashSet<>());
            if (lead.guards().containsKey(at)) {
              faces.addAll(lead.guards().get(at));
            }
            for (var neighbor : RoadLanes.neighbors(at)) {
              if (lead.outward()
                      * (lead.dx() * (neighbor.z() - at.z()) - lead.dz() * (neighbor.x() - at.x()))
                  > 0) {
                faces.add(neighbor);
              }
            }
          }
        }
      }
    }
    return rim.contains(plan);
  }

  /// Follow the outside face of each actual transverse row, including the shifted edge.
  private void widerRim() {
    if (slant != null) {
      rim = new HashSet<>();
      if (line.path().corners().size() > 2) {
        legRim(slant);
      } else {
        slantedRim(slant);
      }
      return;
    }
    if (widened == null) {
      return;
    }
    rim = new HashSet<>();
    for (var column : widened.columns()) {
      long offset = column.offset();
      if (offset == widened.outside(column.station(), offset)) {
        var at = GroundWire.column(column.at());
        rim.add(at);
        addOutside(at, Long.signum(offset), line.stations().get(column.station()).facing());
      }
    }
  }

  /// Read the ordinary walks independently of the writer's splice. Each visit can contribute a
  /// different facing, including two sides meeting on the same column at a turn.
  private void legRim(SlantedWidth extension) {
    var cells = new HashMap<Position, SlantedWidth.Cell>();
    for (var cell : extension.cells()) {
      cells.put(cell.at(), cell);
    }
    for (long offset : List.of(-width / 2, width / 2)) {
      long side = Long.signum(offset);
      var walk = line.path().cells(offset);
      for (var ordinary : walk) {
        var at = ordinary.at();
        var cell = cells.get(at);
        if (cell == null || !extension.moves(cell, side)) {
          Objects.requireNonNull(rim).add(at);
          addOutside(at, side, ordinary.facing());
          addSplitFaces(at, offset, walk, null);
        }
      }
      for (var cell : cells.values()) {
        if (extension.moves(cell, side) && extension.rim(cell, side)) {
          Objects.requireNonNull(rim).add(cell.at());
          outside.put(cell.at(), new LinkedHashSet<>(extension.outside(cell)));
        }
      }
    }
  }

  /// Keep the walked facing on ordinary offset cells, including the inward turn at each end.
  private void slantedRim(SlantedWidth extension) {
    for (var cell : extension.cells()) {
      for (long side : List.of(-1L, 1L)) {
        var ordinary = extension.ordinaryRim(cell, side);
        if (ordinary != null) {
          Objects.requireNonNull(rim).add(cell.at());
          addOutside(cell.at(), side, ordinary.facing());
        } else if (extension.rim(cell, side)) {
          Objects.requireNonNull(rim).add(cell.at());
          outside.put(cell.at(), new LinkedHashSet<>(extension.outside(cell)));
        }
      }
    }
  }

  private void addOutside(Position at, long side, Side facing) {
    var neighbor =
        switch (facing) {
          case NORTH -> new Position(at.x() + side, 0, at.z());
          case SOUTH -> new Position(at.x() - side, 0, at.z());
          case EAST -> new Position(at.x(), 0, at.z() + side);
          case WEST -> new Position(at.x(), 0, at.z() - side);
          default -> throw new IllegalStateException("A road rim needs a horizontal face.");
        };
    outside.computeIfAbsent(at, _ -> new LinkedHashSet<>()).add(neighbor);
  }

  /// Only a merge cap can guard the forward face of an otherwise open terminal.
  private void addSplitFaces(
      Position at, long offset, List<Path.Cell> walk, @Nullable MergeLead lead) {
    boolean capped = lead != null && lead.guards().containsKey(at);
    for (var face : merges.splitFaces(at, offset)) {
      if (capped
          || !RoadLine.endFace(
              at, face, walk.getFirst().at(), walk.getLast().at(), road.positions(LINE))) {
        splitFaces.computeIfAbsent(at, _ -> new LinkedHashSet<>()).add(face);
      }
    }
  }

  /// The side away from the center of the actual offset, excluding the open end of a road.
  Set<Position> outside(Position plan) {
    if (!rim(plan)) {
      return Set.of();
    }
    var faces = Objects.requireNonNull(outside.get(plan));
    var exposed = new LinkedHashSet<Position>();
    for (var face : faces) {
      if (Objects.requireNonNull(rim).contains(face)) {
        // The inner corner of a staggered offset turns through the adjoining rim cell.
        exposed.addAll(Objects.requireNonNull(outside.get(face)));
      } else {
        exposed.add(face);
      }
    }
    // A split guards only this column. A preceding rim cell must not inherit its open face.
    exposed.addAll(splitFaces.getOrDefault(plan, Set.of()));
    return exposed;
  }

  /// Keep the full band for notch tests even if this road narrows at its other end.
  private List<Path.BandCell> full() {
    if (full == null && slant != null) {
      full =
          slant.cells().stream().map(cell -> new Path.BandCell(cell.at(), cell.offset())).toList();
    }
    if (full == null) {
      full =
          widened == null
              ? line.cells(width)
              : widened.columns().stream()
                  .map(c -> new Path.BandCell(GroundWire.column(c.at()), c.offset()))
                  .toList();
    }
    return full;
  }

  /// Assign each original offset at its nearest station. The walked offset itself can run backward
  /// along a slanted leg, so it cannot be used to count stations from the end.
  Map<Position, RoadLanes.Strip> footprint() {
    if (slant != null) {
      return slantedFootprint(slant);
    }
    if (widened != null) {
      return strips.widened(widened, type.name(), first.at());
    }
    return uniformFootprint();
  }

  private Map<Position, RoadLanes.Strip> slantedFootprint(SlantedWidth extension) {
    var assigned = new LinkedHashMap<Position, RoadDeck.Strip>();
    var paint = new CheckedPaint(true);
    var lines = strips.widenedMarks(type.name(), first.at());
    for (var cell : extension.cells()) {
      var section = Objects.requireNonNull(profile).section(through, cell.station());
      var strip = extension.strip(cell, section);
      assigned.put(cell.at(), strip);
      if (strips.hasMarkings()) {
        paint.offerWidened(cell, strip, lines);
      }
    }
    var kept = strips.widened(assigned);
    paint.apply(line.path(), extension.offsetPath(), width / 2, extension.paintBand(), kept);
    return kept;
  }

  /// Resolve any taper or merge against the full original band.
  private Map<Position, RoadLanes.Strip> uniformFootprint() {
    var band = full();
    var kept = new LinkedHashMap<Position, RoadLanes.Strip>();
    if (approachZones.isEmpty() && !strips.hasMarkings() && !merges.present()) {
      var section = section(0, 0);
      for (var cell : band) {
        kept.put(cell.at(), section.at(cell.across()));
      }
      return kept;
    }

    var walk = line.stations().stream().map(Path.Cell::at).toList();
    var stations = SteppedHeights.stationsOf(walk, band.stream().map(Path.BandCell::at).toList());
    var sections = new CheckedStrips.Section[walk.size()];
    var outside = new LinkedHashMap<Position, RoadLanes.Strip>();
    var paint = new CheckedPaint(tapered());
    for (int i = 0; i < band.size(); i++) {
      var cell = band.get(i);
      int station = stations[i];
      if (sections[station] == null) {
        sections[station] = section(station, walk.size() - 1 - station);
      }
      var section = sections[station];
      indexApproach(cell.at(), station, walk.size() - 1 - station);
      var lead = merges.at(cell.at());
      if (lead != null && lead.clipped(cell.at(), cell.across())) {
        continue;
      }
      if (lead != null && lead.shoulder(cell.at(), cell.across())) {
        kept.put(cell.at(), section.at(lead.side() * width / 2));
        continue;
      }
      var strip = section.at(cell.across());
      paint.offer(cell, section, station);
      if (Math.abs(cell.across()) <= section.half()) {
        kept.put(cell.at(), strip);
      } else {
        outside.put(cell.at(), strip);
      }
    }
    if (tapered()) {
      closeNotches(kept, outside);
    }
    paint.apply(line.path(), band, kept);
    return kept;
  }

  /// The full-width boundary station belongs to the approach but is protected from trimming.
  private void indexApproach(Position at, int fromFirst, int fromLast) {
    for (var zone : approachZones) {
      int distance = zone.local.first ? fromFirst : fromLast;
      if (distance <= zone.length) {
        zone.approach.local().add(at);
      }
    }
    if (start != null && fromFirst < start.length) {
      taperPartners.put(at, start.partner.road.name);
    } else if (finish != null && fromLast < finish.length) {
      taperPartners.put(at, finish.partner.road.name);
    }
  }

  private CheckedStrips.Section section(int station, int fromLast) {
    if (start != null && station < start.length) {
      return strips.section(start.joint, station, start.length);
    }
    if (finish != null && fromLast < finish.length) {
      return strips.section(finish.joint, fromLast, finish.length);
    }
    return strips.section(null, 0, 0);
  }

  /// Restoring a cell can expose another three-sided hole. Revisit only its discarded neighbors.
  private void closeNotches(
      Map<Position, RoadLanes.Strip> kept, Map<Position, RoadLanes.Strip> outside) {
    var protectedCells = new HashSet<Position>();
    for (var taper : new Taper[] {start, finish}) {
      if (taper != null) {
        for (var cell : taper.partner.road.full()) {
          protectedCells.add(cell.at());
        }
      }
    }

    var covered = new HashSet<>(protectedCells);
    covered.addAll(kept.keySet());
    var pending = new ArrayDeque<>(outside.keySet());
    while (!pending.isEmpty()) {
      var at = pending.remove();
      if (!outside.containsKey(at)) {
        continue;
      }
      var neighbors = RoadLanes.neighbors(at);
      if (neighbors.stream().filter(covered::contains).count() < 3) {
        continue;
      }
      kept.put(at, outside.remove(at));
      if (covered.add(at)) {
        for (var neighbor : neighbors) {
          if (outside.containsKey(neighbor)) {
            pending.add(neighbor);
          }
        }
      }
    }
    trim(kept, covered, protectedCells);
    checkConnection(kept, covered);
  }

  /// Scan the original band in plan order. Protect all continuation cells and full-width stations.
  private void trim(
      Map<Position, RoadLanes.Strip> kept,
      HashSet<Position> covered,
      HashSet<Position> protectedCells) {
    var offsets = new LinkedHashMap<Position, Long>();
    var gaps = new ArrayDeque<Position>();
    for (var cell : full()) {
      var at = cell.at();
      if (!kept.containsKey(at) || protectedCells.contains(at) || !taperPartners.containsKey(at)) {
        continue;
      }
      offsets.put(at, Math.abs(cell.across()));
      for (var side : RoadLanes.neighbors(at)) {
        if (!covered.contains(side)) {
          gaps.add(side);
        }
      }
    }

    while (!gaps.isEmpty()) {
      var sides = RoadLanes.neighbors(gaps.remove());
      if (sides.stream().filter(covered::contains).count() < 3) {
        continue;
      }
      var remove = outermost(sides, offsets);
      if (remove != null) {
        offsets.remove(remove);
        covered.remove(remove);
        kept.remove(remove);
        gaps.add(remove);
      }
    }
  }

  /// Even a restored column keeps its original offset for this comparison. Plan positions have y
  /// zero.
  private static @Nullable Position outermost(List<Position> sides, Map<Position, Long> offsets) {
    Position selected = null;
    long largest = -1;
    for (var side : sides) {
      long offset = offsets.getOrDefault(side, -1L);
      if (offset > largest
          || offset == largest && selected != null && side.compareTo(selected) < 0) {
        selected = side;
        largest = offset;
      }
    }
    return selected;
  }

  /// A disconnected remainder of the wider deck is a stop even when it carries only a sidewalk.
  private void checkConnection(Map<Position, RoadLanes.Strip> kept, HashSet<Position> covered) {
    var origin = new Position(first.at.x(), 0, first.at.z());
    var reached = new HashSet<Position>();
    var queue = new ArrayDeque<Position>();
    if (covered.contains(origin)) {
      reached.add(origin);
      queue.add(origin);
    }
    while (!queue.isEmpty()) {
      for (var next : RoadLanes.neighbors(queue.remove())) {
        if (covered.contains(next) && reached.add(next)) {
          queue.add(next);
        }
      }
    }
    for (var cell : full()) {
      var at = cell.at();
      if (kept.containsKey(at) && !reached.contains(at)) {
        disconnected = new Position(at.x(), first.at.y(), at.z());
        return;
      }
    }
  }
}
