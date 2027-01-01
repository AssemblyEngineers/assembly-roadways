package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RouteSurface.Column;

/// A forward search per leg. Two rolling cost layers and one parent per state bound the memory
/// independently of the number of ways to arrive at a given position.
final class RouteGrid {
  // A dense 500-block corridor can require over 20 million cells on a full-height capture.
  // Reserve the finer search for short routes and leave room for every fitted deck.
  private static final int DENSE_LENGTH = 256;
  private static final int CENTER_LENGTH = 512;
  private static final int SLOTS = 25;
  private static final int MIDDLE = SLOTS / 2;
  private static final int MAX_STATES = 8388608;
  private static final int MAX_TRANSITIONS = 67108864;
  private static final long UNREACHED = Long.MAX_VALUE;
  private final RouteRequest request;
  private final RouteSurface terrain;
  private final RouteWeights weights;
  private int states;
  private int transitions;
  private final int limit;

  RouteGrid(RouteRequest request, RouteSurface terrain, RouteWeights weights) {
    this(request, terrain, weights, MAX_TRANSITIONS);
  }

  /// A smaller budget exercises the same refusal without allocating a large assembly.
  RouteGrid(RouteRequest request, RouteSurface terrain, RouteWeights weights, int limit) {
    this.limit = limit;
    this.request = request;
    this.terrain = terrain;
    this.weights = weights;
  }

  /// Keep the leg boundary so fitting never cuts across a required point.
  List<List<Position>> search() {
    var legs = new ArrayList<List<Position>>();
    for (int i = 1; i < request.points.size(); i++) {
      legs.add(new Leg(i).search());
    }
    return legs;
  }

  private final class Leg {
    private final int index;
    private final Position start;
    private final Position finish;
    private final boolean alongX;
    private final int direction;
    private final int span;
    private final int lateral;
    private final int steps;
    private final int target;
    private final int low;
    private final int high;
    private final int rises;
    private final int stride;
    private final int size;
    private final int[] parents;
    private final long[] costs;
    private final long[] next;
    private String reason = "the required height exceeds the grade or search range";
    private Position blocked;
    private boolean obstructed;

    Leg(int index) {
      this.index = index;
      start = request.points.get(index - 1);
      finish = request.points.get(index);
      blocked = finish;
      if (request.grade.numerator() == 0 && start.y() != finish.y()) {
        throw request.blocked(
            index, finish, "the type's maximum grade is zero but the heights differ");
      }
      alongX = Math.abs(finish.x() - start.x()) >= Math.abs(finish.z() - start.z());
      direction = Long.compare(major(finish), major(start));
      span = Math.toIntExact(Math.abs(major(finish) - major(start)));
      lateral = Math.toIntExact(minor(finish) - minor(start));
      int spacing = spacing();
      steps = Math.max(1, span / spacing);
      int offset = Math.floorDiv(lateral + 4, 8);
      target = Math.abs(offset) > Math.min(MIDDLE, steps) ? MIDDLE : MIDDLE + offset;
      low =
          Math.toIntExact(Math.max(request.bounds.min().y(), Math.min(start.y(), finish.y()) - 16));
      high =
          Math.toIntExact(Math.min(request.bounds.max().y(), Math.max(start.y(), finish.y()) + 16));
      rises = Math.min(3, Math.max(1, allowedRise(spacing)));
      if (Math.abs(finish.y() - start.y()) > (long) steps * rises) {
        throw request.blocked(
            index, finish, "the grade allows too little height change over this leg");
      }
      stride = 3 * (2 * rises + 1);
      long layer = SLOTS * ((long) high - low + 1) * stride;
      long total = layer * (steps + 1);
      if (total > MAX_STATES - states) {
        throw request.fail(index, finish, "the search exceeds 8,388,608 states. Split the route");
      }
      states += (int) total;
      size = (int) layer;
      parents = new int[(int) total];
      costs = new long[size];
      next = new long[size];
    }

