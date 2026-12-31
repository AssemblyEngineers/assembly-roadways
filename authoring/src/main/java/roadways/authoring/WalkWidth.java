package roadways.authoring;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Measure cuts across an owned walk beside its own guard. A chain of cells touching by faces or
/// corners separates face-connected travel. Each open cell in the chain costs one block. The
/// railing itself costs nothing. A shortest chain gives the narrowest crossing of the walk.
final class WalkWidth {
  private record Cut(long clear, Position at) {}

  private record Sides(boolean left, boolean right, boolean guardedLeft, boolean guardedRight) {}

  private final Map<Position, Column> columns = new LinkedHashMap<>();
  private final Set<Position> rails = new HashSet<>();
  private final Set<Position> guarded = new HashSet<>();
  private final Map<Position, Sides> sides = new LinkedHashMap<>();
  private final Map<Name, Cut> cuts = new HashMap<>();

  static void report(
      StringBuilder summary, RoadDeck deck, Map<Position, Part> parts, BitSet railed) {
    if (railed.isEmpty() || deck.strips().stream().noneMatch(strip -> strip.use() == Use.WALK)) {
      return;
    }

    var width = new WalkWidth();
    width.index(deck, parts, railed);
    if (width.rails.isEmpty()) {
      return;
    }
    width.followEdges();
    width.closedGaps(deck);
    width.boundaries(deck);
    width.measure(true);
    width.measure(false);
    for (var strip : deck.strips()) {
      var cut = width.cuts.get(strip.name());
      if (cut != null) {
        warning(summary, deck.name(), strip, cut);
      }
    }
  }

  /// A slant or a sideways step in a taper can bring the two borders into contact. Their offsets
  /// can differ by just one when the walk shifts. Check both sections for a surviving walk.
  private void closedGaps(RoadDeck deck) {
    var strips = deck.strips();
    var order = new HashMap<Name, Integer>();
    var tapered = new HashMap<Integer, Set<Name>>();
    for (int i = 0; i < strips.size(); i++) {
      order.put(strips.get(i).name(), i);
    }
    for (var column : columns.values()) {
      if (!guarded.contains(GroundWire.column(column.at()))) {
        continue;
      }
      int index = Objects.requireNonNull(order.get(column.strip().name()));
      for (var next : around(column.at())) {
        var neighbor = columns.get(next);
        if (neighbor == null) {
          continue;
        }
        int other = Objects.requireNonNull(order.get(neighbor.strip().name()));
        if (Math.abs(index - other) == 2) {
          var between = strips.get((index + other) / 2);
          if (between.use() == Use.WALK
              && survives(deck, tapered, column.station(), between.name())
              && survives(deck, tapered, neighbor.station(), between.name())) {
            cuts.putIfAbsent(between.name(), new Cut(0, column.at()));
          }
        }
      }
    }
  }

  /// Only a tapered section can end a strip. Index each such section once, even if several
  /// bordering cells touch it.
  private static boolean survives(
      RoadDeck deck, Map<Integer, Set<Name>> tapered, int station, Name walk) {
    if (deck.taperedEnd(station).isEmpty()) {
      return true;
    }
    var names = tapered.get(station);
    if (names == null) {
      names = new HashSet<>();
      for (var strip : deck.stripsAt(station)) {
        names.add(strip.name());
      }
      tapered.put(station, names);
    }
    return names.contains(walk);
  }

  /// A lost column, a drive opening or a standing gap breaks the measured run.
  private void index(RoadDeck deck, Map<Position, Part> parts, BitSet railed) {
    for (var column : deck.ownedColumns()) {
      if (!railed.get(column.station()) || deck.crossed(column)) {
        continue;
      }
      var plan = GroundWire.column(column.at());
      columns.put(plan, column);
      var part = parts.get(RoadRailings.above(column));
      if (part != null && part.role().equals(RoadForms.role(3))) {
        rails.add(plan);
      }
    }
  }

  /// A separate outer edge may have more than one row. Reach the walk through the actual connected
  /// edge, stopping at a drive, a different walk or an open mouth.
  private void followEdges() {
    var queue = new ArrayDeque<Position>();
    for (var entry : columns.entrySet()) {
      if (rails.contains(entry.getKey()) && entry.getValue().strip().use() == Use.EDGE) {
        guarded.add(entry.getKey());
        queue.add(entry.getKey());
      }
    }
    while (!queue.isEmpty()) {
      var at = queue.remove();
      for (var next : RoadLanes.neighbors(at)) {
        var neighbor = columns.get(next);
        if (neighbor != null && neighbor.strip().use() == Use.EDGE && guarded.add(next)) {
          queue.add(next);
        }
      }
    }
  }

