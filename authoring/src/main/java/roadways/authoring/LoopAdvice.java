package roadways.authoring;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import roadways.authoring.InterchangeGeometry.Plan;
import roadways.authoring.InterchangeGeometry.Stop;
import roadways.authoring.TurnMove.LoopRadius;

/// A suggested radius must fit as a written request, including all the other ramps and saved arms.
record LoopAdvice(
    List<RoadDeck> roads,
    List<TurnMove> rows,
    TurnLimits limits,
    boolean right,
    int clearance,
    SavedTurns saved) {

  /// A direct ramp can run out of space because of a loop in its quadrant. Test each independent
  /// setting before attributing the obstruction to a particular request.
  Stop explain(Stop failure) {
    var groups = new LinkedHashSet<TurnMove>();
    for (var row : rows) {
      var choice = row.loopRadius();
      if (choice == null) {
        continue;
      }
      if (row.name().equals(failure.turn())) {
        var advice = suggest(row, choice);
        return new Stop(failure, advice == null ? request(row, choice) : advice);
      }
      if (!choice.shared()
          || groups.stream().noneMatch(group -> choice.equals(group.loopRadius()))) {
        groups.add(row);
      }
    }
    for (var target : groups) {
      var advice = suggest(target, Objects.requireNonNull(target.loopRadius()));
      if (advice != null) {
        return new Stop(failure, advice);
      }
    }
    return failure;
  }

  private @Nullable String suggest(TurnMove target, LoopRadius choice) {
    for (var radius : candidates(target, choice)) {
      if (radius != choice.blocks()
          && fit(target, new LoopRadius(radius, choice.shared())) != null) {
        return request(target, choice)
            + " The whole pattern fits with loop_radius "
            + radius
            + " on "
            + subject(target, choice)
            + ".";
      }
    }
    return null;
  }

  /// Try a neighboring request first. The automatic layout can miss shorter circuits because it
  /// reserves extra room for opposing departures. Also try a few explicit sizes near the minimum.
  private LinkedHashSet<Long> candidates(TurnMove target, LoopRadius choice) {
    var radii = new LinkedHashSet<Long>();
    for (var row : rows) {
      var other = row.loopRadius();
      if (other != null && !affected(row, target, choice)) {
        radii.add(other.blocks());
      }
    }
    var automatic = fit(target, null);
    if (automatic != null) {
      rows.stream()
          .filter(row -> affected(row, target, choice))
          .map(row -> automatic.loopRadii().get(row.name()))
          .sorted()
          .forEach(radii::add);
    }
    long minimum = Math.max(limits.radius(), limits.width() / 2 + 1);
    radii.add(minimum);
    radii.add(minimum + minimum / 2);
    radii.add(minimum * 2);
    return radii;
  }

  private @Nullable Plan fit(TurnMove target, @Nullable LoopRadius replacement) {
    var request = Objects.requireNonNull(target.loopRadius());
    var changed =
        rows.stream()
            .map(row -> affected(row, target, request) ? row.withRadius(replacement) : row)
            .toList();
    try {
      return InterchangeGeometry.fit(roads, changed, limits, right, clearance, saved.copy());
    } catch (Stop | IllegalArgumentException | ArithmeticException ignored) {
      return null;
    }
  }

  private static String request(TurnMove target, LoopRadius choice) {
    return " Requested loop_radius " + choice.blocks() + " on " + subject(target, choice) + ".";
  }

  private static String subject(TurnMove target, LoopRadius choice) {
    return choice.shared() ? "the interchange" : "turn " + target.name().text();
  }

  private static boolean affected(TurnMove row, TurnMove target, LoopRadius choice) {
    return row == target || choice.shared() && choice.equals(row.loopRadius());
  }
}
