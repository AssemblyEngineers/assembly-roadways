package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionStyle.Mark;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Replay the transverse design from the road's walked offsets. The outline supplies the winning
/// source strip and arm geometry. Its marked heights, replacement paints and steps are evidence.
final class JunctionMarkCheck {
  /// Independently computed layers of one winning strip.
  static final class Surface {
    final Column source;
    Rational height;
    long rise;
    @Nullable Name paint;
    boolean step;
    boolean crossing;
    boolean travel;
    long formationTop;

    Surface(Column source, Use route) {
      this.source = source;
      height = source.strip().actual();
      rise = height.ceil();
      travel = source.strip().use() == route;
    }

    long top() {
      return source.at().y() + rise + (step ? 1 : 0);
    }

    Name paintAt(long y) {
      if (step && y == top()) {
        return source.road().stepRole();
      }
      if (paint != null && y == source.at().y() + rise) {
        return paint;
      }
      return source.strip().paint();
    }

    boolean matches() {
      var at = source.at();
      var expectedStep = step ? Optional.of(new Position(at.x(), top(), at.z())) : Optional.empty();
      return source.height().equals(height)
          && source.opened() == (crossing && source.strip().use() != Use.DRIVE)
          && source.paint().equals(Optional.ofNullable(paint))
          && source.step().equals(expectedStep);
    }
  }

  /// Nominal widths count offsets even if a slant gives the station no cell at one of them.
  record Section(List<Strip> strips, Use route, long first, long last, long width) {
    static Section read(RoadDeck road, int station, Use route) {
      var strips = road.stripsAt(station);
      long first = Long.MAX_VALUE;
      long last = Long.MIN_VALUE;
      long width = 0;
      for (var strip : strips) {
        if (strip.use() == route && strip.width() > 0) {
          first = Math.min(first, strip.offset());
          last = Math.max(last, strip.offset() + strip.width() - 1);
          width += strip.width();
        }
      }
      return new Section(strips, route, first, last, width);
    }

    /// Count only travel offsets. The near side is the high end for a right-hand arrival along the
    /// written line and the low end for the same arrival against it.
    long index(long offset, boolean fromLeft) {
      long before = 0;
      for (var strip : strips) {
        if (strip.use() == route) {
          before += Math.clamp(offset - strip.offset(), 0, strip.width());
        }
      }
      return fromLeft ? before : width - 1 - before;
    }

    /// The curb opens only if there is a walk beyond it. Leave the outer verge alone.
    boolean opens(Strip strip) {
      if (strip.use() == route || route == Use.WALK) {
        return strip.use() == route;
      }
      if (strip.use() == Use.WALK || strip.offset() >= first && strip.offset() <= last) {
        return true;
      }
      for (var walk : strips) {
        if (walk.use() == Use.WALK
            && walk.width() > 0
            && (strip.offset() < first
                ? walk.offset() < strip.offset()
                : walk.offset() > strip.offset())) {
          return true;
        }
      }
      return false;
    }
  }

  private final JunctionOutline outline;
  private final JunctionLimit limit;
  private final Map<Position, Surface> surfaces = new LinkedHashMap<>();
  private final Map<RoadDeck, Use> routes = new LinkedHashMap<>();
  private final Map<RoadDeck, Map<Integer, List<RoadDeck.Column>>> stations = new HashMap<>();

  JunctionMarkCheck(JunctionOutline outline, JunctionLimit limit) {
    this.outline = outline;
    this.limit = limit;
    if (outline.style().ring() != null) {
      limit.columns(outline.columns().size());
      limit.layers(outline.columns());
    }
    for (var arm : outline.arms()) {
      limit.poll();
      routes.computeIfAbsent(arm.road(), JunctionMarkCheck::route);
    }
    for (var column : outline.columns()) {
      limit.poll();
      var route = routes.get(column.road());
      if (route == null || surfaces.put(column.at(), new Surface(column, route)) != null) {
        throw fail(column.at(), "The junction has a duplicate or unknown source column.");
      }
    }
  }

  private static Use route(RoadDeck road) {
    return road.strips().stream().anyMatch(s -> s.use() == Use.DRIVE) ? Use.DRIVE : Use.WALK;
  }

