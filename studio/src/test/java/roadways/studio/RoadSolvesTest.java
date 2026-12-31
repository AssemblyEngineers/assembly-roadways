package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.studio.RoadwaysStudioTest.descendants;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import javax.swing.JButton;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Background;
import org.assemblyengine.studio.api.Contributions.SolveStanding;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.testkit.FakeStudioContext;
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
      assertEquals(List.of(stop), runner.stops(selected));
      assertEquals(SolveStanding.STOPPED, runner.standing(selected));
      age.set(Jobs.StopAge.EARLIER);
      assertEquals(List.of(), runner.stops(selected));
      assertEquals(SolveStanding.NEEDS_SOLVE, runner.standing(selected));
    });
    SwingUtilities.invokeAndWait(runner::close);
  }

  @Test
  void changesPagesAndTypeDuringAPendingSearchAndKeepsCancelMountedOnProgress() throws Exception {
    var context = new FakeStudioContext("dark", Map.of());
    var types = new RoadTypes();
    var selected = longRoute();
    SwingUtilities.invokeAndWait(() -> {
      var panel = new AtomicReference<RouteInspector>();
      var owned =
          new RoadSolves(
              request -> {
                job = new Job();
                job.state = new Jobs.Update("pending", "Ready to start", -1);
                return job;
              },
              context.background(),
              () -> panel.get().refreshSearch());
      var inspector = new RouteInspector(context, owned);
      panel.set(inspector);
      inspector.showRoute(selected, types);
      owned.start(selected);
      assertTrue(rows(inspector).contains("Point 1 · (0, 65, 0)"));
      button(inspector, "Next corners").doClick(0);
      assertTrue(rows(inspector).contains("Point 7 · (6, 65, 0)"));
      button(inspector, "Previous corners").doClick(0);
      assertTrue(rows(inspector).contains("Point 1 · (0, 65, 0)"));

      inspector.openType(selected, types);
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      assertSame(inspector, editor.getParent());
      RoadwaysStudioTest.click(editor, "Close");
      assertNull(editor.getParent());

      var cancel = button(inspector, "Cancel search");
      assertTrue(cancel.isFocusable());
      job.update(new Jobs.Update("running", "12 complete", -1));
      job.update(new Jobs.Update("running", "24 complete", -1));
      assertSame(cancel, button(inspector, "Cancel search"));
      assertSame(inspector, cancel.getParent());
      assertTrue(rows(inspector).contains("24 complete"));
      assertTrue(cancel.isEnabled());
      owned.close();
      context.close();
    });
  }

  private static RouteSelection longRoute() {
    String design = "route ridge { type = market }";
    var block = Design.blocks(design).getFirst();
    var type =
        new RoadTypes.Source(
            "types.ae",
            "road_type market {}",
            Design.blocks("road_type market {}").getFirst(),
            false);
    var corners = IntStream.range(0, 8).mapToObj(x -> new RoutePlan.Point(x, 65, 0)).toList();
    var plan = new RoutePlan(2, "market", 7, corners, List.of(0, 0, 0, 0, 0, 0), null);
    return new RouteSelection(
        "ridge",
        "roads.ae",
        design,
        block.fields().get("type"),
        type,
        design,
        SolveState.CURRENT,
        plan,
        "saved",
        "No preference set",
        corners,
        0,
        List.of("", ""));
  }

  private static List<String> rows(RouteInspector inspector) {
    return descendants(inspector, JTextArea.class).stream().map(JTextArea::getText).toList();
  }

  private static JButton button(RouteInspector inspector, String label) {
    return descendants(inspector, JButton.class).stream()
        .filter(button -> label.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void preparesTheInterchangePreviewWithoutAReport() throws Exception {
    var selected =
        new InterchangeSelection(
            "valley", "roads.ae", "", SolveState.ABSENT, null, null, List.of(), true);
    SwingUtilities.invokeAndWait(() -> {
      solves.start(selected);
      job.bytes = InterchangeStudioTest.plan(2);
      job.update(new Jobs.Update("done", "", 1));
    });
    var preview = job.preview.call();
    assertEquals(10, preview.proposed().primitives().size());
    assertTrue(preview.summary().contains("After accepting, run Solve stale"));
    SwingUtilities.invokeAndWait(() -> job.decision.accept("rejected"));
    SwingUtilities.invokeAndWait(() -> {});
  }

  @Test
  void preparesTheRoutePreviewWithoutCachingAFallbackReport() throws Exception {
    var context = new FakeStudioContext("dark", Map.of());
    var file = measuredRoute();
    var selected = measuredSelection(file);
    var owned = new RoadSolves(request -> job = new Job(), new ImmediateBackground(), () -> {});
    SwingUtilities.invokeAndWait(() -> {
      owned.start(selected, context);
      job.bytes = file;
      job.update(new Jobs.Update("done", "", 1));
    });
    var preview = job.preview.call();
    assertEquals(8, preview.proposed().primitives().size());
    assertEquals("", preview.summary());
    SwingUtilities.invokeAndWait(() -> {
      preview.shown().accept(Jobs.PreviewSide.PROPOSED);
      assertTrue(owned.profileAvailable());
      job.decision.accept("accepted");
      assertNull(
          owned.summary(route(SolveState.CURRENT, "edited", RoadSelection.fingerprint(file))));
      assertTrue(context.profileIds().isEmpty());
      context.close();
    });
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static byte[] measuredRoute() throws Exception {
    var hex = Files.readString(Path.of("../docs/fixtures/v2/route/trace.plan.hex"));
    return RoadwaysStudioTest.envelope(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
  }

  private static RouteSelection measuredSelection(byte[] file) {
    var plan = RoutePlan.fromFile(file, "ridge");
    return new RouteSelection(
        "ridge",
        "roads.ae",
        "",
        null,
        null,
        "edited",
        SolveState.STALE,
        plan,
        "saved",
        "",
        plan.trace().points(),
        0,
        List.of("", ""));
  }

  @Test
  void switchesTheMeasuredWalkAndReleasesTheProfileOnRejection() throws Exception {
    var context = new FakeStudioContext("dark", Map.of());
    var file = measuredRoute();
    var selected = measuredSelection(file);
    SwingUtilities.invokeAndWait(() -> {
      var owned = new RoadSolves(request -> job = new Job(), context.background(), () -> {});
      owned.start(selected, context);
      job.bytes = file;
      job.finish("done", "Measured route figures");
      assertTrue(context.profileIds().isEmpty());
      assertTrue(!owned.profileAvailable());
    });
    var review = job.preview.call();
    assertEquals("Measured route figures", review.summary());
    assertEquals(8, review.proposed().primitives().size());
    checkPointLabels(review.proposed(), "Point ");
    checkPointLabels(review.before(), "Saved point ");
    var stroke = (Viewport.Line) review.proposed().primitives().getFirst();
    assertEquals(0.5, stroke.from().x());
    assertEquals(1.5, stroke.to().x());
    assertEquals(65.5, stroke.from().y());
    assertEquals("cad-role-4", stroke.colorToken());
    assertEquals(
        new Viewport.LegendEntry("Proposed line", stroke.colorToken()),
        review.proposed().legend().getFirst());
    assertEquals(
        new Viewport.LegendEntry("Required points", "cad-snap"),
        review.proposed().legend().getLast());
    assertEquals(
        new Viewport.LegendEntry("Before line", "cad-role-2"), review.before().legend().getFirst());
    assertEquals(
        new Viewport.LegendEntry("Saved points", "cad-snap"), review.before().legend().getLast());
    SwingUtilities.invokeAndWait(() -> {
      review.shown().accept(Jobs.PreviewSide.PROPOSED);
      var profile = context.readProfile("route-section");
      assertEquals(3, profile.markers().size());
      assertEquals(new Jobs.Cell(1, 65, 0), profile.markers().get(1).cells().orElseThrow().min());
      assertEquals(3, profile.lines().size());
      assertEquals("Proposed deck", profile.lines().getFirst().label());
      assertEquals(stroke.colorToken(), profile.lines().getFirst().colorToken());
      assertEquals(
          ((Viewport.Label) review.proposed().primitives().getLast()).text(),
          profile.markers().getLast().label());
      assertEquals(64.0, profile.lines().get(1).points().getFirst().height());
      assertEquals(0.5, profile.lines().get(1).points().getLast().distance());
      assertEquals(1.5, profile.lines().get(2).points().getFirst().distance());
      review.shown().accept(Jobs.PreviewSide.BEFORE);
      var before = context.readProfile("route-section");
      assertEquals("Before deck", before.lines().getFirst().label());
      assertEquals("cad-role-2", before.lines().getFirst().colorToken());
      assertEquals(
          ((Viewport.Label) review.before().primitives().getLast()).text(),
          before.markers().getLast().label());
      job.decision.accept("rejected");
      assertTrue(context.profileIds().isEmpty());
      review.shown().accept(Jobs.PreviewSide.PROPOSED);
      assertTrue(context.profileIds().isEmpty());
      context.close();
    });
    SwingUtilities.invokeAndWait(() -> {});
  }

  /// Three adjacent held cells still have separate labels and each leader starts on its own cell.
  private static void checkPointLabels(Viewport.Overlay overlay, String prefix) {
    var parts = overlay.primitives();
    for (int i = 0; i < 3; i++) {
      var leader = (Viewport.Line) parts.get(2 + 2 * i);
      var label = (Viewport.Label) parts.get(3 + 2 * i);
      assertEquals(new Workspace.Point(i + 0.5, 65.5, 0.5), leader.from());
      assertEquals(leader.to(), label.at());
      assertEquals(prefix + (i + 1), label.text());
      assertEquals(leader.from().y(), label.at().y());
      assertTrue(Math.abs(label.at().z() - leader.from().z()) >= 5);
      for (int j = 0; j < i; j++) {
        var previous = (Viewport.Label) parts.get(3 + 2 * j);
        assertTrue(
            Math.abs(label.at().z() - previous.at().z()) >= 7
                || Math.abs(label.at().x() - previous.at().x()) >= 27);
      }
    }
  }

  @Test
  void leavesTheEarlierWalkEmptyWhenOnlyCornersWereSaved() throws Exception {
    var context = new FakeStudioContext("dark", Map.of());
    var old = Files.readString(Path.of("../docs/fixtures/v1/route-editable.plan.hex"));
    var bytes = RoadwaysStudioTest.envelope(HexFormat.of().parseHex(old.replaceAll("\\s+", "")));
    var prior = RoutePlan.fromFile(bytes, "ridge");
    var current = Files.readString(Path.of("../docs/fixtures/v2/route/trace.plan.hex"));
    var data = RoadwaysStudioTest.envelope(HexFormat.of().parseHex(current.replaceAll("\\s+", "")));
    var points = RoutePlan.fromFile(data, "ridge").trace().points();
    var selected =
        new RouteSelection(
            "ridge",
            "roads.ae",
            "",
            null,
            null,
            "edited",
            SolveState.STALE,
            prior,
            "old",
            "",
            points,
            0,
            List.of("", ""));
    var review = new RouteReview(context, selected);
    var pending = new Job();
    pending.bytes = bytes;
    assertThrows(IllegalArgumentException.class, () -> review.prepare(pending, "No walk"));
    pending.bytes = data;
    var preview = review.prepare(pending, "New figures");
    assertTrue(preview.summary().contains("The earlier plan has no measured walk"));
    assertTrue(preview.before().primitives().isEmpty());
    assertEquals(8, preview.proposed().primitives().size());
    SwingUtilities.invokeAndWait(() -> {
      preview.shown().accept(Jobs.PreviewSide.BEFORE);
      assertTrue(review.lines().isEmpty());
      assertTrue(!review.available());
      preview.shown().accept(Jobs.PreviewSide.PROPOSED);
      assertTrue(review.available());
      review.close();
      assertTrue(context.profileIds().isEmpty());
      context.close();
    });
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
        assertNull(solves.failure(current));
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

  @Test
  void distinguishesReplacementsDuringAndAfterAFailedSolve() throws Exception {
    var road = road("ridge", SolveState.ABSENT, null);
    var route = route(SolveState.ABSENT, "edited", null);
    checkFailure(road, route);
    solves.close();
    checkFailure(route, road);
  }

  private void checkFailure(SolveTarget original, SolveTarget replacement) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      solves.start(original);
      solves.observed(replacement);
      assertEquals(SolveStanding.SOLVING, solves.standing(original));
      assertEquals(SolveStanding.NEEDS_SOLVE, solves.standing(replacement));
      job.finish("failed");
      assertEquals("Failure", solves.failure(original));
      assertNull(solves.failure(replacement));
      assertEquals(SolveStanding.NEEDS_SOLVE, solves.standing(replacement));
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

  @Test
  void publishesOnlyTheAcceptedReportForTheMatchingEnvelope() throws Exception {
    var context = new FakeStudioContext("dark", Map.of());
    var background = new AtomicReference<Background>();
    SwingUtilities.invokeAndWait(() -> background.set(context.background()));
    var owned =
        new RoadSolves(
            request -> {
              assertEquals("route", request.jobId());
              assertEquals("ridge", request.arguments().get("element"));
              return job = new Job();
            },
            background.get(),
            () -> {});
    String fingerprint = RoadSelection.fingerprint(new byte[] {1});
    var accepted = route(SolveState.CURRENT, "old", fingerprint);
    SwingUtilities.invokeAndWait(() -> {
      owned.start(accepted);
      job.finish("done", "First road selected");
    });
    context.runBackgroundTasks();
    SwingUtilities.invokeAndWait(() -> {
      assertNull(owned.summary(accepted));
      job.decision.accept("accepted");
    });
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("First road selected", owned.summary(accepted));
      assertNull(owned.summary(route(SolveState.STALE, "old", fingerprint)));
      assertNull(owned.summary(route(SolveState.CURRENT, "old", "different")));
      assertNull(owned.summary(route(SolveState.CURRENT, "edited", fingerprint)));
      assertNull(owned.summary(road("ridge", SolveState.CURRENT, fingerprint)));
      var edited = route(SolveState.STALE, "edited", fingerprint);
      owned.start(edited);
      job.finish("done", "Second road offered");
      job.decision.accept("rejected");
    });
    context.runBackgroundTasks();
    SwingUtilities.invokeAndWait(() -> {
      assertEquals("First road selected", owned.summary(accepted));
      assertNull(owned.summary(route(SolveState.STALE, "edited", fingerprint)));
      owned.close();
      context.close();
    });
  }

  @Test
  void keepsAStoppedComparisonWithNoObstaclesOnlyForTheOriginalSource() throws Exception {
    var jobs =
        new Jobs() {
          private StopAge age = StopAge.CURRENT;

          @Override
          public OwnedJob start(Request request) {
            return job = new Job();
          }

          @Override
          public Optional<StopAge> latestStop(String element) {
            return Optional.of(age);
          }
        };
    var owned = new RoadSolves(jobs, null, () -> {});
    var selected = route(SolveState.CURRENT, "first", "old");
    SwingUtilities.invokeAndWait(() -> {
      owned.start(selected);
      job.finish("stopped", "Two lines available");
      assertEquals("Two lines available", owned.comparison(selected));
      assertEquals(
          SolveStanding.NEEDS_SOLVE, owned.standing(road("ridge", SolveState.ABSENT, null)));
      assertNull(owned.comparison(route(SolveState.STALE, "edited", "old")));
      assertNull(owned.summary(selected));
      jobs.age = Jobs.StopAge.EARLIER;
      assertNull(owned.comparison(selected));
      owned.close();
    });
  }

  private static RouteSelection route(SolveState state, String source, String fingerprint) {
    return new RouteSelection(
        "ridge",
        "roads.ae",
        "",
        null,
        null,
        source,
        state,
        null,
        fingerprint,
        "",
        List.of(),
        0,
        List.of());
  }

  private void fail(RoadSelection road) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      solves.start(road);
      job.finish("failed");
    });
    SwingUtilities.invokeAndWait(() -> {});
  }

  private static RoadSelection road(SolveState state, String fingerprint) {
    return road("lane", state, fingerprint);
  }

  private static RoadSelection road(String name, SolveState state, String fingerprint) {
    var saved =
        fingerprint == null
            ? null
            : new RoadSelection.Saved(0, List.of(), Optional.empty(), fingerprint, null);
    return new RoadSelection(name, "roads.ae", "", null, null, null, state, saved, null, List.of());
  }

  /// A terminal job with no summary can still propose an acceptance decision.
  private static final class Job implements Jobs.OwnedJob, Jobs.ProposedData {
    private Jobs.Update state = new Jobs.Update("running", "", 0);
    private Consumer<Jobs.Update> listener;
    private Consumer<String> decision;
    private byte[] bytes = {1};
    private Callable<Jobs.Preview> preview;

    void update(Jobs.Update next) {
      state = next;
      listener.accept(next);
    }

    void finish(String result) {
      state = new Jobs.Update(result, "Failure", 0);
      listener.accept(state);
    }

    void finish(String result, String summary) {
      var report = new Jobs.Report(summary, List.of());
      state = new Jobs.Update(result, "", 1, Optional.of(report));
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
      return bytes;
    }

    @Override
    public void preparePreview(Callable<Jobs.Preview> prepare) {
      preview = prepare;
    }
  }
}
