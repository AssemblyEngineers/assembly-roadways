package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Reconstruct longitudinal paint from the written sections and the public path, independently of
/// the surface writer. Keep repaired edge cells separate from the walk and its phase.
final class CheckedPaint {
  private static final long SCALE = 1_000_000_000_000L;
  private static final long ROOT =
      BigInteger.valueOf(SCALE).pow(2).shiftLeft(1).sqrt().longValueExact();

  private final Map<Position, Collection<CheckedStrips.Mark>> candidates = new HashMap<>();
  private final Map<Long, Set<Position>> offsets = new LinkedHashMap<>();
  private final Map<Position, Long> sampled = new HashMap<>();
  private final Map<Position, Elbow> elbows = new LinkedHashMap<>();
  private final boolean tapered;
  private final Map<Position, CheckedConnect.Site> sites = new HashMap<>();
  private final Map<Position, CheckedStrips.Mark> repairs = new HashMap<>();
  private final Map<Position, CheckedConnect.Anchor> anchors = new LinkedHashMap<>();

  private record Elbow(Position first, Position last, long offset, int phase) {}

  CheckedPaint(boolean tapered) {
    this.tapered = tapered;
  }

  /// Remember all candidate roles, including the earlier ones a later dash may expose.
  void offer(Path.BandCell cell, CheckedStrips.Section section, int station) {
    var marks = section.marks().get(cell.across());
    if (tapered && Math.abs(cell.across()) > section.half()) {
      offerRepair(cell, section);
      return;
    }
    if (tapered) {
      var strip = section.names().get(section.starts().floorKey(cell.across()));
      sites.put(
          cell.at(),
          new CheckedConnect.Site(station, cell.across(), Objects.requireNonNull(strip), marks));
    }
    if (marks != null) {
      candidates.put(cell.at(), marks);
      offsets.computeIfAbsent(cell.across(), _ -> new HashSet<>());
    }
  }

  /// A shifted strip can move between offsets. A returned edge outside the nominal strip cannot
  /// supply a candidate or a connector.
  void offerWidened(
      SlantedWidth.Cell cell, RoadDeck.Strip strip, WidenedMarks<CheckedStrips.Mark> lines) {
    long offset = cell.offset();
    var marks = lines.offer(strip, offset);
    if (offset < strip.offset() || offset >= strip.offset() + strip.width()) {
      return;
    }
    sites.put(
        cell.at(),
        new CheckedConnect.Site(
            cell.station(), offset, strip.name(), marks.isEmpty() ? null : marks));
    if (!marks.isEmpty()) {
      candidates.put(cell.at(), marks);
      offsets.computeIfAbsent(offset, _ -> new HashSet<>());
    }
  }

  /// Reconstruct the potential edge role from the section at the clipped column's station.
  private void offerRepair(Path.BandCell cell, CheckedStrips.Section section) {
    boolean left = cell.across() < 0;
    long edge = left ? -section.half() : section.half();
    var marks = section.marks().get(edge);
    if (marks == null) {
      return;
    }

    CheckedStrips.Mark solid = null;
    for (var mark : marks) {
      var fraction = mark.fraction();
      long expected = left ? 0 : fraction.denominator();
      if (fraction.numerator() != expected) {
        return;
      }
      if (mark.off() == 0) {
        solid = mark;
      }
    }
    if (solid != null) {
      repairs.put(cell.at(), solid);
    }
  }

  /// The original band gives the phase. Only columns retained after closing notches can carry it.
  void apply(Path path, List<Path.BandCell> full, Map<Position, RoadLanes.Strip> kept) {
    apply(path, path, Long.MAX_VALUE, full, kept);
  }

  /// Walk added stripe offsets from the written leg and all ordinary offsets from the road start.
  void apply(
      Path path,
      Path leg,
      long radius,
      List<Path.BandCell> full,
      Map<Position, RoadLanes.Strip> kept) {
    if (offsets.isEmpty()) {
      return;
    }
    for (var cell : full) {
      var cells = offsets.get(cell.across());
      if (cells != null) {
        cells.add(cell.at());
      }
    }
    for (var entry : offsets.entrySet()) {
      long offset = entry.getKey();
      var corners = offset == 0 ? corners(path) : Set.<Position>of();
      var trace = new Trace(offset, entry.getValue(), corners, kept);
      var walk = Math.abs(offset) > radius ? leg : path;
      walk.visit(offset, trace::visit);
      trace.finish();
    }
    for (var entry : elbows.entrySet()) {
      var at = entry.getKey();
      var elbow = entry.getValue();
      if (kept.containsKey(at) && !sampled.containsKey(at)) {
        for (var mark : Objects.requireNonNull(candidates.get(at))) {
          if (mark.active(elbow.phase()) && connects(at, elbow, mark)) {
            paint(at, mark, elbow.phase(), kept);
          }
        }
      }
    }
    if (tapered) {
      CheckedConnect.fill(sites, anchors, repairs, kept);
    }
  }

