package roadways.authoring;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.CheckedStrips.Mark;

/// Check short joins separately from the walk by enumerating the cells within the endpoints.
final class CheckedConnect {
  record Site(int station, long offset, Name strip, @Nullable Collection<Mark> marks) {}

  record Anchor(int phase, List<Mark> solids) {}

  private final Map<Position, Site> sites;
  private final Map<Position, RoadLanes.Strip> kept;
  private final Map<Position, Anchor> anchors;
  private final Map<Position, Mark> repairs;
  private final Map<Position, Mark> connectors = new LinkedHashMap<>();

  private CheckedConnect(
      Map<Position, Site> sites,
      Map<Position, Anchor> anchors,
      Map<Position, Mark> repairs,
      Map<Position, RoadLanes.Strip> kept) {
    this.sites = sites;
    this.anchors = anchors;
    this.repairs = repairs;
    this.kept = kept;
  }

  /// Preserve each solid line's samples in band order, including those under another marking.
  static void fill(
      Map<Position, Site> sites,
      Map<Position, Anchor> anchors,
      Map<Position, Mark> repairs,
      Map<Position, RoadLanes.Strip> kept) {
    var stripes = new LinkedHashMap<Mark, List<Position>>();
    // Find anchors in band order, independent of offset traversal.
    for (var at : kept.keySet()) {
      var anchor = anchors.get(at);
      if (anchor != null) {
        for (var mark : anchor.solids()) {
          stripes.computeIfAbsent(mark, _ -> new ArrayList<>()).add(at);
        }
      }
    }
    var check = new CheckedConnect(sites, anchors, repairs, kept);
    var order =
        Comparator.comparingInt((Position at) -> Objects.requireNonNull(sites.get(at)).station())
            .thenComparingInt(at -> Objects.requireNonNull(anchors.get(at)).phase())
            .thenComparing(Comparator.naturalOrder());
    for (var entry : stripes.entrySet()) {
      var positions = entry.getValue();
      positions.sort(order);
      for (int i = 1; i < positions.size(); i++) {
        check.connect(positions.get(i - 1), positions.get(i), entry.getKey());
      }
    }
    check.connectors.forEach(
        (at, mark) -> kept.put(at, Objects.requireNonNull(kept.get(at)).marked(mark.paint())));
  }

  private static long length(Position a, Position b) {
    return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
  }

  /// Check the usual join first. Only a two-step break can use a restored outer cell.
  private void connect(Position a, Position b, Mark mark) {
    long distance = length(a, b);
    long left =
        Math.min(
            Objects.requireNonNull(sites.get(a)).offset(),
            Objects.requireNonNull(sites.get(b)).offset());
    long right =
        Math.max(
            Objects.requireNonNull(sites.get(a)).offset(),
            Objects.requireNonNull(sites.get(b)).offset());
    if (distance < 2 || distance > 3 || right - left > 1) {
      return;
    }

    if (left != right && join(a, b, mark, left, right, distance)) {
      return;
    }
    if (distance == 2 && !repairs.isEmpty()) {
      checkRepair(a, b, mark);
    }
  }

  /// Enumerate the first and last intermediate cells in the rectangle. Both must be on a shortest
  /// route and touch each other, or represent the same cell for a two-step join.
  private boolean join(Position a, Position b, Mark mark, long left, long right, long distance) {
    var middle = new ArrayList<Position>();
    for (long x = Math.min(a.x(), b.x()); x <= Math.max(a.x(), b.x()); x++) {
      for (long z = Math.min(a.z(), b.z()); z <= Math.max(a.z(), b.z()); z++) {
        var at = new Position(x, 0, z);
        if (available(at, left, right, mark)) {
          middle.add(at);
        }
      }
    }
    middle.sort(
        Comparator.comparing((Position at) -> Objects.requireNonNull(sites.get(at)).marks() == null)
            .thenComparingInt(at -> Objects.requireNonNull(sites.get(at)).station())
            .thenComparing(Comparator.naturalOrder()));
    for (var first : middle) {
      for (var last : middle) {
        if (length(a, first) == 1
            && length(last, b) == 1
            && length(first, last) == distance - 2
            && forward(a.x(), first.x(), last.x(), b.x())
            && forward(a.z(), first.z(), last.z(), b.z())) {
          reserve(first, mark);
          reserve(last, mark);
          return true;
        }
      }
    }
    return false;
  }

  /// A straight two-step join has a single midpoint. Count its neighbors on this stripe to reject a
  /// repaired cell that would touch a third sample.
  private void checkRepair(Position a, Position b, Mark mark) {
    var at = new Position((a.x() + b.x()) / 2, 0, (a.z() + b.z()) / 2);
    if (2 * at.x() != a.x() + b.x()
        || 2 * at.z() != a.z() + b.z()
        || !kept.containsKey(at)
        || !mark.equals(repairs.get(at))) {
      return;
    }
    int adjacent = 0;
    for (long x = at.x() - 1; x <= at.x() + 1; x++) {
      for (long z = at.z() - 1; z <= at.z() + 1; z++) {
        var anchor = anchors.get(new Position(x, 0, z));
        if (anchor != null && anchor.solids().contains(mark)) {
          adjacent++;
        }
      }
    }
    if (adjacent == 2) {
      reserve(at, mark);
    }
  }

  /// Keep connector choices separate from sampled paint until every line has been checked.
  private void reserve(Position at, Mark mark) {
    var previous = connectors.get(at);
    if (previous == null || previous.index() < mark.index()) {
      connectors.put(at, mark);
    }
  }

  /// The rectangle already bounds both intermediate coordinates. Reject a reversal within it.
  private static boolean forward(long start, long first, long last, long end) {
    return start <= end ? first <= last : first >= last;
  }

  private boolean available(Position at, long left, long right, Mark mark) {
    var site = sites.get(at);
    return site != null
        && site.offset() >= left
        && site.offset() <= right
        && site.strip().equals(mark.strip())
        && kept.containsKey(at)
        && Objects.requireNonNull(kept.get(at)).marking() == null
        && (site.marks() == null || site.marks().contains(mark));
  }
}
