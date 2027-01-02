package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.JunctionDetail;

/// Checks a road's finished blocks against the design and the captured world before any proposal.
final class RoadCheck {
  /// The first cell that needs a cut for travel, in clearance check order. A fit records only that
  /// a design element names this one, even if its areas miss that cell.
  record Result(
      List<Stop> stops,
      boolean hasFit,
      @Nullable Position firstCut,
      List<String> pendingApproaches,
      List<Stop> warnings,
      Set<Position> connectedWalks) {
    Result(List<Stop> stops) {
      this(stops, false, null, List.of(), List.of(), Set.of());
    }

    boolean requiresCut() {
      return firstCut != null;
    }
  }

  private static final Name LINE = new Name("line");
  private static final Name TYPE = new Name("type");
  private static final Name KIT = new Name("kit");

  private final Problem problem;
  private final Name location;
  private final Map<Position, LoweredCell> cells;
  private final List<Stop> stops = new ArrayList<>();
  private @Nullable Position firstCut;
  private final NaturalGround natural;
  private final List<Name> fitted;
  private final RoadGround.Bases bases;
  private final Map<Position, Integer> hanging;
  private final Predicate<Position> slantedCliff;
  private final RoadPeers.Neighborhood neighbors;
  private final Map<Position, Formation.Row> pins = new LinkedHashMap<>();
  private @Nullable HandoverCheck handover;
  private final TreeMap<Position, Formation.Claim> claims =
      new TreeMap<>(
          Comparator.comparingLong(Position::x)
              .thenComparingLong(Position::z)
              .thenComparingLong(Position::y));

  private RoadCheck(
      Problem problem,
      Lowered lowered,
      Formation.Decoded formation,
      boolean junction,
      RoadGround.Bases bases,
      Predicate<Position> slantedCliff,
      RoadPeers.Neighborhood neighbors) {
    this.neighbors = neighbors;
    this.bases = bases;
    hanging = bases.hanging();
    this.slantedCliff = slantedCliff;
    this.problem = problem;
    location = junction ? new Name("at") : LINE;
    cells = lowered.cells();
    natural = NaturalGround.read(problem);
    fitted = problem.namedBy(new Name("fits"));
    for (var row : formation.rows()) {
      pins.put(new Position(row.x(), 0, row.z()), row);
    }
    for (var claim : formation.claims()) {
      claims.put(new Position(claim.x(), claim.fromY(), claim.z()), claim);
    }
  }

  /// Check a road that asks for no fitted cuts.
  static List<Stop> check(
      Problem problem, List<Form> forms, Map<Position, BlockState> declaredWaterChanges) {
    return check(problem, forms, declaredWaterChanges, new Formation.Decoded(List.of(), List.of()));
  }