    /// A gentler type needs a longer run to gain a block. A level type keeps the eight-block grid.
    private int spacing() {
      long numerator = request.grade.numerator();
      if (numerator == 0 || allowedRise(8) >= 1) {
        return 8;
      }
      long denominator = request.grade.denominator();
      return (int) Math.min(span, 1 + (denominator - 1) / numerator);
    }

    private int allowedRise(int distance) {
      return BigInteger.valueOf(request.grade.numerator())
          .multiply(BigInteger.valueOf(distance))
          .divide(BigInteger.valueOf(request.grade.denominator()))
          .min(BigInteger.valueOf(3))
          .intValue();
    }

    private long major(Position at) {
      return alongX ? at.x() : at.z();
    }

    private long minor(Position at) {
      return alongX ? at.z() : at.x();
    }

    private int distance(int layer) {
      return layer * span / steps;
    }

    private int across(int layer, int slot) {
      int shift =
          target == MIDDLE
              ? rounded(lateral * distance(layer), span)
              : layer == steps ? lateral - (target - MIDDLE) * 8 : 0;
      return (int) minor(start) + (slot - MIDDLE) * 8 + shift;
    }

    private Position point(int layer, int slot, int height) {
      long along = major(start) + direction * distance(layer);
      int side = across(layer, slot);
      return alongX ? new Position(along, height, side) : new Position(side, height, along);
    }

    private int state(int slot, int y, int heading, int rise) {
      return ((slot * (high - low + 1) + y - low) * 3 + heading + 1) * (2 * rises + 1)
          + rise
          + rises;
    }

    private List<Position> search() {
      Arrays.fill(costs, UNREACHED);
      costs[state(MIDDLE, (int) start.y(), 0, 0)] = 0;
      for (int layer = 0; layer < steps; layer++) {
        request.progress();
        Arrays.fill(next, UNREACHED);
        obstructed = false;
        reason = "the required height exceeds the grade or search range";
        blocked = finish;
        for (int slot = 0; slot < SLOTS; slot++) {
          if (Math.abs(target - slot) <= steps - layer) {
            expand(layer, slot);
          }
        }
        System.arraycopy(next, 0, costs, 0, size);
        if (!aliveLayer()) {
          throw request.blocked(
              layer == 0 && major(blocked) == major(start) ? index - 1 : index, blocked, reason);
        }
      }
      return recover();
    }

    /// A layer with no reachable successor ends the leg immediately. Later rejected headings cannot
    /// replace the reason for this failure.
    private boolean aliveLayer() {
      for (long cost : costs) {
        if (cost != UNREACHED) {
          return true;
        }
      }
      return false;
    }

    /// The cross-section for one heading is independent of height and incoming direction.
    private void expand(int layer, int slot) {
      var sections = new Section[3];
      for (int y = low; y <= high; y++) {
        int first = state(slot, y, -1, -rises);
        if (!alive(first)) {
          continue;
        }
        for (int heading = -1; heading <= 1; heading++) {
          int to = slot + heading;
          if (to < 0 || to >= SLOTS || Math.abs(target - to) > steps - layer - 1) {
            continue;
          }
          if (sections[heading + 1] == null) {
            sections[heading + 1] = new Section(layer, slot, heading);
          }
          var section = sections[heading + 1];
          if (section.samples != null) {
            advance(section, first, y, to);
          }
        }
      }
    }

    private boolean alive(int first) {
      for (int i = first; i < first + stride; i++) {
        if (costs[i] != UNREACHED) {
          return true;
        }
      }
      return false;
    }

    private void advance(Section section, int first, int y, int slot) {
      int remaining = steps - section.layer - 1;
      for (int rise = -section.allowed; rise <= section.allowed; rise++) {
        int height = y + rise;
        if (height < low || height > high || Math.abs(finish.y() - height) > remaining * rises) {
          continue;
        }
        long cost = section.price(y, rise);
        int to = state(slot, height, section.heading, rise);
        improve(section, first, rise, cost, to);
      }
    }

