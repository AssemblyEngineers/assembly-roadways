package roadways.authoring;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A review has up to two alternatives and a shared direct baseline. A failed preference retains
/// the reason so a previously chosen line can never silently switch to the other one.
record RouteComparison(Option straight, Option ground, Option shorter) {
  record Option(@Nullable RouteMeasure line, RouteRequest.@Nullable Failure failure) {}

  static RouteComparison search(
      RouteRequest request, RouteSurface terrain, RouteEndpoints endpoints) {
    var fit = new RouteFit(request, terrain, endpoints);
    var direct = fit.direct();
    var straight = new Option(direct, direct == null ? fit.failure() : null);
    var ground = option(request, terrain, fit, direct, RouteWeights.GROUND);
    var shorter = option(request, terrain, fit, direct, RouteWeights.SHORTER);
    if (ground.line() == null && shorter.line() == null) {
      throw Objects.requireNonNull(ground.failure());
    }
    return new RouteComparison(straight, ground, shorter);
  }

  private static Option option(
      RouteRequest request,
      RouteSurface terrain,
      RouteFit fit,
      @Nullable RouteMeasure straight,
      RouteWeights weights) {
    var grid = new RouteGrid(request, terrain, weights);
    try {
      var line = fit.best(grid.search(), weights, straight);
      return new Option(line, line == null ? fit.failure() : null);
    } catch (RouteRequest.Failure failure) {
      if (!failure.recoverable) {
        throw failure;
      }
      var fallback = fit.fallback(straight, weights);
      return new Option(fallback, fallback == null ? failure : null);
    }
  }

  boolean distinct() {
    return ground.line() != null
        && shorter.line() != null
        && !ground.line().sameRoad(shorter.line());
  }

  /// A single line needs no prompt. A written choice is binding even when the other is available.
  @Nullable Option select(int choice) {
    if (choice < 0 && distinct()) {
      return null;
    }
    if (choice == 1 || choice < 0 && ground.line() == null) {
      return shorter;
    }
    return ground;
  }

  String review(int choice) {
    var selected = select(choice);
    if (selected != null && selected.line() == null) {
      var alternative = choice == 0 ? shorter.line() : ground.line();
      return "The chosen line is unavailable. "
          + Objects.requireNonNull(selected.failure()).getMessage()
          + " "
          + describe(
              Objects.requireNonNull(alternative),
              "The available road is ",
              choice == 0 ? RouteWeights.SHORTER : RouteWeights.GROUND)
          + "\nChange or remove choice and solve again.";
    }
    if (!distinct()) {
      var weights = selected == ground ? RouteWeights.GROUND : RouteWeights.SHORTER;
      return describe(
          Objects.requireNonNull(Objects.requireNonNull(selected).line()), "The road is ", weights);
    }
    var first = Objects.requireNonNull(ground.line());
    var second = Objects.requireNonNull(shorter.line());
    String summary =
        describe(first, description(first, second, true) + ". It is ", RouteWeights.GROUND)
            + "\n"
            + describe(
                second, description(second, first, false) + ". It is ", RouteWeights.SHORTER);
    if (selected == null) {
      return summary
          + "\nChoose Follow the ground for the first road or Favor a shorter road for the second."
          + " In the design, set choice = follow_ground or choice = favor_shorter, respectively, then solve again.";
    }
    return summary
        + (choice == 0 ? "\nThe first road is selected." : "\nThe second road is selected.");
  }

  private static String description(RouteMeasure line, RouteMeasure other, boolean first) {
    if (line.tunnel() < other.tunnel() && line.length() > other.length()) {
      return "The longer road goes around the hill";
    }
    if (line.tunnel() > other.tunnel() && line.length() < other.length()) {
      return "The shorter road goes through the hill";
    }
    if (line.bridge() < other.bridge()) {
      return "This road needs less bridge work";
    }
    if (line.bridge() > other.bridge()) {
      return "This road needs more bridge work";
    }
    if (line.length() != other.length()) {
      return line.length() < other.length() ? "This road is shorter" : "This road is longer";
    }
    if (line.cut() != other.cut() || line.fill() != other.fill()) {
      return "This road needs an estimated "
          + line.cut()
          + " blocks of cut and "
          + line.fill()
          + " blocks of fill";
    }
    var stations = line.deck().stations();
    var alternate = other.deck().stations();
    for (int i = 0; i < stations.size(); i++) {
      var at = stations.get(i);
      if (!at.equals(alternate.get(i))) {
        return "After " + i + " blocks this road reaches " + RoadDeck.Refusal.coordinates(at);
      }
    }
    return first ? "The first road" : "The second road";
  }

  /// Keep the two copyable members together under the figures for their road.
  private String describe(RouteMeasure line, String opening, RouteWeights weights) {
    return opening
        + line.length()
        + " blocks long, with an estimated "
        + line.tunnel()
        + " blocks in tunnel and "
        + line.bridge()
        + " blocks on bridges. "
        + "Estimated cut is "
        + line.cut()
        + " blocks and fill is "
        + line.fill()
        + " blocks. "
        + line.curveText()
        + " Its steepest grade is "
        + line.gradeText()
        + ". Its cost is "
        + line.cost(weights).decimal(2)
        + (weights == RouteWeights.GROUND
            ? " when following the ground. "
            : " when favoring a shorter road. ")
        + baseline(weights)
        + "\nline = "
        + RoadLine.cornerText(line.deck().corners())
        + "\nradius = "
        + line.deck().innerRadii()
        + waterNotes(line)
        + (line.plantWarning().isEmpty() ? "" : "\nWarning. " + line.plantWarning());
  }

  /// Only the deck height is known. A carrier can extend lower, and standing fill can reach water.
  private static String waterNotes(RouteMeasure line) {
    String notes = "";
    if (line.minimumWaterGap() != Long.MAX_VALUE) {
      notes =
          "\nThe smallest gap between water and the deck is "
              + line.minimumWaterGap()
              + (line.minimumWaterGap() == 1 ? " block" : " blocks")
              + " across the full width.";
    }
    if (line.minimumBridgeGap() != Long.MAX_VALUE) {
      notes =
          notes
              + "\nThe smallest gap under the bridge deck over water is "
              + line.minimumBridgeGap()
              + (line.minimumBridgeGap() == 1 ? " block." : " blocks.")
              + " Check the carrier and its supports separately.";
    }
    if (line.wetStanding() > 0) {
      notes +=
          "\nWarning. Standing fill reaches water in "
              + line.wetStanding()
              + (line.wetStanding() == 1 ? " deck column." : " deck columns.")
              + " Check the shoreline and earthwork before building.";
    }
    return notes;
  }

  /// Compare each option with the same direct attempt, priced with that option's weights.
  private String baseline(RouteWeights weights) {
    var line = straight.line();
    if (line == null) {
      return "The straight attempt failed. "
          + Objects.requireNonNull(straight.failure()).getMessage();
    }
    return "The straight line costs " + line.cost(weights).decimal(2) + ".";
  }
}