  /// Lower the complete road, including clears and restorations, in lowerer order. Give the
  /// equivalent unguarded forms since Problem.lower reads no ground. A water declaration gives the
  /// exact intended final state at a cell with an explicit water change. Ordinary roads have no
  /// such declarations. Return the first stop for each failed row, or an empty list when the road
  /// passes. Only rows decoded from the finished formation can reserve clearance for a fitted
  /// earthwork to cut.
  static List<Stop> check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation) {
    return check(problem, forms, declaredWaterChanges, formation, null).stops();
  }

  /// With a finished column table, also check the ownership and connections of the joined roads.
  static Result check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation,
      @Nullable RoadMeeting meeting) {
    return check(problem, forms, declaredWaterChanges, formation, meeting, null);
  }

  /// Apply the same capture, custody, restoration, clearance and water rules to both participants.
  static Result check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation,
      @Nullable RoadMeeting meeting,
      @Nullable JunctionDetail junction) {
    return check(problem, forms, declaredWaterChanges, formation, meeting, junction, () -> false);
  }

  static Result check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation,
      @Nullable RoadMeeting meeting,
      @Nullable JunctionDetail junction,
      BooleanSupplier cancelled) {
    return check(
        problem,
        forms,
        declaredWaterChanges,
        formation,
        meeting,
        junction,
        Map.of(),
        at -> false,
        cancelled);
  }

  /// Only winning bases of high-ground spans can rely on a tunnel cut. The cliff survey explains a
  /// stop at a bridge column.
  static Result check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation,
      @Nullable RoadMeeting meeting,
      @Nullable JunctionDetail junction,
      Map<Position, Integer> hanging,
      Predicate<Position> slantedCliff,
      BooleanSupplier cancelled) {
    return check(
        problem,
        forms,
        declaredWaterChanges,
        formation,
        meeting,
        junction,
        new RoadGround.Bases(hanging, Set.of()),
        slantedCliff,
        cancelled,
        RoadPeers.nearby(problem, junction != null));
  }

  static Result check(
      Problem problem,
      List<Form> forms,
      Map<Position, BlockState> declaredWaterChanges,
      Formation.Decoded formation,
      @Nullable RoadMeeting meeting,
      @Nullable JunctionDetail junction,
      RoadGround.Bases bases,
      Predicate<Position> slantedCliff,
      BooleanSupplier cancelled,
      RoadPeers.Neighborhood neighbors) {
    var result = problem.lower(forms);
    if (result instanceof LoweringRefused refused) {
      return refused(problem, refused, junction);
    }

    var check =
        new RoadCheck(
            problem, (Lowered) result, formation, junction != null, bases, slantedCliff, neighbors);
    var lanes = new RoadLanes(problem, check.cells, junction != null, neighbors);
    var band = lanes.band(problem.element().name());
    if (band != null && band.disconnected() != null) {
      check.stop(
          band.disconnected(),
          LINE,
          "The taper leaves a disconnected column here. Lengthen the road or adjust the line and width.");
      return new Result(List.copyOf(check.stops));
    }
    if (band != null && band.invalid() != null) {
      check.stop(
          band.invalid(),
          TYPE,
          "The taper is too short. Increase its length, lengthen the road or reduce the width change.");
      return new Result(List.copyOf(check.stops));
    }
    MeetingCheck election = null;
    if (meeting != null) {
      var junctions = new CheckedJunctions(problem, junction != null, cancelled, neighbors);
      if (junction != null) {
        var failed =
            JunctionCheck.verify(
                problem, junction, formation, meeting, junctions, check.cells, cancelled);
        if (failed != null) {
          return new Result(List.of(failed));
        }
      }
      election =
          new MeetingCheck(
              problem,
              check.cells,
              lanes,
              meeting,
              meeting.decks(),
              junctions,
              check::observe,
              check::restoration,
              check::matchesVegetation,
              check::walkingSurface,
              check::standingSeamClear);
      election.fittings(junction);
      check.handover =
          new HandoverCheck(
              problem, election, meeting, check.cells, check::claimAt, check::fittedPlantRelease);
      var failure = check.meetingFailure(junctions, election, formation, meeting, cancelled);
      if (failure == null) {
        failure = election.checkClearances(neighbors, cancelled);
      }
      if (failure != null) {
        return new Result(List.of(failure));
      }
    }
    check.surfaces(lanes, meeting, election, junction, cancelled);
    check.changes(declaredWaterChanges, junction);
    check.rootedClears();
    var pending = election == null ? List.<String>of() : election.pendingApproaches();
    var warnings = election == null ? List.<Stop>of() : election.warnings();
    var connected = election == null ? Set.<Position>of() : election.connectedWalks();
    return new Result(
        List.copyOf(check.stops),
        !check.fitted.isEmpty(),
        check.firstCut,
        pending,
        warnings,
        connected);
  }

  /// A junction checks the opened strips as well as travel. An ordinary road checks the full travel
  /// clearance and the soil directly covering a border separately.
  private void surfaces(
      RoadLanes lanes,
      @Nullable RoadMeeting meeting,
      @Nullable MeetingCheck election,
      @Nullable JunctionDetail junction,
      BooleanSupplier cancelled) {
    if (junction != null) {
      clearance(
          Objects.requireNonNull(election).clearanceTops(),
          lanes,
          "junction travel surface",
          election,
          cancelled);
      return;
    }
    travel(lanes, election, cancelled);
    if (election != null && stops.isEmpty()) {
      buriedStrips(Objects.requireNonNull(meeting), election, cancelled);
    }
  }

  private void connected(RoadLanes lanes) {
    var gap = lanes.gap();
    if (gap == null) {
      return;
    }
    if (lanes.hasDrive()) {
      stop(gap, TYPE, "The lane surface breaks here. Check the drive strips and their kit paint.");
    } else {
      stop(gap, TYPE, "The walk surface breaks here. Use paving or steps for the walk strips.");
    }
  }

  /// A handover exists only when the check has meeting evidence.
  private HandoverCheck requiredHandover() {
    return Objects.requireNonNull(handover);
  }

  /// Establish the winning deck and its exposed rails before checking custody.
  private @Nullable Stop meetingFailure(
      CheckedJunctions junctions,
      MeetingCheck election,
      Formation.Decoded formation,
      RoadMeeting meeting,
      BooleanSupplier cancelled) {
    var failure = election.check();
    if (failure == null && !junctions.target() && bases.hasRailBases()) {
      failure = rails(election, cancelled);
    }
    if (failure == null) {
      failure = meetingFormation(junctions, election, formation, meeting);
    }
    if (failure == null) {
      failure = requiredHandover().custody();
    }
    return failure == null ? retirementClearance(election, meeting) : failure;
  }

  /// Check the finished route after the election has assigned the lost columns.
  private void travel(RoadLanes lanes, @Nullable MeetingCheck election, BooleanSupplier cancelled) {
    connected(lanes);
    steps(lanes);
    clearance(lanes.tops(), lanes, lanes.hasDrive() ? "lane" : "walk", null, cancelled);
    if (stops.isEmpty() && election != null) {
      var failure =
          election.walkFaces(this::crossingClear, this::clearRail, this::openingRail, cancelled);
      if (failure == null) {
        failure = election.walkTapers(this::crossingClear, this::openingRail, cancelled);
      }
      if (failure == null) {
        failure = election.walkCrossings(hanging, this::crossingClear, this::clearRail, cancelled);
      }
      if (failure != null) {
        stops.add(failure);
        return;
      }
    }
    if (stops.isEmpty()
        && !lanes.hasDrive()
        && (bases.hasRailBases() || election != null && election.hangingRoute())) {
      walk(lanes, election, cancelled);
    }
  }

  /// Check every proposed body on a railed deck, including the outer strips of a drive road. Only
  /// verified rail positions can participate in an upper-layer handover.
  private @Nullable Stop rails(MeetingCheck election, BooleanSupplier cancelled) {
    for (var entry : cells.entrySet()) {
      var at = entry.getKey();
      if (cancelled.getAsBoolean()) {
        return election.stop(at, "The road solve was canceled.");
      }
      var part = entry.getValue().part().orElse(null);
      if (part == null || part.role().spatialClass() != SpatialClass.BODY) {
        continue;
      }
      if (!election.acceptRail(at, bases)
          || !railPaint(part.tag(), hanging.getOrDefault(election.railBase(at), 0))) {
        var edge = bases.standingRails().isEmpty() ? "hanging" : "railed";
        return election.stop(
            at, "A railing must stand directly above an exposed " + edge + " edge.");
      }
    }
    return null;
  }

  /// A railing leaves the deck intact underneath it, but the occupied column cannot carry a walk.
  private void walk(RoadLanes lanes, @Nullable MeetingCheck election, BooleanSupplier cancelled) {
    var open = new LinkedHashMap<Position, WalkingSurface>();
    for (var entry : lanes.footprint().entrySet()) {
      var plan = entry.getKey();
      if (cancelled.getAsBoolean()) {
        stop(plan, LINE, "The road solve was canceled.");
        return;
      }
      if (!entry.getValue().walk()) {
        continue;
      }
      if (lanes.lost(plan)) {
        var peer = Objects.requireNonNull(election).peerWalk(plan);
        if (peer != null && crossingClear(peer.at())) {
          open.put(plan, peer);
        } else if (!election.guardedPeer(plan, this::clearRail)) {
          stop(
              election.top(plan),
              LINE,
              "The crossing blocks the walk. Widen the path or adjust its line.");
          return;
        }
        continue;
      }
      var top = Objects.requireNonNull(lanes.tops().get(plan));
      var above = cells.get(new Position(top.x(), top.y() + 1, top.z()));
      if (above == null || air(above.state())) {
        var surface = walkingSurface(top);
        if (surface == null) {
          return;
        }
        open.put(plan, surface);
      }
    }
    var gap = lanes.walkGap(open, cancelled);
    if (gap != null) {
      stop(gap, LINE, "The railings block the walk. Widen the path or adjust its line.");
    }
  }

  /// The neighbor alone can retire its rail. Check every higher block separately.
  private boolean openingRail(Position at, Name owner) {
    return !cells.containsKey(at)
        && requiredHandover().openingRail(at, owner)
        && crossingClear(at, clearance(problem) - 1);
  }

  /// A peer rail can already stand in the capture, or still await construction. Only its own first
  /// layer is exempt from the ordinary clearance check.
  private boolean clearRail(Position rail, BlockState paint) {
    var cell = cells.get(rail);
    var state = cell == null ? captured(rail) : cell.state();
    return state != null
        && (air(state) || paint.equals(state) || cell == null && handoverClears(rail, state))
        && crossingClear(rail, clearance(problem) - 1);
  }

  /// A standing seam can use the local road's exact fitted pin, just as clearance does. A peer can
  /// only prove its own cut. Defer bare dry ground there, while checking actual obstructions,
  /// occupied layers and protected blocks in this solve.
  private boolean standingSeamClear(Position top, boolean local) {
    for (long rise = 1; rise <= Math.max(1, clearance(problem)); rise++) {
      var at = new Position(top.x(), top.y() + rise, top.z());
      var cell = cells.get(at);
      var state = cell == null ? captured(at) : cell.state();
      if (state == null) {
        return false;
      }
      if (local ? !leavesAir(top, at, state, cell) : !peerSeamClear(at, state, cell)) {
        return false;
      }
    }
    return true;
  }

  private boolean peerSeamClear(Position at, BlockState state, @Nullable LoweredCell cell) {
    if (air(state)) {
      return true;
    }
    if (cell != null) {
      return false;
    }
    var one = List.of(at);
    return handoverClears(at, state)
        || dryGround(state)
            && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())
            && !problem.builders(one).containsKey(at)
            && !problem.ownBlocks(one).contains(at);
  }

  /// A crossing needs the same clear space as the local walk. A peer without accepted paint still
  /// has to check its own finished blocks when it solves.
  private boolean crossingClear(Position top) {
    return crossingClear(top, Math.max(1, clearance(problem)));
  }

  private boolean crossingClear(Position top, long clear) {
    for (long rise = 1; rise <= clear; rise++) {
      var at = new Position(top.x(), top.y() + rise, top.z());
      var cell = cells.get(at);
      var state = cell == null ? captured(at) : cell.state();
      if (state == null || !air(state) && (cell != null || !handoverClears(at, state))) {
        return false;
      }
    }
    return true;
  }

  /// Report the failed lowerer at the participant's own location.
  private static Result refused(
      Problem problem, LoweringRefused refused, @Nullable JunctionDetail junction) {
    var road = problem.element();
    if (junction != null) {
      var at =
          junction.removed() ? problem.bounds().min() : Objects.requireNonNull(junction.center());
      var stop =
          new Stop(
              "The junction cannot be lowered ("
                  + String.join(", ", refused.causes())
                  + "). Check the kit and outline.",
              new Box(at, at),
              new StopSubject(road.name(), new Name("at")));
      return new Result(List.of(stop));
    }
    var corners = road.positions(LINE);
    var first = corners.isEmpty() ? problem.bounds().min() : corners.getFirst();
    var reason =
        "The road cannot be lowered ("
            + String.join(", ", refused.causes())
            + "). Check the kit blocks and keep the line and its full width inside the assembly.";
    return new Result(
        List.of(new Stop(reason, new Box(first, first), new StopSubject(road.name(), LINE))));
  }

  /// Compare both positive directions so every side-sharing pair is judged once.
  private void steps(RoadLanes lanes) {
    if (!lanes.hasDrive()) {
      return;
    }

    var surfaces = new LinkedHashMap<Position, WalkingSurface>();
    for (var entry : lanes.tops().entrySet()) {
      if (lanes.lost(entry.getKey())) {
        continue;
      }
      var surface = walkingSurface(entry.getValue());
      if (surface == null) {
        return;
      }
      surfaces.put(entry.getKey(), surface);
    }
    for (var entry : surfaces.entrySet()) {
      var at = entry.getKey();
      var east = surfaces.get(new Position(at.x() + 1, 0, at.z()));
      var south = surfaces.get(new Position(at.x(), 0, at.z() + 1));
      if (tooSteep(entry.getValue(), east) || tooSteep(entry.getValue(), south)) {
        return;
      }
    }
  }

  record WalkingSurface(Position at, long height, @Nullable BlockState state) {
    WalkingSurface(Position at, long height) {
      this(at, height, null);
    }

    /// A first solve can know the peer's geometry without having its paint. Compare only the
    /// occupied layers until its accepted blocks supply a physical height.
    static WalkingSurface pending(Position at) {
      return new WalkingSurface(at, Long.MIN_VALUE);
    }

    boolean meets(WalkingSurface other) {
      if (height == Long.MIN_VALUE || other.height == Long.MIN_VALUE) {
        return Math.abs(at.y() - other.at.y()) <= 1;
      }
      return Math.abs(height - other.height) <= 32;
    }
  }

  private boolean tooSteep(WalkingSurface surface, @Nullable WalkingSurface other) {
    if (other == null || Math.abs(surface.height() - other.height()) <= 32) {
      return false;
    }

    var higher = surface.height() > other.height() ? surface : other;
    stop(
        higher.at(),
        LINE,
        "Neighboring lane columns step by more than one block. "
            + "Lengthen the climb or adjust the corner heights and strip raises.");
    return true;
  }

  /// Compare walking surfaces in half-sixteenths so a horizontal chain's 9.5 sixteenths stay exact.
  /// A wall, fence or closed gate can rise through a thin layer above it. The tallest known shape
  /// reaches 24 sixteenths, so only the cell directly below a layer thinner than eight matters.
  /// Clearance still starts above the highest occupied lane cell.
  private @Nullable WalkingSurface walkingSurface(Position top) {
    var cell = cells.get(top);
    if (cell == null) {
      return null;
    }
    if (RoadMaterials.walkingHeight(cell.state()) >= 8) {
      return walkingSurface(top, cell.state(), null);
    }
    var below = new Position(top.x(), top.y() - 1, top.z());
    var state = finished(below);
    if (state == null) {
      missingCapture(below);
      return null;
    }
    return walkingSurface(top, cell.state(), state);
  }

  /// The same physical comparison applies to this road's lowered cells and accepted peer layers.
  static WalkingSurface walkingSurface(Position top, BlockState state, @Nullable BlockState below) {
    long height = (long) (2 * RoadMaterials.walkingHeight(state));
    var surface = new WalkingSurface(top, top.y() * 32 + height, state);
    if (height >= 16 || below == null || !RoadLanes.bearing(below)) {
      return surface;
    }
    var lower = new Position(top.x(), top.y() - 1, top.z());
    long lowerHeight = lower.y() * 32 + (long) (2 * RoadMaterials.walkingHeight(below));
    return lowerHeight > surface.height() ? new WalkingSurface(lower, lowerHeight, below) : surface;
  }

  /// A retiring rail may expose air or bring back solid ground. Check that result even when the
  /// capture already shows air and when the keeper lost its column or moved away entirely.
  private @Nullable Stop retirementClearance(MeetingCheck election, RoadMeeting evidence) {
    var road = problem.element().name();
    for (var entry : new TreeMap<>(evidence.witnesses()).entrySet()) {
      var at = entry.getKey();
      var witness = entry.getValue();
      if (!witness.retired()) {
        continue;
      }
      var base = election.clearanceBase(at);
      if (base == null) {
        continue;
      }
      var original = witness.original();
      boolean local = election.writesDeck(base);
      if (road.equals(witness.keeper())) {
        if (keeperLeavesRoom(at, witness, base, local)) {
          continue;
        }
      } else if (!local
          || election.roadExists(witness.keeper()) && foreignLeavesRoom(at, original, base)) {
        continue;
      }
      return new Stop(
          original.block()
              + " at "
              + RoadDeck.Refusal.coordinates(at)
              + " blocks the lane within clear_over_road when the ground comes back. "
              + "Fit an earthwork to the roads or adjust their heights.",
          new Box(at, at),
          new StopSubject(road, location.equals(LINE) ? TYPE : location));
    }
    return null;
  }

  /// The keeper can inspect its own yielding restoration. A losing keeper has no row at this column
  /// and cannot read the winner's formation. Both roads must name a fit, and the winner
  /// independently checks its exact row before allowing this original to return.
  private boolean keeperLeavesRoom(
      Position at, RoadMeeting.Witness witness, Position base, boolean local) {
    var original = witness.original();
    var cell = cells.get(at);
    boolean cut = dryGround(original) && !fitted.isEmpty() && (!local || pinsClearance(at, base));
    if (cell == null) {
      var claim = claimAt(at);
      var before = observe(at);
      if (local && before != null && unbuiltCut(at, witness, before, cut)) {
        return true;
      }
      return before != null
          && air(before)
          && (air(original) || cut || claim != null && claim.holding() == Formation.Holding.OWED);
    }
    return air(cell.state()) || cut && yieldingRestoration(at, cell);
  }

  /// A lower deck can leave the original soil standing before the first build. Only the new road's
  /// own pin may ask the fitted earthwork to cut this exact unclaimed block.
  private boolean unbuiltCut(
      Position at, RoadMeeting.Witness witness, BlockState before, boolean groundCut) {
    return claimAt(at) == null
        && witness.original().equals(before)
        && requiredHandover().unbuilt(witness)
        && (groundCut && fittedCut(at, before, null)
            || air(witness.target()) && requiredHandover().standingOverCut(at));
  }

  /// Check the captured obstruction as well as the original. A fit must cut through the latter,
  /// even if the keeper has already cleared the old block.
  private boolean foreignLeavesRoom(Position at, BlockState original, Position base) {
    boolean plant = requiredHandover().keeperClearsPlant(at, original);
    if (!air(original)
        && !plant
        && (fitted.isEmpty() || !dryGround(original) || !pinsClearance(at, base))) {
      return false;
    }
    var before = observe(at);
    return before != null
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())
        && (air(before)
            || before.equals(original)
                && (plant && requiredHandover().standingPlant(at, before)
                    || fittedCut(at, before, null))
            || requiredHandover().retiring(at, before));
  }

  /// The fitted ground sits one block below the bare deck. Its clearance includes the deck, any
  /// raise and step, and the headroom above the finished surface.
  private boolean pinsClearance(Position at, Position base) {
    var pin = pins.get(new Position(at.x(), 0, at.z()));
    return pin != null && pin.topY() == base.y() - 1 && at.y() - pin.topY() <= pin.clearAbove();
  }

  /// A curb or a walk beside a drive can carry decoration. A rise through its finished top still
  /// buries the strip and needs a cut, even if there is no plant on that ground.
  private void buriedStrips(RoadMeeting meeting, MeetingCheck election, BooleanSupplier cancelled) {
    for (var entry : election.borderTops().entrySet()) {
      var top = burialTop(entry.getKey(), election);
      if (top == null) {
        continue;
      }
      var at = new Position(top.x(), top.y() + 1, top.z());
      var winner = entry.getValue();
      var returning = returnedGround(meeting, at, winner.road());
      if (returning == null && !problem.element().name().equals(winner.road())) {
        continue;
      }
      if (cancelled.getAsBoolean()) {
        stop(at, location, "The road clearance check was canceled.");
        return;
      }
      if (at.y() > problem.bounds().max().y()) {
        continue;
      }
      var cell = cells.get(at);
      var visible = returning == null ? finished(at) : returning.original();
      if (visible == null) {
        missingCapture(at);
        return;
      }
      // Only burial looks through the decoration. The cut and support checks still see the
      // actual builder and the captured block.
      boolean standing = returning == null && cell == null;
      var state = standing ? meeting.firstBlocks().getOrDefault(at, visible) : visible;
      if (standing && tunnelCut(top, at, visible)) {
        continue;
      }
      if (!crossesGround(meeting, top, at, state)) {
        continue;
      }
      if (!borderCut(at, winner.base(), returning, visible, cell)) {
        stop(
            at,
            TYPE,
            state.block()
                + " covers the road at "
                + RoadDeck.Refusal.coordinates(at)
                + ". "
                + burialAdvice());
        return;
      }
      recordCut(at);
    }
  }

  /// A verified standing wall raises the burial check by one layer. Hanging rails leave ground
  /// clearance to the carrier.
  private @Nullable Position burialTop(Position top, MeetingCheck election) {
    var above = new Position(top.x(), top.y() + 1, top.z());
    var base = election.railBase(above);
    if (base == null) {
      return top;
    }
    return bases.standingRails().contains(base) ? above : null;
  }

  /// A shared upper layer can still show the former walk until the other road restores it.
  private RoadMeeting.@Nullable Witness returnedGround(
      RoadMeeting meeting, Position at, Name winner) {
    var witness = meeting.witnesses().get(at);
    var road = problem.element().name();
    return witness != null
            && witness.retired()
            && !winner.equals(witness.keeper())
            && (road.equals(winner) || road.equals(witness.keeper()))
            && dryGround(witness.original())
        ? witness
        : null;
  }

  /// A keeper can check its yielding restoration even after losing the column. The winner checks
  /// the exact pin and the retiring predecessor independently, in either solve order.
  private boolean borderCut(
      Position at,
      Position base,
      RoadMeeting.@Nullable Witness returning,
      BlockState state,
      @Nullable LoweredCell cell) {
    if (returning == null) {
      return pinsClearance(at, base) && fittedCut(at, state, cell);
    }
    if (problem.element().name().equals(returning.keeper())) {
      return keeperLeavesRoom(at, returning, base, false)
          || !fitted.isEmpty() && requiredHandover().unbuiltGround(at, returning);
    }
    return foreignLeavesRoom(at, state, base);
  }

  /// A rise can be hidden under old paving. Conversely, a stone bank formerly in air can have an
  /// isolated block above it. Only the same block in the saved column establishes that gap.
  private boolean crossesGround(
      RoadMeeting meeting, Position top, Position above, BlockState state) {
    if (!dryGround(state)) {
      return false;
    }
    var before = captured(top);
    if (before == null) {
      return false;
    }
    var original = heldUnderPaving(meeting, top, before);
    if (original == null) {
      return dryGround(before);
    }
    if (dryGround(original)) {
      return true;
    }
    return dryGround(before) && !(air(original) && state.equals(meeting.savedSoil().apply(above)));
  }

  /// A built bank can hide a rise or look like ground itself. A peer may have already proposed the
  /// replacement, leaving the keeper's indexed predecessor in the capture.
  private @Nullable BlockState heldUnderPaving(
      RoadMeeting meeting, Position top, BlockState before) {
    var witness = meeting.witnesses().get(top);
    if (witness == null || witness.retired()) {
      return null;
    }
    var road = problem.element().name();
    if (requiredHandover().sharedPaving(top, before, witness)) {
      return witness.original();
    }
    var claim = claimAt(top);
    boolean installed = road.equals(witness.writer()) && before.equals(witness.target());
    boolean pending = road.equals(witness.keeper()) && before.equals(witness.witnessed());
    if (!(installed || pending)
        || claim == null
        || claim.holding() != Formation.Holding.HELD
        || !claim.original().equals(witness.original())
        || !problem.ownBlocks(List.of(top)).contains(top)
        || problem.builders(List.of(top)).containsKey(top)) {
      return null;
    }
    return claim.original();
  }

  /// A clear wins over the capture. Where the road leaves a cell alone, what stands there stays.
  private void clearance(
      Map<Position, Position> tops,
      RoadLanes lanes,
      String surface,
      @Nullable MeetingCheck junction,
      BooleanSupplier cancelled) {
    if (tops.isEmpty()) {
      return;
    }

    long clear = clearance(problem);
    for (var entry : tops.entrySet()) {
      if (lanes.lost(entry.getKey())) {
        continue;
      }
      var top = entry.getValue();
      long end = junction == null ? top.y() + clear : junction.clearanceEnd(entry.getKey(), top);
      for (long y = top.y() + 1; y <= end; y++) {
        var at = new Position(top.x(), y, top.z());
        if (cancelled.getAsBoolean()) {
          stop(at, location, "The road clearance check was canceled.");
          return;
        }
        if (junction != null && junction.fitting(at)) {
          continue;
        }
        var cell = cells.get(at);
        var state = cell == null ? captured(at) : cell.state();
        if (state == null) {
          return;
        }
        if (railing(lanes, entry.getKey(), top, at, cell) || leavesAir(top, at, state, cell)) {
          continue;
        }
        blockedClearance(top, at, state, cell, surface, junction != null && y - top.y() > clear);
        return;
      }
    }
  }

  private String burialAdvice() {
    return fitted.isEmpty()
        ? "Fit an earthwork to cut the ground: add one whose areas cover it, with "
            + neededFits()
            + ", or adjust the line."
        : "The fitted earthwork cannot cut this block. "
            + "Adjust the line or height to pass clear of it.";
  }

  private String gapRemedy(Position at, BlockState state, @Nullable LoweredCell cell) {
    var remedy = "Clear the space or move the junction.";
    if (!fitted.isEmpty()) {
      return "The fitted earthwork cannot cut here. " + remedy;
    }
    return cuttable(at, state, cell)
        ? "Add an earthwork whose areas cover this block, with "
            + neededFits()
            + ", or clear the space."
        : remedy;
  }

  /// Only a block that stays in the finished gap can be attributed to its captured builder.
  private void blockedClearance(
      Position top,
      Position at,
      BlockState state,
      @Nullable LoweredCell cell,
      String surface,
      boolean gap) {
    var builder = cell == null ? problem.builders(List.of(at)).get(at) : null;
    if (builder != null) {
      stop(
          at,
          TYPE,
          builder.element().text()
              + " blocks the "
              + surface
              + " at "
              + RoadDeck.Refusal.coordinates(at)
              + ". Move "
              + builder.element().text()
              + " or adjust the line and strips to leave room."
              + RoadFollowers.clearanceAdvice(problem, at, builder));
      return;
    }
    if (gap) {
      stop(
          at,
          location,
          state.block()
              + " occupies the required air gap at "
              + RoadDeck.Refusal.coordinates(at)
              + ". "
              + gapRemedy(at, state, cell));
      return;
    }
    String advice = "Move the obstruction or adjust the line and strips to leave room.";
    if (cell == null && dryGround(state) && bridgeCliff(top, at)) {
      advice =
          "The slanted road meets high ground at the edge of the bridge. "
              + "Cross the cliff on a straight section along x or z.";
    } else if (fitted.isEmpty() && cuttable(at, state, cell)) {
      advice =
          "Add an earthwork whose areas cover this ground, with "
              + neededFits()
              + ", or adjust the line and strips to leave room.";
    } else if (cell == null && !fitted.isEmpty() && surface.equals("lane") && dryGround(state)) {
      var bank = bankAdvice(top, at);
      if (bank != null) {
        advice = bank;
      }
    }
    stop(at, TYPE, state.block() + " blocks the " + surface + " within clear_over_road. " + advice);
  }

  /// The fits list an earthwork needs here. A road brings the junctions that name it, and a
  /// junction brings its roads.
  private String neededFits() {
    var target = problem.element().name();
    var names = new ArrayList<String>();
    names.add(target.text());
    var note = "";
    if (location.equals(LINE)) {
      for (var junction : neighbors.junctions()) {
        if (!JunctionSpec.removed(junction) && JunctionSpec.roads(junction).contains(target)) {
          names.add(junction.name().text());
        }
      }
      if (names.size() > 1) {
        note =
            names.size() == 2
                ? " (the junction belongs there too)"
                : " (the junctions belong there too)";
      }
    } else {
      JunctionSpec.roads(problem.element()).forEach(road -> names.add(road.text()));
    }
    return "fits = [" + String.join(", ", names) + "]" + note;
  }

  /// Explain why the named fit has no pin here. The station's original survey controls support,
  /// while the obstruction and the height of the bank come from the current capture.
  private @Nullable String bankAdvice(Position top, Position at) {
    var base = railBase(top);
    if (base == null || hanging.getOrDefault(base, 0) != 1) {
      return null;
    }
    var bank = bases.bank().apply(base).orElse(null);
    if (bank == null) {
      return null;
    }
    long height = bankHeight(base, bank.maxCut());
    if (height < at.y()) {
      return null;
    }
    long rise = bank.center().y() - bank.ground();
    String advice =
        bank.retained()
            ? "The road retains this survey even after recapture. Move the line clear of the bank."
            : "Move the line clear of the bank or regrade the assembly to bring the center within "
                + "the standing limits and solve again.";
    return "At "
        + RoadDeck.Refusal.coordinates(at)
        + " the bank reaches Y "
        + height
        + ", "
        + (height - base.y())
        + " blocks above the deck. The center at "
        + RoadDeck.Refusal.coordinates(bank.center())
        + " is "
        + rise
        + " blocks above the original survey at Y "
        + bank.ground()
        + ", exceeding max_fill "
        + bank.maxFill()
        + ". This station hangs, so the fitted earthwork has no pin here. "
        + advice;
  }

  /// Measure continuous dry ground through the deck. Leave the ordinary stop in place for a
  /// floating block, a built layer, an incomplete capture or a bank beyond the cut limit.
  private long bankHeight(Position base, long maxCut) {
    var column = new ArrayList<Position>();
    for (long y = base.y(); y <= problem.bounds().max().y(); y++) {
      var cell = new Position(base.x(), y, base.z());
      var state = observe(cell);
      if (state != null && air(state)) {
        break;
      }
      if (state == null
          || y - base.y() > maxCut
          || !dryGround(state)
          || problem.world().hasBlockEntity((int) cell.x(), (int) cell.y(), (int) cell.z())) {
        return Long.MIN_VALUE;
      }
      column.add(cell);
    }
    if (column.isEmpty()
        || !problem.builders(column).isEmpty()
        || !problem.ownBlocks(column).isEmpty()) {
      return Long.MIN_VALUE;
    }
    return column.getLast().y();
  }

  /// Only unclaimed ground above a winning bridge base can indicate a slanted cliff crossing.
  private boolean bridgeCliff(Position top, Position at) {
    if (hanging.isEmpty()) {
      return false;
    }
    int support = hangingSupport(top);
    return (support == 1 || support == 2)
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())
        && !problem.ownBlocks(List.of(at)).contains(at)
        && slantedCliff.test(at);
  }

  /// A foreign keeper's retirement is admissible only after its original has passed
  /// retirementClearance. A fitted cut must cover this exact elevation in the decoded pin.
  private boolean leavesAir(
      Position top, Position at, BlockState state, @Nullable LoweredCell cell) {
    if (air(state) || cell == null && tunnelCut(top, at, state)) {
      return true;
    }
    if (fittedCut(at, state, cell) || cell == null && standingOverCut(at, state)) {
      recordCut(at);
      return true;
    }
    return cell == null && handoverClears(at, state);
  }

  /// Use the first obstruction in the checked order to guide the review.
  private void recordCut(Position at) {
    if (firstCut == null) {
      firstCut = at;
    }
  }

  /// Only the earthwork can decide whether this column is inside its areas.
  private boolean standingOverCut(Position at, BlockState state) {
    if (handover == null) {
      return false;
    }
    if (RoadMaterials.growsOnSoil(state)) {
      return handover.standingOverCut(at);
    }
    if (!fitted.isEmpty()
        && RoadMaterials.simplePlant(state)
        && RoadMaterials.upwardFoliage(state)
        && natural.kindOf(state) == NaturalGround.Kind.VEGETATION
        && problem.defaultBlockState(state.block()).filter(state::equals).isPresent()) {
      return freshPlantCut(at, at);
    }
    if (!fitted.isEmpty() && RoadMaterials.snowLayer(natural, state)) {
      return snowOverCut(at);
    }
    return switch (state.property("half", "")) {
      case "lower" -> pairOverCut(at);
      case "upper" -> pairOverCut(new Position(at.x(), at.y() - 1, at.z()));
      default -> false;
    };
  }

  /// Snow stays for Earthworks to take with the ground it lies on. Follow the layers down to that
  /// ground, with the same winning room and pin as for a plant.
  private boolean snowOverCut(Position at) {
    var base = requiredHandover().freshCutBase(at);
    var support = new Position(at.x(), at.y() - 1, at.z());
    var under = observe(support);
    if (base == null
        || under == null
        || !pinsClearance(at, base)
        || !RoadMaterials.supportsSnow(under)) {
      return false;
    }
    if (under.block().equals(RoadMaterials.SNOW)) {
      return snowOverCut(support);
    }
    return !cells.containsKey(support)
        && claimAt(support) == null
        && dryGround(under)
        && fittedCut(support, under, null);
  }

  /// A complete dry pair can stay for Earthworks to take with the cut. The road writes neither
  /// half. Require the exact supporting soil and a pin covering the whole pair.
  private boolean pairOverCut(Position lower) {
    var upper = new Position(lower.x(), lower.y() + 1, lower.z());
    var low = observe(lower);
    var high = observe(upper);
    if (low == null || high == null || !RoadHandover.plantPair(high, low)) {
      return false;
    }
    return freshPlantCut(lower, upper);
  }

  /// Only a standing original can be left to the fitted cut. Check both ends of the plant's
  /// occupied range, including a single cell, against the same winning room and pin.
  private boolean freshPlantCut(Position lower, Position upper) {
    var base = requiredHandover().freshCutBase(lower);
    if (base == null
        || !lower.equals(upper) && !base.equals(requiredHandover().freshCutBase(upper))) {
      return false;
    }
    var support = new Position(lower.x(), lower.y() - 1, lower.z());
    var soil = observe(support);
    return pinsClearance(upper, base)
        && !cells.containsKey(support)
        && claimAt(support) == null
        && soil != null
        && natural.kindOf(soil) == NaturalGround.Kind.SOIL
        && fittedCut(support, soil, null);
  }

  /// A cell left to the other road must be cleared by that handover.
  private boolean handoverClears(Position at, BlockState state) {
    return handover != null && (handover.retiring(at, state) || handover.standingPlant(at, state));
  }

  /// Only the declared railing above a railed walk rim can occupy the first clear block. Continue
  /// checking every other elevation even in a column with a railing.
  private boolean railing(
      RoadLanes lanes, Position plan, Position top, Position at, @Nullable LoweredCell cell) {
    if (at.y() != top.y() + 1
        || !bases.hasRailBases()
        || lanes.hasDrive()
        || cell == null
        || cell.part().isEmpty()
        || cell.part().orElseThrow().role().spatialClass() != SpatialClass.BODY) {
      return false;
    }
    var band = lanes.band(problem.element().name());
    if (band == null || !band.rim(plan)) {
      return false;
    }
    var base = railBase(top);
    return base != null
        && railPaint(cell.part().orElseThrow().tag(), hanging.getOrDefault(base, 0));
  }

  private boolean railPaint(String tag, int support) {
    var type = problem.named(problem.element().element(TYPE));
    var tunnel = new Name("tunnel_railings");
    var role = new Name("railing");
    return (support != 3 || type.has(tunnel) && type.choice(tunnel) == 1)
        && tag.equals((type.has(role) ? type.name(role) : role).text());
  }

  static long clearance(Problem problem) {
    return problem
        .setting(new Name("urban_infrastructure"), new Name("clear_over_road"))
        .integerOrDefault();
  }

  /// A tunnel can cut unclaimed dry ground. The carrier must still cover the base in the plan.
  private boolean tunnelCut(Position top, Position at, BlockState state) {
    if (hanging.isEmpty() || !dryGround(state)) {
      return false;
    }
    var one = List.of(at);
    return hangingSupport(top) == 3
        && !problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())
        && !problem.builders(one).containsKey(at)
        && !problem.ownBlocks(one).contains(at);
  }

  /// Trace the actual surface layers down to a winning hanging base. A gap, restoration or body
  /// layer is not part of a strip and cannot justify a clearance exception.
  private int hangingSupport(Position top) {
    var base = railBase(top);
    return base == null ? 0 : hanging.getOrDefault(base, 0);
  }

  /// A standing rail justifies its own body layer, never a bridge or tunnel clearance.
  private @Nullable Position railBase(Position top) {
    var base = top;
    while (!bases.canRail(base)) {
      var layer = cells.get(base);
      if (layer == null || layer.part().isEmpty()) {
        return null;
      }
      var spatial = layer.part().orElseThrow().role().spatialClass();
      if (spatial != SpatialClass.EDGE && spatial != SpatialClass.SURFACE) {
        return null;
      }
      base = new Position(base.x(), base.y() - 1, base.z());
    }
    return base;
  }

  /// A fitted earthwork solves after its road. Only a pin covering this block can ask for a cut.
  /// The earthwork checks its own areas when it solves.
  private boolean fittedCut(Position at, BlockState state, @Nullable LoweredCell cell) {
    return !fitted.isEmpty() && cuttable(at, state, cell);
  }

  /// A pin covers this natural dry ground and no one else holds it, so an earthwork that fits the
  /// element can cut it.
  private boolean cuttable(Position at, BlockState state, @Nullable LoweredCell cell) {
    if (!dryGround(state)) {
      return false;
    }
    var pin = pins.get(new Position(at.x(), 0, at.z()));
    if (pin == null || at.y() <= pin.topY() || at.y() - pin.topY() > pin.clearAbove()) {
      return false;
    }
    if (problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
      return false;
    }

    if (cell != null) {
      return yieldingRestoration(at, cell);
    }

    var position = List.of(at);
    var builder = problem.builders(position).get(at);
    return builder == null ? !problem.ownBlocks(position).contains(at) : fits(builder);
  }

  private boolean restoration(Position at, @Nullable LoweredCell cell) {
    return cell != null
        && (handover == null ? yieldingRestoration(at, cell) : handover.restores(at, cell));
  }

  /// The earthwork can cut the original that the road yields to it.
  private boolean yieldingRestoration(Position at, LoweredCell cell) {
    var part = cell.part().orElse(null);
    if (part == null
        || part.role().spatialClass() != SpatialClass.EARTH
        || part.firmness().orElse(null) != Firmness.YIELDING
        || !part.tag().equals("restore")
        || part.payload().isPresent()) {
      return false;
    }

    var claim = claimAt(at);
    return claim != null
        && claim.holding() == Formation.Holding.GIVING_BACK
        && (claim.original().equals(cell.state())
            || CoveredGround.temporary(claim.original(), cell.state())
                && heldPlacement(
                    cells.get(CoveredGround.above(at)), claimAt(CoveredGround.above(at))));
  }

  /// A held placement can cover soil even if the paint is a partial block.
  static boolean heldPlacement(@Nullable LoweredCell above, Formation.@Nullable Claim claim) {
    return above != null
        && claim != null
        && claim.holding() == Formation.Holding.HELD
        && !claim.cleared()
        && !claim.keptOpen()
        && !claim.spill()
        && above.part().isPresent()
        && above.part().orElseThrow().role().spatialClass() != SpatialClass.EARTH
        && !RoadCheck.air(above.state());
  }

  /// Check ordinary road pins as well as custody on both sides of a junction handover.
  private @Nullable Stop meetingFormation(
      CheckedJunctions junctions,
      MeetingCheck election,
      Formation.Decoded formation,
      RoadMeeting meeting) {
    if (!junctions.active() && !junctions.target() && !election.hasMeetingStep()) {
      return null;
    }
    if (!junctions.target()) {
      var failure = election.roadPins(formation, hanging.keySet());
      if (failure != null) {
        return failure;
      }
    }
    return claims(formation, meeting);
  }

  /// Match every claimed elevation to its own write or prior keeper evidence. A fresh deck layer
  /// must have a held original. An ordinary, unrecorded tree clear can lie outside the footprint.
  private @Nullable Stop claims(Formation.Decoded formation, RoadMeeting meeting) {
    var positions = new HashSet<Position>();
    for (var claim : formation.claims()) {
      for (long y = claim.fromY(); y <= claim.toY(); y++) {
        var at = new Position(claim.x(), y, claim.z());
        if (!positions.add(at) || !matchesClaim(claim, at, meeting)) {
          return claimFailure(at);
        }
      }
    }
    for (var entry : cells.entrySet()) {
      var at = entry.getKey();
      var part = entry.getValue().part().orElse(null);
      if (part != null
          && !meeting.witnesses().containsKey(at)
          && (part.role().spatialClass() == SpatialClass.EARTH || !positions.contains(at))) {
        return claimFailure(at);
      }
    }
    return null;
  }

  /// A keeper can retain a claim without a local write only with a prior witness.
  private boolean matchesClaim(Formation.Claim claim, Position at, RoadMeeting meeting) {
    if (claim.sealing() || claim.spill() || claim.keptOpen()) {
      return false;
    }
    var cell = cells.get(at);
    boolean held = claim.holding() == Formation.Holding.HELD;
    if (cell != null && held && claim.cleared() != air(cell.state())) {
      return false;
    }
    return meeting.witnesses().containsKey(at) || cell != null && held;
  }

  private Stop claimFailure(Position at) {
    return new Stop(
        "The ground claim does not match the junction meeting at this layer.",
        new Box(at, at),
        new StopSubject(problem.element().name(), location));
  }

  /// Look up a claim by its first cell without expanding its run.
  private Formation.@Nullable Claim claimAt(Position at) {
    var run = claims.floorEntry(at);
    if (run == null) {
      return null;
    }
    var claim = run.getValue();
    return claim.x() == at.x() && claim.z() == at.z() && at.y() <= claim.toY() ? claim : null;
  }

  private boolean fits(@Nullable Builder builder) {
    return builder != null && builder.followsTarget() && fitted.contains(builder.element());
  }

  private boolean dryGround(BlockState state) {
    var kind = natural.kindOf(state);
    return (kind == NaturalGround.Kind.SOIL || kind == NaturalGround.Kind.ROCK)
        && waterLevel(state) == null;
  }

  /// A guarded whole-tree clear can reach beyond the deck that prompted it. Match the original
  /// state including properties. The normal data and ownership checks still run on the clear.
  private boolean matchesVegetation(Position at, @Nullable BlockState guard) {
    return guard != null
        && guard.equals(observe(at))
        && natural.kindOf(guard) == NaturalGround.Kind.VEGETATION
        && waterLevel(guard) == null;
  }

  /// Compare exact states first. Asking about changed cells only avoids claiming an adopted block.
  private void changes(
      Map<Position, BlockState> declaredWaterChanges, @Nullable JunctionDetail junction) {
    var guards = new LinkedHashMap<Position, BlockState>();
    if (junction != null) {
      for (var write : junction.cells()) {
        guards.put(write.at(), write.predecessor());
      }
    }
    var changed = new LinkedHashMap<Position, BlockState>();
    for (var entry : cells.entrySet()) {
      var at = entry.getKey();
      var before = captured(at);
      if (before == null) {
        return;
      }
      var cell = entry.getValue();
      if (junction != null && !before.equals(guards.get(at))) {
        stop(at, location, "The junction guard differs from the captured block.");
        return;
      }
      if (problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
        stop(at, location, "A block holding data is in the road. Move the line away from it.");
        return;
      }
      if (VanillaTraits.blockEntities().contains(cell.state().block())
          || cell.part().flatMap(part -> part.payload()).isPresent()) {
        stop(
            at,
            KIT,
            "The road would place a block that can hold data. Choose a kit block without data.");
        return;
      }
      if (!before.equals(cell.state())) {
        changed.put(at, before);
      }
    }

    ownership(changed);
    water(changed, declaredWaterChanges);
  }

  /// Only an indexed write proves ownership. An adopted block can match the old paint without
  /// belonging to the road. A fitted earthwork can yield its ground or a guarded plant clear.
  private void ownership(Map<Position, BlockState> changed) {
    if (changed.isEmpty()) {
      return;
    }

    var positions = List.copyOf(changed.keySet());
    var builders = problem.builders(positions);
    var own = problem.ownBlocks(positions);
    for (var entry : changed.entrySet()) {
      var at = entry.getKey();
      var before = entry.getValue();
      var builder = builders.get(at);
      if (!verifiedSoilRelease(at, before, own.contains(at), builder)) {
        stop(
            at,
            location,
            "Cannot verify the road's claim to the released soil here. Check the saved withdrawal.");
        return;
      }
      if (handover != null && handover.permits(at, before, builder)) {
        continue;
      }
      if (builder != null && !canReplace(at, before, builder, own)) {
        stop(
            at,
            location,
            "The road would change a block built by "
                + builder.element().text()
                + ". Move the line or narrow the road to leave it in place."
                + placementAdvice(at, builder));
        return;
      }
      if (builder == null && handover != null && handover.conflicts(at, before, own.contains(at))) {
        stop(
            at,
            location,
            "Cannot verify the road's claim to "
                + before.block()
                + " here. Check the capture and ownership index or move the line away from the block.");
        return;
      }
      if (!own.contains(at)
          && !air(before)
          && !openWater(before)
          && natural.kindOf(before) == NaturalGround.Kind.NONE) {
        stop(
            at,
            location,
            "The road would change "
                + before.block()
                + " outside its own work. "
                + "Move the line or narrow the road to leave the block in place.");
        return;
      }
    }
  }

  /// The bridge sequence applies only to a road placement that meets a built block.
  private String placementAdvice(Position at, Builder builder) {
    if (!location.equals(LINE) || air(Objects.requireNonNull(cells.get(at)).state())) {
      return "";
    }
    return RoadFollowers.placementAdvice(problem, at, builder);
  }

  /// A new claim over a released fill must sit inside the current road's fitted pin.
  private boolean verifiedSoilRelease(
      Position at, BlockState before, boolean own, @Nullable Builder builder) {
    if (handover == null || !handover.releasedSoil(at)) {
      return true;
    }
    var pin = pins.get(new Position(at.x(), 0, at.z()));
    return location.equals(LINE)
        && !fitted.isEmpty()
        && pin != null
        && at.y() > pin.topY()
        && at.y() - pin.topY() <= pin.clearAbove()
        && (builder == null || fits(builder))
        && handover.verifiesSoilRelease(at, before, own, builder);
  }

  /// A named fit can yield dry ground or a verified plant. For another follower recheck the
  /// returned original against the finished dry placement and its held claim.
  private boolean canReplace(Position at, BlockState before, Builder builder, Set<Position> own) {
    if (fits(builder)) {
      return dryGround(before) || fittedPlant(at, before, own);
    }
    return location.equals(LINE)
        && handover != null
        && !own.contains(at)
        && RoadFollowers.returnedPlant(problem, natural, this::observe, at, before, builder)
        && handover.holdsReturnedPlant(at, before);
  }

  /// Recheck the exact guard, live support and finished pin. A tree clear or a stray cell outside
  /// the road's clearance cannot borrow the fit.
  private boolean fittedPlant(Position at, BlockState before, Set<Position> own) {
    var pin = pins.get(new Position(at.x(), 0, at.z()));
    if (!location.equals(LINE)
        || handover == null
        || own.contains(at)
        || pin == null
        || at.y() <= pin.topY()
        || at.y() - pin.topY() > pin.clearAbove()
        || !rootedPlant(at, before)) {
      return false;
    }
    return handover.holdsFittedPlant(at, before);
  }

  private boolean rootedPlant(Position at, BlockState before) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    return RoadMaterials.rootedPlant(natural, before, observe(below));
  }

  /// A named fit can omit this column. Only the earthwork can decide whether to cut the soil and
  /// take the plant, so the road must leave a standing original alone.
  private void rootedClears() {
    if (handover == null || !stops.isEmpty()) {
      return;
    }
    for (var entry : cells.entrySet()) {
      var at = entry.getKey();
      var below = new Position(at.x(), at.y() - 1, at.z());
      if (entry.getValue().part().isPresent()
          || !air(entry.getValue().state())
          || claimAt(at) != null) {
        continue;
      }
      var plant = Objects.requireNonNull(observe(at));
      if (!RoadMaterials.upwardFoliage(plant)) {
        continue;
      }
      if (needsPlantKeeper(below) && !handover.clearsKeptPair(at, below, plant)) {
        stop(
            at,
            location,
            location.equals(LINE)
                ? RoadMaterials.cannotReturnPlant(at, plant)
                : "Cannot give back the plant at "
                    + RoadDeck.Refusal.coordinates(at)
                    + ". Move the junction to leave the plant and its support intact.");
        return;
      }
    }
  }

  /// Fresh paving underneath a plant needs a keeper for the clear. During withdrawal a yielding
  /// restoration can instead strand a plant that appeared after the road was built.
  private boolean needsPlantKeeper(Position below) {
    var support = cells.get(below);
    if (support != null) {
      return support.part().isPresent()
          && support.part().orElseThrow().role().spatialClass() != SpatialClass.EARTH;
    }
    var soil = observe(below);
    return soil != null
        && (RoadMaterials.plantSupport(natural, soil) || RoadMaterials.upwardFoliage(soil));
  }

  /// A fitted earthwork records the plant when it cuts the soil. The new pin must cover both
  /// elevations and the supporting block must be available for that cut.
  private boolean fittedPlantRelease(Position at, Position base) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var soil = observe(below);
    var plant = observe(at);
    var position = List.of(at);
    var builder = problem.builders(position).get(at);
    return pinsClearance(at, base)
        && !problem.ownBlocks(position).contains(at)
        && (builder == null || fits(builder))
        && !cells.containsKey(below)
        && claimAt(below) == null
        && plant != null
        && soil != null
        && RoadMaterials.rootedPlant(natural, plant, soil)
        && fittedCut(below, soil, null);
  }

  /// Only an explicit change at this position to this exact state can move water. A source in a
  /// waterlogged block or water plant counts as a source, and flowing water keeps its level.
  private void water(Map<Position, BlockState> changed, Map<Position, BlockState> declared) {
    for (var entry : changed.entrySet()) {
      var at = entry.getKey();
      var after = Objects.requireNonNull(cells.get(at)).state();
      if (!Objects.equals(waterLevel(entry.getValue()), waterLevel(after))
          && !after.equals(declared.get(at))) {
        stop(
            at,
            KIT,
            "The road would change water here without a matching declaration. "
                + "Move the line out of the water or choose dry kit blocks.");
        return;
      }
      if (waterLevel(after) != null) {
        if (Objects.equals(waterLevel(entry.getValue()), waterLevel(after))
            && changesFlow(at, entry.getValue(), after)) {
          return;
        }
        continue;
      }
      if (after.block().equals("minecraft:sponge") && absorbsWater(at)) {
        return;
      }
      boolean flow = RoadMaterials.washesAway(after);
      if (flow ? flowStop(at) : RoadWater.canReceive(after) && sourceStop(at, after)) {
        return;
      }
    }

    for (var entry : new TreeMap<>(declared).entrySet()) {
      var at = entry.getKey();
      var cell = cells.get(at);
      if (cell == null || !cell.state().equals(entry.getValue())) {
        stop(
            at,
            KIT,
            "The finished blocks differ from the declared water change. "
                + "Check the kit and the saved ground record, then solve again.");
        return;
      }
    }
  }

  /// A waterlogged replacement can change the route out of the cell without changing its level.
  /// Check newly joined openings and interrupted feeds against the finished world.
  private boolean changesFlow(Position at, BlockState before, BlockState after) {
    if (RoadWater.feedsBelow(after) != RoadWater.feedsBelow(before)
        && changesFlowBelow(at, RoadWater.feedsBelow(after))) {
      return true;
    }
    for (var direction : DIRECTIONS) {
      var face = direction.name();
      if (!RoadWater.opensSide(before, after, face) && !RoadWater.opensSide(after, before, face)) {
        continue;
      }
      var neighbor = new Position(at.x() + direction.dx(), at.y(), at.z() + direction.dz());
      var side = finished(neighbor);
      if (side == null) {
        missingCapture(neighbor);
        return true;
      }
      if (RoadWater.opensInto(before, after, face, side) && leaksSide(at, after, neighbor, side)) {
        return true;
      }
      if (RoadWater.opensInto(after, before, face, side) && cutsFeed(neighbor, side, false)) {
        return true;
      }
    }
    return false;
  }

  private boolean changesFlowBelow(Position at, boolean open) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var floor = finished(below);
    if (floor == null) {
      missingCapture(below);
      return true;
    }
    if (!open) {
      return cutsFeed(below, floor, true);
    }
    if (waterLevel(floor) != null) {
      return strengthensFlow(below, floor, 1);
    }
    if (RoadMaterials.washesAway(floor)) {
      return flowing(below);
    }
    return RoadWater.canReceive(floor) && sourceStop(below, floor);
  }

  private boolean leaksSide(Position from, BlockState water, Position at, BlockState side) {
    if (waterLevel(side) != null) {
      return strengthensFlow(at, side, 2);
    }
    if (RoadMaterials.washesAway(side)) {
      return spreadIntoDry(at, from, water).enters() && flowing(at);
    }
    return RoadWater.canReceive(side) && sourceStop(at, side);
  }

  /// A falling column needs the opening above it. A sideways stream only loses its feed when no
  /// other finished neighbor can sustain its level. A source needs neither opening.
  private boolean cutsFeed(Position at, BlockState state, boolean fromAbove) {
    var level = waterLevel(state);
    if (level == null || level.equals("0")) {
      return false;
    }
    int existingLevel = Integer.parseInt(level);
    if (existingLevel >= 8 ? !fromAbove : hasOtherFeed(at, existingLevel)) {
      return false;
    }
    stop(
        at,
        KIT,
        "The road would cut off flowing water here. Leave its feed open or move the road "
            + "away from the stream.");
    return true;
  }

  /// Existing water takes its strength from open neighbors. A falling neighbor still supplies that
  /// strength while continuing downward, even when it cannot spread into a new dry cell.
  private boolean hasOtherFeed(Position at, int level) {
    var above = new Position(at.x(), at.y() + 1, at.z());
    var top = finished(above);
    if (top != null && RoadWater.feedsBelow(top)) {
      return true;
    }
    for (var direction : DIRECTIONS) {
      var neighbor = new Position(at.x() + direction.dx(), at.y(), at.z() + direction.dz());
      var side = finished(neighbor);
      if (side == null || !RoadWater.feedsSide(side, direction.name())) {
        continue;
      }
      int supply = Integer.parseInt(waterLevel(side));
      if (supply < level || supply >= 8) {
        return true;
      }
    }
    return false;
  }

  /// A source sends level one sideways and falling water down. Source formation takes precedence
  /// over a fall from above, even when the existing stream would otherwise keep its level.
  private boolean strengthensFlow(Position at, BlockState state, int firstWeakerLevel) {
    int existingLevel = Integer.parseInt(waterLevel(state));
    if (existingLevel == 0) {
      return false;
    }
    if (existingLevel < firstWeakerLevel || existingLevel >= 8) {
      return sourceStop(at, state);
    }
    stop(
        at,
        KIT,
        "The road would strengthen flowing water here. Keep the water enclosed or "
            + "move the road away from the stream.");
    return true;
  }

  /// A newly placed dry sponge absorbs adjacent water directly, including water held in a block. An
  /// intervening solid cell keeps water farther away out of reach.
  private boolean absorbsWater(Position at) {
    var neighbors =
        List.of(
            new Position(at.x(), at.y() - 1, at.z()),
            new Position(at.x(), at.y() + 1, at.z()),
            new Position(at.x() - 1, at.y(), at.z()),
            new Position(at.x() + 1, at.y(), at.z()),
            new Position(at.x(), at.y(), at.z() - 1),
            new Position(at.x(), at.y(), at.z() + 1));
    Position unknown = null;
    for (var neighbor : neighbors) {
      var state = finished(neighbor);
      if (state == null) {
        if (unknown == null) {
          unknown = neighbor;
        }
      } else if (waterLevel(state) != null) {
        stop(
            at,
            KIT,
            "A dry sponge would absorb water here. Use a wet sponge or keep the "
                + "sponge away from the water.");
        return true;
      }
    }
    if (unknown != null) {
      missingCapture(unknown);
      return true;
    }
    return false;
  }

  /// A clear or washable block admits a stream from one open face. Check the finished blocks above
  /// and beside it, preferring a known flow to an unknown cell elsewhere.
  private boolean flowStop(Position at) {
    var above = new Position(at.x(), at.y() + 1, at.z());
    var top = finished(above);
    if (top != null && RoadWater.feedsBelow(top)) {
      return flowing(at);
    }
    Position unknown = top == null ? above : null;
    for (var direction : DIRECTIONS) {
      var neighbor = new Position(at.x() + direction.dx(), at.y(), at.z() + direction.dz());
      var side = finished(neighbor);
      if (side == null) {
        if (unknown == null) {
          unknown = neighbor;
        }
      } else if (RoadWater.feedsSide(side, direction.name())) {
        var flow = spreadIntoDry(at, neighbor, side);
        if (flow.enters()) {
          return flowing(at);
        }
        if (unknown == null) {
          unknown = flow.missing();
        }
      }
    }
    if (unknown != null) {
      missingCapture(unknown);
      return true;
    }
    return false;
  }

  private record Flow(boolean enters, @Nullable Position missing) {}

  /// Check both the downward path at the supplier and the shortest outlet from it. These tests
  /// apply to an opening in the dry bank and to a newly exposed face on the wet side.
  private Flow spreadIntoDry(Position at, Position from, BlockState water) {
    var flow = sideFlow(at, from, water);
    if (flow.enters() && RoadSlope.diverted(from, water, at, this::finished, this::mayFormSource)) {
      return new Flow(false, null);
    }
    return flow;
  }

  /// A non-source stream that can continue down a water hole does not also spill sideways. When it
  /// spreads into a new cell below, three adjacent sources can still send it sideways.
  private Flow sideFlow(Position at, Position neighbor, BlockState side) {
    if ("0".equals(waterLevel(side))) {
      return new Flow(true, null);
    }
    var below = new Position(neighbor.x(), neighbor.y() - 1, neighbor.z());
    var floor = finished(below);
    if (floor == null) {
      return new Flow(false, below);
    }
    if (!RoadWater.openFromAbove(floor)) {
      return new Flow(true, null);
    }
    if (waterLevel(floor) != null) {
      return new Flow(false, null);
    }
    if (!RoadMaterials.washesAway(floor)) {
      if (!RoadWater.canReceive(floor)) {
        return new Flow(true, null);
      }
      // A dry waterloggable block accepts a new source, not an ordinary falling stream.
      var source = sourceFormation(below, floor);
      if (!source.enters()) {
        return new Flow(source.missing() == null, source.missing());
      }
    }
    return fedByThreeSources(at, neighbor);
  }

  /// The dry target already rules out one side. All of the other three must be sources.
  private Flow fedByThreeSources(Position at, Position neighbor) {
    Position unknown = null;
    for (var direction : DIRECTIONS) {
      var side =
          new Position(neighbor.x() + direction.dx(), neighbor.y(), neighbor.z() + direction.dz());
      if (side.equals(at)) {
        continue;
      }
      var state = finished(side);
      if (state == null) {
        unknown = side;
      } else if (!"0".equals(waterLevel(state))) {
        return new Flow(false, null);
      }
    }
    return new Flow(unknown == null, unknown);
  }

  private boolean flowing(Position at) {
    stop(
        at,
        KIT,
        "Water would flow into this cell. Leave a solid block there or move the line "
            + "away from the water.");
    return true;
  }

  private boolean sourceStop(Position at, BlockState target) {
    var source = sourceFormation(at, target);
    if (source.enters() && waterLevel(target) == null) {
      source = sourceEntry(at, target);
    }
    if (source.missing() != null) {
      missingCapture(source.missing());
      return true;
    }
    if (!source.enters()) {
      return false;
    }
    stop(
        at,
        KIT,
        "Water would form a source here between neighboring sources. "
            + "Use a full block or move the line away from the water.");
    return true;
  }

  /// Existing fluid can form a source on its own tick. A dry waterloggable block needs an actual
  /// spread into it. Check only after the candidate liquid is known to be a source, so a lone
  /// unknown neighbor cannot force a read of the whole bank.
  private Flow sourceEntry(Position at, BlockState target) {
    Position unknown = null;
    if (RoadWater.openFromAbove(target)) {
      var above = new Position(at.x(), at.y() + 1, at.z());
      var top = finished(above);
      if (top == null) {
        unknown = above;
      } else if (RoadWater.feedsBelow(top)) {
        return new Flow(true, null);
      }
    }
    for (var direction : DIRECTIONS) {
      if (!RoadWater.openFace(target, direction.name())) {
        continue;
      }
      var neighbor = new Position(at.x() + direction.dx(), at.y(), at.z() + direction.dz());
      var side = finished(neighbor);
      if (side == null) {
        if (unknown == null) {
          unknown = neighbor;
        }
      } else if (RoadWater.feedsSide(side, direction.name())
          && RoadWater.letsWaterIn(target, side, direction.name())) {
        var flow = spreadIntoDry(at, neighbor, side);
        if (flow.enters()) {
          return flow;
        }
        if (unknown == null) {
          unknown = flow.missing();
        }
      }
    }
    return new Flow(false, unknown);
  }

  /// A route through a stream must still work after its next tick. Missing evidence can hide
  /// another source, so it cannot establish a diversion either.
  private boolean mayFormSource(Position at, BlockState target) {
    var source = sourceFormation(at, target);
    return source.enters() || source.missing() != null;
  }

  /// Count the known sources and the unknown open sides that could still supply one. An unknown
  /// neighbor matters only if two sides could feed the cell and the ground below permits it.
  private Flow sourceFormation(Position at, BlockState target) {
    int sources = 0;
    int unknown = 0;
    Position firstUnknown = null;
    for (var direction : DIRECTIONS) {
      if (!RoadWater.openFace(target, direction.name())) {
        continue;
      }
      var neighbor = new Position(at.x() + direction.dx(), at.y(), at.z() + direction.dz());
      var state = finished(neighbor);
      if (state == null) {
        unknown++;
        if (firstUnknown == null) {
          firstUnknown = neighbor;
        }
      } else if ("0".equals(waterLevel(state))
          && RoadWater.letsWaterIn(target, state, direction.name())) {
        sources++;
      }
      if (sources == 2) {
        break;
      }
    }
    if (sources + unknown < 2) {
      return new Flow(false, null);
    }

    var support = new Position(at.x(), at.y() - 1, at.z());
    var below = finished(support);
    if (below == null) {
      return new Flow(false, support);
    }
    if (!RoadWater.supportsSource(below)) {
      return new Flow(false, null);
    }
    return new Flow(sources == 2, sources == 2 ? null : firstUnknown);
  }

  private record Direction(String name, int dx, int dz) {}

  private static final List<Direction> DIRECTIONS =
      List.of(
          new Direction("north", 0, -1),
          new Direction("east", 1, 0),
          new Direction("south", 0, 1),
          new Direction("west", -1, 0));

  private @Nullable BlockState finished(Position at) {
    var lowered = cells.get(at);
    return lowered == null ? observe(at) : lowered.state();
  }

  static @Nullable String waterLevel(BlockState state) {
    if (state.block().equals("minecraft:water")) {
      return state.property("level", "0");
    }
    return openWater(state) || state.property("waterlogged", "false").equals("true") ? "0" : null;
  }

  static boolean openWater(BlockState state) {
    return switch (state.block()) {
      case "minecraft:water",
          "minecraft:bubble_column",
          "minecraft:kelp",
          "minecraft:kelp_plant",
          "minecraft:seagrass",
          "minecraft:tall_seagrass" ->
          true;
      default -> false;
    };
  }

  static boolean air(BlockState state) {
    return switch (state.block()) {
      case "minecraft:air", "minecraft:cave_air", "minecraft:void_air" -> true;
      default -> false;
    };
  }

  /// Unknown cells cannot establish either a safe replacement or clear space.
  private @Nullable BlockState captured(Position at) {
    var state = observe(at);
    if (state == null) {
      missingCapture(at);
    }
    return state;
  }

  /// Record the Engine's observation even when the cell is outside the capture. The water check can
  /// decide whether an unknown neighbor matters after it has read the other sides.
  private @Nullable BlockState observe(Position at) {
    try {
      return problem
          .world()
          .blockState(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
    } catch (IllegalStateException | ArithmeticException missing) {
      return null;
    }
  }

  private void missingCapture(Position at) {
    stop(
        at,
        location,
        "The capture is missing a block needed to check the road. "
            + "Capture the road, its clear height and the neighboring cells, then solve again.");
  }

  private void stop(Position at, Name member, String reason) {
    var subject = location.equals(LINE) ? member : location;
    stops.add(
        new Stop(reason, new Box(at, at), new StopSubject(problem.element().name(), subject)));
  }
}
