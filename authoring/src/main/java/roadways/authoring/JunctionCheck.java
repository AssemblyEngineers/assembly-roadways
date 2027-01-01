package roadways.authoring;

import earthworks.authoring.Formation;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.JunctionDetail;
import roadways.JunctionForms;
import roadways.RoadForms;
import roadways.authoring.JunctionMarkCheck.Surface;

/// Independently check the actual proposed junction, including any retained ground on withdrawal.
final class JunctionCheck {
  private static final Name AT = new Name("at");
  private final Problem problem;
  private final JunctionDetail detail;
  private final RoadMeeting meeting;
  private final Map<Position, LoweredCell> cells;
  private final JunctionLimit limit;
  private Map<Position, Surface> columns = Map.of();
  private Map<Position, LoweredCell> expected = Map.of();
  private @Nullable JunctionPartCheck parts;

  JunctionCheck(
      Problem problem,
      JunctionDetail detail,
      RoadMeeting meeting,
      Map<Position, LoweredCell> cells,
      BooleanSupplier cancelled) {
    limit =
        new JunctionLimit(
            detail.name(),
            detail.removed() ? problem.bounds().min() : Objects.requireNonNull(detail.center()),
            cancelled);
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
    return check(problem, detail, formation, meeting, cancelled, RoadPeers.nearby(problem, true));
  }

  static RoadCheck.Result check(
      Problem problem,
      JunctionDetail detail,
      Formation.Decoded formation,
      RoadMeeting meeting,
      BooleanSupplier cancelled,
      RoadPeers.Neighborhood neighbors) {
    var forms = new ArrayList<Form>();
    var positions = new HashSet<Position>();
    for (var cell : detail.cells()) {
      if (cancelled.getAsBoolean()) {
        return new RoadCheck.Result(
            List.of(stop(problem, cell.at(), "The junction solve was canceled.")));
      }
      if (!positions.add(cell.at())) {
        return new RoadCheck.Result(List.of(stop(problem, cell.at(), "Duplicate junction write.")));
      }
    }
    var kit = detail.removed() ? null : problem.element().kitOrDefault(RoadSurface.KIT);
    List<Form> guarded;
    try {
      guarded = JunctionForms.forms(detail, kit);
    } catch (LoweringRefusal refusal) {
      return new RoadCheck.Result(
          List.of(
              stop(
                  problem,
                  Objects.requireNonNull(detail.center()),
                  Objects.requireNonNull(refusal.getMessage()))));
    }
    for (var form : guarded) {
      forms.add(
          switch (form) {
            case Form.GuardedSolid solid -> new Form.Solid(solid.box(), solid.part());
            case Form.Removal removal -> new Form.Clear(removal.box());
            default -> form;
          });
    }
    try {
      return RoadCheck.check(
          problem,
          forms,
          Map.of(),
          formation,
          meeting,
          detail,
          new RoadGround.Bases(Map.of(), Set.of()),
          at -> false,
          cancelled,
          neighbors);
    } catch (RoadDeck.Refusal refusal) {
      return new RoadCheck.Result(List.of(refusal.stop()));
    }
  }

  /// The saved column table and the meeting's winning cells must describe the same outline. Use the
  /// design's heights when validating the formation, including the top of each raised layer.
  static @Nullable Stop verify(
      Problem problem,
      JunctionDetail detail,
      Formation.Decoded formation,
      RoadMeeting meeting,
      CheckedJunctions junctions,
      Map<Position, LoweredCell> cells) {
    return verify(problem, detail, formation, meeting, junctions, cells, () -> false);
  }

  /// Check the design, its promised clearance and every lowered placement with the same
  /// cancellation signal as the capture and handover checks.
  static @Nullable Stop verify(
      Problem problem,
      JunctionDetail detail,
      Formation.Decoded formation,
      RoadMeeting meeting,
      CheckedJunctions junctions,
      Map<Position, LoweredCell> cells,
      BooleanSupplier cancelled) {
    var check = new JunctionCheck(problem, detail, meeting, cells, cancelled);
    return check.verify(junctions.outline(problem.element().name()), junctions.roads(), formation);
  }

