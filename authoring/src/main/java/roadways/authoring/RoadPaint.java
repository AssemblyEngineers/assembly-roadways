package roadways.authoring;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;

/// Sample the actual offset walks without changing the road's face-connected deck.
final class RoadPaint {
  // Trillionths of a block. Even the longest permitted walk fits in a signed long.
  private static final long BLOCK = 1_000_000_000_000L;
  private static final long DIAGONAL = 1_414_213_562_373L;

  /// Keep the original offset with the distance. A restored notch may have a different offset.
  record Sample(long offset, int distance, @Nullable Position before, @Nullable Position after) {
    boolean elbow() {
      return before != null;
    }
  }

  private RoadPaint() {}

  /// A band column can belong to a different offset than the one walking through it. Index only the
  /// requested offsets and measure them before tapering or suppressing crossings.
  static Map<Position, Sample> measure(RoadDeck deck, Set<Long> offsets) {
    var owners = new HashMap<Long, Set<Position>>();
    index(deck, offsets, owners);
    var columns = owners;
    if (deck.slantedWidth()) {
      // Count the entire walk, even where the selected leg crosses another offset on a later
      // pass. Only the actual deck assignment can claim a sample or an elbow.
      columns = new HashMap<>();
      for (var cell : deck.paintBand()) {
        if (offsets.contains(cell.across())) {
          columns.computeIfAbsent(cell.across(), _ -> new HashSet<>()).add(cell.at());
        }
      }
    }

    var samples = new HashMap<Position, Sample>();
    for (long offset : offsets) {
      var band = columns.get(offset);
      if (band != null) {
        var corners = offset == 0 ? sharpCorners(deck) : Set.<Position>of();
        walk(
            deck.paintPath(offset).cells(offset),
            offset,
            band,
            owners.getOrDefault(offset, Set.of()),
            corners,
            samples,
            deck.tapered() || deck.slantedWidth());
      }
    }
    return samples;
  }

  private static void index(RoadDeck deck, Set<Long> offsets, Map<Long, Set<Position>> columns) {
    for (Column column : deck.fullColumns()) {
      if (offsets.contains(column.offset())) {
        var band = columns.computeIfAbsent(column.offset(), _ -> new HashSet<>());
        Position at = column.at();
        band.add(new Position(at.x(), 0, at.z()));
      }
    }
  }

  /// Preserve a deliberate change of direction even when its two legs meet at a right angle.
  private static Set<Position> sharpCorners(RoadDeck deck) {
    var corners = new HashSet<Position>();
    for (int i = 1; i < deck.corners().size() - 1; i++) {
      if (deck.radii().get(i) == 0 && RoadLine.turn(deck.corners(), i)) {
        Position corner = deck.corners().get(i);
        corners.add(new Position(corner.x(), 0, corner.z()));
      }
    }
    return corners;
  }

  /// Skip the middle of a stair only when the destination is available on this offset.
  private static void walk(
      List<Path.Cell> path,
      long offset,
      Set<Position> band,
      Set<Position> owned,
      Set<Position> corners,
      Map<Position, Sample> samples,
      boolean tapered) {
    int index = 0;
    while (index < path.size() && !band.contains(path.get(index).at())) {
      index++;
    }

    long distance = 0;
    while (index < path.size()) {
      Position current = path.get(index).at();
      if (owned.contains(current)) {
        var first = samples.get(current);
        if (first == null || first.elbow()) {
          samples.put(current, new Sample(offset, (int) (distance / BLOCK), null, null));
        }
      }

      if (index + 2 < path.size() && !corners.contains(path.get(index + 1).at())) {
        Position next = path.get(index + 2).at();
        if (current.x() != next.x() && current.z() != next.z() && band.contains(next)) {
          Position middle = path.get(index + 1).at();
          if (tapered && band.contains(current) && owned.contains(middle)) {
            int midpoint = (int) ((distance + DIAGONAL / 2) / BLOCK);
            samples.putIfAbsent(middle, new Sample(offset, midpoint, current, next));
          }
          index += 2;
          distance += DIAGONAL;
          continue;
        }
      }
      index++;
      distance += BLOCK;
    }
  }
}
