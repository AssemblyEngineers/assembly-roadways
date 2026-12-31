package roadways.authoring;

import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import roadways.authoring.InterchangeGeometry.Stop;
import roadways.authoring.TurnMove.LoopRadius;

/// A suggested radius must fit as a written request, including all the other ramps and saved arms.
final class LoopAdvice {
  private LoopAdvice() {}

  static Stop explain(
      List<RoadDeck> roads,
      List<TurnMove> rows,
      TurnLimits limits,
      boolean right,
      int clearance,
      SavedTurns saved,
      Stop failure) {
    var requested = rows.stream().filter(row -> row.loopRadius() != null).toList();
    if (requested.isEmpty()) {
      return failure;
    }
    var target =
        requested.stream()
            .filter(row -> row.name().equals(failure.turn()))
            .findFirst()
            .orElse(requested.getFirst());
    var choice = Objects.requireNonNull(target.loopRadius());
    var subject = choice.shared() ? "the interchange" : "turn " + target.name().text();
    var explanation = " Requested loop_radius " + choice.blocks() + " on " + subject + ".";
    try {
      var automatic = change(rows, target, null);
      var fit = InterchangeGeometry.fit(roads, automatic, limits, right, clearance, saved.copy());
      var candidates =
          requested.stream()
              .filter(row -> affected(row, target, choice))
              .map(row -> fit.loopRadii().get(row.name()))
              .distinct()
              .sorted()
              .toList();
      for (var radius : candidates) {
        var alternative = change(rows, target, new LoopRadius(radius, choice.shared()));
        try {
          InterchangeGeometry.fit(roads, alternative, limits, right, clearance, saved.copy());
          return new Stop(
              failure,
              explanation
                  + " The whole pattern fits with loop_radius "
                  + radius
                  + " on "
                  + subject
                  + ".");
        } catch (Stop | IllegalArgumentException | ArithmeticException ignored) {
          // A radius from one automatic loop may not fit the other inheriting loops.
        }
      }
    } catch (Stop | IllegalArgumentException | ArithmeticException ignored) {
      // The original obstruction still applies. A failed trial cannot establish a usable radius.
    }
    return new Stop(failure, explanation);
  }

  private static List<TurnMove> change(
      List<TurnMove> rows, TurnMove target, @Nullable LoopRadius replacement) {
    var request = Objects.requireNonNull(target.loopRadius());
    return rows.stream()
        .map(row -> affected(row, target, request) ? row.withRadius(replacement) : row)
        .toList();
  }

  private static boolean affected(TurnMove row, TurnMove target, LoopRadius choice) {
    return row == target || choice.shared() && choice.equals(row.loopRadius());
  }
}