  @Nullable Stop verify(
      @Nullable JunctionOutline outline, Iterable<RoadDeck> roads, Formation.Decoded formation) {
    try {
      var failure = outline(outline, roads);
      if (failure == null) {
        failure = formation(formation);
      }
      return failure == null ? material() : failure;
    } catch (RoadDeck.Refusal refusal) {
      return refusal.stop();
    } catch (ArithmeticException overflow) {
      return stop("A junction part or mark exceeds the coordinate range.");
    }
  }

  private @Nullable Stop outline(@Nullable JunctionOutline outline, Iterable<RoadDeck> roads) {
    var name = problem.element().name();
    if (!name.equals(detail.name())
        || detail.removed() != (outline == null)
        || detail.clearance() != RoadCheck.clearance(problem)) {
      return stop("The saved junction does not match its name, removal or clearance.");
    }
    if (outline != null) {
      if (!outline.center().equals(detail.center())
          || outline.radius() != detail.radius()
          || outline.style().driveOn() != detail.driveOn()
          || !detail.roads().equals(JunctionSpec.roads(problem.element()))) {
        return stop("The saved junction does not match its roads, center, radius or traffic side.");
      }
      var failure = design(outline, roads);
      if (failure != null) {
        return failure;
      }
    }
    return columns(outline, name);
  }

  /// Resolve the expected blocks separately from the ordered guarded writes. A stamp makes the
  /// Engine rotate explicit properties as well as offsets and fill the registry defaults.
  private @Nullable Stop design(JunctionOutline outline, Iterable<RoadDeck> roads) {
    var marks = new JunctionMarkCheck(outline, limit);
    columns = marks.check();
    var obstruction = checkOpenings();
    if (obstruction != null) {
      return obstruction;
    }
    var kit = problem.element().kitOrDefault(RoadSurface.KIT);
    var forms = new ArrayList<Form>();
    if (outline.style().ring() != null) {
      requireRingRoles(outline, kit);
    }
    for (var mark : outline.style().marks()) {
      limit.poll();
      if (!kit.hasRole(mark.paint())) {
        return stop("The junction kit lacks mark role " + mark.paint().text() + ".");
      }
    }
    parts =
        new JunctionPartCheck(
            outline,
            marks,
            limit,
            kit,
            problem.bounds(),
            detail.clearance(),
            columns,
            cells,
            forms);
    parts.check(roads);
    forms.addFirst(new Form.Cells(layers(kit, parts)));
    limit.poll();
    var lowered = problem.lower(forms);
    if (lowered instanceof LoweringRefused refused) {
      return stop("The junction kit cannot lower the expected placements: " + refused.causes());
    }
    expected = ((Lowered) lowered).cells();
    return null;
  }

  /// A crossing needs a bearing top on the opened border even though that border remains outside
  /// the drive graph. Use the finished layer, including any step, after lowering.
  private @Nullable Stop checkOpenings() {
    for (var surface : columns.values()) {
      limit.poll();
      if (!surface.crossing || surface.source.strip().use() == RoadDeck.Use.DRIVE) {
        continue;
      }
      var base = surface.source.at();
      var top = new Position(base.x(), surface.top(), base.z());
      var cell = cells.get(top);
      if (cell == null || !RoadLanes.bearing(cell.state())) {
        return stop(
            problem,
            top,
            "The opened "
                + surface.source.strip().name().text()
                + " needs a bearing surface at "
                + RoadDeck.Refusal.coordinates(top)
                + ". Check its kit paint.");
      }
    }
    return checkCrossingFaces();
  }

