package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SlotPoint;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedSlotPoint;

/// Keep each strip's places on its own winning surface, including the last layer of a railing.
final class RoadSlots {
  private RoadSlots() {}

  /// Select places from the complete band before applying losses. A crossing must not push a
  /// fixture sideways onto a different column of the strip.
  static Map<Name, List<SolvedSlotPoint>> places(
      Problem problem, @Nullable RoadDeck deck, Map<Position, Write> writes, RoadChanges changes) {
    var slots = new TreeMap<Name, List<SolvedSlotPoint>>(Comparator.comparing(Name::text));
    if (deck == null) {
      return slots;
    }

    var candidates = candidates(deck);
    var walk = deck.path().cells(0);
    long limit = Math.min(problem.bounds().max().y(), Solved.MAX_HEIGHT);
    for (var entry : candidates.entrySet()) {
      var points = new ArrayList<SolvedSlotPoint>();
      for (var column : entry.getValue().values()) {
        if (!deck.owns(column) || deck.crossed(column)) {
          continue;
        }
        Position at = above(column, writes);
        if (at.y() <= limit && !writes.containsKey(at) && !changes.occupiedPlace(at)) {
          int station = column.station();
          points.add(new SolvedSlotPoint(station, at, walk.get(station).facing()));
        }
      }
      slots.put(entry.getKey(), List.copyOf(points));
    }
    return slots;
  }

  /// A connected walk needs air even at zero clearance. Keep the declared strip and remove only
  /// points over the checked bases, including those above a raised surface.
  static boolean reserveWalks(Map<Name, List<SolvedSlotPoint>> slots, Set<Position> connected) {
    if (connected.isEmpty()) {
      return false;
    }
    var columns = new TreeSet<>(GroundWire.ORDER);
    connected.forEach(at -> columns.add(GroundWire.column(at)));
    boolean changed = false;
    for (var entry : slots.entrySet()) {
      var points = entry.getValue();
      var free =
          points.stream()
              .filter(point -> !columns.contains(GroundWire.column(point.at())))
              .toList();
      if (free.size() != points.size()) {
        entry.setValue(free);
        changed = true;
      }
    }
    return changed;
  }

  /// Keep the names even when a walk supplies the travel surface or a taper removes a strip.
  private static Map<Name, Map<Integer, Column>> candidates(RoadDeck deck) {
    boolean hasLanes = deck.ownedColumns().stream().anyMatch(c -> c.strip().use() == Use.DRIVE);
    var widths = new HashMap<Name, Long>();
    var full = placeOffsets(deck.strips());
    var tapers = new HashMap<Integer, Map<Name, Long>>();
    var candidates = new TreeMap<Name, Map<Integer, Column>>(Comparator.comparing(Name::text));
    for (var strip : deck.strips()) {
      if (strip.use() != Use.DRIVE) {
        widths.put(strip.name(), strip.width());
        candidates.put(strip.name(), new TreeMap<>());
      }
    }
    for (var column : deck.columns()) {
      var strip = column.strip();
      if (strip.use() == Use.DRIVE
          || strip.use() == Use.WALK && !hasLanes
          || strip.width() < Objects.requireNonNull(widths.get(strip.name()))) {
        continue;
      }
      int station = column.station();
      var offsets = full;
      if (deck.taperedEnd(station).isPresent() || deck.widerAt(station)) {
        offsets = tapers.computeIfAbsent(station, i -> placeOffsets(deck.stripsAt(i)));
      }
      long offset = Objects.requireNonNull(offsets.get(strip.name()));
      if (column.offset() != offset && !shiftedEdge(deck, column)) {
        continue;
      }
      Position center = deck.stations().get(column.station());
      Objects.requireNonNull(candidates.get(strip.name()))
          .merge(column.station(), column, (first, next) -> closer(first, next, offset, center));
    }

    return candidates;
  }

