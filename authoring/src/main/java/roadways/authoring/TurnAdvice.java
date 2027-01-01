package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Box;
import roadways.authoring.InterchangeGeometry.Stop;
import roadways.authoring.RoadDeck.Refusal;

/// A directed pattern can change its physical connections if a two-way parent is written in
/// reverse. Only suggest a reversal after the whole alternative fits the same assembly and limits.
final class TurnAdvice {
  private TurnAdvice() {}

  static void check(
      List<RoadDeck> roads,
      List<TurnMove> rows,
      TurnLimits limits,
      boolean right,
      int clearance,
      Box site,
      SavedTurns saved,
      Stop original) {
    for (int slot = 0; slot < roads.size(); slot++) {
      var road = roads.get(slot);
      var changed = new ArrayList<>(roads);
      try {
        var reversed = road.reversed();
        reversed.requireWithin(site);
        changed.set(slot, reversed);
        InterchangeGeometry.fit(changed, rows, limits, right, clearance, saved);
      } catch (Stop | Refusal | IllegalArgumentException | ArithmeticException ignored) {
        continue;
      }

      var message =
          new StringBuilder()
              .append(" The whole pattern fits if you reverse the line and radii of ")
              .append(road.name().text())
              .append(". Review the changed connections.");
      for (var move : rows) {
        boolean leaving = move.from() == slot;
        int direction = leaving ? move.depart() : move.arrive();
        message
            .append(" ")
            .append(move.name().text())
            .append(leaving ? " leaves " : " joins ")
            .append(road.name().text())
            .append(" toward its current ")
            .append(direction == 0 ? "start" : "end")
            .append(" instead of its ")
            .append(direction == 0 ? "end" : "start")
            .append(".");
      }
      throw new Stop(original, message.toString());
    }
  }
}