  /// Shared bands belong to the core. All other marks start from a fixed arm edge.
  Map<Position, Surface> check() {
    var style = outline.style();
    if (style.ring() != null) {
      new JunctionRingCheck(outline, limit, surfaces).check();
    }
    if (!style.marks().isEmpty() || !style.parts().isEmpty()) {
      for (var arm : outline.arms()) {
        requireExtent(arm);
      }
      for (var mark : style.marks()) {
        if (routes.size() == 1 && !mark.entering()) {
          shared(mark);
        } else {
          for (var arm : outline.arms()) {
            if (!mark.entering() || routes.get(arm.road()) == Use.DRIVE) {
              band(arm.road(), arm.station(mark.back()), arm.direction(), mark, nearLeft(arm));
            }
          }
        }
      }
    }

    boundarySteps();
    gradeCrossings();
    approachSteps();
    for (var surface : surfaces.values()) {
      limit.poll();
      checkStep(surface);
      if (!surface.matches()) {
        throw fail(surface.source.at(), "The junction mark, rise or step differs from the design.");
      }
      surface.formationTop = surface.top();
    }
    return surfaces;
  }

  /// Right-hand traffic arrives on the written left when the arm runs out along the line.
  boolean nearLeft(Arm arm) {
    return (arm.direction() > 0) == (outline.style().driveOn() == 0);
  }

  private void requireExtent(Arm arm) {
    int extent = 0;
    for (var mark : outline.style().marks()) {
      limit.poll();
      if (mark.entering() ? routes.get(arm.road()) == Use.DRIVE : routes.size() > 1) {
        extent =
            Math.max(
                extent, mark.back() + mark.deep() - 1 + Math.toIntExact(mark.requested().ceil()));
      }
    }
    for (var part : outline.style().parts()) {
      limit.poll();
      extent = Math.max(extent, part.back());
    }
    if (arm.extent() != extent
        || arm.station(extent + 1) < 0
        || arm.station(extent + 1) >= arm.road().stations().size()) {
      throw fail(outline.center(), "The junction has a wrong or incomplete arm extension.");
    }
    for (int back = 1; back <= extent; back++) {
      requireStation(arm.road(), arm.station(back));
    }
  }

  /// Use the closest station with earlier ties, independently of either arm's direction.
  private void shared(Mark mark) {
    var road = outline.arms().getFirst().road();
    var walk = road.stations();
    int center = 0;
    for (int i = 1; i < walk.size(); i++) {
      limit.poll();
      if (JunctionOutline.distance(walk.get(i), outline.center())
          < JunctionOutline.distance(walk.get(center), outline.center())) {
        center = i;
      }
    }
    int first = center - (mark.deep() - 1) / 2;
    int last = first + mark.deep() - 1;
    for (var arm : outline.arms()) {
      if (arm.direction() < 0
          ? arm.edge() > first - mark.back()
          : arm.edge() < last + mark.back()) {
        throw fail(outline.center(), "The shared mark lacks its core reserve.");
      }
    }
    for (int station = first - mark.back(); station <= last + mark.back(); station++) {
      requireStation(road, station);
    }
    band(road, first, 1, mark, true);
  }

  /// Check the original cells, rather than trusting an output that omits a whole offset or station.
  private void requireStation(RoadDeck road, int station) {
    for (var source : station(road, station)) {
      var surface = surfaces.get(source.at());
      if (surface == null
          || !surface.source.road().name().equals(road.name())
          || !surface.source.original().equals(Optional.of(source))
          || !source.strip().equals(surface.source.strip())
          || source.station() != surface.source.station()
          || source.offset() != surface.source.offset()) {
        throw fail(source.at(), "The junction omits or changes a source column in a marked band.");
      }
    }
  }

  List<RoadDeck.Column> station(RoadDeck road, int station) {
    limit.poll();
    if (station < 0 || station >= road.stations().size()) {
      throw fail(outline.center(), "The junction band runs past the road.");
    }
    var byStation = stations.computeIfAbsent(road, this::index);
    return byStation.getOrDefault(station, List.of());
  }

  private Map<Integer, List<RoadDeck.Column>> index(RoadDeck road) {
    var result = new HashMap<Integer, List<RoadDeck.Column>>();
    for (var column : road.columns()) {
      limit.poll();
      result.computeIfAbsent(column.station(), _ -> new ArrayList<>()).add(column);
    }
    return result;
  }

  Section section(RoadDeck road, int station) {
    return Section.read(road, station, Objects.requireNonNull(routes.get(road)));
  }

