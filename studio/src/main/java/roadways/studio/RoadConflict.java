package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Marker;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// A current solver refusal has its own location. Only the named road's line and the exact
/// single-cell stop can supply a meeting mark. Preserve the solver's wording for the pick.
record RoadConflict(Jobs.Stop stop, String movement) {
  private static final String NAME = "[a-z][a-z0-9_]{0,254}";
  private static final String DISTANCE = "[1-9][0-9]{0,4} blocks?";
  private static final String PLACE = "(\\(-?\\d+, -?\\d+, -?\\d+\\))";
  private static final Pattern JOIN =
      Pattern.compile(
          "Roads ("
              + NAME
              + ") and ("
              + NAME
              + ") are \\d+ blocks apart at "
              + PLACE
              + "\\. (Raise \\1 or lower \\2 by "
              + DISTANCE
              + " to join)\\."
              + "(?: To pass over, raise \\2 or lower \\1 by "
              + DISTANCE
              + "\\."
              + "| The joining roads span both heights\\. Separate the decks or bring them to one height\\.)");
  private static final Pattern PASS =
      Pattern.compile(
          "Road ("
              + NAME
              + ") needs room over ("
              + NAME
              + ") at "
              + PLACE
              + "\\. (Raise \\1 by "
              + DISTANCE
              + ") to clear the lower road's top at -?\\d+\\.");
  private static final Pattern RAIL =
      Pattern.compile(
          "(Raise "
              + NAME
              + " by "
              + DISTANCE
              + ") to clear the railing of "
              + NAME
              + " at "
              + PLACE
              + "\\.");
  private static final Pattern CLOSE =
      Pattern.compile(
          "The road is too close to "
              + NAME
              + "\\. (Move it at least "
              + DISTANCE
              + " farther away in height) to pass over\\.");

  static List<RoadConflict> current(String road, List<Jobs.Stop> stops) {
    var result = new ArrayList<RoadConflict>();
    for (var stop : stops) {
      if (result.size() == 16) break;
      var subject = stop.subject().orElse(null);
      if (subject == null
          || !subject.element().equals(road)
          || !subject.member().equals("line")
          || subject.row().isPresent()
          || subject.field().isPresent()
          || !stop.box().min().equals(stop.box().max())
          || stop.reason().length() > 2048) continue;
      var at = stop.box().min();
      if (!inside(at)) continue;

      var movement = movement(stop.reason(), at);
      if (movement != null) result.add(new RoadConflict(stop, movement));
    }
    return List.copyOf(result);
  }

  private static boolean inside(Jobs.Cell at) {
    return at.x() >= -33_554_432
        && at.x() <= 33_554_432
        && at.z() >= -33_554_432
        && at.z() <= 33_554_432
        && at.y() >= -2048
        && at.y() <= 2047;
  }

  private static @Nullable String movement(String reason, Jobs.Cell at) {
    String place = "(" + at.x() + ", " + at.y() + ", " + at.z() + ")";
    for (var pattern : List.of(JOIN, PASS)) {
      var match = pattern.matcher(reason);
      if (match.matches() && place.equals(match.group(3))) return match.group(4);
    }
    var rail = RAIL.matcher(reason);
    if (rail.matches() && place.equals(rail.group(2))) return rail.group(1);
    var close = CLOSE.matcher(reason);
    return close.matches() ? close.group(1) : null;
  }

  static int station(@Nullable RoadColumns saved, Jobs.Cell at) {
    if (saved == null) return -1;
    var column = saved.columns().get(RoadColumns.plan((int) at.x(), (int) at.z()));
    return column != null && column.base() == at.y() ? column.station() : -1;
  }

  /// A changed line can put the stop outside its saved deck. A detached mark uses the chart origin
  /// solely for display and carries no station or distance pick.
  void draw(
      @Nullable RoadColumns saved,
      String id,
      List<Marker> markers,
      List<Line> lines,
      List<Viewport.Primitive> meetings,
      Runnable pick) {
    var at = stop.box().min();
    int station = station(saved, at);
    int distance = Math.max(0, station);
    String label = movement + (station >= 0 ? " · Saved S" + station : " · No saved station");
    markers.add(
        new Marker(
            id, distance, at.y(), at.y() + 1, label, MarkerState.WARNING, Optional.of(stop.box())));
    double left = Math.max(0, distance - 0.4);
    double right = distance == 0 ? 0.4 : distance;
    lines.add(
        new Line(
            "Meeting conflict",
            List.of(
                new Point(left, at.y()),
                new Point(left, at.y() + 1),
                new Point(right, at.y() + 1),
                new Point(right, at.y())),
            RoadMeetingDrawing.SHORT));

    var low = new Workspace.Point(at.x(), at.y(), at.z());
    var high = new Workspace.Point(at.x() + 1, at.y() + 1, at.z() + 1);
    var leader = new Workspace.Point(at.x() + 5, at.y() + 0.5, at.z() + 5);
    String color = RoadMeetingDrawing.SHORT;
    List<Viewport.Primitive> parts =
        List.of(
            new Viewport.Outline(low, high, color, "stroke-selection", Viewport.LineStyle.SOLID),
            new Viewport.Line(high, leader, color, "stroke-hairline"),
            new Viewport.Label(leader, movement, color, "ui-caption"));
    meetings.add(new Viewport.Pickable(parts, stop.reason(), pick));
  }
}
