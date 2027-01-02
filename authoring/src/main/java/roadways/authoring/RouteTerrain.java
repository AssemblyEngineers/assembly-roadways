package roadways.authoring;

import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Survey the accepted shared ground records. Only a live downstream change needs a carrier check.
/// The route never selects cells for handover or opens a writable road history.
final class RouteTerrain implements RouteSurface {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final Name AREAS = new Name("areas");
  private static final Name BOX = new Name("box");
  private static final int MAX_COLUMNS = 524288;
  private static final int MAX_READS = 16777216;
  private static final int MAX_OWNERSHIP = 524288;
  private final HashSet<Position> checked = new HashSet<>();
  private final RouteRequest request;
  private final Problem problem;
  private final NaturalGround natural;
  private final Map<Long, Column> columns = new HashMap<>();
  private final @Nullable GroundCatalog catalog;
  private final @Nullable GroundFile ground;
  private final @Nullable RouteCarriers carriers;
  private @Nullable Map<Name, List<Box>> fits;
  private final int floor;
  private final int ceiling;
  private final int readLimit;
  private int reads;

  RouteTerrain(RouteRequest request, Problem problem) throws LoweringRefusal {
    this(request, problem, MAX_READS);
  }

  /// Exercise the snapshot limit on a small fixture without changing the solve budget.
  RouteTerrain(RouteRequest request, Problem problem, int readLimit) throws LoweringRefusal {
    this.readLimit = readLimit;
    this.request = request;
    this.problem = problem;
    natural = NaturalGround.read(problem);
    floor = Math.toIntExact(request.bounds.min().y());
    ceiling = Math.toIntExact(request.bounds.max().y());
    var index = problem.storeFile(StoreName.parse("ground.aer"));
    var history = problem.storeFile(StoreName.parse("ground.aeground"));
    if (index.isPresent() != history.isPresent()) {
      throw new IllegalArgumentException(
          "Restore both ground.aer and ground.aeground before searching.");
    }
    if (index.isEmpty()) {
      catalog = null;
      ground = null;
      carriers = null;
      return;
    }
    catalog = GroundCatalog.read(index.get(), history.orElseThrow());
    ground = GroundFile.read(history.orElseThrow(), catalog.anchor);
    catalog.verify(ground);
    carriers = new RouteCarriers(request, problem, catalog);
    if (!ground.covers(floor, ceiling)) {
      throw new IllegalArgumentException(
          "The saved ground has different height bounds. Restore the matching capture and ground files.");
    }
  }

  private static long key(int x, int z) {
    return ((long) x << 32) | (z & 0xffffffffL);
  }

  /// The fitted walk has already measured this column. A presentation trace must never add
  /// observations or trigger another survey.
  Column measured(Position at) {
    var column = columns.get(key((int) at.x(), (int) at.z()));
    if (column == null) throw new IllegalStateException("Missing route station observation.");
    return column;
  }

  @Override
  public Column column(int x, int z) {
    long key = key(x, z);
    var known = columns.get(key);
    if (known != null) {
      return known;
    }
    if (columns.size() >= MAX_COLUMNS) {
      throw exhausted(x, z, "surveyed columns", MAX_COLUMNS);
    }
    var found = survey(x, z);
    columns.put(key, found);
    if ((columns.size() & 255) == 0) {
      request.progress();
    }
    return found;
  }

  /// The first station survey takes precedence over later earthwork. A retained column also records
  /// the original runs across the whole height, including a former edge or a moved deck.
  private Column survey(int x, int z) {
    var key = new Position(x, 0, z);
    boolean recorded = ground != null && ground.hasColumn(key);
    var first = catalog == null ? null : catalog.surveys.get(key);
    var evidence = new ArrayList<Position>();
    int water = NONE;
    int bearing = NONE;
    for (long y = ceiling; y >= floor; y--) {
      var at = new Position(x, y, z);
      BlockState state = original(at, recorded);
      if (!recorded && !RoadCheck.air(state)) {
        evidence.add(at);
      }
      if (RoadCheck.waterLevel(state) != null) {
        water = Math.max(water, (int) y);
      }
      var kind = natural.kindOf(state);
      if (kind == NaturalGround.Kind.ROCK || kind == NaturalGround.Kind.SOIL) {
        bearing = (int) y;
        break;
      }
    }
    if (!recorded) {
      int y = bearing == NONE ? floor : bearing;
      if (y < ceiling) {
        evidence.add(new Position(x, y + 1L, z));
      }
      verifyUnrecorded(evidence);
    }
    if (first != null && (first.height() != bearing || first.water() != (water != NONE))) {
      throw missingOriginal(key, "the first survey and the original column disagree");
    }
    return new Column(bearing, water);
  }