  private void band(RoadDeck road, int first, int direction, Mark mark, boolean fromLeft) {
    boolean selected = false;
    for (int i = 0; i < mark.deep(); i++) {
      int at = first + i * direction;
      var section = section(road, at);
      for (var source : station(road, at)) {
        limit.poll();
        selected |=
            paint(Objects.requireNonNull(surfaces.get(source.at())), section, mark, fromLeft);
      }
    }
    if (!selected) {
      throw fail(
          road.stations().get(first),
          "Mark "
              + mark.name().text()
              + " has no selected travel column on "
              + road.name().text()
              + " at station "
              + first
              + ".");
    }
    if (!mark.entering() && routes.get(road) == Use.DRIVE) {
      checkAccess(road, first, direction, mark);
    }
  }

  /// Start on each walk and follow face-connected openings until a drive cell is reached. The
  /// station list alone can claim a walk that is missing from a slanted band.
  private void checkAccess(RoadDeck road, int first, int direction, Mark mark) {
    var missing = new LinkedHashSet<Name>();
    var remaining = new LinkedHashSet<Position>();
    for (int i = 0; i < mark.deep(); i++) {
      int station = first + i * direction;
      for (var strip : road.stripsAt(station)) {
        limit.poll();
        if (strip.use() == Use.WALK && strip.width() > 0) {
          missing.add(strip.name());
        }
      }
      for (var source : station(road, station)) {
        limit.poll();
        if (Objects.requireNonNull(surfaces.get(source.at())).crossing) {
          remaining.add(source.at());
        }
      }
    }
    while (!remaining.isEmpty() && !missing.isEmpty()) {
      var reached = new LinkedHashSet<Name>();
      var queue = new ArrayDeque<Position>();
      queue.add(remaining.iterator().next());
      boolean drive = false;
      while (!queue.isEmpty()) {
        limit.poll();
        var at = queue.removeFirst();
        if (!remaining.remove(at)) {
          continue;
        }
        var strip = Objects.requireNonNull(surfaces.get(at)).source.strip();
        drive |= strip.use() == Use.DRIVE;
        reached.add(strip.name());
        queue.addAll(JunctionOutline.sides(at));
      }
      if (drive) {
        missing.removeAll(reached);
      }
    }
    if (!missing.isEmpty()) {
      throw fail(road.stations().get(first), "The crossing does not reach every walk on this arm.");
    }
  }

  /// Report selection before applying the pattern. A gap still counts as part of the band.
  private static boolean paint(Surface surface, Section section, Mark mark, boolean fromLeft) {
    var strip = surface.source.strip();
    if (!mark.entering() && section.opens(strip)) {
      surface.crossing = true;
      surface.height = mark.actual();
      surface.rise = mark.up();
      surface.step = false;
      surface.travel = true;
    }
    if (strip.use() != section.route()) {
      return false;
    }
    long index = section.index(surface.source.offset(), fromLeft);
    long count = mark.entering() ? Math.max(1, section.width() / 2) : section.width();
    if (index >= count) {
      return false;
    }
    if (index % (mark.on() + mark.off()) < mark.on()) {
      surface.paint = mark.paint();
    }
    return true;
  }

  /// Find the ends of each surviving raised run after later marks have changed its height.
  private void boundarySteps() {
    var raised = new LinkedHashMap<RoadDeck, Set<Integer>>();
    for (var surface : surfaces.values()) {
      limit.poll();
      var source = surface.source;
      if (surface.crossing
          && SurfaceHeight.needsStep(new Rational(0, 1), surface.height)
          && source.strip().use() == routes.get(source.road())) {
        raised.computeIfAbsent(source.road(), _ -> new LinkedHashSet<>()).add(source.station());
      }
    }

    for (var entry : raised.entrySet()) {
      var heights = entry.getValue();
      for (int station : heights) {
        limit.poll();
        if (!heights.contains(station - 1)) {
          lowSide(entry.getKey(), station - 1);
        }
        if (!heights.contains(station + 1)) {
          lowSide(entry.getKey(), station + 1);
        }
      }
    }
  }

  private void lowSide(RoadDeck road, int at) {
    for (var source : station(road, at)) {
      limit.poll();
      var surface = Objects.requireNonNull(surfaces.get(source.at()));
      if (source.strip().use() == routes.get(road) && surface.rise == 0) {
        surface.step = true;
      }
    }
  }

