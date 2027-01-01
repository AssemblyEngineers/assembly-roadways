package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.JunctionDetail;
import roadways.RoadForms;
import roadways.authoring.JunctionMarkCheck.Surface;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

/// Place a fresh copy of each requested kit model. Keep its unturned offsets separate from the
/// world cells so even a symmetric model has to agree on its origin and orientation.
final class JunctionPartCheck {
  private static final Position ZERO = new Position(0, 0, 0);
  private final JunctionOutline outline;
  private final JunctionMarkCheck marks;
  private final JunctionLimit limit;
  private final Kit kit;
  private final Box site;
  private final int clearance;
  private final Map<Position, Surface> surfaces;
  private final Map<Position, LoweredCell> actual;
  private final Map<Name, Map<Position, Part>> models = new HashMap<>();
  private final Map<Position, JunctionDetail.Fitting> expected = new HashMap<>();
  private final List<Form> forms;
  private final HashSet<Position> footings = new HashSet<>();
  private final long islandRadius;
  private int remaining;

  JunctionPartCheck(
      JunctionOutline outline,
      JunctionMarkCheck marks,
      JunctionLimit limit,
      Kit kit,
      Box site,
      int clearance,
      Map<Position, Surface> surfaces,
      Map<Position, LoweredCell> actual,
      List<Form> forms) {
    this.outline = outline;
    this.marks = marks;
    this.limit = limit;
    this.kit = kit;
    this.site = site;
    this.clearance = clearance;
    this.surfaces = surfaces;
    this.actual = actual;
    this.forms = forms;
    remaining = actual.size();
    var ring = outline.style().ring();
    islandRadius = ring == null ? 0 : ring.innerRadius();
  }

  /// Resolve even a model whose side or station cannot supply a footing.
  void check(Iterable<RoadDeck> roads) {
    var ring = outline.style().ring();
    if (ring != null && ring.centerPart().isPresent()) {
      var name = ring.centerPart().orElseThrow();
      models.put(name, model(name));
      var center = outline.center();
      var surface = Objects.requireNonNull(surfaces.get(center));
      var base = new Position(center.x(), surface.top(), center.z());
      requireSupport(surface, base, name);
      stamp(name, base, 0, true);
    }
    for (var part : outline.style().parts()) {
      limit.poll();
      models.computeIfAbsent(part.part(), this::model);
    }
    for (var arm : outline.arms()) {
      for (var part : outline.style().parts()) {
        limit.poll();
        if (part.side() != 1) {
          place(arm, part, marks.nearLeft(arm));
        }
        if (part.side() != 0) {
          place(arm, part, !marks.nearLeft(arm));
        }
      }
    }
    if (!expected.isEmpty()) {
      walkPassage();
      passage(roads);
    }
  }

  /// Check the final, turned model, including the low cells of another part beside the post.
  private void walkPassage() {
    for (var fitting : expected.values()) {
      limit.poll();
      if (!fitting.at().equals(fitting.origin())) {
        continue;
      }
      var base = Objects.requireNonNull(surfaces.get(plan(fitting.origin())));
      if (base.source.strip().use() != Use.WALK || base.crossing) {
        continue;
      }
      if (!hasPassage(base)) {
        throw fail(
            fitting.origin(),
            "Part "
                + fitting.name().text()
                + " blocks the walk. Give it more width or use a post with a smaller footprint.");
      }
    }
  }

  /// A wider model can cover several offsets. Follow the same contiguous strip to the first free
  /// cell, without counting a different station or a walk across the road.
  private boolean hasPassage(Surface base) {
    var pending = new ArrayDeque<Position>();
    var visited = new HashSet<Position>();
    pending.add(base.source.at());
    while (!pending.isEmpty()) {
      limit.poll();
      var at = pending.removeFirst();
      if (!visited.add(at)) {
        continue;
      }
      var neighbor = surfaces.get(at);
      if (neighbor == null
          || neighbor.source.road() != base.source.road()
          || neighbor.source.station() != base.source.station()
          || !neighbor.source.strip().name().equals(base.source.strip().name())
          || neighbor.crossing
          || !neighbor.height.equals(base.height)
          || neighbor.step) {
        continue;
      }
      if (walkClear(at, neighbor.top())) {
        return true;
      }
      pending.addAll(JunctionOutline.sides(at));
    }
    return false;
  }

