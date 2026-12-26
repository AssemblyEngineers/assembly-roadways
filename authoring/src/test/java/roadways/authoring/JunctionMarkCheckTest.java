package roadways.authoring;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionStyle.Mark;

/// A shared walk-only crossing must keep the earlier paint in a later pattern's gaps.
final class JunctionMarkCheckTest {
  @Test
  void ignoresEnteringAndAppliesBothWalkPatternsInOrder() {
    var center = new Position(0, 0, 0);
    var name = new Name("path_crossing");
    var road =
        RoadDeck.lay(
            RoadMembers.road(3, List.of(new Position(-4, 0, 0), new Position(4, 0, 0))),
            RoadMembers.type(RoadMembers.remainder("path", 2)));
    var under = new Name("under");
    var stripe = new Name("stripe");
    var style =
        new JunctionStyle(
            List.of(
                new Mark(new Name("first"), 1, 1, false, 1, 0, under, 0),
                new Mark(new Name("second"), 1, 1, false, 1, 1, stripe, 0),
                new Mark(new Name("stop"), 2, 1, true, 1, 0, new Name("bar"), 0)),
            List.of(),
            1);
    var surface = new LinkedHashMap<Position, Column>();
    for (var original : road.columns()) {
      var at = original.at();
      if (Math.abs(at.x()) <= 1) {
        var column = Column.from(road, original);
        if (at.x() == 0) {
          column = column.marked(0, Optional.of(at.z() == 0 ? under : stripe));
        }
        surface.put(at, column);
      }
    }
    var outline =
        new JunctionOutline(
            name, center, 1, List.of(new Arm(road, 3, -1), new Arm(road, 5, 1)), surface, style);
    new JunctionMarkCheck(outline, new JunctionLimit(name, center, () -> false)).check();
  }
}