  /// The outside walks retain their actual sides even at coincident offsets. A walk between other
  /// strips instead meets its boundaries where those strips touch it in plan.
  private void boundaries(RoadDeck deck) {
    var left = new HashSet<>(deck.rim(-deck.width() / 2));
    var right = new HashSet<>(deck.rim(deck.width() / 2));
    for (var entry : columns.entrySet()) {
      var column = entry.getValue();
      if (column.strip().use() != Use.WALK) {
        continue;
      }
      var at = entry.getKey();
      // A tapered edge can lie inside the original rim.
      boolean leftGuard = rails.contains(at) && (left.contains(at) || column.offset() < 0);
      boolean rightGuard = rails.contains(at) && (right.contains(at) || column.offset() > 0);
      boolean onLeft = left.contains(at) || leftGuard;
      boolean onRight = right.contains(at) || rightGuard;
      for (var next : around(at)) {
        var neighbor = columns.get(next);
        if (neighbor == null || neighbor.strip().name().equals(column.strip().name())) {
          continue;
        }
        if (neighbor.offset() < column.offset()) {
          onLeft = true;
          leftGuard |= guarded.contains(next);
        } else if (neighbor.offset() > column.offset()) {
          onRight = true;
          rightGuard |= guarded.contains(next);
        }
      }
      sides.put(at, new Sides(onLeft, onRight, leftGuard, rightGuard));
    }
  }

  /// Search from each guarded side separately. Every rail on that side is already a source, and a
  /// rail on the opposite side ends the cut. Only open walk cells add to its length.
  private void measure(boolean fromLeft) {
    var queue = new ArrayDeque<Position>();
    var open = new ArrayDeque<Position>();
    var distance = new HashMap<Position, Integer>();
    for (var entry : sides.entrySet()) {
      var side = entry.getValue();
      if (fromLeft ? side.guardedLeft() : side.guardedRight()) {
        var at = entry.getKey();
        if (rails.contains(at)) {
          distance.put(at, 0);
          queue.addLast(at);
        } else {
          distance.put(at, 1);
          open.addLast(at);
        }
      }
    }
    queue.addAll(open);
    while (!queue.isEmpty()) {
      var at = queue.remove();
      var column = Objects.requireNonNull(columns.get(at));
      var side = Objects.requireNonNull(sides.get(at));
      int clear = Objects.requireNonNull(distance.get(at));
      if (fromLeft ? side.right() : side.left()) {
        consider(column, clear);
      }
      for (var next : around(at)) {
        var neighbor = columns.get(next);
        if (neighbor == null || !neighbor.strip().name().equals(column.strip().name())) {
          continue;
        }
        if (rails.contains(next)) {
          var end = Objects.requireNonNull(sides.get(next));
          if (fromLeft ? end.right() : end.left()) {
            consider(neighbor, clear);
          }
        } else if (distance.putIfAbsent(next, clear + 1) == null) {
          queue.addLast(next);
        }
      }
    }
  }

  /// Keep the smallest measured cut per named strip, using the local width on a taper.
  private void consider(Column column, int clear) {
    var strip = column.strip();
    var prior = cuts.get(strip.name());
    if (clear < strip.width() && (prior == null || clear < prior.clear())) {
      var at = column.at();
      cuts.put(strip.name(), new Cut(clear, new Position(at.x(), column.top(), at.z())));
    }
  }

  private static List<Position> around(Position at) {
    long x = at.x();
    long z = at.z();
    return List.of(
        new Position(x - 1, 0, z - 1),
        new Position(x - 1, 0, z),
        new Position(x - 1, 0, z + 1),
        new Position(x, 0, z - 1),
        new Position(x, 0, z + 1),
        new Position(x + 1, 0, z - 1),
        new Position(x + 1, 0, z),
        new Position(x + 1, 0, z + 1));
  }

  private static void warning(StringBuilder summary, Name road, Strip strip, Cut cut) {
    summary
        .append("\nWarning. Road ")
        .append(road.text())
        .append(" requests ")
        .append(RoadSummary.blocks(strip.width()))
        .append(" on walk strip ")
        .append(strip.name().text())
        .append(". The railing leaves ")
        .append(RoadSummary.blocks(cut.clear()))
        .append(" clear. ")
        .append(cut.clear() == 0 ? "The walk is blocked at " : "The walk narrows at ")
        .append(RoadDeck.Refusal.coordinates(cut.at()))
        .append(".");
  }
}
