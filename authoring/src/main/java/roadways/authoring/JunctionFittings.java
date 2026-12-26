package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import roadways.JunctionDetail;
import roadways.RoadForms;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Use;

/// Fit the kit's actual cells to the completed outline. A model can have empty spaces, so each
/// occupied offset gets its own position, guard and claim. Only the formation needs its peak.
final class JunctionFittings {
  private static final Position ZERO = new Position(0, 0, 0);
  private final JunctionOutline outline;
  private final Kit kit;
  private final JunctionLimit limit;
  private final Map<Position, Part> parts;
  private final Map<Position, JunctionDetail.Fitting> fittings = new LinkedHashMap<>();
  private final Map<Position, Long> peaks = new HashMap<>();
  private final Map<Position, Column> columns = new HashMap<>();
  private final Map<Name, Map<Position, Part>> models = new HashMap<>();
  private final List<Form> stamps = new ArrayList<>();

  JunctionFittings(
      JunctionOutline outline, Kit kit, JunctionLimit limit, Map<Position, Part> parts) {
    this.outline = outline;
    this.kit = kit;
    this.limit = limit;
    this.parts = parts;
  }

  /// Order matters for diagnostics. Check and place each instance in arm and declaration order.
  RoadPlacement place() {
    if (outline.style().parts().isEmpty()) {
      return new RoadPlacement(outline.columns(), parts);
    }
    for (var column : outline.columns()) {
      limit.poll();
      columns.put(column.at(), column);
    }
    for (var arm : outline.arms()) {
      boolean nearRight = (arm.direction() < 0) == (outline.style().driveOn() == 0);
      for (var fitting : outline.style().parts()) {
        limit.poll();
        if (fitting.side() != 1) {
          place(arm, fitting, nearRight);
        }
        if (fitting.side() != 0) {
          place(arm, fitting, !nearRight);
        }
      }
    }
    return new RoadPlacement(outline.columns(), parts, fittings, peaks, stamps);
  }

  private void place(Arm arm, JunctionStyle.Fitting fitting, boolean right) {
    int station = arm.station(fitting.back());
    var road = arm.road();
    var at = road.stations().get(station);
    var before = road.stations().get(arm.station(fitting.back() - 1));
    var base = base(arm, station, right, fitting.part());
    var origin = new Position(base.at().x(), base.top() + 1, base.at().z());
    int turn = turn(before, at);
    var model = models.computeIfAbsent(fitting.part(), this::model);
    limit.fittings(fittings.size() + model.size());
    if (!model.containsKey(ZERO)) {
      throw fail(fitting.part(), origin, "has no block at its origin");
    }

    for (var entry : model.entrySet()) {
      limit.poll();
      var paint = entry.getValue();
      var cell =
          new JunctionDetail.Fitting(
              fitting.part(), origin, turn, entry.getKey(), new Name(paint.tag()));
      add(cell, paint);
    }
    stamps.add(new Form.Stamp(new Anchor.At(origin), turn, model));
  }

  private Map<Position, Part> model(Name name) {
    return kit.part(
        name,
        (paint, block) -> {
          limit.poll();
          return Optional.of(Part.of(RoadForms.role(1), paint.text(), block));
        });
  }

  /// Find the first exterior strip beyond travel. A walk-only arm has to supply an edge.
  private Column base(Arm arm, int station, boolean right, Name part) {
    var road = arm.road();
    var center = road.stations().get(station);
    var use = road.strips().stream().anyMatch(s -> s.use() == Use.DRIVE) ? Use.DRIVE : Use.WALK;
    var facing = JunctionOutlineRoad.Section.of(road.stripsAt(station), use).facing(right);
    if (facing.size() < 2 || use == Use.WALK && facing.get(1).use() != Use.EDGE) {
      throw fail(part, center, "needs an exterior edge or walk on road " + road.name().text());
    }
    var border = facing.get(1);
    long offset = right ? border.offset() : border.offset() + border.width() - 1;
    Column best = null;
    long nearest = Long.MAX_VALUE;
    for (var column : outline.columns()) {
      limit.poll();
      if (column.road() == road
          && column.station() == station
          && column.offset() == offset
          && column.original().isPresent()) {
        long distance = JunctionOutline.distance(center, column.at());
        if (distance < nearest) {
          nearest = distance;
          best = column;
        }
      }
    }
    if (best == null) {
      throw fail(part, center, "has no supporting column on road " + road.name().text());
    }
    return best;
  }

  /// A step of the walked line is cardinal. The part faces outward, toward the arriving driver.
  private static int turn(Position before, Position at) {
    if (before.x() != at.x()) {
      return before.x() < at.x() ? 0 : 2;
    }
    return before.z() < at.z() ? 1 : 3;
  }

  private void add(JunctionDetail.Fitting fitting, Part paint) {
    var at = fitting.at();
    var base = new Position(at.x(), outline.center().y(), at.z());
    var column = columns.get(base);
    if (column == null) {
      throw fail(fitting.name(), at, "extends outside the outline");
    }
    if (at.y() <= column.top() || parts.putIfAbsent(at, paint) != null) {
      throw fail(fitting.name(), at, "overlaps the finished surface or another part");
    }
    fittings.put(at, fitting);
    peaks.merge(base, at.y(), Math::max);
  }

  private RoadDeck.Refusal fail(Name part, Position at, String reason) {
    return JunctionOutline.stop(
        outline.name(), at, "Part " + part.text() + " " + reason + " at " + at + ".");
  }
}
