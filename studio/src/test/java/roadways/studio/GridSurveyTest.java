package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.charset.MalformedInputException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.assemblyengine.studio.testkit.FakeSurvey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Drive the action and Studio's question as a builder with no selected road.
class GridSurveyTest {
  private static final Jobs.Box BOX =
      new Jobs.Box(new Jobs.Cell(11, 50, 11), new Jobs.Cell(123, 80, 123));
  private static final String LIBRARY = ".ae/libraries/" + "a".repeat(64);
  private final StrictSite site =
      new StrictSite(
          Map.of(
              "",
              List.of(".ae", "ae.lock", "bad.ae", "empty", "local.ae", "notes"),
              ".ae",
              List.of(".ae/libraries"),
              ".ae/libraries",
              List.of(LIBRARY),
              LIBRARY,
              List.of(LIBRARY + "/broken.ae", LIBRARY + "/folder.ae", LIBRARY + "/manifest"),
              LIBRARY + "/folder.ae",
              List.of(LIBRARY + "/folder.ae/.roads.ae")),
          Map.of(
              ".ae",
              new IllegalArgumentException("This site path is not readable."),
              "bad.ae",
              new MalformedInputException(1),
              LIBRARY + "/broken.ae",
              new IOException("Unreadable design")));
  private final FakeStudioContext context =
      new FakeStudioContext(
          "dark",
          Map.of(
              "local.ae",
              "road_type market {}\nroad sample {}",
              "ae.lock",
              "{\"libraries\":{\"roadways\":\"sha256:" + "a".repeat(64) + "\"}}",
              "empty",
              "",
              "notes",
              "A file without a suffix",
              LIBRARY + "/manifest",
              "Library metadata",
              LIBRARY + "/folder.ae/.roads.ae",
              "road_type std_lane {}\nroad_type std_street {}\nroad_type harbor {}"));
  private final RoadwaysStudio module = new RoadwaysStudio();

  @BeforeEach
  void start() throws Exception {
    onUi(() -> module.start(site.wrap(context)));
    context.runBackgroundTasks();
    assertEquals(
        List.of("", ".ae", ".ae/libraries", LIBRARY, LIBRARY + "/folder.ae"), site.listed());
    assertEquals(1, java.util.Collections.frequency(site.reads(), ".ae"));
  }

  @AfterEach
  void close() throws Exception {
    onUi(() -> {
      module.close();
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
    });
  }