  /// A tread can meet the next walk along the road while leaving a jump across the curb. Compare
  /// the lowered tops in both directions, including the drive and the opened edge.
  private @Nullable Stop checkCrossingFaces() {
    for (var surface : columns.values()) {
      if (!surface.crossing) {
        continue;
      }
      limit.poll();
      var at = surface.source.at();
      for (var side : JunctionOutline.sides(at)) {
        var neighbor = columns.get(side);
        if (neighbor == null || !neighbor.crossing) {
          continue;
        }
        var first = cells.get(new Position(at.x(), surface.top(), at.z()));
        var second = cells.get(new Position(side.x(), neighbor.top(), side.z()));
        if (first == null || second == null) {
          continue;
        }
        double delta =
            (surface.top() - neighbor.top()) * 16
                + RoadMaterials.walkingHeight(first.state())
                - RoadMaterials.walkingHeight(second.state());
        boolean full = fullWalk(surface) && fullWalk(neighbor);
        if (Math.abs(delta) > (full ? 16 : 8)) {
          var step = full ? "one block" : "half a block";
          return stop(
              problem,
              at,
              "The crosswalk has a step above "
                  + step
                  + " between "
                  + RoadDeck.Refusal.coordinates(at)
                  + " and "
                  + RoadDeck.Refusal.coordinates(side)
                  + ". Move the grade beyond the crossing or choose paints and heights that meet within "
                  + step
                  + ".");
        }
      }
    }
    return null;
  }

  /// A full sidewalk keeps its original one-block limit, including its approach tread.
  private static boolean fullWalk(Surface surface) {
    var source = surface.source;
    boolean full = false;
    for (var strip : source.road().stripsAt(source.station())) {
      if (strip.use() == RoadDeck.Use.WALK && strip.width() > 0) {
        if (!strip.actual().equals(new Rational(1, 1))) {
          return false;
        }
        full = true;
      }
    }
    return full;
  }

  /// Check every declared band even when every cell of a curb or sidewalk is open at a mouth. The
  /// road list is also the source of the indices in the saved column table.
  private void requireRingRoles(JunctionOutline outline, Kit kit) {
    var ring = Objects.requireNonNull(outline.style().ring());
    requireRole(kit, ring.paint());
    requireRole(kit, ring.curb());
    ring.sidewalk().ifPresent(role -> requireRole(kit, role));
    for (var strip : ring.island()) {
      limit.poll();
      requireRole(kit, strip.paint());
    }
    var names = new HashSet<Name>();
    for (var arm : outline.arms()) {
      limit.poll();
      if (names.add(arm.road().name())) {
        for (var strip : arm.road().strips()) {
          limit.poll();
          requireRole(kit, strip.paint());
        }
        requireRole(kit, arm.road().stepRole());
      }
    }
    if (names.size() != detail.roads().size() || !names.containsAll(detail.roads())) {
      throw JunctionOutline.stop(
          detail.name(), Objects.requireNonNull(detail.center()), "The ring omits a named road.");
    }
    var site = problem.bounds();
    for (var surface : columns.values()) {
      limit.poll();
      var at = surface.source.at();
      if (!JunctionOutline.inside(site, at) || surface.top() > site.max().y()) {
        throw JunctionOutline.stop(detail.name(), at, "A ring column leaves the assembly.");
      }
    }
  }

  private void requireRole(Kit kit, Name role) {
    if (!kit.hasRole(role)) {
      throw JunctionOutline.stop(
          detail.name(),
          Objects.requireNonNull(detail.center()),
          "The junction kit lacks role " + role.text() + ".");
    }
  }

  private Map<Position, Part> layers(Kit kit, JunctionPartCheck parts) {
    var result = new LinkedHashMap<Position, Part>();
    for (var surface : columns.values()) {
      var at = surface.source.at();
      var role = RoadForms.role(surface.source.strip().use().ordinal());
      for (long y = at.y(); y <= surface.top(); y++) {
        limit.poll();
        var paint = surface.paintAt(y);
        if (!kit.hasRole(paint)) {
          throw JunctionOutline.stop(
              detail.name(), at, "The junction kit lacks role " + paint.text() + ".");
        }
        var position = new Position(at.x(), y, at.z());
        var state =
            y == at.y() + surface.rise && !parts.footing(position)
                ? SurfaceHeight.top(
                    kit,
                    paint,
                    surface.height,
                    new StopSubject(detail.name(), RoadSurface.KIT.name()),
                    position)
                : kit.role(paint);
        result.put(position, Part.of(role, paint.text(), state));
      }
    }
    return result;
  }