  /// Reconstruct the treads from the written mark and the first unowned walk on the climb.
  private void gradeCrossings() {
    for (var road : routes.keySet()) {
      for (var outside : road.columns()) {
        limit.poll();
        var at = outside.at();
        var plan = new Position(at.x(), outline.center().y(), at.z());
        if (surfaces.containsKey(plan)) {
          continue;
        }
        for (var side : JunctionOutline.sides(plan)) {
          var end = surfaces.get(side);
          if (end == null
              || !end.crossing
              || end.height.numerator() != 0
              || end.source.road() != road
              || end.source.strip().use() != Use.WALK) {
            continue;
          }
          int treads = SurfaceHeight.crossingTreads(end.source, at, outside.strip());
          var current = side;
          var previous = plan;
          for (int height = treads; height > 0; height--) {
            var surface = surfaces.get(current);
            if (surface == null
                || !surface.crossing
                || surface.height.numerator() != 0
                || !SurfaceHeight.sameCrossing(end.source, surface.source)) {
              throw fail(side, "The crossing lacks room for half-block treads before the climb.");
            }
            surface.height = SurfaceHeight.halfSteps(height);
            surface.rise = surface.height.ceil();
            var next = SurfaceHeight.inward(current, previous);
            previous = current;
            current = next;
          }
        }
      }
    }
  }

  /// Walk the original roads from outside the outline. A grade step must survive paint, but an
  /// original step inside the outline cannot prove a finished height difference.
  private void approachSteps() {
    for (var road : routes.keySet()) {
      for (var outside : road.columns()) {
        limit.poll();
        var at = outside.at();
        var plan = new Position(at.x(), outline.center().y(), at.z());
        if (surfaces.containsKey(plan)) {
          continue;
        }
        for (var side : JunctionOutline.sides(plan)) {
          var inside = surfaces.get(side);
          if (inside != null
              && inside.source.original().isPresent()
              && inside.source.road() == road) {
            checkApproach(inside, outside);
          }
        }
      }
    }
  }

  private void checkApproach(Surface inside, RoadDeck.Column outside) {
    long inner = inside.source.at().y();
    long outer = outside.at().y();
    if (inside.crossing
        && inside.source.strip().use() == Use.WALK
        && SurfaceHeight.checkWalkApproach(outside.strip(), outer - inner)) {
      int rise = SurfaceHeight.steps(inside.height, outside.strip().actual(), outer - inner);
      if (rise > 1) {
        throw fail(
            inside.source.at(), "The junction approach changes height by more than one block.");
      }
      if (rise == 1 && inside.height.denominator() == 1) {
        inside.step = true;
      }
      return;
    }
    if (inside.source.strip().use() == Use.DRIVE && outside.strip().use() == Use.DRIVE) {
      inner += inside.rise;
      outer += outside.strip().up();
    }
    if (outer > inner + 1 || inner > outer + 1) {
      throw fail(
          inside.source.at(), "The junction approach changes height by more than one block.");
    }
    if (SurfaceHeight.needsApproachStep(outside.strip(), inner - outer)
        && outside.step().isEmpty()) {
      throw fail(outside.at(), "The road lacks a low step at the junction approach.");
    }
    if (SurfaceHeight.needsApproachStep(inside.source.strip(), outer - inner)) {
      inside.step = true;
    }
  }

  /// A neighboring drive strip can add a step independently of the marked band.
  private void checkStep(Surface surface) {
    if (surface.source.strip().use() == Use.WALK) {
      checkWalkStep(surface);
      return;
    }
    if (surface.source.strip().use() != Use.DRIVE) {
      return;
    }
    var ring = outline.style().ring();
    if (ring != null
        && ring.bandDistance(outline.center(), surface.source.at())
            <= ring.laneRadius() * ring.laneRadius()) {
      // A raised approach may meet a flush circulation lane. Never extend its step into the ring.
      return;
    }
    for (var side : JunctionOutline.sides(surface.source.at())) {
      var neighbor = surfaces.get(side);
      if (neighbor != null
          && neighbor.source.strip().use() == Use.DRIVE
          && SurfaceHeight.needsStep(surface.height, neighbor.height)) {
        surface.step = true;
      }
    }
  }

  /// Reconstruct the lip of each opened sidewalk independently of the outline.
  private void checkWalkStep(Surface surface) {
    for (var side : JunctionOutline.sides(surface.source.at())) {
      var neighbor = surfaces.get(side);
      if (neighbor != null
          && neighbor.source.strip().use() == Use.WALK
          && surface.height.denominator() == 1
          && (surface.crossing || neighbor.crossing)
          && SurfaceHeight.needsStep(surface.height, neighbor.height)) {
        surface.step = true;
      }
    }
  }

  private RoadDeck.Refusal fail(Position at, String reason) {
    return JunctionOutline.stop(outline.name(), at, reason);
  }
}
