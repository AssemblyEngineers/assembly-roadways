package roadways.authoring;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// A review has up to two alternatives and a shared direct baseline. A failed preference retains
/// the reason so a previously chosen line can never silently switch to the other one.
record RouteComparison(@Nullable RouteMeasure straight, Option ground, Option shorter) {
  record Option(@Nullable RouteMeasure line, RouteRequest.@Nullable Failure failure) {}

  static RouteComparison search(
      RouteRequest request, RouteSurface terrain, RouteEndpoints endpoints) {
    var fit = new RouteFit(request, terrain, endpoints);
    var straight = fit.direct();
    var ground = option(request, terrain, fit, straight, RouteWeights.GROUND);
    var shorter = option(request, terrain, fit, straight, RouteWeights.SHORTER);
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
          + describe(Objects.requireNonNull(alternative), "The available road is ")
          + "\nChange or remove choice and solve again.";
    }
    if (!distinct()) {
      return describe(
          Objects.requireNonNull(Objects.requireNonNull(selected).line()), "The road is ");
    }
    var first = Objects.requireNonNull(ground.line());
    var second = Objects.requireNonNull(shorter.line());
    String summary =
        describe(first, description(first, second, true) + ". It is ")
            + "\n"
            + describe(second, description(second, first, false) + ". It is ");
    if (selected == null) {
      return summary
          + "\nSet choice = follow_ground for the first road or choice = favor_shorter for the second, then solve again.";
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
  private static String describe(RouteMeasure line, String opening) {
    return opening
        + line.length()
        + " blocks long, with an estimated "
        + line.tunnel()
        + " blocks in tunnel and "
        + line.bridge()
        + " blocks on bridges. "
        + "Its steepest grade is "
        + line.gradeText()
        + ".\nline = "
        + RoadLine.cornerText(line.deck().corners())
        + "\nradius = "
        + line.deck().innerRadii()
        + (line.plantWarning().isEmpty() ? "" : "\nWarning. " + line.plantWarning());
  }
}
