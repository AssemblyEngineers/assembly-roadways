package roadways.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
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
  record Preset(Name type, long width, long turnRadius) {
    static Preset load() {
      var data = new Properties();
      try (var stream =
          Objects.requireNonNull(RoadTool.class.getResourceAsStream("new-road.properties"))) {
        data.load(stream);
      } catch (IOException failure) {
        throw new UncheckedIOException(failure);
      }
      return new Preset(
          new Name(data.getProperty("type")),
          Long.parseLong(data.getProperty("width")),
          Long.parseLong(data.getProperty("turnRadius")));
    }
  }

  private final Preset preset = Preset.load();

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
    return new RoadDrawing(preset);
  }

  @Override
  public Session begin(Element element) {
    return new RoadDrawing(element);
  }
}