  /// An overlying dash changes the visible role without removing the underlying solid sample.
  private void paint(
      Position at, CheckedStrips.Mark mark, int phase, Map<Position, RoadLanes.Strip> kept) {
    kept.put(at, Objects.requireNonNull(kept.get(at)).marked(mark.paint()));
    if (tapered && mark.off() == 0) {
      var anchor =
          anchors.computeIfAbsent(at, _ -> new CheckedConnect.Anchor(phase, new ArrayList<>()));
      anchor.solids().add(mark);
    }
  }

  /// The earlier and later ends belong to the same walk. Only a matching marking that moves to a
  /// distinct walk can require the middle cell. A diagonal neighbor also connects.
  private boolean connects(Position at, Elbow elbow, CheckedStrips.Mark mark) {
    boolean first = includes(elbow.first(), mark);
    if (first == includes(elbow.last(), mark)) {
      return false;
    }
    Position end = first ? elbow.first() : elbow.last();
    for (long x = at.x() - 1; x <= at.x() + 1; x++) {
      for (long z = at.z() - 1; z <= at.z() + 1; z++) {
        var neighbor = new Position(x, 0, z);
        if (includes(neighbor, mark)
            && Math.max(Math.abs(x - end.x()), Math.abs(z - end.z())) > 1
            && Objects.requireNonNull(sampled.get(neighbor)) != elbow.offset()) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean includes(Position at, CheckedStrips.Mark mark) {
    return sampled.containsKey(at) && Objects.requireNonNull(candidates.get(at)).contains(mark);
  }

  /// A collinear grade point is still part of the same straight stripe.
  private static Set<Position> corners(Path path) {
    var result = new HashSet<Position>();
    for (int i = 1; i < path.corners().size() - 1; i++) {
      Position before = path.corners().get(i - 1);
      Position at = path.corners().get(i);
      Position after = path.corners().get(i + 1);
      long dx = at.x() - before.x();
      long dz = at.z() - before.z();
      if (path.radii().get(i) == 0 && dx * (after.z() - at.z()) != dz * (after.x() - at.x())) {
        result.add(at);
      }
    }
    return result;
  }

  /// Delay each elbow by one cell. The next arrival either completes the diagonal or leaves the
  /// pending cell on the stripe. Count the two kinds of steps separately until sampling paint.
  private final class Trace {
    private final long offset;
    private final Set<Position> band;
    private final Set<Position> corners;
    private final Map<Position, RoadLanes.Strip> kept;
    private @Nullable Position previous;
    private @Nullable Position pending;
    private int faces;
    private int diagonals;

    Trace(
        long offset,
        Set<Position> band,
        Set<Position> corners,
        Map<Position, RoadLanes.Strip> kept) {
      this.offset = offset;
      this.band = band;
      this.corners = corners;
      this.kept = kept;
    }

    boolean visit(Path.Cell cell) {
      Position at = cell.at();
      if (previous == null) {
        if (band.contains(at)) {
          sample(at);
        }
      } else if (pending == null) {
        pending = at;
      } else if (band.contains(at)
          && !corners.contains(pending)
          && previous.x() != at.x()
          && previous.z() != at.z()) {
        if (tapered
            && band.contains(previous)
            && band.contains(pending)
            && candidates.containsKey(pending)
            && owns(pending)) {
          int phase = faces + (int) ((diagonals * ROOT + ROOT / 2) / SCALE);
          elbows.putIfAbsent(pending, new Elbow(previous, at, offset, phase));
        }
        diagonals++;
        sample(at);
        pending = null;
      } else {
        faces++;
        sample(pending);
        pending = at;
      }
      return true;
    }

    void finish() {
      if (pending != null) {
        faces++;
        sample(pending);
      }
    }

    /// A widened offset can walk over another pass outside the selected stretch. It still
    /// contributes distance but the retained column belongs to its own offset.
    private boolean owns(Position at) {
      var site = sites.get(at);
      return !tapered || site != null && site.offset() == offset;
    }

    private void sample(Position at) {
      previous = at;
      if (!band.contains(at)) {
        return;
      }
      var marks = candidates.get(at);
      var strip = kept.get(at);
      if (marks == null || strip == null || !owns(at) || sampled.putIfAbsent(at, offset) != null) {
        return;
      }
      int phase = faces + (int) (diagonals * ROOT / SCALE);
      for (var mark : marks) {
        if (mark.active(phase)) {
          paint(at, mark, phase, kept);
        }
      }
    }
  }
}
