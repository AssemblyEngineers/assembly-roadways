package roadways.authoring;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.Session;
import org.assemblyengine.authoring.api.Tool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Draws a new road or edits the corners of a road already in the design.
final class RoadTool implements Tool {
  static final Name LINE = new Name("line");
  static final Name RADIUS = new Name("radius");
  static final int MAX_CORNERS = 1024;

  /// The initial surface and turn size belong to the drawing preset.
  record Preset(Name type, long width, long turnRadius) {}

  // The isolated authoring loader exposes classes only. The type itself lives in the library.
  private static final Preset PRESET = new Preset(new Name("std_lane"), 7, 4);

  static ToolDeclaration declaration() {
    var road = new Name("road");
    var handle = new Handle(LINE, List.of(Axis.X, Axis.Y, Axis.Z), 1000);
    return new ToolDeclaration(
        road,
        List.of(road),
        List.of(handle),
        new RoadTool(),
        List.of(),
        List.of(),
        Optional.of(new SequenceGesture(2, MAX_CORNERS, false)));
  }

  @Override
  public Session scratch(Name kind, Name element) {
    return new RoadDrawing(PRESET);
  }

  @Override
  public Session begin(Element element) {
    return new RoadDrawing(element);
  }
}