  private static void onUi(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  private Contributions.Question ask() {
    assertTrue(context.runAction("street-grid").isEmpty());
    return context.openQuestion().orElseThrow();
  }

  private List<JTextField> fields() {
    var fields = new ArrayList<JTextField>();
    collect(context.openQuestion().orElseThrow().content(), fields);
    return fields;
  }

  private static void collect(Component component, List<JTextField> fields) {
    if (component instanceof JTextField field) fields.add(field);
    if (component instanceof Container container)
      for (var child : container.getComponents()) collect(child, fields);
  }

  private void enter(int index, String text) {
    var field = fields().get(index);
    field.setText(text);
    field.postActionEvent();
  }

  @Test
  void opensWithTheExampleAndOffersEverySettingInReadingOrder() throws Exception {
    onUi(() -> {
      var question = ask();
      assertEquals("Street grid", question.title());
      assertEquals("Draw box", question.confirm());
      assertEquals(
          List.of(
              "Spacing along X",
              "Spacing along Z",
              "Road type",
              "Road width",
              "Main street every",
              "Main street type",
              "Main street width",
              "Name prefix",
              "Design file"),
          fields().stream().map(f -> f.getAccessibleContext().getAccessibleName()).toList());
      assertEquals(
          List.of("20", "20", "std_lane", "7", "3", "std_street", "13", "township", "streets.ae"),
          fields().stream().map(JTextField::getText).toList());
      assertTrue(question.refusal().get().isEmpty());
      assertTrue(context.startedSurveys().isEmpty());
      context.confirmQuestion();
      var survey = context.startedSurveys().getFirst();
      assertEquals("pending", survey.current().state());
      assertEquals("street_grid", survey.request().jobId());
      assertEquals(Jobs.SurveyArea.DRAWN_BOX, survey.request().area());
      assertEquals("streets.ae", survey.request().path());
      assertEquals(
          Map.of(
              "spacing_x",
              "20",
              "spacing_z",
              "20",
              "type",
              "std_lane",
              "width",
              "7",
              "main_every",
              "3",
              "main_type",
              "std_street",
              "main_width",
              "13",
              "prefix",
              "township"),
          survey.request().settings());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void validatesLiveNamesAndPathsBeforeConfirming() throws Exception {
    onUi(() -> {
      var question = ask();
      for (String invalid : List.of("", " ", "Upper", "1a", "a b", "bad-name")) {
        fields().get(7).setText(invalid);
        assertTrue(question.refusal().get().isPresent(), invalid);
      }
      fields().get(7).setText("ward_4");
      for (String invalid : List.of("", "sample", "missing", "std_lane ")) {
        fields().get(2).setText(invalid);
        assertTrue(question.refusal().get().isPresent(), invalid);
      }
      fields().get(2).setText("market");
      fields().get(5).setText("");
      assertTrue(question.refusal().get().isPresent());
      fields().get(5).setText("harbor");
      for (String invalid :
          List.of(
              "",
              " ",
              "../streets.ae",
              "/streets.ae",
              "site.ae",
              "Site.ae",
              "assembly.ae",
              "Assembly.ae",
              "data/streets.ae",
              ".ae/streets.ae",
              "a//b.ae",
              "a/./b.ae",
              "a/../b.ae",
              "a\\b.ae",
              "C:/roads.ae",
              "roads.txt",
              "x\t.ae")) {
        fields().getLast().setText(invalid);
        assertTrue(question.refusal().get().isPresent(), invalid);
        assertThrows(AssertionError.class, context::confirmQuestion);
      }
      assertTrue(context.startedSurveys().isEmpty());
      fields().getLast().setText("district/roads.ae");
      context.confirmQuestion();
      var request = context.startedSurveys().getFirst().request();
      assertEquals("district/roads.ae", request.path());
      assertEquals("ward_4", request.settings().get("prefix"));
      assertEquals("market", request.settings().get("type"));
      assertEquals("harbor", request.settings().get("main_type"));
    });
  }

  @Test
  void invalidNumbersCannotSubmitAnEarlierValue() throws Exception {
    onUi(() -> {
      ask();
      for (int index : List.of(0, 1, 3, 4, 6)) {
        for (String invalid : List.of("0", "-2", "hello", "9223372036854775808")) {
          enter(index, invalid);
          assertThrows(AssertionError.class, context::confirmQuestion);
        }
        if (index == 3 || index == 6) {
          enter(index, "6");
          assertThrows(AssertionError.class, context::confirmQuestion);
        }
        enter(index, "9");
      }
      context.confirmQuestion();
      assertEquals("9", context.startedSurveys().getFirst().request().settings().get("width"));
    });
  }

  @Test
  void onlyConfirmedValuesSurviveCancellationAndRepeatedCommands() throws Exception {
    onUi(() -> {
      var old = ask();
      enter(0, "19");
      assertFalse(old == ask());
      assertEquals("20", fields().getFirst().getText());
      enter(0, "18");
      context.cancelQuestion();
      ask();
      assertEquals("20", fields().getFirst().getText());
      enter(0, "21");
      enter(1, "25");
      enter(7, "district");
      context.confirmQuestion();
      var survey = context.startedSurveys().getFirst();
      assertTrue(context.runAction("street-grid").isPresent());
      assertTrue(context.runAction("solve-stale").isPresent());
      assertTrue(context.openQuestion().isEmpty());
      survey.end("cancelled", "Cancelled.", Optional.empty());
    });
    onUi(() -> {
      ask();
      assertEquals("21", fields().getFirst().getText());
      assertEquals("25", fields().get(1).getText());
      assertEquals("district", fields().get(7).getText());
      context.confirmQuestion();
      var survey = context.startedSurveys().getLast();
      survey.draw(BOX);
      survey.end("stopped", "Box too small.", Optional.empty());
    });
    onUi(() -> {
      assertTrue(context.actionUnavailableReason("street-grid").isEmpty());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void remembersConfirmedSettingsWhenAnotherJobPreventsTheSurveyFromStarting() throws Exception {
    onUi(() -> {
      ask();
      enter(0, "17");
      enter(8, "district/streets.ae");
      var other = context.jobs().start(Jobs.Request.forElement("grade", "hill"));
      try {
        assertThrows(IllegalStateException.class, context::confirmQuestion);
        assertTrue(context.openQuestion().isEmpty());
        assertTrue(context.startedSurveys().isEmpty());
      } finally {
        other.close();
      }

      ask();
      assertEquals("17", fields().getFirst().getText());
      assertEquals("district/streets.ae", fields().getLast().getText());
      context.confirmQuestion();
      var request = context.startedSurveys().getFirst().request();
      assertEquals("17", request.settings().get("spacing_x"));
      assertEquals("district/streets.ae", request.path());
    });
  }

  @Test
  void aSolveBlocksBothAnOpenQuestionAndANewOne() throws Exception {
    onUi(() ->
        context.select(
            new Workspace.Selected(
                List.of(new Workspace.Element("sample", Optional.of("local.ae"), Map.of())))));
    context.runBackgroundTasks();
    onUi(() -> {});
    context.runBackgroundTasks();
    onUi(() -> {
      ask();
      assertTrue(context.runAction("solve").isEmpty());
      assertTrue(context.runAction("street-grid").isPresent());
      assertThrows(AssertionError.class, context::confirmQuestion);
      assertTrue(context.startedSurveys().isEmpty());
    });
  }

  private FakeSurvey proposal(String summary) {
    ask();
    enter(7, "ward");
    context.confirmQuestion();
    var survey = context.startedSurveys().getLast();
    survey.draw(BOX);
    survey.propose(Map.of(), Optional.of(new Jobs.Report(summary, List.of())));
    survey.openReview();
    assertTrue(context.runAction("street-grid").isPresent());
    assertTrue(context.runAction("solve-stale").isPresent());
    return survey;
  }

  @Test
  void keepsTheJobThroughReviewAndReleasesItAfterEveryDecision() throws Exception {
    for (String decision : List.of("accepted", "rejected", "discarded")) {
      onUi(() -> proposal("Proposed 12 roads at y 65. Use an empty box."));
      context.runBackgroundTasks();
      onUi(() -> {
        var survey = context.startedSurveys().getLast();
        var preview = survey.preview().orElseThrow();
        assertTrue(preview.before().primitives().isEmpty());
        assertEquals(24, preview.proposed().primitives().size());
        survey.decide(decision);
      });
      onUi(() -> {
        assertTrue(context.actionUnavailableReason("street-grid").isEmpty());
        ask();
        assertEquals("ward", fields().get(7).getText());
        context.cancelQuestion();
      });
    }
  }

  @Test
  void aMismatchedSummaryLeavesTheNormalReviewAvailable() throws Exception {
    onUi(() -> proposal("Proposed 11 roads at y 65."));
    context.runBackgroundTasks();
    onUi(() -> {
      var survey = context.startedSurveys().getFirst();
      assertTrue(survey.preview().isEmpty());
      survey.decide("rejected");
    });
    onUi(() -> assertTrue(context.actionUnavailableReason("street-grid").isEmpty()));
  }

  @Test
  void releasesAFailedSurveyAndResetsSettingsAtTheEndOfTheSession() throws Exception {
    onUi(() -> {
      ask();
      enter(0, "17");
      context.confirmQuestion();
      context
          .startedSurveys()
          .getFirst()
          .end("failed", "The engine is unavailable.", Optional.empty());
    });
    onUi(() -> {
      ask();
      assertEquals("17", fields().getFirst().getText());
      module.close();
      module.start(site.wrap(context));
    });
    context.runBackgroundTasks();
    onUi(() -> {
      ask();
      assertEquals("20", fields().getFirst().getText());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void disposalWithdrawsTheQuestionAndCancelsAnUnfinishedDrawing() throws Exception {
    onUi(() -> {
      ask();
      module.close();
      assertTrue(context.openQuestion().isEmpty());
      module.start(site.wrap(context));
    });
    context.runBackgroundTasks();
    onUi(() -> {
      ask();
      context.confirmQuestion();
      module.close();
      assertEquals("cancelled", context.startedSurveys().getFirst().current().state());
    });
  }
}
