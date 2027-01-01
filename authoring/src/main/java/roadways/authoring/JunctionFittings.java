package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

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
  private final List<String> notices = new ArrayList<>();

  JunctionFittings(
      JunctionOutline outline, Kit kit, JunctionLimit limit, Map<Position, Part> parts) {
    this.outline = outline;
    this.kit = kit;
    this.limit = limit;
    this.parts = parts;
  }

  /// The current support and heading come from members alone. A peer cannot see the kit model.
  record Request(Name name, Position origin, int turn, boolean island) {
    boolean matches(JunctionDetail.Fitting fitting) {
      return name.equals(fitting.name())
          && origin.equals(fitting.origin())
          && turn == fitting.turn();
    }
  }

  static List<Request> requests(JunctionOutline outline, JunctionLimit limit) {
    return requests(outline, limit, null, new ArrayList<>());
  }

  /// A proposed radius must have room for the origin of every requested part. The kit can require
  /// further space, but the support and the origin follow from the members alone.
  static void checkTrial(JunctionOutline outline, JunctionLimit limit, Box site) {
    var origins = new HashSet<Position>();
    for (var request : requests(outline, limit, site, new ArrayList<>())) {
      limit.poll();
      var at = request.origin();
      if (at.y() > Solved.MAX_HEIGHT || !JunctionOutline.inside(site, at) || !origins.add(at)) {
        throw new JunctionRingLayout.NoFit(
            "Part "
                + request.name().text()
                + " has an occupied or out-of-bounds origin at "
                + RoadDeck.Refusal.coordinates(at)
                + ".");
      }
    }
  }

  private record Station(RoadDeck road, int number) {}

  /// Index only original exterior columns. The outline's plan order supplies the tie break.
  private static Map<Station, List<Column>> supports(JunctionOutline outline, JunctionLimit limit) {
    var supports = new HashMap<Station, List<Column>>();
    for (var column : outline.columns()) {
      limit.poll();
      if (column.original().isPresent() && column.strip().use() != Use.DRIVE) {
        var station = new Station(column.road(), column.station());
        supports.computeIfAbsent(station, _ -> new ArrayList<>()).add(column);
      }
    }
    return supports;
  }

  private static List<Request> requests(
      JunctionOutline outline, JunctionLimit limit, @Nullable Box trial, List<String> notices) {
    var requests = new ArrayList<Request>();
    var ring = outline.style().ring();
    if (ring != null && ring.centerPart().isPresent()) {
      limit.fittings(1);
      requests.add(center(outline, limit, ring.centerPart().orElseThrow()));
    }
    if (outline.style().parts().isEmpty()) {
      return requests;
    }
    var supports = supports(outline, limit);
    for (var arm : outline.arms()) {
      boolean nearRight = (arm.direction() < 0) == (outline.style().driveOn() == 0);
      for (var fitting : outline.style().parts()) {
        limit.poll();
        limit.fittings(requests.size() + (fitting.side() == 2 ? 2 : 1));
        if (fitting.side() != 1) {
          request(outline, limit, arm, fitting, nearRight, supports, trial, requests, notices);
        }
        if (fitting.side() != 0) {
          request(outline, limit, arm, fitting, !nearRight, supports, trial, requests, notices);
        }
      }
    }
    return requests;
  }

  /// The center part faces forward and stands on the finished height of the innermost strip.
  private static Request center(JunctionOutline outline, JunctionLimit limit, Name part) {
    var center = outline.center();
    for (var column : outline.columns()) {
      limit.poll();
      if (column.at().equals(center)) {
        return new Request(part, new Position(center.x(), column.top() + 1, center.z()), 0, true);
      }
    }
    throw fail(outline, part, center, "has no supporting column on the island");
  }

  /// Order matters for diagnostics. Check and place each instance in arm and declaration order.
  RoadPlacement place() {
    if (!outline.style().hasParts()) {
      return new RoadPlacement(outline.columns(), parts);
    }
    for (var column : outline.columns()) {
      limit.poll();
      columns.put(column.at(), column);
    }
    for (var request : requests(outline, limit, null, notices)) {
      place(request);
    }
    return new RoadPlacement(outline.columns(), parts, fittings, peaks, stamps, notices);
  }

  private static void request(
      JunctionOutline outline,
      JunctionLimit limit,
      Arm arm,
      JunctionStyle.Fitting fitting,
      boolean right,
      Map<Station, List<Column>> supports,
      @Nullable Box trial,
      List<Request> requests,
      List<String> notices) {
    int station = arm.station(fitting.back());
    var road = arm.road();
    var at = road.stations().get(station);
    var before = road.stations().get(arm.station(fitting.back() - 1));
    var columns = supports.getOrDefault(new Station(road, station), List.of());
    var base = base(limit, road, station, right, columns);
    if (base == null || trial != null && base.opened()) {
      var failure =
          fail(
              outline,
              fitting.part(),
              at,
              "has no supporting column on road " + road.name().text());
      if (trial != null) {
        throw new JunctionRingLayout.NoFit(Objects.requireNonNull(failure.getMessage()));
      }
      throw failure;
    }
    var origin = new Position(base.at().x(), base.top() + 1, base.at().z());
    if (blocksWalk(base, columns)) {
      notices.add(
          " Part "
              + fitting.part().text()
              + " was left out at "
              + RoadDeck.Refusal.coordinates(base.at())
              + " to keep the walk on "
              + road.name().text()
              + " open. Give it a wider walk or a supporting edge.");
      return;
    }
    requests.add(new Request(fitting.part(), origin, turn(before, at), false));
  }

  /// A post on a walk needs a second, face-adjacent cell of that walk at the same height.
  static boolean blocksWalk(Column base, List<Column> station) {
    if (base.strip().use() != Use.WALK || base.opened()) {
      return false;
    }
    for (var neighbor : station) {
      if (neighbor.strip().name().equals(base.strip().name())
          && !neighbor.opened()
          && neighbor.height().equals(base.height())
          && neighbor.step().isEmpty()
          && JunctionOutline.sides(base.at()).contains(neighbor.at())) {
        return false;
      }
    }
    return true;
  }

  /// A junction owns the entire footing. Only its post's own cell needs the full paint.
  static boolean fullFooting(Column column) {
    return column.strip().use() == Use.WALK
        && !column.opened()
        && column.height().denominator() != 1
        && column.step().isEmpty();
  }

  private void place(Request request) {
    var origin = request.origin();
    int turn = request.turn();
    var base = columns.get(new Position(origin.x(), outline.center().y(), origin.z()));
    if (base != null && fullFooting(base)) {
      var at = new Position(origin.x(), origin.y() - 1, origin.z());
      var paint = base.strip().paint();
      parts.put(at, Part.of(RoadForms.role(Use.WALK.ordinal()), paint.text(), kit.role(paint)));
    }
    var model = models.computeIfAbsent(request.name(), this::model);
    limit.fittings(fittings.size() + model.size());
    if (!model.containsKey(ZERO)) {
      throw fail(outline, request.name(), origin, "has no block at its origin");
    }

    for (var entry : model.entrySet()) {
      limit.poll();
      var paint = entry.getValue();
      var cell =
          new JunctionDetail.Fitting(
              request.name(), origin, turn, entry.getKey(), new Name(paint.tag()));
      var ring = outline.style().ring();
      if (request.island()
          && Objects.requireNonNull(ring).bandDistance(outline.center(), cell.at())
              > ring.innerRadius() * ring.innerRadius()) {
        throw fail(outline, request.name(), cell.at(), "extends beyond the innermost island strip");
      }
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

  /// Search the actual station band outward from the travel envelope. On a slant the nearest
  /// nominal offset may belong to a different station. A walk-only arm needs an exterior edge.
  private static @Nullable Column base(
      JunctionLimit limit, RoadDeck road, int station, boolean right, List<Column> columns) {
    var center = road.stations().get(station);
    var use = road.strips().stream().anyMatch(s -> s.use() == Use.DRIVE) ? Use.DRIVE : Use.WALK;
    var section = JunctionOutlineRoad.Section.of(road.stripsAt(station), use);
    if (section.last() < section.first()) {
      return null;
    }
    var outer = section.strips().get(right ? section.last() : section.first());
    long boundary = right ? outer.offset() + outer.width() - 1 : outer.offset();
    Column best = null;
    long closest = Long.MAX_VALUE;
    long nearest = Long.MAX_VALUE;
    for (var column : columns) {
      limit.poll();
      if (column.strip().use() == use) {
        continue;
      }
      long outward = right ? column.offset() - boundary : boundary - column.offset();
      if (outward <= 0 || outward > closest) {
        continue;
      }
      long distance = JunctionOutline.distance(center, column.at());
      // The outline already visits smaller z, then smaller x first.
      if (outward < closest || distance < nearest) {
        closest = outward;
        nearest = distance;
        best = column;
      }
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
      throw fail(outline, fitting.name(), at, "extends outside the outline");
    }
    if (at.y() <= column.top() || parts.putIfAbsent(at, paint) != null) {
      throw fail(outline, fitting.name(), at, "overlaps the finished surface or another part");
    }
    fittings.put(at, fitting);
    peaks.merge(base, at.y(), Math::max);
  }

  private static RoadDeck.Refusal fail(
      JunctionOutline outline, Name part, Position at, String reason) {
    return JunctionOutline.stop(
        outline.name(),
        at,
        "Part "
            + part.text()
            + " "
            + reason
            + " at ("
            + at.x()
            + ", "
            + at.y()
            + ", "
            + at.z()
            + ").");
  }
}
