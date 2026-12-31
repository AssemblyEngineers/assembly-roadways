package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.junit.jupiter.api.Test;

/// Exercise the job and decision callbacks without assuming that selection facts arrive first.
class RoadSolvesTest {
  private Job job;
  private final RoadSolves solves = new RoadSolves(request -> job = new Job(), null, () -> {});

  @Test
  void targetsTheJunctionAndRetiresTheStopWhenItsDesignChanges() throws Exception {
    var requested = new AtomicReference<Jobs.Request>();
    var age = new AtomicReference<>(Jobs.StopAge.CURRENT);
    var jobs =
        new Jobs() {
          @Override
          public OwnedJob start(Request request) {
            requested.set(request);
            job = new Job();
            return job;
          }

          @Override
          public Optional<StopAge> latestStop(String name) {
            return Optional.of(age.get());
          }
        };
    var runner = new RoadSolves(jobs, null, () -> {});
    var selected =
        new JunctionSelection(
            "gate",
            "town.ae",
            "",
            "plaza",
            List.of("west"),
            new Coordinate(0, 65, 0),
            SolveState.ABSENT,
            null,
            List.of(),
            true,
            false);
    var cell = new Jobs.Cell(0, 65, 0);
    var stop = new Jobs.Stop("The road ends before the crossing.", new Jobs.Box(cell, cell));
    SwingUtilities.invokeAndWait(() -> {
      runner.start(selected);
      assertEquals(Jobs.Request.forElement("junction", "gate", true), requested.get());
      job.listener.accept(
          new Jobs.Update(
              "stopped", "", 1, Optional.of(new Jobs.Report("Meeting", List.of(stop)))));
      assertEquals(List.of(stop), runner.stops("gate"));
      assertEquals(SolveStanding.STOPPED, runner.standing(selected));
      age.set(Jobs.StopAge.EARLIER);
      assertEquals(List.of(), runner.stops("gate"));
      assertEquals(SolveStanding.NEEDS_SOLVE, runner.standing(selected));
    });
    SwingUtilities.invokeAndWait(runner::close);
  }

  @Test
  void distinguishesAFirstObservationFromANewBatchResult() throws Exception {
    var current = road(SolveState.CURRENT, "old");
    fail(road(null, null));
    solves.observed(current);
    assertEquals(SolveStanding.FAILED, solves.standing(current));
    solves.observed(road(SolveState.STALE, "new"));
    assertEquals(SolveStanding.FAILED, solves.standing(current));
    var changed = road(SolveState.CURRENT, "new");
    solves.observed(changed);
    assertEquals(SolveStanding.SOLVED, solves.standing(changed));

    fail(road(SolveState.ABSENT, null));
    solves.observed(current);
    assertEquals(SolveStanding.SOLVED, solves.standing(current));
  }

  @Test
  void keepsTheFailureUntilAProposalIsAcceptedEvenWithIdenticalBytes() throws Exception {
    var current = road(SolveState.CURRENT, "unchanged");
    fail(current);
    for (String decision : List.of("rejected", "discarded", "accepted")) {
      SwingUtilities.invokeAndWait(() -> {
        solves.start(current);
        assertNull(solves.failure("lane"));
        assertEquals(SolveStanding.SOLVING, solves.standing(current));
        job.finish("done");
        job.decision.accept(decision);
      });
      SwingUtilities.invokeAndWait(() -> {});
      solves.observed(current);
      assertEquals(
          decision.equals("accepted") ? SolveStanding.SOLVED : SolveStanding.FAILED,
          solves.standing(current));
    }
  }

  @Test
  void anAcceptedWalkWarningStaysWithItsOwnRoadAndSolution() throws Exception {
    var summary =
        "Road lane.\nWarning. Walk at (30, 65, 42) rises from lane at y = 66 "
            + "to street at y = 67. Set up = 1 on low strip path.";
    var reports = new RoadSolves(request -> job = new Job(), new ImmediateBackground(), () -> {});
    var current = road(SolveState.CURRENT, RoadSelection.fingerprint(new byte[] {1}));
    SwingUtilities.invokeAndWait(() -> {
      reports.start(current);
      job.state = new Jobs.Update("done", "", 1, Optional.of(new Jobs.Report(summary, List.of())));
      job.listener.accept(job.state);
      assertNull(reports.summary(current));
      job.decision.accept("accepted");
      assertEquals(summary, reports.summary(current));
      assertNull(reports.summary(road(SolveState.STALE, current.saved().fingerprint())));
      assertNull(reports.summary(road(SolveState.CURRENT, "other")));
    });
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static final class ImmediateBackground implements Background {
    @Override
    public <T> Registration submit(
        Callable<T> work, Consumer<T> success, Consumer<Throwable> failure) {
      try {
        success.accept(work.call());
      } catch (Exception error) {
        failure.accept(error);
      }
      return () -> {};
    }
  }

  private void fail(RoadSelection road) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      solves.start(road);
      job.finish("failed");
    });
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static RoadSelection road(SolveState state, String fingerprint) {
    var saved =
        fingerprint == null
            ? null
            : new RoadSelection.Saved(0, List.of(), Optional.empty(), fingerprint);
    return new RoadSelection("lane", "roads.ae", "", null, null, null, state, saved, null);
  }

  /// A terminal job with no summary can still propose an acceptance decision.
  private static final class Job implements Jobs.OwnedJob, Jobs.ProposedData {
    private Jobs.Update state = new Jobs.Update("running", "", 0);
    private Consumer<Jobs.Update> listener;
    private Consumer<String> decision;

    void finish(String result) {
      state = new Jobs.Update(result, "Failure", 0);
      listener.accept(state);
    }

    @Override
    public Jobs.Update current() {
      return state;
    }

    @Override
    public Optional<Jobs.ProposedData> proposedData() {
      return state.state().equals("done") ? Optional.of(this) : Optional.empty();
    }

    @Override
    public Registration follow(Consumer<Jobs.Update> callback) {
      listener = callback;
      return () -> listener = null;
    }

    @Override
    public void cancel() {
      throw new AssertionError();
    }

    @Override
    public void close() {
      listener = null;
    }

    @Override
    public boolean pending() {
      return true;
    }

    @Override
    public Registration onDecision(Consumer<String> callback) {
      decision = callback;
      return () -> decision = null;
    }

    @Override
    public byte[] read(int maxBytes) {
      return new byte[] {1};
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      throw new AssertionError();
    }
  }
}
