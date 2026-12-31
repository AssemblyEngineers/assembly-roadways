package roadways.studio;

import java.util.StringJoiner;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Tie feedback to the exact buffer and element Studio selected after Finish. The gesture's
/// coordinates can differ from the worker's written line.
record RoadFinish(String name, Viewport.DesignText design) {
  static @Nullable RoadFinish of(Viewport.Finished event) {
    var elements = event.after().elements();
    if (elements.size() != 1 || event.design().isEmpty()) return null;
    return new RoadFinish(elements.getFirst().id(), event.design().orElseThrow());
  }

  boolean matches(Workspace.Selected selection) {
    var elements = selection.elements();
    return elements.size() == 1
        && name.equals(elements.getFirst().id())
        && elements.getFirst().file().filter(design.file()::equals).isPresent();
  }

  /// Discard a result after an undo or another edit to the drawing. Recheck the peer roads against
  /// the current effective design, including unsaved buffers in other files.
  RoadContacts.@Nullable Report describe(RoadTypes types) throws InterruptedException {
    var source = types.writtenRoad(name);
    if (source == null
        || !source.file().equals(design.file())
        || !source.text().equals(design.text())) return null;
    var line = types.line(name);
    if (line == null)
      return new RoadContacts.Report("Check the written line. Heights and contacts are uncertain.");
    var contact = RoadContacts.describe(line, types);
    return new RoadContacts.Report(heights(line) + "\n" + contact.message(), contact.meetings());
  }

  /// Keep a long drawing readable in the Inspector. Preserve corner order for short lines.
  private static String heights(RoadLine line) {
    var points = line.points();
    long low = points.stream().mapToLong(point -> point.y()).min().orElseThrow();
    long high = points.stream().mapToLong(point -> point.y()).max().orElseThrow();
    if (low == high) return "Written Y " + low + ".";
    if (points.size() > 6)
      return "Written Y " + low + " to " + high + " across " + points.size() + " corners.";
    var heights = new StringJoiner(", ", "Written corner heights (Y) ", ".");
    for (var point : points) heights.add(Long.toString(point.y()));
    return heights.toString();
  }
}
