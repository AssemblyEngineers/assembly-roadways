package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.BiPredicate;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.MeetingCheck.Deck;
import roadways.authoring.RoadCheck.WalkingSurface;

/// A walk with a deliberate drop can still be built. Keep its advice separate from stops.
final class WalkWarnings {
  private final List<Stop> warnings = new ArrayList<>();
  private final RoadLanes lanes;
  private final BiPredicate<Deck, WalkingSurface> gradeStep;
  private final BiPredicate<Deck, Long> roomForRaise;

  WalkWarnings(
      RoadLanes lanes,
      BiPredicate<Deck, WalkingSurface> gradeStep,
      BiPredicate<Deck, Long> roomForRaise) {
    this.lanes = lanes;
    this.gradeStep = gradeStep;
    this.roomForRaise = roomForRaise;
  }

  List<Stop> warnings() {
    return List.copyOf(warnings);
  }

  /// Check the same half of the shared face on each side. A transverse stair offers two possible
  /// treads. A missing peer top cannot establish a warning or a match.
  void compare(
      Deck here, @Nullable WalkingSurface first, Deck there, @Nullable WalkingSurface second) {
    if (first == null || second == null || first.state() == null || second.state() == null) {
      return;
    }
    long a = WalkHeights.lip(first, there.base(), -1);
    long b = WalkHeights.lip(second, here.base(), -1);
    if (WalkHeights.passable(a, b)
        || WalkHeights.passable(
            WalkHeights.lip(first, there.base(), 1), WalkHeights.lip(second, here.base(), 1))) {
      return;
    }

    var lower = a < b ? here : there;
    var higher = a < b ? there : here;
    var lowerSurface = a < b ? first : second;
    long low = Math.min(a, b);
    long high = Math.max(a, b);
    var at = lowerSurface.at();
    var other = a < b ? second.at() : first.at();
    var reason =
        "Walk at "
            + RoadDeck.Refusal.coordinates(at)
            + " rises from "
            + lower.road().text()
            + " at y = "
            + WalkHeights.blocks(low)
            + " to "
            + higher.road().text()
            + " at y = "
            + WalkHeights.blocks(high)
            + " across the face toward "
            + RoadDeck.Refusal.coordinates(other)
            + ". "
            + edit(lower, lowerSurface, low, higher, a < b ? second : first, high)
            + end(lower, higher);
    warnings.add(
        new Stop(reason, new Box(at, at), new StopSubject(lower.road(), new Name("line"))));
  }

  private String end(Deck lower, Deck higher) {
    return " Or end the walk on "
        + lower.road().text()
        + " with walk_ends = ["
        + point(lower.base())
        + ", "
        + point(higher.base())
        + "].";
  }

  /// A written raise replaces an automatic meeting step. A native grade step stays above the new
  /// paint, so subtract its actual lip before rounding to a layer.
  private String edit(
      Deck low, WalkingSurface lower, long bottom, Deck high, WalkingSurface upper, long top) {
    if (low.road().equals(high.road())
        && low.strip().name().equals(high.strip().name())
        && low.strip().adjustable()) {
      var change = editStrip(low, "leave up out");
      if (high.step() && Objects.requireNonNull(upper.state()).block().endsWith("_stairs")) {
        return change + " Set the kit role " + high.strip().step() + " to a bottom slab.";
      }
      return change;
    }
    long up = matchingRaise(low, lower, bottom, top);
    if (roomForRaise.test(low, up)) {
      return editStrip(low, "set up = " + up);
    }
    long down = matchingRaise(high, upper, top, bottom);
    if (down >= 0 && down <= high.strip().raise()) {
      return editStrip(high, "set up = " + down);
    }
    return "Lower the line of "
        + high.road().text()
        + " by "
        + (high.strip().raise() - down)
        + " blocks to meet the lower walk.";
  }

  private long matchingRaise(Deck deck, WalkingSurface surface, long lip, long target) {
    long offset =
        gradeStep.test(deck, surface) ? lip - (deck.base().y() + deck.strip().raise()) * 32 : 32;
    return Math.floorDiv(target - offset + 16, 32) - deck.base().y();
  }

  private String editStrip(Deck low, String raise) {
    var strip = low.strip();
    return "For this face, copy type "
        + lanes.requiredBand(low.road()).typeName().text()
        + " and kit for "
        + low.road().text()
        + " alone. In the copies "
        + raise
        + " on strip "
        + strip.name()
        + ", give it a new full-block paint role and remove any lines on that strip.";
  }

  private static String point(Position at) {
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }
}
