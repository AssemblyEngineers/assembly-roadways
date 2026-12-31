package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// Prepare only saved geometry, alongside the selection's background read. A legacy result has no
/// measured walk. Give it a caption without connecting its control points.
record AcceptedPlan(@Nullable SolveTarget target, Viewport.@Nullable Overlay drawing) {
  private static final String COLOR = "cad-role-2";

  static AcceptedPlan prepare(@Nullable SolveTarget target) {
    if (target == null
        || target.state() != SolveState.CURRENT && target.state() != SolveState.STALE)
      return new AcceptedPlan(target, null);

    String status = target.state() == SolveState.STALE ? "Stale " : "Saved ";
    if (target instanceof RouteSelection route && route.plan() != null)
      return new AcceptedPlan(target, route(route.plan(), route.points(), status + "route"));
    if (target instanceof InterchangeSelection interchange && interchange.plan() != null)
      return new AcceptedPlan(target, interchange(interchange.plan(), status + "interchange"));
    return new AcceptedPlan(target, null);
  }

  /// AERP 2 limits the route to 8,192 stations and 64 held points. Use the saved indices even when
  /// the current design has different points.
  private static Viewport.Overlay route(
      RoutePlan plan, List<RoutePlan.Point> through, String label) {
    var trace = plan.trace();
    if (trace == null) return notice(label + " · Legacy plan without a measured walk");
    var parts = new ArrayList<Viewport.Primitive>();
    RouteReview.drawWalk(trace, COLOR, parts);
    var labels = new RouteLabels(trace, through);
    int number = 0;
    for (int index : trace.held()) {
      var at = trace.walk().get(index).at();
      number++;
      labels.add(parts, at, "Saved point " + number);
    }
    return new Viewport.Overlay(
        parts,
        List.of(
            new Viewport.LegendEntry(label, COLOR),
            new Viewport.LegendEntry("Saved points", RouteLabels.POINT)),
        label + " · " + (trace.walk().size() - 1) + " blocks");
  }

  /// The saved interchange stores ramp corners and radii. Use its written lines, as in review.
  private static Viewport.Overlay interchange(InterchangePlan plan, String label) {
    return InterchangeReview.side(plan, label, COLOR, new StringBuilder());
  }

  private static Viewport.Overlay notice(String caption) {
    return new Viewport.Overlay(List.of(), List.of(), caption);
  }
}