  /// A fitted earthwork can leave a new bearing block or clear the layer immediately above it. A
  /// downstream owner is evidence of a change, never evidence of the earlier state.
  private void verifyUnrecorded(List<Position> cells) {
    var pending = new ArrayList<Position>();
    for (var cell : cells) {
      if (checked.add(cell)) {
        if (checked.size() > MAX_OWNERSHIP) {
          throw exhausted((int) cell.x(), (int) cell.z(), "ownership observations", MAX_OWNERSHIP);
        }
        pending.add(cell);
      }
    }
    if (pending.isEmpty()) {
      return;
    }
    var builders = problem.builders(pending);
    for (var cell : pending) {
      var owner = builders.get(cell);
      if (owner != null && owner.followsTarget()) {
        throw missingOriginal(
            cell, owner.element().text() + " changed this column without an original record");
      }
    }
  }

  /// A witness can still show the old state until a build. A different block must have a recorded
  /// explanation before a saved original can hide it.
  private BlockState original(Position at, boolean recorded) {
    return original(at, recorded, captured(at));
  }

  private BlockState original(Position at, boolean recorded, BlockState captured) {
    if (!recorded) {
      return captured;
    }
    var saved = Objects.requireNonNull(ground);
    BlockState prior = saved.original(at);
    if (prior.equals(captured)) {
      return prior;
    }
    var write = saved.write(at);
    if (write != null
        && (captured.equals(write.target())
            || captured.equals(write.witness())
            || captured.equals(write.applied()))) {
      return prior;
    }
    var builder = problem.builders(List.of(at)).get(at);
    if (builder != null
        && builder.followsTarget()
        && restores(at, prior, captured, write, builder)) {
      return prior;
    }
    if (write == null
        && builder == null
        && AIR.equals(captured)
        && Objects.requireNonNull(carriers).cleared(at, prior)) {
      return prior;
    }
    throw missingOriginal(at, "the captured block differs from the saved ground");
  }

  /// A downstream fit can change natural ground. A carrier needs a separate reservation and
  /// original, and cannot replace an outstanding road write.
  private boolean restores(
      Position at,
      BlockState prior,
      BlockState captured,
      GroundFile.@Nullable Write write,
      Builder builder) {
    if (write != null && settled(at, captured, write, builder)) {
      return true;
    }
    if (write == null && Objects.requireNonNull(carriers).restores(at, prior, builder)) {
      return true;
    }
    return (RoadCheck.air(captured) || natural.kindOf(captured) != NaturalGround.Kind.NONE)
        && fitted(at, builder.element());
  }

  /// A downstream reference can also be a crossing or a fixture. Only an earthwork fitting the
  /// recorded road can explain new ground or a cut within its written work areas.
  private boolean fitted(Position at, Name builder) {
    if (fits == null) {
      fits = new HashMap<>();
      for (var road : Objects.requireNonNull(carriers).followers()) {
        var link =
            new DesignLink(
                road, "earthworks", new Name("earthwork"), new Name("fits"), List.of(AREAS));
        for (var row : problem.incoming(link)) {
          if (row.written().get(AREAS) instanceof DesignValue.Records areas) {
            var boxes = fits.computeIfAbsent(row.name(), _ -> new ArrayList<>());
            for (var area : areas.values()) {
              if (area.get(BOX) instanceof DesignValue.BoxValue box) {
                boxes.add(box.value());
              }
            }
          }
        }
      }
    }
    return fits.getOrDefault(builder, List.of()).stream()
        .anyMatch(box -> JunctionOutline.inside(box, at));
  }

