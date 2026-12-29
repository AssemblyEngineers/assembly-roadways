package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionOutlineFit.Interval;
import roadways.authoring.JunctionStyle.Mark;

/// Derive the extra station intervals from the design alone. The arms keep the core edges even when
/// a part or step needs a longer approach.
final class JunctionExtensions {
  private final JunctionStyle style;
  private final JunctionOutlineMeeting meeting;
  private final JunctionLimit limit;

  JunctionExtensions(JunctionStyle style, JunctionOutlineMeeting meeting, JunctionLimit limit) {
    this.style = style;
    this.meeting = meeting;
    this.limit = limit;
  }

  /// Include the shared band and both reserves in the first trial. A bend can make an intermediate
  /// station farther from the center than either end.
  long initialRadius() {
    long radius = meeting.initialRadius();
    if (meeting.approaches().size() != 1) {
      return radius;
    }
    var approach = meeting.approaches().getFirst();
    var stations = approach.road().deck().stations();
    for (var mark : style.marks()) {
      limit.poll();
      if (mark.entering()) {
        continue;
      }
      int start = start(approach.anchor(), mark) - mark.back();
      int end = start + mark.deep() + 2 * mark.back() - 1;
      if (start <= 0 || end >= stations.size() - 1) {
        throw JunctionOutline.stop(
            limit.name(),
            meeting.center(),
            "The shared mark " + mark.name().text() + " needs room on both approaches.");
      }
      for (int i = start; i <= end; i++) {
        limit.poll();
        radius =
            Math.max(
                radius,
                JunctionOutline.radius(
                    JunctionOutline.distance(meeting.center(), stations.get(i))));
      }
    }
    return radius;
  }

  static int start(int center, Mark mark) {
    return center - (mark.deep() - 1) / 2;
  }

  /// Count an entering mark only on a drive road. A raised mark needs its outer low station.
  List<Arm> arms(Interval core, RoadDeck.Use travel) {
    int extent = 0;
    for (var mark : style.marks()) {
      limit.poll();
      if (mark.entering() ? travel == RoadDeck.Use.DRIVE : meeting.approaches().size() > 1) {
        extent = Math.max(extent, mark.extent());
      }
    }
    for (var part : style.parts()) {
      limit.poll();
      extent = Math.max(extent, part.back());
    }
    var result = new ArrayList<Arm>();
    for (var edge : core.arms()) {
      var arm = new Arm(edge.road(), edge.edge(), edge.direction(), extent);
      var stations = arm.road().stations();
      if (arm.station(extent + 1) < 0 || arm.station(extent + 1) >= stations.size()) {
        throw JunctionOutline.stop(
            limit.name(),
            arm.outside(),
            "Road "
                + arm.road().name().text()
                + " ends before its junction extension and approach.");
      }
      for (int back = 1; back <= extent; back++) {
        limit.poll();
        var at = stations.get(arm.station(back));
        if (at.y() != meeting.center().y()) {
          throw JunctionOutline.stop(
              limit.name(),
              at,
              "Road "
                  + arm.road().name().text()
                  + " must be level through the junction extension.");
        }
      }
      result.add(arm);
    }
    return result;
  }

  /// Once the core fits, add only complete station bands. A shared position outside the core
  /// requires another trial, even if one of its roads has no mark on that arm.
  boolean extend(
      List<Arm> arms, Map<RoadDeck, Interval> intervals, Map<Position, List<Column>> decks) {
    for (var arm : arms) {
      var prior = Objects.requireNonNull(intervals.get(arm.road()));
      intervals.put(
          arm.road(),
          new Interval(
              arm.road(), Math.min(prior.first(), arm.last()), Math.max(prior.last(), arm.last())));
    }
    for (var columns : decks.values()) {
      limit.poll();
      if (columns.size() > 1) {
        for (var column : columns) {
          if (Objects.requireNonNull(intervals.get(column.road())).contains(column.station())) {
            for (var arm : arms) {
              if (arm.road() == column.road()
                  && (column.station() - arm.edge()) * arm.direction() > 0) {
                return false;
              }
            }
          }
        }
      }
    }
    return true;
  }
}
