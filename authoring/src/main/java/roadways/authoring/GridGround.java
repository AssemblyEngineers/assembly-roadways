package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.SurveyProblem;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Reads each street band and counts dry columns once, including at crossings. The deck sits one
/// block above the earthwork's pin. Wet or unsupported columns need separate review.
final class GridGround {
  private static final int MAX_COLUMNS = 1_048_576;
  private static final int MAX_READS = 16_777_216;
  private static final Set<String> WATER =
      Set.of(
          "minecraft:water",
          "minecraft:bubble_column",
          "minecraft:kelp",
          "minecraft:kelp_plant",
          "minecraft:seagrass",
          "minecraft:tall_seagrass");

  /// A refusal with the place where the survey ran out of ground or room.
  static final class Refusal extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    final transient Box box;

    Refusal(String reason, Position at) {
      super(reason + " at " + RoadDeck.Refusal.coordinates(at) + ".");
      box = new Box(at, at);
    }
  }

  private final SurveyProblem problem;
  private final Job job;
  private final Box box;
  private final Set<String> ground = new TreeSet<>(NaturalGround.rock());
  private final List<Stop> warnings = new ArrayList<>();
  private final TreeMap<Long, Integer> heights = new TreeMap<>();
  private final BitSet rows = new BitSet();
  private final long maxFill;
  private final long maxCut;
  private long low;
  private long high;
  private @Nullable Position lowest;
  private @Nullable Position highest;
  private int dry;
  private int reads;

  GridGround(SurveyProblem problem, Box box, Job job) {
    this.problem = problem;
    this.box = box;
    this.job = job;
    maxFill = limit("max_fill");
    maxCut = limit("max_cut");
    low = Math.max(box.min().y(), problem.bounds().min().y() + 1);
    high = box.max().y();
    if (low > high) {
      throw new IllegalArgumentException(
          "Leave room for a pin below the deck inside the assembly.");
    }

    ground.addAll(NaturalGround.soil());
    var extra = problem.setting(new Name("earthworks"), new Name("extra_natural"));
    if (extra.has()) {
      for (int i = 0; i < extra.count(); i++) {
        ground.add(extra.record(i).resourceId(new Name("block")));
      }
    }
  }

  private long limit(String field) {
    long value = problem.setting(new Name("roadways"), new Name(field)).integerOrDefault();
    if (value < 0) {
      throw new IllegalArgumentException("Set " + field + " to at least zero.");
    }
    return value;
  }

  List<Stop> warnings() {
    return warnings;
  }

  /// Bound the work before reading any columns, then report progress by completed street.
  void scan(List<GridStreet> streets) {
    long columns = 0;
    for (var street : streets) {
      columns += street.length() * street.width();
    }
    if (columns > MAX_COLUMNS) {
      throw new IllegalArgumentException(
          "Survey at most 1,048,576 street columns, counting overlaps.");
    }

    long done = 0;
    for (var street : streets) {
      scan(street);
      done += street.length() * street.width();
      job.progress(done, columns);
    }
  }

  boolean hasDryGround() {
    return dry != 0;
  }

  /// The lower median minimizes the sum of absolute pin movements. Project it into the intersection
  /// of the standing intervals so the entire grid uses one buildable level.
  long level() {
    int remaining = (dry - 1) / 2;
    for (var entry : heights.entrySet()) {
      remaining -= entry.getValue();
      if (remaining < 0) {
        return Math.clamp(entry.getKey() + 1, low, high);
      }
    }
    throw new IllegalStateException("Missing ground heights.");
  }

  /// The x streets come first. Their rows cover the shared columns of every later z street.
  private void scan(GridStreet street) {
    boolean warned = false;
    int length = street.length();
    for (long offset = -street.width() / 2; offset <= street.width() / 2; offset++) {
      for (int station = 0; station < length; station++) {
        if (job.cancelled()) {
          throw new IllegalArgumentException("The street grid survey was canceled.");
        }
        Position column = street.at(station, offset, 0);
        int row = (int) (column.z() - box.min().z());
        Position at = surface(column);
        if (at == null) {
          if (!warned) {
            String reason =
                "Street "
                    + street.name().text()
                    + " crosses water or has no bearing ground at x "
                    + column.x()
                    + ", z "
                    + column.z()
                    + ". It needs a bridge.";
            warnings.add(
                new Stop(
                    reason,
                    new Box(
                        street.at(station, offset, box.min().y()),
                        street.at(station, offset, box.max().y()))));
            warned = true;
          }
        } else if (!rows.get(row)) {
          include(at);
        }
      }
      if (street.alongX()) {
        rows.set((int) (street.center() + offset - box.min().z()));
      }
    }
  }

  /// Look through air, vegetation and built blocks as the road solver does, using the whole site's
  /// height. The request's y range restricts the proposed deck, not the ground reading.
  private @Nullable Position surface(Position column) {
    Box bounds = problem.bounds();
    for (long y = bounds.max().y(); y >= bounds.min().y(); y--) {
      if (++reads > MAX_READS) {
        throw new IllegalArgumentException(
            "The survey needs more than 16,777,216 block reads. Use a smaller box.");
      }
      BlockState state;
      try {
        state =
            problem
                .world()
                .blockState(
                    Math.toIntExact(column.x()), Math.toIntExact(y), Math.toIntExact(column.z()));
      } catch (IllegalStateException | ArithmeticException missing) {
        throw new Refusal("The capture misses ground", new Position(column.x(), y, column.z()));
      }
      if (WATER.contains(state.block()) || state.property("waterlogged", "false").equals("true")) {
        return null;
      }
      if (ground.contains(state.block())) {
        return new Position(column.x(), y, column.z());
      }
    }
    return null;
  }

  /// Compare the differences before adding the settings, which can be as large as Long.MAX_VALUE.
  private void include(Position at) {
    if (highest == null || at.y() > highest.y()) {
      highest = at;
    }
    if (lowest == null || at.y() < lowest.y()) {
      lowest = at;
    }

    if (at.y() - low > maxCut) {
      low = at.y() - maxCut;
    }
    if (high - at.y() > maxFill) {
      high = at.y() + maxFill;
    }
    if (low > high) {
      throw heightConflict();
    }

    heights.merge(at.y(), 1, Integer::sum);
    dry++;
  }

  /// Check the full ground range before suggesting a box change. The box can hide either extreme,
  /// and subtracting the cut from the height difference avoids overflowing the limits.
  private Refusal heightConflict() {
    var highPoint = Objects.requireNonNull(highest);
    var lowPoint = Objects.requireNonNull(lowest);
    if (highPoint.y() - lowPoint.y() - maxCut > maxFill) {
      return new Refusal(
          "The ground is too steep for a common level within Maximum cut (max_cut) and "
              + "Maximum fill (max_fill). The low ground at "
              + RoadDeck.Refusal.coordinates(lowPoint)
              + " conflicts with the high ground",
          highPoint);
    }
    if (low > box.max().y()) {
      return new Refusal(
          "Raise the top of the box to y "
              + low
              + " or higher to stay within Maximum cut (max_cut) for the ground",
          highPoint);
    }
    if (high <= problem.bounds().min().y()) {
      return new Refusal(
          "The deck needs room for a pin inside the assembly. Even the lowest deck would exceed "
              + "Maximum fill (max_fill) over the ground",
          lowPoint);
    }
    return new Refusal(
        "Lower the bottom of the box to y "
            + high
            + " or below to stay within Maximum fill (max_fill) over the ground",
        lowPoint);
  }
}