  private boolean walkClear(Position at, long top) {
    var cell = actual.get(new Position(at.x(), top, at.z()));
    if (cell == null || !RoadLanes.bearing(cell.state())) {
      return false;
    }
    for (int i = 1; i <= Math.max(2, clearance); i++) {
      limit.poll();
      if (expected.containsKey(new Position(at.x(), top + i, at.z()))) {
        return false;
      }
    }
    return true;
  }

  private Map<Position, Part> model(Name name) {
    if (!kit.hasPart(name)) {
      throw fail(outline.center(), "The junction kit lacks part " + name.text() + ".");
    }
    var size = new int[1];
    var model =
        kit.part(
            name,
            (paint, block) -> {
              limit.poll();
              limit.fittings(++size[0]);
              if (!kit.hasRole(paint) || !kit.role(paint).equals(block)) {
                throw fail(
                    outline.center(), "The junction part has a missing or different kit role.");
              }
              return Optional.of(Part.of(RoadForms.role(1), paint.text(), block));
            });
    if (!model.containsKey(ZERO)) {
      throw fail(outline.center(), "Part " + name.text() + " has no block at its origin.");
    }
    connected(name, model);
    return model;
  }

  /// A connected cantilever can leave empty space below it. Every block must still reach the origin
  /// by faces of this instance alone.
  private void connected(Name name, Map<Position, Part> model) {
    var reached = new HashSet<Position>();
    var queue = new ArrayDeque<Position>();
    queue.add(ZERO);
    while (!queue.isEmpty()) {
      limit.poll();
      var cell = queue.removeFirst();
      if (!model.containsKey(cell) || !reached.add(cell)) {
        continue;
      }
      queue.addAll(JunctionOutline.sides(cell));
      queue.add(new Position(cell.x(), cell.y() + 1, cell.z()));
      queue.add(new Position(cell.x(), cell.y() - 1, cell.z()));
    }
    if (reached.size() != model.size()) {
      throw fail(outline.center(), "Part " + name.text() + " is disconnected from its base.");
    }
  }

  private void place(Arm arm, JunctionStyle.Fitting request, boolean left) {
    var road = arm.road();
    int station = arm.station(request.back());
    var base = support(road, station, left, request.part());
    if (base == null) {
      return;
    }
    int turn =
        turn(road.stations().get(arm.station(request.back() - 1)), road.stations().get(station));
    stamp(request.part(), base, turn, false);
  }

  /// A center model uses the same kit and fitting records as an arm. Every occupied offset, even a
  /// high cantilever, has to project onto the last island strip.
  private void stamp(Name name, Position base, int turn, boolean center) {
    var origin = new Position(base.x(), base.y() + 1, base.z());
    var model = Objects.requireNonNull(models.get(name));
    limit.fittings(model.size());
    remaining -= model.size();
    if (remaining < 0) {
      throw fail(origin, "The junction has missing part blocks.");
    }
    for (var entry : model.entrySet()) {
      limit.poll();
      var offset = entry.getKey();
      var role = new Name(entry.getValue().tag());
      var fitting = new JunctionDetail.Fitting(name, origin, turn, offset, role);
      var at = turned(origin, offset, turn);
      if (center) {
        requireIsland(at);
      }
      occupy(at, fitting);
    }
    forms.add(new Form.Stamp(new Anchor.At(origin), turn, model));
  }

  private void requireIsland(Position at) {
    var ring = Objects.requireNonNull(outline.style().ring());
    if (!JunctionOutline.inside(site, at)
        || ring.bandDistance(outline.center(), at) > islandRadius * islandRadius) {
      throw fail(at, "The center part extends beyond the last island strip.");
    }
  }

  /// Use the first occupied exterior offset. Among repeated walked offsets, choose the closest
  /// column to the selected station, with plan order breaking ties.
  private @Nullable Position support(RoadDeck road, int station, boolean left, Name name) {
    var section = marks.section(road, station);
    long boundary = left ? section.first() : section.last();
    var center = road.stations().get(station);
    RoadDeck.Column best = null;
    for (var column : marks.station(road, station)) {
      limit.poll();
      long distance = left ? boundary - column.offset() : column.offset() - boundary;
      if (distance > 0 && closer(column, best, center, left)) {
        best = column;
      }
    }
    if (best == null
        || best.strip().use() == Use.DRIVE
        || section.route() == Use.WALK && best.strip().use() != Use.EDGE) {
      throw fail(center, "Part " + name.text() + " has no walk or edge at this arm station.");
    }
    var surface = Objects.requireNonNull(surfaces.get(best.at()));
    if (JunctionFittings.blocksWalk(
        surface.source,
        marks.station(road, station).stream()
            .map(column -> surfaces.get(column.at()))
            .filter(Objects::nonNull)
            .map(s -> s.source)
            .filter(column -> column.road() == road && column.station() == station)
            .toList())) {
      return null;
    }
    var base = new Position(best.at().x(), surface.top(), best.at().z());
    if (JunctionFittings.fullFooting(surface.source)) {
      footings.add(base);
    }
    requireSupport(surface, base, name);
    return base;
  }

