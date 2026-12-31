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
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// One Roadways solve at a time. The host owns the preview and review. Keep its data handle alive
/// through the decision. Studio reports whether each retained stop still applies.
final class RoadSolves implements Registration {
  /// A design can replace a road with a route of the same name or vice versa.
  private record Key(String solver, String name) {
    static Key of(SolveTarget selected) {
      return new Key(selected.kind(), selected.name());
    }
  }

  private record Summary(String fingerprint, @Nullable String source, String text) {}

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

  private record Stopped(@Nullable String source, Jobs.@Nullable Report report) {}

  private record Failure(String message, SavedVersion previous) {}

  private final Jobs jobs;
  private final Background background;
  private final Map<Key, Summary> reports = new LinkedHashMap<>();
  private Registration reading = () -> {};
  private final Runnable changed;
  private final Map<Jobs.OwnedJob, Key> pending = new LinkedHashMap<>();
  private final Map<Key, Stopped> stops = new LinkedHashMap<>();
  private final Map<Key, Failure> failures = new LinkedHashMap<>();
  private Jobs.@Nullable OwnedJob active;
  private @Nullable RouteReview review;
  private @Nullable String source;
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

  void start(SolveTarget selected) {
    start(selected, null);
  }

  void start(SolveTarget selected, @Nullable StudioContext context) {
    if (busy()) return;
    var key = Key.of(selected);
    var job = jobs.start(Jobs.Request.forElement(key.solver(), key.name(), true));
    active = job;
    if (context != null && selected instanceof RouteSelection route) {
      review = new RouteReview(context, route);
    }
    source = selected instanceof RouteSelection route ? route.source() : null;
    interchangeReview =
        selected instanceof InterchangeSelection interchange
            ? new InterchangeReview(interchange)
            : null;
    previous = SavedVersion.of(selected);
    pending.put(job, key);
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

  /// A pending guarded comparison has its own geometry for this selection.
  boolean reviewing(@Nullable SolveTarget selected) {
    return selected != null && active == null && pending.containsValue(Key.of(selected));
  }

  boolean profileAvailable() {
    return review != null && review.available();
  }

  /// A cancel button belongs to this handle only. A late click cannot cancel a later search.
  Jobs.@Nullable OwnedJob search(RouteSelection route) {
    return running(Key.of(route)) ? active : null;
  }

  /// The result belongs to the original target even if the builder selected another element.
  private void finish(Jobs.OwnedJob job, Jobs.Update update) {
    var key = Objects.requireNonNull(pending.get(job));
    var originalSource = source;
    var interchange = interchangeReview;
    interchangeReview = null;
    var report = update.report();
    if (update.state().equals("stopped")) {
      // Studio tracks just one retained stop per element name.
      stops.keySet().removeIf(prior -> prior.name().equals(key.name()));
      stops.put(key, new Stopped(originalSource, report.orElse(null)));
      if (jobs.latestStop(key.name()).orElse(null) == Jobs.StopAge.CURRENT) failures.remove(key);
    }
    if (update.state().equals("failed") || update.state().equals("legacy-store")) {
      failures.put(key, new Failure(update.message(), Objects.requireNonNull(previous)));
    }
    active = null;
    source = null;
    previous = null;

    var data = job.proposedData();
    if (data.isPresent() && data.get().pending()) {
      var proposal = data.get();
      var pendingReport = new PendingReport(key);
      var summary = report.map(Jobs.Report::summary).orElse("");
      var comparison = review;
      if (interchange != null) {
        proposal.preparePreview(() -> interchange.prepare(proposal, summary));
      } else {
        if (report.isPresent()) readSummary(pendingReport, proposal, originalSource, summary);
        if (comparison != null) {
          proposal.preparePreview(() -> comparison.prepare(proposal, summary));
        }
      }
      proposal.onDecision(decision -> {
        if (decision.equals("accepted")) {
          failures.remove(key);
          stops.remove(key);
          reports.remove(key);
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
  /// matches exactly, even after another command solves the same element.
  private void readSummary(
      PendingReport report, Jobs.ProposedData data, @Nullable String source, String text) {
    reading.close();
    reading =
        background.submit(
            () -> RoadSelection.fingerprint(data.read(RoadDetail.MAX_FILE)),
            fingerprint -> report.loaded(new Summary(fingerprint, source, text)),
            failure -> {});
  }

  /// The decision and background read can arrive in either order on the event thread.
  private final class PendingReport {
    private final Key key;
    private @Nullable Summary summary;
    private boolean accepted;

    PendingReport(Key key) {
      this.key = key;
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
      reports.put(key, Objects.requireNonNull(summary));
      changed.run();
    }
  }

  @Nullable String summary(SolveTarget selected) {
    var report = reports.get(Key.of(selected));
    if (report == null || selected.state() != SolveState.CURRENT) return null;
    if (selected instanceof RouteSelection route && !route.source().equals(report.source()))
      return null;
    return report.fingerprint().equals(selected.fingerprint()) ? report.text() : null;
  }

  /// A stopped comparison can have no individual obstacles. Its report belongs to the source that
  /// started the job, even when the builder returns to this selection later.
  @Nullable String comparison(RouteSelection route) {
    var stopped = stops.get(Key.of(route));
    if (stopped == null || stopped.report() == null || !route.source().equals(stopped.source()))
      return null;
    return standing(route) == SolveStanding.STOPPED
        ? Objects.requireNonNull(stopped.report()).summary()
        : null;
  }

  /// Leave the handle open while Studio delivers the terminal update or decision to listeners.
  private void release(Jobs.OwnedJob job) {
    closeReview();
    SwingUtilities.invokeLater(() -> {
      if (pending.remove(job) != null) {
        job.close();
        changed.run();
      }
    });
  }

  private void closeReview() {
    if (review != null) review.close();
    review = null;
  }

  List<Jobs.Stop> stops(SolveTarget road) {
    var key = Key.of(road);
    var stopped = stops.get(key);
    if (stopped == null || stopped.report() == null || running(key) || !currentStop(key))
      return List.of();
    return Objects.requireNonNull(stopped.report()).stops();
  }

  /// The host looks up stop age by name only. A retained stop from the other kind cannot apply even
  /// if Studio has yet to observe the replacement.
  private boolean currentStop(Key key) {
    if (jobs.latestStop(key.name()).orElse(null) != Jobs.StopAge.CURRENT) return false;
    return stops.containsKey(key)
        || stops.keySet().stream().noneMatch(prior -> prior.name().equals(key.name()));
  }

  private boolean running(Key key) {
    return active != null && key.equals(pending.get(active));
  }

  /// Batch solves expose no job handle. A different accepted current envelope supersedes the
  /// failure. The old solution can still be current after a failed retry or a cancelled preview.
  void observed(@Nullable SolveTarget selected) {
    if (selected == null) return;
    var version = SavedVersion.of(selected);
    if (!version.known()) return;
    var key = Key.of(selected);
    if (running(key) && !Objects.requireNonNull(previous).known()) previous = version;
    var failure = failures.get(key);
    if (failure == null) return;
    if (!failure.previous().known()) {
      failures.put(key, new Failure(failure.message(), version));
    } else if (selected.state() == SolveState.CURRENT
        && version.fingerprint() != null
        && !version.fingerprint().equals(failure.previous().fingerprint())) {
      failures.remove(key);
    }
  }

  @Nullable String failure(SolveTarget selected) {
    var key = Key.of(selected);
    if (running(key)) return null;
    var failure = failures.get(key);
    return failure == null ? null : failure.message();
  }

  SolveStanding standing(SolveTarget selected) {
    var key = Key.of(selected);
    if (running(key)) return SolveStanding.SOLVING;
    if (failures.containsKey(key)) return SolveStanding.FAILED;
    if (currentStop(key)) return SolveStanding.STOPPED;
    return selected.state() == SolveState.CURRENT
        ? SolveStanding.SOLVED
        : SolveStanding.NEEDS_SOLVE;
  }

  @Override
  public void close() {
    active = null;
    interchangeReview = null;
    closeReview();
    pending.keySet().forEach(Jobs.OwnedJob::close);
    pending.clear();
    reading.close();
    reports.clear();
    failures.clear();
    stops.clear();
    source = null;
    previous = null;
  }
}
