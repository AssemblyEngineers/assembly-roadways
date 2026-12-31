package roadways.studio;

import java.util.Objects;
import java.util.StringJoiner;
import javax.swing.JButton;
import javax.swing.JTextArea;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// The design, the accepted main line and a stopped comparison have different lifetimes.
@SuppressWarnings("serial")
final class RouteInspector extends InspectorRows {
  private static final int PAGE = 6;
  private final RoadSolves solves;
  private @Nullable RouteSelection route;
  private Jobs.@Nullable OwnedJob search;
  private @Nullable JTextArea progress;
  private @Nullable JButton cancel;
  private int page;

  RouteInspector(StudioContext context, RoadSolves solves) {
    super(context);
    this.solves = solves;
  }

  void showRoute(@Nullable RouteSelection selected, RoadTypes types) {
    rebaseType(selected, types);
    if (route == null || selected == null || !route.name().equals(selected.name())) page = 0;
    route = selected;
    refresh();
  }

  /// Only solve notifications can update the progress row in place. Page, editor and theme changes
  /// must rebuild the form even if the same job continues to run.
  void refreshSearch() {
    if (route != null && search != null && search == solves.search(route)) {
      updateProgress();
      return;
    }
    refresh();
  }

  @Override
  void refresh() {
    search = route == null ? null : solves.search(route);
    progress = null;
    cancel = null;
    removeAll();
    setVisible(route != null);
    if (route != null) {
      constraints();
      addTypeEditor();
      search();
      saved();
    }
    revalidate();
    repaint();
  }

  /// The written preference can change before the builder accepts another plan.
  private void constraints() {
    var route = Objects.requireNonNull(this.route);
    if (route.preference() == null) {
      line("Check the route settings and points.", "warning-text");
      return;
    }
    line("Preferred line · " + route.preference(), "text-primary");
    var points = route.points();
    String requirements = points.size() + " exact points";
    if (route.exclusions() > 0) {
      requirements +=
          " · Avoid " + route.exclusions() + (route.exclusions() == 1 ? " box" : " boxes");
    }
    line(requirements, "text-secondary");
    if (!route.roads().getFirst().isEmpty()) {
      line("Start road · " + route.roads().getFirst(), "text-secondary");
    }
    if (!route.roads().getLast().isEmpty()) {
      line("End road · " + route.roads().getLast(), "text-secondary");
    }
  }

  /// A comparison can stop for a choice without reporting any blocked cell.
  private void search() {
    if (search != null) {
      progress = line("", "text-primary");
      cancel = button("Cancel search", search::cancel);
      updateProgress();
      return;
    }
    var route = Objects.requireNonNull(this.route);
    var comparison = solves.comparison(route);
    if (comparison != null) {
      line("Search stopped · No changes saved", "warning-text");
      line(comparison, "text-primary");
    }
    var failure = solves.failure(route);
    if (failure != null) line(failure, "warning-text");
  }

  /// Keep the focused button mounted through successive worker updates. A cancel request can
  /// synchronously deliver a cancelling or terminal update.
  private void updateProgress() {
    var update = Objects.requireNonNull(search).current();
    Objects.requireNonNull(progress).setText(update.message());
    Objects.requireNonNull(cancel)
        .setEnabled(update.state().equals("running") || update.state().equals("pending"));
  }

  private void saved() {
    var route = Objects.requireNonNull(this.route);
    if (route.state() == SolveState.INVALID) {
      line(
          "The saved route is damaged or unreadable. Solve again or restore the matching plan.",
          "warning-text");
      return;
    }
    var plan = route.plan();
    if (plan == null) {
      if (route.state() == null) line("Waiting for the saved route.", "text-secondary");
      else line("No saved line", "text-secondary");
      return;
    }

    boolean stale = route.state() == SolveState.STALE;
    line(
        stale ? "Previous line · Solve again to update it" : "Saved line",
        stale ? "warning-text" : "text-primary");
    line(plan.type() + " · " + plan.width() + " blocks wide", "text-secondary");
    if (stale && !route.points().isEmpty()) retained();
    var summary = solves.summary(route);
    if (summary != null) line(summary, "text-primary");
    else if (!stale)
      line("Solve again to see the estimates and compare available lines.", "text-secondary");
    corners(plan);
  }

  /// List the points that still match before paging through a long previous line.
  private void retained() {
    var route = Objects.requireNonNull(this.route);
    var matches = new StringJoiner(", ");
    for (int i = 0; i < Objects.requireNonNull(route.plan()).corners().size(); i++) {
      int point = route.pointAt(i);
      if (point > 0) matches.add(Integer.toString(point));
    }
    line(
        matches.length() == 0
            ? "No exact points match the previous line"
            : "Points on the previous line · " + matches,
        "text-secondary");
  }

  /// Show exact point matches in the saved corner sequence. Rounded control corners are separate
  /// from required positions, even when an edit places a new point at the same coordinates.
  private void corners(RoutePlan plan) {
    var route = Objects.requireNonNull(this.route);
    int count = plan.corners().size();
    page = Math.min(page, (count - 1) / PAGE);
    int start = page * PAGE;
    int end = Math.min(start + PAGE, count);
    for (int i = start; i < end; i++) {
      int point = route.pointAt(i);
      String label = point > 0 ? "Point " + point : "Corner " + (i + 1);
      String text = label + " · " + plan.corners().get(i).coordinates();
      if (i > 0 && i < count - 1 && plan.radii().get(i - 1) > 0) {
        text += " · Radius " + plan.radii().get(i - 1);
      }
      line(text, "text-secondary");
    }
    if (start > 0) button("Previous corners", () -> changePage(-1));
    if (end < count) button("Next corners", () -> changePage(1));
  }

  private void changePage(int delta) {
    page += delta;
    refresh();
  }
}
