package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.junit.jupiter.api.Test;

/// Exercise the job and decision callbacks without assuming that selection facts arrive first.
class RoadSolvesTest {
  private Job job;
  private final RoadSolves solves = new RoadSolves(request -> job = new Job(), null, () -> {});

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
    return new RoadSelection(
        "lane", "roads.ae", "", Map.of(), null, Optional.empty(), state, saved);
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
      throw new AssertionError();
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      throw new AssertionError();
    }
  }
}
