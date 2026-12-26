package roadways.authoring;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;

/// Check every common column, including the rim of a bend and the steps on the low side of a climb.
/// A ramp may join only its two parents, at its two mouths.
record TurnFit(TurnMove move, int source, int target, RoadDeck deck, int leave, int join) {
  static void check(
      TurnFit fit, InterchangeRoads roads, List<TurnFit> previous, TurnLimits limits) {
    for (int i = 0; i < roads.roads().size(); i++) {
      fit.parent(i, roads, limits);
    }
    for (var other : previous) {
      fit.ramp(other, limits);
    }
  }

  private void parent(int index, InterchangeRoads roads, TurnLimits limits) {
    var parent = roads.roads().get(index);
    var footprint = roads.footprint(index);
    boolean atStart = index == source;
    boolean atEnd = index == target;
    if (atStart || atEnd) {
      var mouth = atStart ? deck.corners().getFirst() : deck.corners().getLast();
      var lane = footprint.get(InterchangeRoads.plan(mouth));
      if (lane == null || !lane.at().equals(mouth)) {
        throw move.stop(mouth, "needs a mouth on " + parent.name().text() + ".");
      }
    }

    for (var column : deck.columns()) {
      var peer = footprint.get(InterchangeRoads.plan(column.at()));
      if (peer == null) {
        continue;
      }
      boolean mouth = atStart && column.station() <= leave || atEnd && column.station() >= join;
      if (mouth && column.at().y() != peer.at().y()) {
        long difference = Math.abs(column.at().y() - peer.at().y());
        throw move.stop(
            column.at(),
            "needs to match the height of "
                + parent.name().text()
                + " through the mouth, "
                + difference
                + " blocks away.");
      }
      if (column.at().y() == peer.at().y()) {
        if (mouth) {
          continue;
        }
        throw move.stop(
            column.at(),
            "would join "
                + parent.name().text()
                + " outside its mouth. Move the decks apart "
                + "by "
                + separation(parent)
                + " blocks along an axis to clear their extents.");
      }
      clear(move, column, peer, limits.clearance(), deck.name(), parent.name());
    }
  }

  void ramp(TurnFit other, TurnLimits limits) {
    Map<Position, Column> footprint = InterchangeRoads.footprint(other.deck);
    for (var column : deck.columns()) {
      var peer = footprint.get(InterchangeRoads.plan(column.at()));
      if (peer == null) {
        continue;
      }

      if (move.level() == other.move.level()) {
        throw move.stop(
            column.at(),
            "would overlap "
                + other.move.name().text()
                + " at the same level. Separating the decks along an axis needs "
                + separation(other.deck)
                + " blocks at "
                + column.at()
                + ".");
      }
      boolean above = move.level() > other.move.level();
      if (above ? column.at().y() <= peer.at().y() : column.at().y() >= peer.at().y()) {
        long missing =
            limits.clearance()
                + 1
                + (above ? peer.top() - column.at().y() : column.top() - peer.at().y());
        throw move.stop(
            column.at(),
            "has the wrong height for level relative to "
                + other.move.name().text()
                + ". The upper turn needs "
                + missing
                + " more blocks of height at "
                + column.at()
                + ".");
      }
      clear(move, column, peer, limits.clearance(), deck.name(), other.deck.name());
    }
  }

  /// The minimum translation along one axis to put the entire deck clear of the other deck's extent
  /// on that axis. The occupied columns, including both shoulders, set the edges.
  private long separation(RoadDeck other) {
    var x = deck.columns().stream().mapToLong(c -> c.at().x()).summaryStatistics();
    var z = deck.columns().stream().mapToLong(c -> c.at().z()).summaryStatistics();
    var otherX = other.columns().stream().mapToLong(c -> c.at().x()).summaryStatistics();
    var otherZ = other.columns().stream().mapToLong(c -> c.at().z()).summaryStatistics();
    long dx = Math.min(x.getMax() - otherX.getMin(), otherX.getMax() - x.getMin());
    long dz = Math.min(z.getMax() - otherZ.getMin(), otherZ.getMax() - z.getMin());
    return Math.min(dx, dz) + 1;
  }

  /// Count empty blocks, excluding the lower road's highest occupied layer and the upper deck.
  static void clear(TurnMove move, Column a, Column b, int clearance, Name first, Name second) {
    var low = a.at().y() < b.at().y() ? a : b;
    var high = low == a ? b : a;
    // Even with zero clear blocks the ordinary road solver joins a one-block difference.
    long missing =
        Math.max(2 - (high.at().y() - low.at().y()), clearance + 1 - (high.at().y() - low.top()));
    if (missing > 0) {
      throw move.stop(
          high.at(),
          "needs "
              + missing
              + " more blocks for clear_over_road "
              + clearance
              + " between "
              + first.text()
              + " and "
              + second.text()
              + " at "
              + high.at()
              + ".");
    }
  }
}