    private void improve(Section section, int first, int rise, long cost, int to) {
      for (int i = first; i < first + stride; i++) {
        if (costs[i] == UNREACHED) {
          continue;
        }
        if (++transitions > limit) {
          throw request.fail(
              index, finish, "the search exceeds " + limit + " transitions. Split the route");
        }
        if ((transitions & 1023) == 0) {
          request.poll();
        }
        if (cost < 0) {
          continue;
        }
        long candidate = costs[i] + cost;
        if (section.layer > 0) {
          int turn = Math.abs(section.heading - (i / (2 * rises + 1) % 3 - 1));
          if (turn > 1) {
            continue;
          }
          int change = Math.abs(rise - (i % (2 * rises + 1) - rises));
          candidate += turn * weights.turn() + change * weights.gradeChange();
        }
        if (candidate < next[to]) {
          next[to] = candidate;
          parents[(section.layer + 1) * size + to] = i;
        }
      }
    }

    private List<Position> recover() {
      int best = state(target, (int) finish.y(), -1, -rises);
      for (int i = best + 1; i < best - best % stride + stride; i++) {
        if (costs[i] < costs[best]) {
          best = i;
        }
      }
      if (costs[best] == UNREACHED) {
        throw request.blocked(blocked.equals(start) ? index - 1 : index, blocked, reason);
      }
      var points = new ArrayList<Position>();
      for (int layer = steps; layer >= 0; layer--) {
        int cell = best / stride;
        int levels = high - low + 1;
        points.add(point(layer, cell / levels, low + cell % levels));
        best = parents[layer * size + best];
      }
      Collections.reverse(points);
      return points;
    }

    /// Estimate a heading from its center and sides. A long leg uses fewer cross-sections during
    /// search. Every fitted column is surveyed before a line can be offered.
    private final class Section {
      private final int layer;
      private final int heading;
      private final int run;
      private final int change;
      private final int allowed;
      private final Column @Nullable [] @Nullable [] samples;
      private final int[] xs;
      private final int[] zs;

      Section(int layer, int slot, int heading) {
        this.layer = layer;
        this.heading = heading;
        run = distance(layer + 1) - distance(layer);
        change = across(layer + 1, slot + heading) - across(layer, slot);
        allowed = Math.min(rises, allowedRise(run + Math.abs(change)));
        xs = new int[run + 1];
        zs = new int[run + 1];
        samples = sample(slot);
      }

      private Column @Nullable [] @Nullable [] sample(int slot) {
        int half = request.width / 2;
        var result = new Column[run + 1][];
        for (int i = 0; i <= run; i++) {
          int u = (int) major(start) + direction * (distance(layer) + i);
          int v = across(layer, slot) + rounded(change * i, run);
          xs[i] = alongX ? u : v;
          zs[i] = alongX ? v : u;
          if (!fits(xs[i], zs[i], half)) {
            if (!obstructed) {
              blocked = new Position(xs[i], finish.y(), zs[i]);
              reason = "the full deck would leave the assembly bounds";
            }
            return null;
          }
        }
        for (int i = 0; i <= run; i++) {
          if (request.length <= CENTER_LENGTH || i == 0 || i == run || i == run - 1) {
            try {
              result[i] = crossSection(i, half);
            } catch (RouteTerrain.Exhausted exhausted) {
              throw exhausted.atPoint(request, layer == 0 && i == 0 ? index - 1 : index);
            }
          }
        }
        return result;
      }

      private boolean fits(int x, int z, int half) {
        int dx = alongX ? 0 : half;
        int dz = alongX ? half : 0;
        return x - dx >= request.bounds.min().x()
            && x + dx <= request.bounds.max().x()
            && z - dz >= request.bounds.min().z()
            && z + dz <= request.bounds.max().z();
      }

