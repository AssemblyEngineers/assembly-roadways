package roadways.studio;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace.SolveState;

/// One road solve at a time. The host owns the preview and review. Keep its data handle alive
/// through the decision and retain only a summary of an accepted result for the Inspector.
final class RoadSolves implements Registration {
  private final Jobs jobs;
  private final Runnable changed;
  private final Map<Jobs.OwnedJob, String> pending = new LinkedHashMap<>();
  private final Map<String, String> summaries = new LinkedHashMap<>();
  private final Map<String, List<Jobs.Stop>> stops = new LinkedHashMap<>();
  private Jobs.OwnedJob active;
  private String target;
  private String failure;

  RoadSolves(Jobs jobs, Runnable changed) {
    this.jobs = jobs;
    this.changed = changed;
  }

  boolean busy() {
    return !pending.isEmpty();
  }

  void start(String name) {
    if (busy()) return;
    var job = jobs.start(Jobs.Request.forElement("road", name, true));
    target = name;
    active = job;
    failure = null;
    stops.remove(name);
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
    String name = pending.get(job);
    active = null;
    var report = update.report();
    if (update.state().equals("stopped")) {
      report.ifPresent(result -> stops.put(name, result.stops()));
    }
    if (update.state().equals("failed") || update.state().equals("legacy-store")) {
      failure = update.message();
    }
    var data = job.proposedData();
    if (data.isPresent() && data.get().pending()) {
      data.get()
          .onDecision(decision -> {
            if (decision.equals("accepted")) {
              report.ifPresent(result -> summaries.put(name, result.summary()));
            }
            release(job);
          });
    } else {
      release(job);
    }
    changed.run();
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
    if (jobs.latestStop(name).orElse(null) != Jobs.StopAge.CURRENT) return List.of();
    return stops.getOrDefault(name, List.of());
  }

  String summary(RoadSelection road) {
    if (road.state() != SolveState.CURRENT) {
      if (road.state() != null) summaries.remove(road.name());
      return null;
    }
    return summaries.get(road.name());
  }

  String failure(String name) {
    return name.equals(target) ? failure : null;
  }

  SolveStanding standing(RoadSelection road) {
    String name = road.name();
    if (active != null && name.equals(target)) return SolveStanding.SOLVING;
    if (failure(name) != null) return SolveStanding.FAILED;
    if (jobs.latestStop(name).orElse(null) == Jobs.StopAge.CURRENT) return SolveStanding.STOPPED;
    return road.state() == SolveState.CURRENT ? SolveStanding.SOLVED : SolveStanding.NEEDS_SOLVE;
  }

  @Override
  public void close() {
    active = null;
    pending.keySet().forEach(Jobs.OwnedJob::close);
    pending.clear();
    summaries.clear();
    stops.clear();
  }
}
