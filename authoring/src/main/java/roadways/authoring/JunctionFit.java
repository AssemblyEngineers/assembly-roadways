package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;

/// Check the model before asking the ground history for any of its layers. The independent checker
/// also compares the guarded result with the original kit and the current travel surface.
final class JunctionFit {
  private final JunctionOutline outline;
  private final JunctionLimit limit;
  private final int clearance;

  private JunctionFit(JunctionOutline outline, int clearance, BooleanSupplier cancelled) {
    this.outline = outline;
    this.clearance = clearance;
    limit = new JunctionLimit(outline.name(), outline.center(), cancelled);
  }

  /// A passing road can be well clear of the deck but too low for the lamp above it.
  static void check(
      Problem problem,
      RoadMeetings meetings,
      RoadPlacement placement,
      int clearance,
      BooleanSupplier cancelled) {
    if (placement.fittings().isEmpty()) {
      return;
    }
    var outline = Objects.requireNonNull(meetings.junctions().get(problem.element().name()));
    var fit = new JunctionFit(outline, clearance, cancelled);
    fit.cells(problem, placement);
    fit.passage(meetings, placement);
  }

  private void cells(Problem problem, RoadPlacement placement) {
    var columns = new HashMap<Position, JunctionOutline.Column>();
    for (var column : outline.columns()) {
      limit.poll();
      columns.put(column.at(), column);
    }
    var instances = new HashMap<Position, Set<Position>>();
    for (var entry : placement.fittings().entrySet()) {
      limit.poll();
      var at = entry.getKey();
      var fitting = entry.getValue();
      if (!JunctionOutline.inside(problem.bounds(), at) || at.y() > Solved.MAX_HEIGHT) {
        throw failure(at, "A part extends above the assembly or the saved height limit.");
      }
      var column = columns.get(new Position(at.x(), outline.center().y(), at.z()));
      if (column == null) {
        throw failure(at, "A part has no supporting outline column.");
      }
      if (travel(column) && at.y() <= column.top() + Math.max(1, clearance)) {
        throw failure(at, "Part " + fitting.name().text() + " obstructs the travel clearance.");
      }
      instances.computeIfAbsent(fitting.origin(), _ -> new HashSet<>()).add(at);
    }
    for (var entry : instances.entrySet()) {
      connected(entry.getKey(), entry.getValue());
    }
  }

  private static boolean travel(JunctionOutline.Column column) {
    return column.opened()
        || column.strip().use() == Use.DRIVE
        || column.strip().use() == Use.WALK
            && column.road().strips().stream().noneMatch(s -> s.use() == Use.DRIVE);
  }

  /// Air below a cantilever is permitted. The occupied cells themselves must connect by faces to
  /// the first block on the finished walk or edge.
  private void connected(Position origin, Set<Position> remaining) {
    var pending = new ArrayDeque<Position>();
    pending.add(origin);
    while (!pending.isEmpty()) {
      limit.poll();
      var at = pending.remove();
      if (remaining.remove(at)) {
        pending.addAll(JunctionOutline.sides(at));
        pending.add(new Position(at.x(), at.y() - 1, at.z()));
        pending.add(new Position(at.x(), at.y() + 1, at.z()));
      }
    }
    if (!remaining.isEmpty()) {
      throw failure(origin, "A part is disconnected from its base.");
    }
  }

  private void passage(RoadMeetings meetings, RoadPlacement placement) {
    for (var road : meetings.others()) {
      for (var column : road.columns()) {
        limit.poll();
        var at = column.at();
        var base = new Position(at.x(), outline.center().y(), at.z());
        var peak = placement.peaks().get(base);
        if (peak != null && at.y() > base.y() && at.y() <= peak + clearance) {
          throw failure(
              at, "A part leaves too little clearance under road " + road.name().text() + ".");
        }
      }
    }
  }

  private RoadDeck.Refusal failure(Position at, String reason) {
    return JunctionOutline.stop(outline.name(), at, reason);
  }
}
