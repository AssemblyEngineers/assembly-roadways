package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// A comparison belongs to the exact proposal and the previous plan captured when the job started.
/// Studio draws the existing roads beneath both sides and owns the overlay through its decision.
record InterchangeReview(String owner, @Nullable InterchangePlan previous, boolean firstSolve) {

  InterchangeReview(InterchangeSelection selected) {
    this(selected.name(), selected.plan(), selected.firstReference());
  }

  /// Studio calls this in the background. Read only the guarded offer, with no further assembly
  /// reads, Swing work or registrations.
  Jobs.Preview prepare(Jobs.ProposedData data, String summary) throws Exception {
    var proposed = InterchangePlan.fromFile(data.read(RoadDetail.MAX_FILE), owner);
    var text = new StringBuilder(summary);
    text.append(
        "\nAfter accepting, run Solve stale for the affected roads. "
            + "If a ramp moves, run Solve stale again to update its meetings and the plan.");
    text.append(
        "\nWritten ramp lines join the corners with straight segments. Rounded bends and deck steps are omitted.");
    var before =
        firstSolve ? reference(proposed, text) : side(previous, "Before", "cad-role-2", text);
    var after = side(proposed, "Proposed", "cad-role-4", text);
    return new Jobs.Preview(before, after, text.toString(), ignored -> {});
  }

  /// On the first solve the accepted roads have no ramps. Show the complete offer for reference in
  /// a different color, with an explicit label even if the review pane is out of view.
  private static Viewport.Overlay reference(InterchangePlan proposed, StringBuilder summary) {
    String color = "cad-role-2";
    var overlay = side(proposed, "Before", color, summary);
    if (overlay.primitives().isEmpty()) return overlay;
    summary.append(
        "\nBefore has no accepted ramps. Its unsaved reference shows the proposed lines.");
    return new Viewport.Overlay(
        overlay.primitives(),
        List.of(new Viewport.LegendEntry("Unsaved reference", color)),
        "Before · No accepted ramps");
  }

  static Viewport.Overlay side(
      @Nullable InterchangePlan plan, String label, String color, StringBuilder summary) {
    var empty = new Viewport.Overlay(List.of());
    if (plan == null) {
      summary.append("\n").append(label).append(" has no readable saved plan.");
      return empty;
    }
    var strokes = new ArrayList<Viewport.Primitive>();
    for (var line : plan.lines()) {
      var corners = line.corners();
      for (int i = 1; i < corners.size(); i++) {
        strokes.add(
            new Viewport.Line(
                center(corners.get(i - 1)), center(corners.get(i)), color, "stroke-selection"));
      }
    }
    return new Viewport.Overlay(
        strokes,
        List.of(new Viewport.LegendEntry("Written ramp lines", color)),
        label + " · " + plan.lines().size() + " turns");
  }

  private static Workspace.Point center(Coordinate point) {
    return new Workspace.Point(point.x() + 0.5, point.y() + 0.5, point.z() + 0.5);
  }
}
