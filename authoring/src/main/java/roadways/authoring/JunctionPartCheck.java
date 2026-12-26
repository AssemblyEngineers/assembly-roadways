package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.JunctionDetail;
import roadways.RoadForms;
import roadways.authoring.JunctionMarkCheck.Surface;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.RoadDeck.Use;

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
  }

  /// Resolve even a model whose side or station cannot supply a footing.
  void check(Iterable<RoadDeck> roads) {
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
      passage(roads);
    }
  }

  private Map<Position, Part> model(Name name) {
    if (!kit.hasPart(name)) {
      throw fail(outline.center(), "The junction kit lacks part " + name.text() + ".");
    }
    var model =
        kit.part(
            name,
            (paint, block) -> {
              limit.poll();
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
    var origin = new Position(base.x(), base.y() + 1, base.z());
    int turn =
        turn(road.stations().get(arm.station(request.back() - 1)), road.stations().get(station));
    var model = models.get(request.part());
    remaining -= model.size();
    if (remaining < 0) {
      throw fail(origin, "The junction has missing part blocks.");
    }
    for (var entry : model.entrySet()) {
      limit.poll();
      var offset = entry.getKey();
      var role = new Name(entry.getValue().tag());
      var fitting = new JunctionDetail.Fitting(request.part(), origin, turn, offset, role);
      occupy(turned(origin, offset, turn), fitting);
    }
    forms.add(new Form.Stamp(new Anchor.At(origin), turn, model));
  }

  /// Use the first occupied exterior offset. Among repeated walked offsets, choose the closest
  /// column to the selected station, with plan order breaking ties.
  private Position support(RoadDeck road, int station, boolean left, Name name) {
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
    var surface = surfaces.get(best.at());
    var base = new Position(best.at().x(), surface.top(), best.at().z());
    var block = actual.get(base);
    if (surface.travel
        || block == null
        || !RoadLanes.bearing(block.state())
        || RoadMaterials.walkingHeight(block.state()) < 16) {
      throw fail(base, "Part " + name.text() + " needs a supporting walk or edge.");
    }
    return base;
  }

  private static boolean closer(
      RoadDeck.Column candidate, RoadDeck.Column best, Position center, boolean left) {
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
    if (!JunctionOutline.inside(site, at) || surface == null || at.y() <= surface.top()) {
      throw fail(at, "The junction part crosses the outline, deck or site bounds.");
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

  boolean matches(Position at, JunctionDetail.Fitting saved) {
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
