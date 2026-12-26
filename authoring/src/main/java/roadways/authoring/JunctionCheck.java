package roadways.authoring;

import earthworks.authoring.Formation;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.JunctionDetail;
import roadways.JunctionForms;
import roadways.RoadForms;

/// Independently check the actual proposed junction, including any retained ground on withdrawal.
final class JunctionCheck {
  private static final Name AT = new Name("at");
  private final Problem problem;
  private final JunctionDetail detail;
  private final RoadMeeting meeting;
  private final Map<Position, LoweredCell> cells;
  private final Map<Position, JunctionOutline.Column> columns = new HashMap<>();

  private JunctionCheck(
      Problem problem,
      JunctionDetail detail,
      RoadMeeting meeting,
      Map<Position, LoweredCell> cells) {
    this.problem = problem;
    this.detail = detail;
    this.meeting = meeting;
    this.cells = cells;
  }

  /// Reuse the actual lowerer's ordered forms. Problem.lower checks part shape and collisions
  /// without consulting the world, so the guard and ground checks run against the capture below.
  static RoadCheck.Result check(
      Problem problem, JunctionDetail detail, Formation.Decoded formation, RoadMeeting meeting) {
    return check(problem, detail, formation, meeting, () -> false);
  }

  static RoadCheck.Result check(
      Problem problem,
      JunctionDetail detail,
      Formation.Decoded formation,
      RoadMeeting meeting,
      BooleanSupplier cancelled) {
    var forms = new ArrayList<Form>();
    var positions = new HashSet<Position>();
    for (var cell : detail.cells()) {
      if (cancelled.getAsBoolean()) {
        return new RoadCheck.Result(
            List.of(stop(problem, cell.at(), "The junction solve was canceled.")), false);
      }
      if (!positions.add(cell.at())) {
        return new RoadCheck.Result(
            List.of(stop(problem, cell.at(), "Duplicate junction write.")), false);
      }
    }
    var kit = detail.removed() ? null : problem.element().kitOrDefault(RoadSurface.KIT);
    for (var form : JunctionForms.forms(detail, kit)) {
      forms.add(
          switch (form) {
            case Form.GuardedSolid solid -> new Form.Solid(solid.box(), solid.part());
            case Form.Removal removal -> new Form.Clear(removal.box());
            default -> form;
          });
    }
    try {
      return RoadCheck.check(problem, forms, Map.of(), formation, meeting, detail, cancelled);
    } catch (RoadDeck.Refusal refusal) {
      return new RoadCheck.Result(List.of(refusal.stop()), false);
    }
  }

  /// The saved column table and the meeting's winning cells must describe the same outline. Use the
  /// design's heights when validating the formation, including the top of each raised layer.
  static Stop verify(
      Problem problem,
      JunctionDetail detail,
      Formation.Decoded formation,
      RoadMeeting meeting,
      CheckedJunctions junctions,
      Map<Position, LoweredCell> cells) {
    var check = new JunctionCheck(problem, detail, meeting, cells);
    var failure = check.outline(junctions.outline(problem.element().name()));
    if (failure != null) {
      return failure;
    }
    failure = check.formation(formation);
    return failure == null ? check.material() : failure;
  }

  private Stop outline(JunctionOutline outline) {
    var name = problem.element().name();
    if (!name.equals(detail.name())
        || detail.removed() != (outline == null)
        || detail.clearance() != RoadCheck.clearance(problem)) {
      return stop("The saved junction does not match its name, removal or clearance.");
    }
    if (outline != null) {
      if (!outline.center().equals(detail.center())
          || outline.radius() != detail.radius()
          || !detail.roads().equals(JunctionSpec.roads(problem.element()))) {
        return stop("The saved junction does not match its roads, center or radius.");
      }
      for (var column : outline.columns()) {
        columns.put(column.at(), column);
      }
    }

    return columns(outline, name);
  }

  private Stop columns(JunctionOutline outline, Name name) {
    var reported = new HashSet<Position>();
    for (var record : meeting.columns()) {
      var at = record.at();
      if (!name.equals(record.winner()) || !columns.containsKey(at) || !reported.add(at)) {
        return stop(problem, at, "The junction has a duplicate, extra or wrongly owned column.");
      }
    }
    var saved = new HashSet<Position>();
    for (var column : detail.columns()) {
      var at = column.at();
      var expected = columns.get(at);
      if (expected == null || !saved.add(at) || !matches(column, expected)) {
        return stop(problem, at, "The saved column does not match its junction strip or top.");
      }
    }
    if (outline != null) {
      for (var column : outline.columns()) {
        if (!saved.contains(column.at()) || !reported.contains(column.at())) {
          return stop(problem, column.at(), "The junction omits an outline column.");
        }
      }
    }
    return null;
  }

  private static boolean matches(JunctionDetail.Column saved, JunctionOutline.Column expected) {
    return saved.road().equals(expected.road().name())
        && saved.strip().equals(expected.strip().name())
        && saved.use() == expected.strip().use().ordinal()
        && saved.top() == expected.top();
  }

  private Stop formation(Formation.Decoded formation) {
    var rows = new ArrayList<Formation.Row>();
    for (var column : detail.columns()) {
      rows.add(RoadFiles.pin(column.at(), column.top(), detail.clearance()));
    }
    try {
      RoadFiles.verifyFormation(rows, detail.claims(), formation);
    } catch (LoweringRefusal mismatch) {
      return stop(mismatch.getMessage());
    }

    return null;
  }

  /// Every placement must be a lowered layer of the specified strip. Compare registry-complete
  /// states even where the kit omitted a default property.
  private Stop material() {
    if (cells.size() != detail.cells().size()) {
      return stop("The lowered junction has missing or extra writes.");
    }
    for (var write : detail.cells()) {
      var at = write.at();
      var cell = cells.get(at);
      if (cell == null || !write.target().equals(cell.state())) {
        return stop(problem, at, "The lowered junction does not match its saved material.");
      }
      if (write.action() == 0) {
        var failure = placement(at, cell);
        if (failure != null) {
          return failure;
        }
      } else if (write.action() == 1
          && !write.predecessor().equals(meeting.guardedClears().get(at))) {
        return stop(problem, at, "The junction clear has no matching guard.");
      }
    }
    return null;
  }

  private Stop placement(Position at, LoweredCell cell) {
    var column = columns.get(new Position(at.x(), detail.center().y(), at.z()));
    var part = cell.part().orElse(null);
    if (column == null || at.y() < column.at().y() || at.y() > column.top() || part == null) {
      return stop(problem, at, "The junction has an extra or missing surface layer.");
    }
    var paint =
        column.step().filter(at::equals).isPresent()
            ? column.road().stepRole()
            : column.strip().paint();
    var use = column.strip().use();
    if (!part.role().equals(RoadForms.role(use.ordinal()))
        || !part.tag().equals(paint.text())
        || RoadCheck.air(cell.state())
        || RoadCheck.openWater(cell.state())
        || cell.state().block().equals("minecraft:lava")) {
      return stop(problem, at, "The junction has the wrong paint or role at this layer.");
    }
    return null;
  }

  private Stop stop(String reason) {
    return stop(problem, detail.removed() ? problem.bounds().min() : detail.center(), reason);
  }

  private static Stop stop(Problem problem, Position at, String reason) {
    return new Stop(reason, new Box(at, at), new StopSubject(problem.element().name(), AT));
  }
}