  /// A placed railing can acquire connections. Only the accepted writer's live block can use
  /// Earthworks' predecessor check for this exact capture, as in a road handover.
  private boolean settled(
      Position at, BlockState captured, GroundFile.Write write, Builder builder) {
    var records = Objects.requireNonNull(catalog);
    var entry = records.entries.get(at);
    if (entry == null
        || !builder.element().equals(entry.writer())
        || !captured.block().equals(write.target().block())) {
      return false;
    }
    try {
      var selected = Objects.requireNonNull(ground).subset(Set.of(at), true).encode(records.anchor);
      var predecessors =
          RoadHistory.boundHistory(
              observed(at, captured),
              RouteRequest.SOLVED,
              records.anchor,
              Optional.of(selected),
              List.of());
      predecessors.verifyPredecessor(at);
      return true;
    } catch (Refusal refused) {
      throw missingOriginal(at, "the captured block differs from the saved ground");
    }
  }

  /// Earthworks needs the exact captured predecessor. Reuse the tracked state already read for this
  /// cell, and count any additional observations against the same search budget.
  private Problem observed(Position at, BlockState state) {
    var world =
        CapturedView.forward(
            SnapshotWorld.class,
            problem.world(),
            (method, args) -> {
              if (!method.equals("blockState") || args == null) {
                return null;
              }
              var cell = new Position((int) args[0], (int) args[1], (int) args[2]);
              return cell.equals(at) ? state : captured(cell);
            });
    return CapturedView.forward(
        Problem.class, problem, (method, args) -> method.equals("world") ? world : null);
  }

  /// Check the same interval used to fit the deck. A standing pin must be dry, and a bridge cannot
  /// rely on a tunnel cut above its top. Only the live capture can supply a plant warning.
  @Override
  public String checkDeck(RoadDeck.Column column, int support, long low, long top, long high) {
    var base = column.at();
    int x = (int) base.x();
    int z = (int) base.z();
    long firstDry = support == 0 ? base.y() - 1 : low;
    long rockLimit = support == 1 ? top : high;
    boolean recorded = ground != null && ground.hasColumn(new Position(x, 0, z));
    if (!recorded) {
      verifyInterval(x, z, (int) low, (int) high);
    }

    String warning = "";
    BlockState below = null;
    boolean originalBelow = false;
    for (long y = low; y <= high; y++) {
      var at = new Position(x, y, z);
      var live = captured(at);
      var state = original(at, recorded, live);
      checkCell(at, state, firstDry, rockLimit);
      if (warning.isEmpty() && (y == base.y() || y == top || y == top + 1) && isPlant(live)) {
        warning =
            plantWarning(at, live, below, y == base.y(), top, originalBelow && live.equals(state));
      }
      below = live;
      originalBelow = live.equals(state);
    }
    return warning;
  }

  private void checkCell(Position at, BlockState state, long firstDry, long rockLimit) {
    if (RoadCheck.waterLevel(state) != null
        && (at.y() >= firstDry || !RoadCheck.openWater(state))) {
      throw new Obstruction(at, "water occupies the standing pin, deck or clearance");
    }
    var kind = natural.kindOf(state);
    if (at.y() > rockLimit
        && (kind == NaturalGround.Kind.ROCK || kind == NaturalGround.Kind.SOIL)) {
      throw new Obstruction(at, "ground blocks the bridge clearance");
    }
    if (blockEntity(at)) {
      throw new Obstruction(at, "a block entity occupies the deck or clearance");
    }
    if (kind == NaturalGround.Kind.NONE && !RoadCheck.air(state) && !RoadCheck.openWater(state)) {
      throw new Obstruction(at, "a " + state.block() + " occupies the deck or clearance");
    }
  }

  private boolean isPlant(BlockState state) {
    return natural.kindOf(state) == NaturalGround.Kind.VEGETATION
        && RoadMaterials.upwardFoliage(state);
  }

  /// A split at the base takes priority when a single deck layer cuts through both ends of a stem.
  private String plantWarning(
      Position at,
      BlockState plant,
      @Nullable BlockState below,
      boolean atBase,
      long top,
      boolean originalPair) {
    String warning = atBase ? baseWarning(at, plant, below) : "";
    if (warning.isEmpty() && at.y() == top && request.settings.clearance() == 0) {
      return continuationWarning(at, plant);
    }
    if (at.y() == top + 1 && request.settings.clearance() > 0) {
      return clearanceWarning(at, plant, below, originalPair);
    }
    return warning;
  }