  /// A returned edge can lose its nominal place. Only the edge translated at this station can use a
  /// substitute. An ordinary bend keeps its original gaps.
  private static boolean shiftedEdge(RoadDeck deck, Column column) {
    if (!deck.slantedWidth() || !deck.widerAt(column.station())) {
      return false;
    }
    var strip = column.strip();
    var outer = deck.strips();
    var original =
        strip.name().equals(outer.getFirst().name()) ? outer.getFirst() : outer.getLast();
    return strip.offset() != original.offset();
  }

  /// Prefer the declared place on a slant. At a return the actual edge can be closer to the through
  /// lane, and the nominal place may have been clipped from this station.
  private static Column closer(Column first, Column next, long offset, Position center) {
    long a = Math.abs(first.offset() - offset);
    long b = Math.abs(next.offset() - offset);
    if (a != b) {
      return a < b ? first : next;
    }
    return distance(first.at(), center) <= distance(next.at(), center) ? first : next;
  }

  /// Use the whole cross section, including drives that have no surviving column at this station.
  static Map<Name, Long> placeOffsets(List<Strip> section) {
    var boundaries = new TreeSet<Long>();
    for (var strip : section) {
      if (strip.use() == Use.DRIVE) {
        boundaries.add(strip.offset());
        boundaries.add(strip.offset() + strip.width());
      }
    }
    var offsets = new HashMap<Name, Long>();
    for (var strip : section) {
      if (strip.use() != Use.DRIVE) {
        offsets.put(strip.name(), placeOffset(strip, boundaries));
      }
    }
    return offsets;
  }

  /// The middle of an even walk is the boundary between its two central columns. Choose the column
  /// toward the nearest drive boundary. A tie keeps the choice nearest offset zero.
  private static long placeOffset(Strip strip, TreeSet<Long> boundaries) {
    long middle = strip.offset() + strip.width() / 2;
    if (strip.use() != Use.WALK || strip.width() % 2 != 0) {
      return middle;
    }
    var left = boundaries.floor(middle);
    var right = boundaries.ceiling(middle);
    long toLeft = left == null ? Long.MAX_VALUE : middle - left;
    long toRight = right == null ? Long.MAX_VALUE : right - middle;
    return toLeft < toRight || toLeft == toRight && middle > 0 ? middle - 1 : middle;
  }

  /// The band's z then x order gives the tie break for equal distances.
  private static long distance(Position at, Position center) {
    long dx = at.x() - center.x();
    long dz = at.z() - center.z();
    return dx * dx + dz * dz;
  }

  /// The step and raised paint belong to the column. A separately placed body can finish it.
  private static Position above(Column column, Map<Position, Write> writes) {
    var base = column.at();
    var at = new Position(base.x(), column.top() + 1, base.z());
    if (writes.containsKey(at) && Objects.requireNonNull(writes.get(at)).action() == 0) {
      return new Position(at.x(), at.y() + 1, at.z());
    }
    return at;
  }

  /// Ask the Engine to lay the generic part sweeps. Check all positions and turns against the
  /// actual saved points and ensure the sweeps contribute no cells.
  static void verify(Problem problem, RoadDetail detail, List<Form> forms) {
    var sweeps = forms.stream().filter(Form.Sweep.class::isInstance).toList();
    if (sweeps.isEmpty()) {
      return;
    }
    var result = problem.lower(sweeps);
    if (result instanceof LoweringRefused refused) {
      throw new IllegalArgumentException(
          "The Engine refused the road's slots. " + refused.causes());
    }

    var lowered = (Lowered) result;
    int count = 0;
    for (var slot : detail.slots()) {
      var placed = lowered.slots().get(slot.name());
      if (placed == null) {
        continue;
      }
      count++;
      var points =
          slot.points().stream()
              .map(point -> new SlotPoint(point.at(), RoadForms.facing(point.facing())))
              .toList();
      if (placed.outside() || !placed.points().equals(points)) {
        throw new IllegalArgumentException(
            "The Engine changed the places of " + slot.name().text() + ".");
      }
    }
    if (count != sweeps.size() || !lowered.cells().isEmpty()) {
      throw new IllegalArgumentException("The Engine changed the road's slot declarations.");
    }
  }
}
