package roadways.studio;

import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.jspecify.annotations.Nullable;

/// Own the survey through Studio's decision. The last confirmed request belongs to this assembly
/// session, including when the builder cancels the drawing or rejects the proposal.
final class GridSurvey implements Registration {
  private final StudioContext context;
  private final Supplier<RoadTypes> types;
  private final Supplier<Optional<String>> unavailable;
  private final Runnable refreshActions;
  private Registration question = () -> {};
  private Jobs.@Nullable OwnedJob active;
  private boolean closed;
  private Jobs.SurveyRequest last =
      new Jobs.SurveyRequest(
          "street_grid",
          Jobs.SurveyArea.DRAWN_BOX,
          Map.of(
              "spacing_x", "20",
              "spacing_z", "20",
              "type", "std_lane",
              "width", "7",
              "main_type", "std_street",
              "main_width", "13",
              "main_every", "3",
              "prefix", "township"),
          "streets.ae");

  GridSurvey(
      StudioContext context,
      Supplier<RoadTypes> types,
      Supplier<Optional<String>> unavailable,
      Runnable refreshActions) {
    this.context = context;
    this.types = types;
    this.unavailable = unavailable;
    this.refreshActions = refreshActions;
  }

  boolean busy() {
    return active != null;
  }

  void ask() {
    if (closed || unavailable.get().isPresent()) return;
    var draft = new GridQuestion(context, types, last);
    question =
        context.ask(
            new Contributions.Question(
                "Street grid",
                draft.content(),
                "Draw box",
                () -> unavailable.get().or(draft::refusal),
                () -> start(draft)));
  }

  private void start(GridQuestion draft) {
    if (closed || unavailable.get().isPresent()) return;
    // Studio has closed the confirmed question even if it now refuses to start the survey.
    last = draft.request();
    var job = context.jobs().startSurvey(last);
    active = job;
    job.follow(update -> updated(job, update));
    updated(job, job.current());
    refreshActions.run();
  }

  /// Only the terminal update can offer a preview. Studio retains its own stop and failure notices
  /// and handles the proposal even when no overlay can be prepared.
  private void updated(Jobs.OwnedJob job, Jobs.Update update) {
    if (job != active) return;
    switch (update.state()) {
      case "pending", "running", "cancelling" -> {
        return;
      }
      default -> {}
    }
    var proposal = job.proposedData().filter(Jobs.ProposedData::pending);
    if (proposal.isEmpty()) {
      release(job);
      return;
    }

    var data = proposal.orElseThrow();
    data.onDecision(decision -> release(job));
    var box = job.surveyedBox();
    var report = update.report();
    if (box.isEmpty() || report.isEmpty()) return;

    var request = last;
    GridPreview.prepare(request, box.orElseThrow(), report.orElseThrow().summary())
        .ifPresent(preview -> data.preparePreview(() -> preview));
  }

  /// Leave the handle alive until Studio has delivered the update or decision to every listener.
  private void release(Jobs.OwnedJob job) {
    SwingUtilities.invokeLater(() -> {
      if (active != job) return;
      active = null;
      job.close();
      refreshActions.run();
    });
  }

  @Override
  public void close() {
    closed = true;
    question.close();
    if (active != null) {
      var job = active;
      active = null;
      job.close();
    }
  }
}