  /// A hanging deck starts at the base. Read the lower half or stem for advice without treating its
  /// cell as a standing pin.
  private String baseWarning(Position at, BlockState plant, @Nullable BlockState below) {
    if (at.y() <= floor) {
      return "";
    }
    var lower = new Position(at.x(), at.y() - 1, at.z());
    var support = below == null ? captured(lower) : below;
    if (RoadHandover.plantPair(plant, support)) {
      return RoadMaterials.coversOnlyTop("road", at, plant);
    }
    return isPlant(support) && RoadMaterials.sameStem(plant, support)
        ? RoadMaterials.cannotReturnPlant(lower, support)
        : "";
  }

  /// Earthworks takes an entire stem even at zero clearance. Only a continuation of the plant
  /// covered by the deck needs a warning outside the occupied interval.
  private String continuationWarning(Position at, BlockState plant) {
    if (at.y() >= ceiling) {
      return "";
    }
    var upper = new Position(at.x(), at.y() + 1, at.z());
    var above = captured(upper);
    return isPlant(above) && RoadMaterials.sameStem(above, plant)
        ? RoadMaterials.cannotReturnPlant(upper, above)
        : "";
  }

  /// Above the deck a single plant or a complete pair can be recorded with the placement below it.
  /// Snow needs both original states, including the marked grass.
  private String clearanceWarning(
      Position at, BlockState plant, @Nullable BlockState below, boolean originalPair) {
    if (!plant.property("half", "").isEmpty()
        || RoadMaterials.simplePlant(plant)
        || RoadMaterials.rootedPlant(natural, plant, below)
        || originalPair && RoadMaterials.snowOnGround(natural, plant, below)) {
      return "";
    }
    return RoadMaterials.cannotReturnPlant(at, plant);
  }

  /// Ask about every layer in a bounded batch, including positions that currently hold air.
  private void verifyInterval(int x, int z, int low, int high) {
    var cells = new ArrayList<Position>();
    for (long y = low; y <= high; y++) {
      cells.add(new Position(x, y, z));
      if (cells.size() == 256 || y == high) {
        request.poll();
        verifyUnrecorded(cells);
        cells.clear();
      }
    }
  }

  private boolean blockEntity(Position at) {
    try {
      return problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z());
    } catch (IllegalStateException missing) {
      throw missing(at);
    }
  }

  /// One candidate can fail on an obstruction. Unknown evidence always stops the search.
  static final class Obstruction extends RuntimeException {
    private static final long serialVersionUID = 1L;
    final transient Position at;

    Obstruction(Position at, String reason) {
      super(reason);
      this.at = at;
    }
  }

  private BlockState captured(Position at) {
    if (++reads > readLimit) {
      throw exhausted((int) at.x(), (int) at.z(), "snapshot reads", readLimit);
    }
    if ((reads & 1023) == 0) {
      request.poll();
    }
    try {
      return problem.world().blockState((int) at.x(), (int) at.y(), (int) at.z());
    } catch (IllegalStateException missing) {
      throw missing(at);
    }
  }

  private RouteRequest.Failure missing(Position at) {
    var box = columnBox(at);
    String message =
        "The snapshot misses "
            + RoadDeck.Refusal.coordinates(at)
            + ". Fetch the box from "
            + RoadDeck.Refusal.coordinates(box.min())
            + " to "
            + RoadDeck.Refusal.coordinates(box.max())
            + " and solve again.";
    return new RouteRequest.Failure(new Stop(message, box));
  }

  private RouteRequest.Failure missingOriginal(Position at, String why) {
    return new RouteRequest.Failure(
        new Stop(
            "Cannot verify the original ground at "
                + RoadDeck.Refusal.coordinates(at)
                + " because "
                + why
                + ". Restore the matching ground files and capture before solving again.",
            columnBox(at)));
  }

  private Box columnBox(Position at) {
    return new Box(new Position(at.x(), floor, at.z()), new Position(at.x(), ceiling, at.z()));
  }

  private Exhausted exhausted(int x, int z, String unit, int limit) {
    return new Exhausted(columnBox(new Position(x, floor, z)), limit + " " + unit);
  }

  /// The grid or fitted deck supplies the affected point. A column can belong to different legs on
  /// different candidates, so its coordinates alone cannot identify the destination.
  static final class Exhausted extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient Box column;

    Exhausted(Box column, String limit) {
      super(
          "The search reached its limit of "
              + limit
              + ". Split the route and solve the shorter parts.");
      this.column = column;
    }

    RouteRequest.Failure atPoint(RouteRequest request, int index) {
      return request.exhausted(index, column, Objects.requireNonNull(getMessage()));
    }
  }
}