  private @Nullable Stop columns(@Nullable JunctionOutline outline, Name name) {
    var reported = new HashSet<Position>();
    for (var record : meeting.columns()) {
      limit.poll();
      var at = record.at();
      if (!name.equals(record.winner()) || !columns.containsKey(at) || !reported.add(at)) {
        return stop(problem, at, "The junction has a duplicate, extra or wrongly owned column.");
      }
    }
    var saved = new HashSet<Position>();
    for (var column : detail.columns()) {
      limit.poll();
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

  private static boolean matches(JunctionDetail.Column saved, Surface expected) {
    var source = expected.source;
    boolean opening = expected.crossing && source.strip().use() != RoadDeck.Use.DRIVE;
    int headroom = opening ? 2 : expected.travel ? 1 : 0;
    return (saved.headroom() < 0 || saved.headroom() == headroom)
        && saved.road().equals(source.road().name())
        && saved.strip().equals(source.strip().name())
        && saved.use() == source.strip().use().ordinal()
        && saved.top() == expected.top()
        && saved.formationTop() == expected.formationTop;
  }

  private @Nullable Stop formation(Formation.Decoded formation) {
    var rows = new ArrayList<Formation.Row>();
    for (var column : detail.columns()) {
      limit.poll();
      rows.add(RoadFiles.pin(column.at(), column.formationTop(), detail.clearance()));
    }
    try {
      RoadFiles.verifyFormation(rows, detail.claims(), detail.cells(), formation);
    } catch (LoweringRefusal mismatch) {
      return stop(Objects.requireNonNull(mismatch.getMessage()));
    }

    return null;
  }

  /// Every placement must be a lowered layer of the specified strip. Compare registry-complete
  /// states even where the kit omitted a default property.
  private @Nullable Stop material() {
    if (cells.size() != detail.cells().size()) {
      return stop("The lowered junction has missing or extra writes.");
    }
    int placements = 0;
    for (var write : detail.cells()) {
      limit.poll();
      var at = write.at();
      var cell = cells.get(at);
      if (cell == null || !write.target().equals(cell.state())) {
        return stop(problem, at, "The lowered junction does not match its saved material.");
      }
      if (write.action() == 0) {
        placements++;
        var failure = placement(at, cell, write.role());
        if (failure != null) {
          return failure;
        }
      } else if (write.action() == 1
          && !write.predecessor().equals(meeting.guardedClears().get(at))) {
        return stop(problem, at, "The junction clear has no matching guard.");
      }
    }
    return placements == expected.size()
        ? null
        : stop("The junction omits a surface or part layer.");
  }

  private @Nullable Stop placement(Position at, LoweredCell cell, String paint) {
    var intended = expected.get(at);
    var part = cell.part().orElse(null);
    var reference = intended == null ? null : intended.part().orElse(null);
    if (intended == null
        || reference == null
        || part == null
        || parts == null
        || !parts.matches(at, detail.part(at))) {
      return stop(
          problem, at, "The junction has an extra, missing or mismatched surface or part layer.");
    }
    if (!part.role().equals(reference.role())
        || !part.tag().equals(reference.tag())
        || !part.tag().equals(paint)
        || part.payload().isPresent()
        || RoadCheck.air(cell.state())
        || RoadCheck.openWater(cell.state())
        || cell.state().block().equals("minecraft:lava")) {
      return stop(problem, at, "The junction has the wrong paint or role at this layer.");
    }
    if (!intended.state().equals(cell.state())) {
      return stop(problem, at, "The lowered junction block differs from the kit or its turn.");
    }
    return null;
  }

  private Stop stop(String reason) {
    return stop(
        problem,
        detail.removed() ? problem.bounds().min() : Objects.requireNonNull(detail.center()),
        reason);
  }

  private static Stop stop(Problem problem, Position at, String reason) {
    return new Stop(reason, new Box(at, at), new StopSubject(problem.element().name(), AT));
  }
}
