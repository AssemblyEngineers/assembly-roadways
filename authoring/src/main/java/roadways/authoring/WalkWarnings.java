package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.MeetingCheck.Deck;
import roadways.authoring.RoadCheck.WalkingSurface;

/// A walk with a deliberate drop can still be built. Keep its advice separate from stops.
final class WalkWarnings {
  private final List<Stop> warnings = new ArrayList<>();
  private final RoadLanes lanes;

  WalkWarnings(RoadLanes lanes) {
    this.lanes = lanes;
  }

  List<Stop> warnings() {
    return List.copyOf(warnings);
  }

  /// Check the same half of the shared face on each side. A transverse stair offers two possible
  /// treads. A missing peer top cannot establish a warning or a match.
  void compare(Deck here, WalkingSurface first, Deck there, WalkingSurface second) {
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
    long low = Math.min(a, b);
    long high = Math.max(a, b);
    var at = lower.top();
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
            + RoadDeck.Refusal.coordinates(higher.top())
            + ". "
            + edit(lower, high)
            + end(lower, higher);
    warnings.add(
        new Stop(reason, new Box(at, at), new StopSubject(lower.road(), new Name("line"))));
  }

  private String end(Deck lower, Deck higher) {
    if (lower.road().equals(higher.road())) {
      return "";
    }
    return " Or end the walk on "
        + lower.road().text()
        + " with walk_ends = ["
        + point(lower.base())
        + ", "
        + point(higher.base())
        + "].";
  }

  /// A full top on the nearest layer reaches within half a block of the measured lip. Name the
  /// exact strip and its role, even where a marking supplied the visible paint.
  private String edit(Deck low, long high) {
    long up = Math.floorDiv(high + 16, 32) - low.base().y() - 1;
    var strip = low.strip();
    return "Set up = "
        + up
        + " on "
        + lanes.band(low.road()).typeName().text()
        + " strip "
        + strip.name()
        + " and use a full block for "
        + strip.paint()
        + ".";
  }

  private static String point(Position at) {
    return "[" + at.x() + ", " + at.y() + ", " + at.z() + "]";
  }
}
