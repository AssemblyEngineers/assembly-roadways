package roadways.authoring;

import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Handle;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;

/// Draws a new road or edits the corners of a road already in the design.
final class RoadTool implements SequencePreviewTool {
  static final Name LINE = new Name("line");
  static final Name RADIUS = new Name("radius");
  static final int MAX_CORNERS = 1024;

  /// The initial surface and turn size belong to the drawing preset.
  record Preset(Name type, long width, long turnRadius) {}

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
  public SequencePreviewSession scratch(Name kind, Name element) {
    return new RoadDrawing(RoadPreset.VALUE);
  }

  @Override
  public SequencePreviewSession scratch(Name kind, Name element, ToolView view) {
    return new RoadDrawing(RoadPreset.VALUE, RoadDrawingContacts.open(view, element, null));
  }

  @Override
  public SequencePreviewSession begin(Element element) {
    return new RoadDrawing(element);
  }

  @Override
  public SequencePreviewSession begin(Element element, ToolView view) {
    return new RoadDrawing(element, RoadDrawingContacts.open(view, element.name(), element));
  }
}
