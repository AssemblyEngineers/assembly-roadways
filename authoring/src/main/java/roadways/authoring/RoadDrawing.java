package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;

/// A draft with one handle per corner. A newly inserted inner corner takes the preset radius on a
/// new road, or starts sharp on an existing road.
final class RoadDrawing implements Session {
  private final RoadTool.Preset preset;
  private final boolean follows;
  private final boolean writtenRadii;
  private final List<Position> corners = new ArrayList<>();
  private final List<Long> radii = new ArrayList<>();

  RoadDrawing(RoadTool.Preset preset) {
    this.preset = preset;
    follows = false;
    writtenRadii = false;
  }

  RoadDrawing(Element road) {
    preset = null;
    follows = road.has(new Name("follows"));
    writtenRadii = road.has(RoadTool.RADIUS);
    corners.addAll(road.positions(RoadTool.LINE));
    if (writtenRadii) {
      radii.addAll(road.integers(RoadTool.RADIUS));
    }
  }

  @Override
  public State state() {
    var points = new ArrayList<HandlePoint>();
    for (int index = 0; index < corners.size(); index++) {
      var at = corners.get(index);
      var point = new Point(at.x() * 1000, at.y() * 1000, at.z() * 1000);
      points.add(new HandlePoint(RoadTool.LINE, index, point, Optional.empty()));
    }
    if (corners.size() < 2) {
      return new State(points, new Proposal(List.of()));
    }
    return new State(points, proposal(), List.of(new OverlayLine(corners, OverlayStyle.PROPOSED)));
  }

  @Override
  public State gesture(GestureInput input) {
    if (follows) {
      throw new ToolInputRefused("Remove the followed plan before drawing this road by hand.");
    }
    if (!(input instanceof SequenceInput(var points))
        || points.size() < 2
        || points.size() > RoadTool.MAX_CORNERS) {
      throw new ToolInputRefused("Place 2 to 1,024 corners.");
    }
    for (int index = 1; index < points.size(); index++) {
      var a = points.get(index - 1);
      var b = points.get(index);
      if (a.x() == b.x() && a.z() == b.z()) {
        throw new ToolInputRefused("Move corner " + (index + 1) + " to a different column.");
      }
    }
    if (writtenRadii && points.size() != corners.size()) {
      throw new ToolInputRefused(
          "Keep the number of corners or change the corner radii in the Inspector first.");
    }
    corners.clear();
    corners.addAll(points);
    if (preset != null) {
      radii.clear();
      for (int index = 1; index < corners.size() - 1; index++) {
        radii.add(preset.turnRadius());
      }
    }
    return state();
  }

  @Override
  public State move(Name handle, int index, Point to) {
    requireEditable(handle);
    corners.set(index, cell(to));
    return state();
  }

  @Override
  public State insert(Name handle, int index, Point at) {
    requireEditable(handle);
    if (corners.size() >= RoadTool.MAX_CORNERS) {
      throw new IllegalArgumentException("A road can have at most 1,024 corners.");
    }
    corners.add(index, cell(at));
    if (corners.size() > 2 && (writtenRadii || preset != null)) {
      radii.add(radiusIndex(index), preset == null ? 0L : preset.turnRadius());
    }
    return state();
  }

  @Override
  public State remove(Name handle, int index) {
    requireEditable(handle);
    if (corners.size() <= 2 && preset == null) {
      throw new IllegalArgumentException("Keep at least two corners.");
    }
    if (corners.size() > 2 && !radii.isEmpty()) {
      radii.remove(radiusIndex(index));
    }
    corners.remove(index);
    return state();
  }

  /// At either end, the adjoining corner gains or loses its radius.
  private int radiusIndex(int index) {
    return Math.clamp(index - 1, 0, corners.size() - 3);
  }

  private void requireEditable(Name handle) {
    if (!RoadTool.LINE.equals(handle) || follows) {
      throw new IllegalArgumentException("Only corners of a road drawn by hand can move.");
    }
  }

  /// The worker has snapped all three axes to whole blocks.
  private static Position cell(Point point) {
    return new Position(point.x() / 1000, point.y() / 1000, point.z() / 1000);
  }

  private Proposal proposal() {
    var edits = new ArrayList<Edit>();
    String line =
        corners.stream()
            .map(p -> "[" + p.x() + ", " + p.y() + ", " + p.z() + "]")
            .collect(Collectors.joining(", ", "[", "]"));
    edits.add(new Edit(RoadTool.LINE, line));
    if (writtenRadii || !radii.isEmpty()) {
      edits.add(new Edit(RoadTool.RADIUS, radii.toString()));
    }
    if (preset != null) {
      edits.add(new Edit(new Name("width"), Long.toString(preset.width())));
      edits.add(Edit.word(new Name("type"), preset.type()));
    }
    return new Proposal(edits);
  }

  @Override
  public Proposal commit() {
    return state().proposal();
  }

  @Override
  public void cancel() {
    corners.clear();
    radii.clear();
  }
}
