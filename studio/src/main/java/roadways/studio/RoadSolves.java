package roadways.studio;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// One Roadways solve at a time. The host owns the preview and review. Keep its data handle alive
/// through the decision. Studio reports whether each retained stop still applies.
final class RoadSolves implements Registration {
  private record Summary(String fingerprint, String text) {}

  /// A missing member state means Studio has yet to report it. Only an explicit ABSENT observation
  /// establishes that an incoming file is new.
  private record SavedVersion(@Nullable SolveState state, @Nullable String fingerprint) {
    static SavedVersion of(SolveTarget road) {
      return new SavedVersion(road.state(), road.fingerprint());
    }

    boolean known() {
      return state == SolveState.ABSENT || fingerprint != null;
    }
  }

  private record Failure(String message, SavedVersion previous) {}

  private final Jobs jobs;
  private final Background background;
  private final Map<String, Summary> reports = new LinkedHashMap<>();
  private Registration reading = () -> {};
  private final Runnable changed;
  private final Map<Jobs.OwnedJob, String> pending = new LinkedHashMap<>();
  private final Map<String, List<Jobs.Stop>> stops = new LinkedHashMap<>();
  private Jobs.@Nullable OwnedJob active;
  private @Nullable String target;
  private final Map<String, Failure> failures = new LinkedHashMap<>();
  private @Nullable SavedVersion previous;
  private @Nullable InterchangeReview interchangeReview;

  RoadSolves(Jobs jobs, Background background, Runnable changed) {
    this.background = background;
    this.jobs = jobs;
    this.changed = changed;
  }

  boolean busy() {
    return !pending.isEmpty();
  }

  void start(SolveTarget road) {
    if (busy()) return;
    String name = road.name();
    var job = jobs.start(Jobs.Request.forElement(road.kind(), name, true));
    target = name;
    active = job;
    previous = SavedVersion.of(road);
    interchangeReview =
        road instanceof InterchangeSelection selected ? new InterchangeReview(selected) : null;
    pending.put(job, name);
    job.follow(update -> updated(job, update));
    updated(job, job.current());
  }

  private void updated(Jobs.OwnedJob job, Jobs.Update update) {
    if (active != job) return;
    switch (update.state()) {
      case "pending", "running", "cancelling" -> changed.run();
      default -> finish(job, update);
    }
  }

  /// The result belongs to the original target even if the builder selected another road.
  private void finish(Jobs.OwnedJob job, Jobs.Update update) {
    String name = Objects.requireNonNull(pending.get(job));
    active = null;
    var comparison = interchangeReview;
    interchangeReview = null;
    var report = update.report();
    if (update.state().equals("stopped")) {
      stops.remove(name);
      report.ifPresent(result -> stops.put(name, result.stops()));
      if (jobs.latestStop(name).orElse(null) == Jobs.StopAge.CURRENT) failures.remove(name);
    }
    if (update.state().equals("failed") || update.state().equals("legacy-store")) {
      failures.put(name, new Failure(update.message(), Objects.requireNonNull(previous)));
    }
    var data = job.proposedData();
    if (data.isPresent() && data.get().pending()) {
      var proposal = data.get();
      var pendingReport = new PendingReport(name);
      if (comparison != null) {
        String summary = report.map(Jobs.Report::summary).orElse("");
        proposal.preparePreview(() -> comparison.prepare(proposal, summary));
      } else {
        report.ifPresent(result -> readSummary(pendingReport, proposal, result.summary()));
      }
      proposal.onDecision(decision -> {
        if (decision.equals("accepted")) {
          failures.remove(name);
          stops.remove(name);
          pendingReport.accept();
        }
        release(job);
      });
    } else {
      release(job);
    }
    changed.run();
  }

  /// The proposal is readable only while pending. Its text can be used only if the saved envelope
  /// matches exactly, even after another command solves the same road.
  private void readSummary(PendingReport report, Jobs.ProposedData data, String text) {
    reading.close();
    reading =
        background.submit(
            () -> RoadSelection.fingerprint(data.read(RoadDetail.MAX_FILE)),
            fingerprint -> report.loaded(new Summary(fingerprint, text)),
            failure -> {});
  }

  /// The decision and background read can arrive in either order on the event thread.
  private final class PendingReport {
    private final String name;
    private @Nullable Summary summary;
    private boolean accepted;

    PendingReport(String name) {
      this.name = name;
    }

    void loaded(Summary summary) {
      this.summary = summary;
      if (accepted) publish();
    }

    void accept() {
      accepted = true;
      if (summary != null) publish();
    }

    private void publish() {
      reports.put(name, Objects.requireNonNull(summary));
      changed.run();
    }
  }

  @Nullable String summary(RoadSelection road) {
    var report = reports.get(road.name());
    if (report == null || road.state() != SolveState.CURRENT || road.saved() == null) return null;
    return report.fingerprint().equals(road.saved().fingerprint()) ? report.text() : null;
  }

  /// Leave the handle open while Studio delivers the terminal update or decision to listeners.
  private void release(Jobs.OwnedJob job) {
    SwingUtilities.invokeLater(() -> {
      if (pending.remove(job) != null) {
        job.close();
        changed.run();
      }
    });
  }

  List<Jobs.Stop> stops(String name) {
    if (active != null && name.equals(target)) return List.of();
    if (jobs.latestStop(name).orElse(null) != Jobs.StopAge.CURRENT) return List.of();
    return stops.getOrDefault(name, List.of());
  }

  /// Batch solves expose no job handle. A different accepted current envelope supersedes the
  /// failure. The old solution can still be current after a failed retry or a cancelled preview.
  void observed(@Nullable SolveTarget road) {
    if (road == null) return;
    var version = SavedVersion.of(road);
    if (!version.known()) return;
    if (active != null && road.name().equals(target) && !Objects.requireNonNull(previous).known())
      previous = version;
    var failure = failures.get(road.name());
    if (failure == null) return;
    if (!failure.previous().known()) {
      failures.put(road.name(), new Failure(failure.message(), version));
    } else if (road.state() == SolveState.CURRENT
        && version.fingerprint() != null
        && !version.fingerprint().equals(failure.previous().fingerprint())) {
      failures.remove(road.name());
    }
  }

  @Nullable String failure(String name) {
    if (active != null && name.equals(target)) return null;
    var failure = failures.get(name);
    return failure == null ? null : failure.message();
  }

  SolveStanding standing(SolveTarget road) {
    String name = road.name();
    if (active != null && name.equals(target)) return SolveStanding.SOLVING;
    if (failure(name) != null) return SolveStanding.FAILED;
    if (jobs.latestStop(name).orElse(null) == Jobs.StopAge.CURRENT) return SolveStanding.STOPPED;
    return road.state() == SolveState.CURRENT ? SolveStanding.SOLVED : SolveStanding.NEEDS_SOLVE;
  }

  @Override
  public void close() {
    active = null;
    interchangeReview = null;
    pending.keySet().forEach(Jobs.OwnedJob::close);
    pending.clear();
    reading.close();
    reports.clear();
    failures.clear();
    stops.clear();
  }
}
