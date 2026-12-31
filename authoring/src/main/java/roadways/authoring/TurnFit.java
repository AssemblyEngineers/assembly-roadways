package roadways.authoring;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;

/// Check every common column, including the rim of a bend and the steps on the low side of a climb.
/// A ramp may join only its two parents, at its two mouths.
record TurnFit(TurnMove move, int source, int target, RoadDeck deck, int leave, int join) {
  static void check(
      TurnFit fit, InterchangeRoads roads, List<TurnFit> previous, TurnLimits limits) {
    for (int i = 0; i < roads.roads().size(); i++) {
      fit.parent(i, roads, limits);
    }
    var approaches = roads.approaches(fit.move);
    var from = approaches.getFirst();
    var to = approaches.getLast();
    boolean junction = from.crossesTraffic(to) || fit.move.junction();
    if (!junction || fit.move.from() == 0) {
      fit.checkSide(from, roads.footprint(fit.source));
    }
    if (!junction || fit.move.from() == 1) {
      fit.checkSide(to, roads.footprint(fit.target));
    }
    for (var other : previous) {
      fit.ramp(other, limits);
    }
  }

  /// Follow the center of the fitted ramp from the mouth toward the free run. Each shared column
  /// has a signed offset from the local parent walk, including on bends. A shoulder may overlap the
  /// center of the parent while the ramp's own center stays on the traffic side.
  private void checkSide(TurnApproach approach, Map<Position, Column> footprint) {
    boolean departure = approach.end() < 0;
    int start = departure ? 0 : deck.stations().size() - 1;
    int finish = departure ? leave : join;
    int step = -approach.end();
    for (int i = start; i != finish + step; i += step) {
      var at = deck.stations().get(i);
      var peer = footprint.get(InterchangeRoads.plan(at));
      if (peer == null || peer.at().y() != at.y()) {
        continue;
      }
      long offset = peer.offset() * approach.trafficSide();
      if (offset < 0) {
        throw move.stop(
            at,
            "crosses to the wrong traffic side of "
                + approach.road().name().text()
                + " at the "
                + (departure ? "departure" : "arrival")
                + ". Move the center "
                + (-offset)
                + " blocks toward the traffic side to reach the centerline.");
      }
    }
  }

  private void parent(int index, InterchangeRoads roads, TurnLimits limits) {
    var parent = roads.roads().get(index);
    var footprint = roads.footprint(index);
    boolean atStart = index == source;
    boolean atEnd = index == target;
    var mouth = endpoint(index, parent, footprint);
    var contacts = new LinkedHashSet<Position>();
    for (var column : deck.columns()) {
      var peer = footprint.get(InterchangeRoads.plan(column.at()));
      if (peer == null) {
        continue;
      }
      boolean joining = atStart && column.station() <= leave || atEnd && column.station() >= join;
      if (joining && column.at().y() != peer.at().y()) {
        long difference = Math.abs(column.at().y() - peer.at().y());
        throw new InterchangeGeometry.Stop(
            move.name(),
            column.at(),
            "needs to match the height of "
                + parent.name().text()
                + " through the mouth, "
                + difference
                + (difference == 1 ? " block away." : " blocks away."),
            InterchangeGeometry.Stop.Advice.EXTEND);
      }
      if (column.at().y() == peer.at().y()) {
        if (joining) {
          contacts.add(InterchangeRoads.plan(column.at()));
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
    if (mouth != null) {
      checkMouth(parent, contacts, mouth);
    }
  }

  /// A road other than the two selected parents has no permitted join.
  private @Nullable Position endpoint(int index, RoadDeck parent, Map<Position, Column> footprint) {
    if (index != source && index != target) {
      return null;
    }
    var mouth = index == source ? deck.corners().getFirst() : deck.corners().getLast();
    var lane = footprint.get(InterchangeRoads.plan(mouth));
    if (lane == null || !lane.at().equals(mouth)) {
      throw move.stop(mouth, "needs a mouth on " + parent.name().text() + ".");
    }
    return mouth;
  }

  /// The width can touch the parent again within a level lead. Follow shared columns from the
  /// mouth, including diagonal neighbors where the two outer rims meet on a slant.
  private void checkMouth(RoadDeck parent, LinkedHashSet<Position> contacts, Position mouth) {
    var pending = new ArrayDeque<Position>();
    var start = InterchangeRoads.plan(mouth);
    contacts.remove(start);
    pending.add(start);
    while (!pending.isEmpty()) {
      var at = pending.remove();
      for (int dx = -1; dx <= 1; dx++) {
        for (int dz = -1; dz <= 1; dz++) {
          var next = new Position(at.x() + dx, 0, at.z() + dz);
          if (contacts.remove(next)) {
            pending.add(next);
          }
        }
      }
    }
    if (!contacts.isEmpty()) {
      var again = contacts.getFirst();
      throw new InterchangeGeometry.Stop(
          move.name(),
          new Position(again.x(), mouth.y(), again.z()),
          "would rejoin "
              + parent.name().text()
              + " after the decks part. The second contact covers "
              + contacts.size()
              + (contacts.size() == 1 ? " shared block." : " shared blocks.")
              + " Move the leads apart there.",
          contacts.size() == 1
              ? InterchangeGeometry.Stop.Advice.EXTEND
              : InterchangeGeometry.Stop.Advice.STOP);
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
                + RoadDeck.Refusal.coordinates(column.at())
                + ".");
      }
      boolean above = move.level() > other.move.level();
      if (above ? column.at().y() <= peer.at().y() : column.at().y() >= peer.at().y()) {
        long missing =
            above
                ? missingHeight(peer, column, limits.clearance())
                : missingHeight(column, peer, limits.clearance());
        throw move.stop(
            column.at(),
            "has the wrong height for level relative to "
                + other.move.name().text()
                + ". The upper turn needs "
                + missing
                + (missing == 1 ? " more block of height at " : " more blocks of height at ")
                + RoadDeck.Refusal.coordinates(column.at())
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

  /// A passage needs both a two-block deck difference and the specified empty space above the lower
  /// surface. Use the intended order even when the higher level is below.
  private static long missingHeight(Column low, Column high, int clearance) {
    return Math.max(
        2 - (high.at().y() - low.at().y()), clearance + 1 - (high.at().y() - low.top()));
  }

  /// Count empty blocks, excluding the lower road's highest occupied layer and the upper deck.
  static void clear(TurnMove move, Column a, Column b, int clearance, Name first, Name second) {
    var low = a.at().y() < b.at().y() ? a : b;
    var high = low == a ? b : a;
    long missing = missingHeight(low, high, clearance);
    if (missing > 0) {
      throw move.stop(
          high.at(),
          "needs "
              + missing
              + (missing == 1
                  ? " more block for clear_over_road "
                  : " more blocks for clear_over_road ")
              + clearance
              + " between "
              + first.text()
              + " and "
              + second.text()
              + " at "
              + RoadDeck.Refusal.coordinates(high.at())
              + ".");
    }
  }
}
