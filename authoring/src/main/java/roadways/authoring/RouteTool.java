package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Draw the exact required points. The solver fits the line only when the builder asks for it.
final class RouteTool implements Tool {
  private static final Name THROUGH = RouteRequest.THROUGH;
  private static final int MAX_POINTS = RouteRequest.MAX_POINTS;

  static ToolDeclaration declaration() {
    var route = new Name("route");
    var handle = new Handle(THROUGH, List.of(Axis.X, Axis.Y, Axis.Z), 1000);
    return new ToolDeclaration(
        route,
        List.of(route),
        List.of(handle),
        new RouteTool(),
        List.of(),
        List.of(),
        Optional.of(new SequenceGesture(2, MAX_POINTS, false)));
  }

  @Override
  public Session scratch(Name kind, Name element) {
    return new Draft(List.of(), RoadPreset.VALUE);
  }

  @Override
  public Session begin(Element element) {
    return new Draft(element.positions(THROUGH), null);
  }

  /// A new route has the same initial surface as a new road. An edit changes only through, so a
  /// previous preference, endpoint road or exclusion stays in force.
  private static final class Draft implements Session {
    private final RoadTool.@Nullable Preset preset;
    private List<Position> points;

    Draft(List<Position> points, RoadTool.@Nullable Preset preset) {
      this.points = List.copyOf(points);
      this.preset = preset;
    }

    @Override
    public State state() {
      var handles = new ArrayList<HandlePoint>();
      for (int index = 0; index < points.size(); index++) {
        var at = points.get(index);
        var point = new Point(at.x() * 1000, at.y() * 1000, at.z() * 1000);
        handles.add(new HandlePoint(THROUGH, index, point, Optional.empty()));
      }
      if (points.size() < 2) return new State(handles, new Proposal(List.of()));
      return new State(handles, commit(), List.of(new OverlayLine(points, OverlayStyle.PROPOSED)));
    }

    @Override
    public State gesture(GestureInput input) {
      if (!(input instanceof SequenceInput(var positions)) || positions.size() < 2) {
        throw new ToolInputRefused("Place 2 to 64 route points.");
      }
      return replace(positions);
    }

    @Override
    public State move(Name handle, int index, Point to) {
      var next = new ArrayList<>(points);
      next.set(index, RoadDrawing.cell(to));
      return replace(next);
    }

    @Override
    public State insert(Name handle, int index, Point at) {
      var next = new ArrayList<>(points);
      next.add(index, RoadDrawing.cell(at));
      return replace(next);
    }

    @Override
    public State remove(Name handle, int index) {
      if (points.size() <= 2 && preset == null) {
        throw new ToolInputRefused("Keep at least two route points.");
      }
      var next = new ArrayList<>(points);
      next.remove(index);
      return replace(next);
    }

    /// Validate the entire candidate before changing the draft. A repeated column is ambiguous even
    /// if the two requested deck heights differ.
    private State replace(List<Position> next) {
      if (next.size() > MAX_POINTS) throw new ToolInputRefused("Place at most 64 route points.");
      for (int i = 0; i < next.size(); i++) {
        var at = next.get(i);
        for (int j = 0; j < i; j++) {
          var prior = next.get(j);
          if (prior.x() == at.x() && prior.z() == at.z()) {
            throw new ToolInputRefused("Move point " + (i + 1) + " to a different column.");
          }
        }
      }
      points = List.copyOf(next);
      return state();
    }

    @Override
    public Proposal commit() {
      if (points.size() < 2) return new Proposal(List.of());
      var edits = new ArrayList<Edit>();
      edits.add(new Edit(THROUGH, RoadLine.cornerText(points)));
      if (preset != null) {
        edits.add(new Edit(RouteRequest.WIDTH, Long.toString(preset.width())));
        edits.add(Edit.word(RouteRequest.TYPE, preset.type()));
      }
      return new Proposal(edits);
    }

    @Override
    public void cancel() {
      points = List.of();
    }
  }
}