      private Column[] crossSection(int i, int half) {
        int count = request.width;
        if (request.length > DENSE_LENGTH || count > 33) {
          count = i == run && half > 0 ? 3 : 1;
        }
        var columns = new Column[count];
        for (int j = 0; j < count; j++) {
          int offset = offset(count, j);
          columns[j] = terrain.column(xs[i] + (alongX ? 0 : offset), zs[i] + (alongX ? offset : 0));
        }
        return columns;
      }

      private int offset(int count, int index) {
        return (index - count / 2) * (count == 3 ? request.width / 2 : 1);
      }

      private long price(int y, int rise) {
        long cost =
            RouteWeights.LENGTH * (run + Math.abs(change)) + weights.climb() * Math.abs(rise);
        int prior = support(0, y);
        if (prior < 0) {
          return -1;
        }
        int last = 0;
        for (int i = 1; i <= run; i++) {
          int height = y + rounded(rise * i, run);
          if (Objects.requireNonNull(samples)[i] == null) {
            if (excluded(i, height)) {
              return -1;
            }
            continue;
          }
          int distance = i - last;
          last = i;
          int kind = support(i, height);
          if (kind < 0) {
            return -1;
          }
          if (kind != 0 && prior != kind) {
            cost += weights.spanStart();
          }
          prior = kind;
          if (kind == 1) {
            cost += distance * weights.bridge();
          } else if (kind == 2) {
            cost += distance * weights.tunnel();
          } else {
            cost += distance * groundCost(i, height);
          }
        }
        return cost;
      }

      private int support(int i, int height) {
        var section = Objects.requireNonNull(Objects.requireNonNull(samples)[i]);
        int kind = section[section.length / 2].support(height, request.settings);
        if (kind == 1) {
          for (int j = 0; j < section.length; j++) {
            var side = section[j];
            boolean center = j == section.length / 2;
            if (side.water() != RouteSurface.NONE
                && height < side.bridgeFloor(request.clearOverWater, center)) {
              obstructed = true;
              reason = side.waterRefusal(request.clearOverWater, center);
              int offset = offset(section.length, j);
              blocked =
                  new Position(
                      xs[i] + (alongX ? 0 : offset), height, zs[i] + (alongX ? offset : 0));
              return -1;
            }
          }
        }
        if (excluded(i, height)) {
          return -1;
        }
        return kind;
      }

      private boolean excluded(int i, int height) {
        if (request.avoid.isEmpty() && request.protections.isEmpty()) {
          return false;
        }
        String exclusion = blocked(i, height);
        if (exclusion == null) {
          return false;
        }
        obstructed = true;
        reason = exclusion;
        return true;
      }

      private @Nullable String blocked(int i, int height) {
        int half = request.width / 2;
        for (int side = -half; side <= half; side++) {
          int x = xs[i] + (alongX ? 0 : side);
          int z = zs[i] + (alongX ? side : 0);
          var section = Objects.requireNonNull(samples)[i];
          boolean standing =
              section != null && section[section.length / 2].support(height, request.settings) == 0;
          long bottom = standing ? height - 1L : height;
          String exclusion = request.exclusion(x, bottom, height + request.settings.clearance(), z);
          if (exclusion != null) {
            blocked = new Position(x, height, z);
            return exclusion;
          }
        }
        return null;
      }

      private long groundCost(int i, int height) {
        long work = 0;
        var section = Objects.requireNonNull(Objects.requireNonNull(samples)[i]);
        for (var side : section) {
          if (side.ground() == RouteSurface.NONE) {
            work += weights.bridge();
            continue;
          }
          long delta = (long) height - 1 - side.ground();
          work += delta > 0 ? delta * weights.fill() : -delta * weights.cut();
          if (side.support(height, request.settings) != 0) {
            work += weights.bridge();
          }
        }
        return (work + section.length / 2) / section.length;
      }
    }
  }

  /// Interpolation rounds a half up, including for negative displacements.
  private static int rounded(int numerator, int denominator) {
    return Math.floorDiv(numerator + denominator / 2, denominator);
  }
}
