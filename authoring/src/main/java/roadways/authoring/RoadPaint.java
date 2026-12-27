package roadways.authoring;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;

/// Sample the actual offset walks without changing the road's face-connected deck.
final class RoadPaint {
  // Trillionths of a block. Even the longest permitted walk fits in a signed long.
  private static final long BLOCK = 1_000_000_000_000L;
  private static final long DIAGONAL = 1_414_213_562_373L;

  /// Keep the original offset with the distance. A restored notch may have a different offset.
  record Sample(long offset, int distance) {}

  private RoadPaint() {}

  /// A band column can belong to a different offset than the one walking through it. Index only the
  /// requested offsets and measure them before tapering or suppressing crossings.
  static Map<Position, Sample> measure(RoadDeck deck, Set<Long> offsets) {
    var columns = new HashMap<Long, Map<Position, Position>>();
    for (Column column : deck.fullColumns()) {
      if (offsets.contains(column.offset())) {
        var band = columns.computeIfAbsent(column.offset(), _ -> new HashMap<>());
        Position at = column.at();
        band.put(new Position(at.x(), 0, at.z()), at);
      }
    }

    var samples = new HashMap<Position, Sample>();
    for (long offset : offsets) {
      var band = columns.get(offset);
      if (band != null) {
        var corners = offset == 0 ? sharpCorners(deck) : Set.<Position>of();
        walk(deck.path().cells(offset), offset, band, corners, samples);
      }
    }
    return samples;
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
      Map<Position, Position> band,
      Set<Position> corners,
      Map<Position, Sample> samples) {
    int index = 0;
    while (index < path.size() && !band.containsKey(path.get(index).at())) {
      index++;
    }

    long distance = 0;
    while (index < path.size()) {
      Position current = path.get(index).at();
      Position column = band.get(current);
      if (column != null) {
        samples.putIfAbsent(column, new Sample(offset, (int) (distance / BLOCK)));
      }

      if (index + 2 < path.size() && !corners.contains(path.get(index + 1).at())) {
        Position next = path.get(index + 2).at();
        if (current.x() != next.x() && current.z() != next.z() && band.containsKey(next)) {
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