  private void requireSupport(Surface surface, Position base, Name name) {
    var block = actual.get(base);
    if (surface.travel
        || block == null
        || !RoadLanes.bearing(block.state())
        || RoadMaterials.walkingHeight(block.state()) < 16) {
      throw fail(base, "Part " + name.text() + " needs a supporting walk or edge.");
    }
  }

  private static boolean closer(
      RoadDeck.Column candidate, RoadDeck.@Nullable Column best, Position center, boolean left) {
    if (best == null) {
      return true;
    }
    if (candidate.offset() != best.offset()) {
      return left ? candidate.offset() > best.offset() : candidate.offset() < best.offset();
    }
    long next = JunctionOutline.distance(candidate.at(), center);
    long previous = JunctionOutline.distance(best.at(), center);
    return next < previous
        || next == previous && JunctionOutline.PLAN.compare(candidate.at(), best.at()) < 0;
  }

  /// Travel toward the origin of the arm faces the part. The model's front points outward.
  private int turn(Position previous, Position station) {
    long dx = station.x() - previous.x();
    long dz = station.z() - previous.z();
    if (Math.abs(dx) == Math.abs(dz)) {
      throw fail(station, "The junction part has no unique outward turn.");
    }
    if (Math.abs(dx) > Math.abs(dz)) {
      return dx > 0 ? 0 : 2;
    }
    return dz > 0 ? 1 : 3;
  }

  private Position turned(Position origin, Position offset, int turn) {
    long x = offset.x();
    long z = offset.z();
    for (int i = 0; i < turn; i++) {
      long previous = x;
      x = Math.negateExact(z);
      z = previous;
    }
    return new Position(
        Math.addExact(origin.x(), x),
        Math.addExact(origin.y(), offset.y()),
        Math.addExact(origin.z(), z));
  }

  private void occupy(Position at, JunctionDetail.Fitting fitting) {
    var surface = surfaces.get(plan(at));
    if (!JunctionOutline.inside(site, at)
        || at.y() > Solved.MAX_HEIGHT
        || surface == null
        || at.y() <= surface.top()) {
      throw fail(at, "The junction part crosses the outline, deck or assembly bounds.");
    }
    if (surface.travel && at.y() - surface.top() <= Math.max(1, clearance)) {
      throw fail(at, "The junction part enters lane clearance.");
    }
    if (expected.put(at, fitting) != null) {
      throw fail(at, "The junction parts overlap.");
    }
    surface.formationTop = Math.max(surface.formationTop, at.y());
  }

  /// A separate passing road needs its own clear interval, including the raised top and step. Keep
  /// the fitting out of the next deck's underside as well.
  private void passage(Iterable<RoadDeck> roads) {
    for (var road : roads) {
      for (var column : road.columns()) {
        limit.poll();
        var at = column.at();
        var surface = surfaces.get(plan(at));
        if (surface == null
            || surface.formationTop == surface.top()
            || at.y() == outline.center().y()) {
          continue;
        }
        if (at.y() > outline.center().y() && at.y() - surface.formationTop <= clearance
            || at.y() < outline.center().y() && outline.center().y() - column.top() <= clearance) {
          throw fail(
              at,
              "The junction part conflicts with the clearance of road " + road.name().text() + ".");
        }
      }
    }
  }

  private Position plan(Position at) {
    return new Position(at.x(), outline.center().y(), at.z());
  }

  boolean footing(Position at) {
    return footings.contains(at);
  }

  boolean matches(Position at, JunctionDetail.@Nullable Fitting saved) {
    var fitting = expected.get(at);
    if (saved == null || fitting == null) {
      return saved == fitting;
    }
    return saved.name().equals(fitting.name())
        && saved.origin().equals(fitting.origin())
        && saved.turn() == fitting.turn()
        && saved.offset().equals(fitting.offset())
        && saved.role().equals(fitting.role());
  }

  private RoadDeck.Refusal fail(Position at, String reason) {
    return JunctionOutline.stop(outline.name(), at, reason);
  }
}
