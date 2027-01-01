package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.MalformedInputException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.CRC32;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// The actions and picture provider against the public Studio testkit.
class RoadwaysStudioTest {
  private static final String ROAD =
      """
      road lane {
        line = [[0, 0, 0], [1, 0, 0]]
        width = 3
        type = market # market
      }
      """;
  private static final String TYPE =
      """
      road_type market {
        min_radius = 4
        strips = [
          { name = curb use = edge width = 1 paint = curb },
          { name = lanes use = drive paint = paving }
        ]
        lines = [{ on_strip = lanes at = 1/2 paint = line }]
      }
      """;
  private final FakeStudioContext context =
      new FakeStudioContext(
          "dark",
          Map.of(
              "roads.ae",
              ROAD,
              "local.ae",
              TYPE.replace("market", "local"),
              "ae.lock",
              "{\"libraries\":{\"roadways\":\"sha256:" + "a".repeat(64) + "\"}}",
              ".ae/libraries/" + "a".repeat(64) + "/roads.ae",
              TYPE));
  private final RoadwaysStudio module = new RoadwaysStudio();
  private final List<ProfileSource> sources = new ArrayList<>();
  private RoadInspector inspector;
  private RouteInspector routeInspector;

  @BeforeEach
  void start() throws Exception {
    onUi(() -> {
      // The testkit registers sections but does not mount them.
      var studio =
          (StudioContext)
              Proxy.newProxyInstance(
                  StudioContext.class.getClassLoader(),
                  new Class<?>[] {StudioContext.class},
                  (_, method, args) -> {
                    if (method.getName().equals("profile")) sources.add((ProfileSource) args[1]);
                    if (method.getName().equals("inspector")) {
                      var section = (Contributions.InspectorSection) args[0];
                      var panel = section.content().get();
                      inspector = descendants(panel, RoadInspector.class).getFirst();
                      routeInspector = descendants(panel, RouteInspector.class).getFirst();
                      new JPanel().add(panel);
                    }
                    return method.invoke(context, args);
                  });
      module.start(studio);
    });
    settle();
  }

  @AfterEach
  void close() throws Exception {
    onUi(() -> {
      module.close();
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
    });
  }

  private static void onUi(Runnable action) throws Exception {
    SwingUtilities.invokeAndWait(action);
  }

  /// A second design change during a scan can schedule a new catalog before reading the selection.
  private void settle() throws Exception {
    for (int batch = 0; batch < 3; batch++) {
      context.runBackgroundTasks();
      onUi(() -> {});
    }
  }

  private void select(Workspace.SolveState state) throws Exception {
    var element = new Workspace.Element("lane", Optional.of("roads.ae"), Map.of("detail", state));
    onUi(() -> context.select(new Workspace.Selected(List.of(element))));
    settle();
  }

  @Test
  void checksForTapersBeyondTheDrawnDeck() throws Exception {
    String wide = "road east { line = [[0, 64, 0], [20, 64, 0]] width = 9 type = market }\n";
    onUi(() -> {
      context.setDesignBuffer("local.ae", wide);
      draw("road lane { line = [[2, 66, 7], [4, 66, 7]] width = 7 type = market }");
    });
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().contains("Decks clash"));
      context.setDesignBuffer(
          "local.ae",
          wide
              + """
              road_type path { strips = [{ name = lane use = drive paint = paving }] }
              road west { line = [[-10, 64, 0], [0, 64, 0]] width = 1 type = path }
              """);
    });
    settle();
    onUi(() -> assertTrue(inspectorLines().getFirst().contains("uncertain")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "settings urban_infrastructure { clear_over_road = 5",
        "settings urban_infrastructure {} settings urban_infrastructure { clear_over_road = 5 }",
        "settings urban_infrastructure { clear_over_road = 5 } settings urban_infrastructure {}",
        "unfinished"
      })
  void refusesToInferClearanceFromAnIncompleteOrAmbiguousDesign(String settings) throws Exception {
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            """
            road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = market }
            """
                + settings));
    finish(69);
    onUi(() -> assertTrue(inspectorLines().getFirst().contains("uncertain")));
  }

  @Test
  void doesNotAssumeADuplicateStripNameDefinesADeck() throws Exception {
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            TYPE.replace("market", "local").replace("name = curb", "name = lanes")
                + """
                road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = local }
                """));
    finish(69);
    onUi(() -> assertTrue(inspectorLines().getFirst().contains("uncertain")));
  }

  @Test
  void reportsWrittenHeightsAndChecksClearanceInTheEffectiveDesign() throws Exception {
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            """
            road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = market }
            """));
    finish(64);
    onUi(() ->
        assertEquals(
            "Written Y 64.\nwest at Y 64. Gap 0 blocks. Decks join.", inspectorLines().getFirst()));
    finish(65);
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().contains("Gap 1 block. Decks join. Level the roads"));
      assertFalse(hasMeetingAction());
    });
    finish(68);
    onUi(() ->
        assertTrue(inspectorLines().getFirst().endsWith("Decks clash. Need 4 clear blocks.")));
    finish(69);
    onUi(() -> assertTrue(inspectorLines().getFirst().endsWith("This road passes over west.")));
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            """
            road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = market }
            settings urban_infrastructure { clear_over_road = 5 }
            """));
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().endsWith("Decks clash. Need 5 clear blocks."));
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void checksRaisedStripsAndReportsWhichRoadPassesOver() throws Exception {
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            TYPE.replace("use = edge", "use = edge up = 1").replace("market", "local")
                + """
                road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = local }
                """));
    finish(69);
    onUi(() -> assertTrue(inspectorLines().getFirst().endsWith("Strip clearance uncertain.")));
    finish(70);
    onUi(() -> assertTrue(inspectorLines().getFirst().endsWith("This road passes over west.")));
    finish(59);
    onUi(() -> assertTrue(inspectorLines().getFirst().endsWith("west passes over this road.")));
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            """
            road west { line = [[-8, 64, 0], [8, 64, 0]] width = 3 type = market }
            settings urban_infrastructure { clear_over_road = -1 }
            """));
    settle();
    onUi(() -> assertTrue(inspectorLines().getFirst().endsWith("Clearance uncertain.")));
  }

  @Test
  void clearsTheResultOnUndoAndIgnoresSupersededFinishes() throws Exception {
    finish(64);
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().startsWith("Written Y 64."));
      context.setDesignBuffer("roads.ae", null);
      assertFalse(inspectorLines().contains("Written Y 64.\nNo other active roads."));
    });
    settle();
    onUi(() -> {
      assertFalse(inspectorLines().getFirst().startsWith("Written"));
      draw(65);
      draw(66);
    });
    settle();
    onUi(() -> {
      assertEquals("Written Y 66.\nNo other active roads.", inspectorLines().getFirst());
      context.select(new Workspace.Selected(List.of()));
      assertFalse(inspector.isVisible());
    });
    select(Workspace.SolveState.ABSENT);
    onUi(() -> assertFalse(inspectorLines().getFirst().startsWith("Written")));
  }

  @Test
  void leavesASlopeAndAnIncompletePeerUndecided() throws Exception {
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            """
            road west { line = [[-8, 64, 0], [8, 65, 0]] width = 3 type = market }
            """));
    finish(64);
    onUi(() -> assertTrue(inspectorLines().getFirst().contains("uncertain")));
    onUi(() -> context.setDesignBuffer("local.ae", TYPE + "road west { width = 3 }"));
    settle();
    onUi(() -> assertTrue(inspectorLines().getFirst().contains("uncertain")));
  }

  private void finish(int height) throws Exception {
    onUi(() -> draw(height));
    settle();
  }

  private static final String WEST =
      "road west { line = [[-8, 64, 3], [8, 64, 3]] width = 3 type = market }\n";

  private AbstractButton meetingAction(String label) {
    return descendants(inspector, AbstractButton.class).stream()
        .filter(button -> label.equals(button.getText()))
        .findFirst()
        .orElseThrow();
  }

  private boolean hasMeetingAction() {
    return descendants(inspector, AbstractButton.class).stream()
        .anyMatch(button ->
            button.getText().equals("Add junction") || button.getText().equals("Add interchange"));
  }

  private void finishMeeting(int height) throws Exception {
    String patterns = Files.readString(Path.of("../library/interchanges.ae"));
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            WEST
                + "junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }\n"
                + "road_type path { strips = [{ name = lane use = drive paint = paving }] }\n"
                + TYPE.replace("market", "std_lane")
                + TYPE.replace("market", "std_street")
                + patterns));
    finish(height);
  }

  @Test
  void picksTwoIndependentMeetingsOnAnExistingRoadAndRetiresTheOldPick() throws Exception {
    String patterns = Files.readString(Path.of("../library/interchanges.ae"));
    onUi(() -> {
      context.setDesignBuffer(
          "roads.ae", "road lane { line = [[0, 64, -8], [0, 64, 8]] width = 3 type = market }");
      context.setDesignBuffer(
          "local.ae",
          WEST
              + "road east { line = [[-8, 72, -3], [8, 72, -3]] width = 3 type = market }\n"
              + "road hill { line = [[16, 64, 0], [24, 65, 0]] width = 3 type = market }\n"
              + "junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }\n"
              + patterns);
    });
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      String overlay = "road-contact-actions";
      var items = context.readOverlay(overlay).primitives();
      assertEquals(2, items.size());
      var first = (Viewport.Pickable) items.getFirst();
      context.pickOverlayItem(overlay, "Add junction for lane and west at 0, 64, 3");
      var question = context.openQuestion().orElseThrow();
      assertEquals("Junction", question.title());
      assertEquals("3", meetingControl(question, JTextField.class, "Meeting point Z").getText());
      context.cancelQuestion();
      context.pickOverlayItem(overlay, "Add interchange for lane and east at 0, 64, -3");
      question = context.openQuestion().orElseThrow();
      assertEquals("Interchange", question.title());
      assertEquals(
          "0, 64, -3", meetingControl(question, JTextField.class, "Crossing x, y, z").getText());
      context.cancelQuestion();
      context.setDesignBuffer("local.ae", WEST.replace("64", "67"));
      first.picked().run();
      assertTrue(context.openQuestion().isEmpty());
      assertFalse(context.overlayIds().contains(overlay));
    });
    settle();
    onUi(() -> assertFalse(hasMeetingAction()));
  }

  @Test
  void anUnfinishedJunctionLeavesTheOtherRoadAndItsMeetingAvailable() throws Exception {
    finishMeeting(64);
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            WEST
                + "junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }\n"
                + "junction j { at = }"));
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().contains("market · 3 blocks wide"));
      context.pickOverlayItem("road-contact-actions", "Add junction for lane and west at 0, 64, 3");
      assertEquals("Junction", context.openQuestion().orElseThrow().title());
      context.cancelQuestion();
    });
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void aRoadSharingAJunctionNameCannotHideAThirdParticipant(boolean junctionFirst)
      throws Exception {
    finishMeeting(64);
    String crossing = "road third { line = [[-8, 64, 3], [8, 64, 3]] width = 3 type = market }\n";
    String junction = "junction third { roads = [lane, west] at = [0, 64, -6] type = plaza }\n";
    onUi(() ->
        context.setDesignBuffer(
            "local.ae",
            WEST
                + "junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }\n"
                + (junctionFirst ? junction + crossing : crossing + junction)));
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().contains("uncertain"));
      assertFalse(hasMeetingAction());
      assertFalse(context.overlayIds().contains("road-contact-actions"));
    });
  }

  @Test
  void onlyAnActiveJunctionAtTheMeetingRetiresThatChoice() throws Exception {
    finishMeeting(64);
    String junction =
        WEST
            + "junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }\n"
            + "junction first { roads = [west, lane] at = [0, 64, 3] type = plaza }";
    onUi(() -> context.setDesignBuffer("local.ae", junction));
    settle();
    onUi(() -> {
      assertFalse(hasMeetingAction());
      context.setDesignBuffer(
          "local.ae", junction.replace("type = plaza", "type = plaza remove = yes"));
    });
    settle();
    onUi(() -> assertTrue(meetingAction("Add junction").isEnabled()));
  }

  @Test
  void seedsAnInterchangeAtTheSharedColumnWhenTheCenterlinesMiss() throws Exception {
    finishMeeting(72);
    onUi(() -> draw("road lane { line = [[0, 72, 8], [0, 72, 4]] width = 1 type = path }"));
    settle();
    onUi(() -> {
      meetingAction("Add interchange").doClick(0);
      var question = context.openQuestion().orElseThrow();
      assertEquals(
          "0, 64, 4", meetingControl(question, JTextField.class, "Crossing x, y, z").getText());
      context.cancelQuestion();
      draw("road lane { line = [[-8, 72, 4], [8, 72, 4]] width = 1 type = path }");
    });
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().contains("passes over"));
      assertFalse(hasMeetingAction());
    });
  }

  @Test
  void restoresTheMeetingActionAfterCancellingASurveyWithoutEditing() throws Exception {
    finishMeeting(64);
    onUi(() -> {
      assertTrue(meetingAction("Add junction").isEnabled());
      assertTrue(context.runAction("street-grid").isEmpty());
      context.confirmQuestion();
      assertFalse(meetingAction("Add junction").isEnabled());
      context.useTheme("hc");
      assertFalse(meetingAction("Add junction").isEnabled());
      context.startedSurveys().getFirst().end("cancelled", "Cancelled.", Optional.empty());
    });
    onUi(() -> {
      var button = meetingAction("Add junction");
      assertTrue(button.isEnabled());
      button.doClick(0);
      assertEquals("Junction", context.openQuestion().orElseThrow().title());
      context.cancelQuestion();
    });
  }

  @Test
  void opensTheWrittenJoinByKeyboardAndReviewsOnlyTheChosenType() throws Exception {
    finishMeeting(64);
    onUi(() -> {
      var button = meetingAction("Add junction");
      assertTrue(button.isEnabled() && button.isFocusable());
      assertTrue(inspectorLines().contains("Meeting point 0, 64, 3"));
      for (String key : List.of("pressed SPACE", "released SPACE")) {
        var binding = button.getInputMap().get(KeyStroke.getKeyStroke(key));
        button
            .getActionMap()
            .get(binding)
            .actionPerformed(new ActionEvent(button, ActionEvent.ACTION_PERFORMED, key));
      }
      var question = context.openQuestion().orElseThrow();
      assertEquals("Choose a junction type.", question.refusal().get().orElseThrow());
      descendants(question.content(), AbstractButton.class).stream()
          .filter(item -> "plaza".equals(item.getText()))
          .findFirst()
          .orElseThrow()
          .doClick(0);
      assertTrue(question.refusal().get().isEmpty());
      assertTrue(context.proposedChanges().isEmpty());
      context.confirmQuestion();
      assertEquals(
          List.of(
              new ProposedEdits.Create(
                  "junction_1.ae",
                  """
                  junction junction_1 {
                    roads = [lane, west]
                    at = [0, 64, 3]
                    type = plaza
                  }
                  """)),
          context.proposedChanges().getFirst().changes());
    });
  }

  @Test
  void opensThePassByPointerAndReviewsTheFirstDocumentAtTheLowerDeck() throws Exception {
    finishMeeting(72);
    onUi(() -> {
      var button = meetingAction("Add interchange");
      button.setSize(button.getPreferredSize());
      for (int event : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
        button.dispatchEvent(
            new MouseEvent(button, event, 0, 0, 5, 5, 1, false, MouseEvent.BUTTON1));
      }
      var question = context.openQuestion().orElseThrow();
      assertEquals("Choose an interchange type.", question.refusal().get().orElseThrow());
      var gallery = meetingControl(question, JList.class, "Interchange type");
      assertEquals(-1, gallery.getSelectedIndex());
      gallery.setSelectedIndex(0);
      var ramps = meetingControl(question, JComboBox.class, "Ramp type");
      assertEquals(-1, ramps.getSelectedIndex());
      assertTrue(question.refusal().get().isPresent());
      ramps.setSelectedItem("market");
      assertEquals(Optional.empty(), question.refusal().get());
      context.confirmQuestion();
      var replace =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals("roads.ae", replace.file());
      assertEquals(
          "road lane { line = [[0, 72, -8], [0, 72, 8]] width = 3 type = market }",
          replace.expectedText());
      assertTrue(replace.text().contains("roads = [lane, west]\n  at = [0, 64, 3]"));
      assertTrue(replace.text().contains("type = std_diamond\n  ramp = market"));
    });
  }

  @Test
  void keepsTheMeetingQuestionDuringARefreshOfTheSameWrittenRoad() throws Exception {
    finishMeeting(72);
    onUi(() -> {
      assertTrue(inspectorLines().contains("Save open files before reviewing the meeting."));
      meetingAction("Add interchange").doClick(0);
      var question = context.openQuestion().orElseThrow();
      meetingControl(question, JList.class, "Interchange type").setSelectedIndex(0);
      meetingControl(question, JComboBox.class, "Ramp type").setSelectedItem("market");
      context.select(context.selection().current());
      assertEquals(Optional.empty(), question.refusal().get());
    });
    settle();
    onUi(() -> {
      var question = context.openQuestion().orElseThrow();
      assertEquals(Optional.empty(), question.refusal().get());
      context.setDesignBuffer("local.ae", WEST.replace("64", "72"));
      assertTrue(question.refusal().get().orElseThrow().contains("design changed"));
      context.cancelQuestion();
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void retiresMeetingActionsAndOpenQuestionsOnSelectionAndDesignChanges() throws Exception {
    finishMeeting(64);
    onUi(() -> {
      var old = meetingAction("Add junction");
      old.doClick(0);
      var question = context.openQuestion().orElseThrow();
      descendants(question.content(), AbstractButton.class).stream()
          .filter(item -> "plaza".equals(item.getText()))
          .findFirst()
          .orElseThrow()
          .doClick(0);
      assertTrue(question.refusal().get().isEmpty());
      context.setDesignBuffer("local.ae", WEST.replace("64", "68"));
      assertTrue(question.refusal().get().isPresent());
      context.cancelQuestion();
      old.doClick(0);
      assertTrue(context.openQuestion().isEmpty());
    });
    settle();
    onUi(() -> {
      assertFalse(hasMeetingAction());
      assertTrue(context.proposedChanges().isEmpty());
    });
    finishMeeting(72);
    onUi(() -> {
      var old = meetingAction("Add interchange");
      old.doClick(0);
      var question = context.openQuestion().orElseThrow();
      meetingControl(question, JList.class, "Interchange type").setSelectedIndex(0);
      meetingControl(question, JComboBox.class, "Ramp type").setSelectedItem("market");
      assertEquals(Optional.empty(), question.refusal().get());
      context.select(new Workspace.Selected(List.of()));
      assertTrue(question.refusal().get().isPresent());
      context.cancelQuestion();
      old.doClick(0);
      assertTrue(context.openQuestion().isEmpty());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void offersNeitherActionForAClashOrAnAmbiguousMeeting() throws Exception {
    finishMeeting(68);
    onUi(() -> {
      assertFalse(hasMeetingAction());
      context.setDesignBuffer("local.ae", WEST + WEST.replace("west", "east").replace("3]", "4]"));
    });
    settle();
    onUi(() -> {
      assertFalse(hasMeetingAction());
      assertTrue(inspectorLines().getFirst().contains("uncertain"));
    });
  }

  @Test
  void requiresOnePlaceAndRetiresTheActionWhenFinishIsUndone() throws Exception {
    finishMeeting(64);
    onUi(() -> {
      var old = meetingAction("Add junction");
      context.setDesignBuffer("roads.ae", null);
      old.doClick(0);
      assertTrue(context.openQuestion().isEmpty());
      assertFalse(hasMeetingAction());
      draw(WEST.replace("west", "lane"));
    });
    settle();
    onUi(() -> {
      assertTrue(inspectorLines().getFirst().contains("Decks join."));
      assertFalse(hasMeetingAction());
    });
  }

  private static <T extends Component> T meetingControl(
      Contributions.Question question, Class<T> kind, String label) {
    return descendants(question.content(), kind).stream()
        .filter(item -> label.equals(item.getAccessibleContext().getAccessibleName()))
        .findFirst()
        .orElseThrow();
  }

  /// Deliberately differ from the written height so a gesture cannot stand in for the buffer.
  private void draw(int height) {
    draw(
        "road lane { line = [[0, %d, -8], [0, %d, 8]] width = 3 type = market }"
            .formatted(height, height));
  }

  private void draw(String text) {
    var after =
        new Workspace.Selected(List.of(new Workspace.Element("lane", Optional.of("roads.ae"))));
    context.finishTool(
        "road",
        new Viewport.Finished(
            List.of(new Workspace.Point(0, 0, -8), new Workspace.Point(0, 0, 8)),
            context.selection().current(),
            after,
            Optional.of(new Viewport.DesignText("roads.ae", text))));
  }

  @Test
  void offersTheCommandsAndRunsTheSelectedKitAndSolvers() throws Exception {
    onUi(() -> {
      assertEquals(
          List.of(
              "junction",
              "interchange",
              "detach-ramp",
              "street-grid",
              "type",
              "take-out",
              "kit",
              "solve",
              "road-profile",
              "route-profile",
              "solve-stale"),
          context.actions().stream().map(Contributions.Action::id).toList());
      assertTrue(context.actionUnavailableReason("solve").isPresent());
      assertTrue(context.actionUnavailableReason("route-profile").isPresent());
      assertTrue(context.pictures("road", "type"));
      assertTrue(context.pictures("route", "type"));
      assertFalse(context.pictures("route", "avoid"));
      var box = context.shapeTools().getFirst();
      assertEquals("avoid-box", box.id());
      assertEquals("avoid", box.member());
      assertEquals(Set.of("route"), box.elementKinds());
      assertEquals(4, context.picture("market").orElseThrow().strokes().size());
      assertTrue(context.runAction("solve-stale").isEmpty());
      assertEquals(1, context.outOfDateSolves());
    });
    onUi(() -> context.setDataFile("lane", "kit", "roadways:kits/plain.aekit"));
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      assertTrue(context.runAction("kit").isEmpty());
      assertEquals(
          List.of(new FakeStudioContext.KitAction("kit.open", "roadways:kits/plain.aekit")),
          context.kitActionRuns());
      assertTrue(context.runAction("type").isEmpty());
      assertTrue(context.runAction("solve").isEmpty());
      assertTrue(context.actionUnavailableReason("solve").isPresent());
      assertTrue(context.actionFailures().isEmpty());
    });
  }

  @Test
  void discoversDesignsAndRejectsOccupiedCopyNamesAcrossKinds() throws Exception {
    String library = ".ae/libraries/" + "b".repeat(64);
    var files =
        new FakeStudioContext(
            "dark",
            Map.of(
                "ae.lock",
                "{\"libraries\":{\"shared\":\"sha256:" + "b".repeat(64) + "\"}}",
                "site.ae",
                TYPE.replace("market", "reserved"),
                "data/ignored.ae",
                TYPE.replace("market", "data_file"),
                ".hidden/ignored.ae",
                TYPE.replace("market", "hidden"),
                ".types.ae",
                TYPE.replace("market", "dot_file"),
                "district/site.ae",
                TYPE.replace("market", "district_type"),
                "district/data/.types.ae",
                TYPE.replace("market", "nested_type"),
                "folder.ae/more.ae",
                "road market_copy_2 {}",
                "local.ae",
                TYPE.replace("market", "market_copy"),
                library + "/site.ae",
                TYPE + "\nbridge market_copy_3 {}"));
    try {
      var types = readCatalog(files, null);
      assertEquals(
          List.of("dot_file", "nested_type", "district_type", "market_copy", "market"),
          types.names());
      assertEquals("market_copy_4", types.copyName("market"));
      onUi(() -> {
        var road =
            new RoadSelection(
                "lane",
                "roads.ae",
                ROAD,
                Design.blocks(ROAD).getFirst().fields().get("type"),
                types.source("market"),
                null,
                Workspace.SolveState.ABSENT,
                null,
                null,
                List.of());
        var editor = new TypeEditor(context, road, types, () -> {});
        var name = descendants(editor, JTextField.class).getFirst();
        assertEquals("market_copy_4", name.getText());
        var button =
            descendants(editor, AbstractButton.class).stream()
                .filter(b -> "Copy type".equals(b.getText()))
                .findFirst()
                .orElseThrow();
        for (String occupied : List.of("market_copy", "market_copy_2", "market_copy_3")) {
          name.setText(occupied);
          button.doClick(0);
          assertTrue(context.proposedChanges().isEmpty());
        }
        name.setText("market_copy_4");
        button.doClick(0);
        assertEquals(1, context.proposedChanges().size());
      });
    } finally {
      onUi(files::close);
    }
  }

  /// Read the catalog through the testkit's background service, with optional host directory rules.
  private static RoadTypes readCatalog(FakeStudioContext context, StrictSite strict)
      throws Exception {
    var catalog = new AtomicReference<RoadTypes>();
    onUi(() -> {
      SiteFiles files = strict == null ? context.siteFiles() : strict.wrap(context.siteFiles());
      context
          .background()
          .submit(
              () -> RoadTypes.read(files),
              catalog::set,
              failure -> {
                throw new AssertionError(failure);
              });
    });
    context.runBackgroundTasks();
    return catalog.get();
  }

  @Test
  void ignoresRepeatedAndOutOfDirectoryEntriesFromLinkedDirectories() throws Exception {
    String library = ".ae/libraries/" + "a".repeat(64);
    var site =
        new StrictSite(
            Map.of(
                "",
                List.of(".ae", "ae.lock", "district.ae", "district.ae"),
                "district.ae",
                List.of("district.ae/again.ae", "district.ae/valid.ae"),
                "district.ae/again.ae",
                List.of("district.ae/again.ae", "outside.ae"),
                ".ae",
                List.of(".ae/libraries"),
                ".ae/libraries",
                List.of(library),
                library,
                List.of("a.ae", library + "/shared.ae")),
            Map.of());
    var files =
        new FakeStudioContext(
            "dark",
            Map.of(
                "ae.lock",
                "{\"libraries\":{\"shared\":\"sha256:" + "a".repeat(64) + "\"}}",
                "district.ae/valid.ae",
                TYPE,
                "outside.ae",
                TYPE.replace("market", "outside"),
                "a.ae",
                TYPE.replace("market", "wrong"),
                library + "/shared.ae",
                TYPE.replace("market", "shared")));
    try {
      assertEquals(List.of("market", "shared"), readCatalog(files, site).names());
      assertEquals(
          List.of("", "district.ae", "district.ae/again.ae", ".ae", ".ae/libraries", library),
          site.listed());
    } finally {
      onUi(files::close);
    }
  }

  @Test
  void readsEffectiveNestedDesignsWithoutListingFilesOrAmbiguousFailures() throws Exception {
    String library = ".ae/libraries/" + "a".repeat(64);
    var site =
        new StrictSite(
            Map.of(
                "",
                List.of(
                    ".ae",
                    ".hidden.ae",
                    "ae.lock",
                    "alias.ae",
                    "bad.ae",
                    "data",
                    "district",
                    "empty",
                    "notes",
                    "site.ae",
                    "unreadable"),
                "district",
                List.of("district/.types.ae", "district/large", "district/site.ae"),
                ".ae",
                List.of(".ae/libraries"),
                ".ae/libraries",
                List.of(library, ".ae/libraries/" + "b".repeat(64)),
                library,
                List.of(library + "/bad.ae", library + "/notes", library + "/roads.ae")),
            Map.of(
                "alias.ae",
                new IllegalArgumentException("A design file is required."),
                "bad.ae",
                new MalformedInputException(1),
                "unreadable",
                new IOException("Unreadable"),
                "district/large",
                new AccessDeniedException("district/large"),
                library + "/bad.ae",
                new IOException("Unreadable design"),
                library + "/notes",
                new IOException("The file exceeds the byte limit.")));
    onUi(() -> context.setDesignBuffer("district/.types.ae", TYPE.replace("market", "draft")));
    var types = readCatalog(context, site);
    assertTrue(types.incompleteCarriers());
    assertEquals(List.of("draft", "market"), types.names());
    assertFalse(types.completeRoads());
    assertTrue(types.source("market").shipped());
    assertEquals(List.of("", "district", ".ae", ".ae/libraries", library), site.listed());
  }

  @Test
  void recognizesWorldFileLimitsWithoutListingOrdinaryFiles() throws Exception {
    String library = ".ae/libraries/" + "a".repeat(64);
    String manifest = library + "/library.json";
    var site =
        new StrictSite(
            Map.of(
                "",
                List.of(".ae", "ae.lock"),
                ".ae",
                List.of(".ae/libraries"),
                ".ae/libraries",
                List.of(library),
                library,
                List.of(library + "/roads.ae", manifest)),
            Map.of(manifest, new IOException(manifest + " exceeds the byte limit.")));
    assertTrue(readCatalog(context, site).complete());
    assertEquals(List.of("", ".ae", ".ae/libraries", library), site.listed());
  }

  @ParameterizedTest
  @ValueSource(strings = {".ae", ".ae/libraries", ".ae/libraries/hash"})
  void stopsBeforeListingAFileOnTheLockedLibraryPath(String blocked) throws Exception {
    String library = ".ae/libraries/" + "a".repeat(64);
    String file = blocked.replace(".ae/libraries/hash", library);
    var path = List.of("", ".ae", ".ae/libraries", library);
    var directories = new java.util.HashMap<String, List<String>>();
    directories.put("", List.of(".ae", "ae.lock"));
    if (!file.equals(".ae")) directories.put(".ae", List.of(".ae/libraries"));
    if (file.equals(library)) directories.put(".ae/libraries", List.of(library));
    var site =
        new StrictSite(
            directories, Map.of(file, new IOException("The file exceeds the byte limit.")));
    assertTrue(readCatalog(context, site).names().isEmpty());
    assertEquals(path.subList(0, path.indexOf(file)), site.listed());
  }

  @Test
  void skipsLibraryAliasesOutsideTheListedParentWithoutGuessingPaths() throws Exception {
    var site =
        new StrictSite(
            Map.of(
                "", List.of(".ae", "ae.lock"),
                ".ae", List.of(".ae/libraries"),
                ".ae/libraries", List.of("different-folder")),
            Map.of());
    assertTrue(readCatalog(context, site).names().isEmpty());
    assertEquals(List.of("", ".ae", ".ae/libraries"), site.listed());
  }

  @Test
  void reviewsDraftAgainstMovedOffsetsInTheSameDesignFile() throws Exception {
    String road = ROAD.replace("market", "local");
    String type = TYPE.replace("market", "local");
    onUi(() -> {
      context.setDesignBuffer("local.ae", "");
      context.setDesignBuffer("roads.ae", road + type);
    });
    select(Workspace.SolveState.ABSENT);
    String draft = startDraft();
    String latest = "# Moved both blocks\n" + road.replace("width = 3", "width = 5") + type;
    onUi(() -> context.setDesignBuffer("roads.ae", latest));
    settle();
    onUi(() -> {
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      assertEquals(draft, descendants(editor, JTextArea.class).getFirst().getText());
      click(editor, "Review changes");
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals(latest, change.expectedText());
      assertEquals(latest.replace(type.strip(), draft), change.text());
      var choices = descendants(editor, JComboBox.class).getFirst();
      choices.setSelectedItem("market");
      click(editor, "Use type");
      var assignment =
          (ProposedEdits.Replace) context.proposedChanges().getLast().changes().getFirst();
      assertEquals(latest, assignment.expectedText());
      assertEquals(latest.replace("type = local", "type = market"), assignment.text());
    });
  }

  @Test
  void preservesTheSeparateTypeDraftAndBlocksConflictingEdits() throws Exception {
    String road = ROAD.replace("market", "local");
    String type = TYPE.replace("market", "local");
    onUi(() -> context.setDesignBuffer("roads.ae", road));
    select(Workspace.SolveState.ABSENT);
    String draft = startDraft();
    String latest = "# New header\n" + type;
    onUi(() -> {
      context.setDesignBuffer("roads.ae", road.replace("width = 3", "width = 5"));
      context.setDesignBuffer("local.ae", latest);
    });
    settle();
    onUi(() -> {
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      assertEquals(draft, descendants(editor, JTextArea.class).getFirst().getText());
      click(editor, "Review changes");
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals("local.ae", change.file());
      assertEquals(latest, change.expectedText());
      assertEquals(latest.replace(type.strip(), draft), change.text());
    });
    for (String changed : List.of(type.replace("4", "8"), type.replace("local", "renamed"))) {
      onUi(() -> context.setDesignBuffer("local.ae", changed));
      settle();
      assertDraftBlocked(draft);
    }
    onUi(() -> context.setDesignBuffer("roads.ae", ROAD));
    settle();
    assertDraftBlocked(draft);
    onUi(() -> {
      context.setDesignBuffer("local.ae", type);
      context.setDesignBuffer("roads.ae", road);
    });
    settle();
    onUi(() -> {
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      assertEquals(draft, descendants(editor, JTextArea.class).getFirst().getText());
      click(editor, "Review changes");
      assertEquals(2, context.proposedChanges().size());
    });
  }

  private String startDraft() throws Exception {
    String draft =
        TYPE.replace("market", "local").replace("min_radius = 4", "min_radius = 6").strip();
    onUi(() -> {
      assertTrue(context.runAction("type").isEmpty());
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      descendants(editor, JTextArea.class).getFirst().setText(draft);
    });
    return draft;
  }

  private void assertDraftBlocked(String draft) throws Exception {
    onUi(() -> {
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      var areas = descendants(editor, JTextArea.class);
      assertEquals(draft, areas.getFirst().getText());
      assertTrue(areas.getLast().getText().contains("Copy your draft"));
      assertFalse(descendants(editor, JComboBox.class).getFirst().isEnabled());
      click(editor, "Review changes");
      click(editor, "Use type");
      assertEquals(1, context.proposedChanges().size());
    });
  }

  static void click(TypeEditor editor, String label) {
    descendants(editor, AbstractButton.class).stream()
        .filter(button -> label.equals(button.getText()))
        .findFirst()
        .orElseThrow()
        .doClick(0);
  }

  @Test
  void keepsSolveAndTheStopReasonWhileRepairingAJunctionPoint() throws Exception {
    String junction = "junction gate { roads = [lane] at = [20, 65] type = plaza }";
    var gate = new Workspace.Element("gate", Optional.of("roads.ae"));
    String reason = "The junction needs three coordinates.";
    onUi(() -> {
      context.setDesignBuffer("roads.ae", ROAD + junction);
      context.select(new Workspace.Selected(List.of(gate)));
    });
    settle();
    onUi(() -> {
      context.setFindings(
          List.of(new Workspace.Finding("point", "error", reason, "gate", Optional.empty())));
      var lines = descendants(inspector, JTextArea.class).stream().map(JTextArea::getText).toList();
      assertTrue(lines.contains("Junction · plaza"));
      assertTrue(lines.contains("Check the meeting point. Set at to [X, Y, Z]."));
      assertTrue(lines.contains(reason));
      assertFalse(lines.stream().anyMatch(text -> text.startsWith("Arms")));
      assertTrue(context.actionUnavailableReason("solve").isEmpty());
      assertTrue(context.runAction("solve").isEmpty());
    });
  }

  @Test
  void recoversAfterMalformedRoadAndTypeValuesWithoutReselecting() throws Exception {
    String road = ROAD.replace("market", "local");
    String type = TYPE.replace("market", "local");
    onUi(() -> context.setDesignBuffer("roads.ae", road));
    select(Workspace.SolveState.ABSENT);
    for (String member : List.of("max_grade", "min_radius", "width", "type")) {
      String malformed =
          member.equals("width") || member.equals("type")
              ? road.replaceFirst(member + " = [^\\n]+", member + " = []")
              : road.replace("width = 3", "width = 3\n  " + member + " = []");
      changeAndCheck("roads.ae", malformed, "Check", !member.equals("type"));
      changeAndCheck("roads.ae", road, "Maximum grade 1/6", true);
    }
    for (String member : List.of("max_grade", "min_radius")) {
      String malformed = type.replace("min_radius = 4", member + " = []");
      changeAndCheck("local.ae", malformed, "Check minimum radius", true);
      changeAndCheck("local.ae", type, "Minimum radius 4", true);
    }
    changeAndCheck("local.ae", type.replace("at = 1/2", "at = /"), "Check the road width", true);
    changeAndCheck("local.ae", type, "Minimum radius 4", true);
    onUi(() -> {
      assertTrue(context.runAction("type").isEmpty());
      assertTrue(context.runAction("solve").isEmpty());
      assertTrue(context.actionFailures().isEmpty());
    });
  }

  private void changeAndCheck(String file, String text, String expected, boolean canOpenType)
      throws Exception {
    onUi(() -> context.setDesignBuffer(file, text));
    settle();
    onUi(() -> {
      assertTrue(
          descendants(inspector, JTextArea.class).stream()
              .anyMatch(area -> area.getText().contains(expected)));
      assertEquals(canOpenType, context.actionUnavailableReason("type").isEmpty());
      assertTrue(context.actionUnavailableReason("solve").isEmpty());
      assertTrue(context.actionUnavailableReason("solve-stale").isEmpty());
    });
  }

  @Test
  void distinguishesInactiveAndDetachedInspectorPanes() throws Exception {
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      var tabs = new JTabbedPane();
      var dock = new JPanel();
      dock.add(inspector);
      tabs.addTab("Inspector", dock);
      tabs.addTab("Site", new JPanel());
      assertTrue(RoadInspector.mounted(inspector, true));
      tabs.setSelectedIndex(1);
      assertFalse(RoadInspector.mounted(inspector, true));
      assertTrue(
          context.actionUnavailableReason("type").orElseThrow().contains("Open the Inspector"));
      tabs.setSelectedIndex(0);
      tabs.remove(dock);
      assertTrue(dock.isVisible());
      assertFalse(RoadInspector.mounted(inspector, false));
      tabs.addTab("Inspector", dock);
      tabs.setSelectedComponent(dock);
      assertTrue(context.actionUnavailableReason("type").isEmpty());
    });
  }

  @Test
  void keepsTheLockedTypeAndPictureOverADuplicateSiteDefinition() throws Exception {
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      assertTrue(context.runAction("type").isEmpty());
      context.setDesignBuffer("local.ae", "road_type market {}");
    });
    settle();
    onUi(() -> {
      assertEquals(4, context.picture("market").orElseThrow().strokes().size());
      assertFalse(descendants(inspector, TypeEditor.class).isEmpty());
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      assertFalse(descendants(editor, JTextArea.class).getFirst().isEditable());
      assertEquals("market_copy", descendants(editor, JTextField.class).getFirst().getText());
    });
  }

  @Test
  void updatesAnOpenTypeEditorForHighContrastAndKeepsTheDraft() throws Exception {
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      context.useTheme("light");
      assertTrue(context.runAction("type").isEmpty());
      var editor = descendants(inspector, TypeEditor.class).getFirst();
      var areas = descendants(editor, JTextArea.class);
      var name = descendants(editor, JTextField.class).getFirst();
      var choices = descendants(editor, JComboBox.class).getFirst();
      name.setText("market_draft");
      choices.setSelectedItem("local");
      context.useTheme("hc");
      var tokens = context.tokens();
      assertEquals("market_draft", name.getText());
      assertEquals("local", choices.getSelectedItem());
      assertEquals(tokens.color("surface-editor"), areas.getFirst().getBackground());
      assertEquals(tokens.color("text-primary"), areas.getFirst().getForeground());
      assertEquals(tokens.type("code-small"), areas.getFirst().getFont());
      assertEquals(tokens.color("text-secondary"), areas.getLast().getForeground());
      assertEquals(tokens.color("surface-editor"), name.getBackground());
      assertEquals(tokens.color("text-primary"), name.getForeground());
      assertEquals(tokens.color("surface-editor"), choices.getBackground());
      assertEquals(tokens.color("text-primary"), choices.getForeground());
    });
  }

  @Test
  void refreshesTheOpenChooserAndRejectsRemovedTypes() throws Exception {
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      assertTrue(context.runAction("type").isEmpty());
      var choices = descendants(inspector, JComboBox.class).getFirst();
      var use =
          descendants(inspector, AbstractButton.class).stream()
              .filter(button -> "Use type".equals(button.getText()))
              .findFirst()
              .orElseThrow();
      choices.setSelectedItem("local");
      assertTrue(use.isEnabled());
      context.setDesignBuffer(
          "local.ae", TYPE.replace("market", "other") + TYPE.replace("market", "local"));
      assertFalse(use.isEnabled());
      use.doClick(0);
      assertTrue(context.proposedChanges().isEmpty());
    });
    settle();
    onUi(() -> {
      var choices = descendants(inspector, JComboBox.class).getFirst();
      assertEquals("local", choices.getSelectedItem());
      assertEquals(3, choices.getItemCount());
      context.setDesignBuffer("local.ae", TYPE.replace("market", "other"));
    });
    settle();
    onUi(() -> {
      var choices = descendants(inspector, JComboBox.class).getFirst();
      var use =
          descendants(inspector, AbstractButton.class).stream()
              .filter(button -> "Use type".equals(button.getText()))
              .findFirst()
              .orElseThrow();
      assertEquals(2, choices.getItemCount());
      assertEquals("market", choices.getSelectedItem());
      assertFalse(use.isEnabled());
      choices.setSelectedItem("local");
      use.doClick(0);
      assertTrue(context.proposedChanges().isEmpty());
      choices.setSelectedItem("other");
      use.doClick(0);
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertTrue(change.text().contains("type = other # market"));
    });
  }

  @Test
  void copiesALockedTypeAndReassignsOnlyTheSelectedRoad() throws Exception {
    select(Workspace.SolveState.ABSENT);
    onUi(() -> {
      var road =
          new RoadSelection(
              "lane",
              "roads.ae",
              ROAD,
              Design.blocks(ROAD).getFirst().fields().get("type"),
              new RoadTypes.Source("library", TYPE, Design.blocks(TYPE).getFirst(), true),
              null,
              Workspace.SolveState.ABSENT,
              null,
              null,
              List.of());
      var editor = new TypeEditor(context, road, new RoadTypes(), () -> {});
      var fields = descendants(editor, JTextArea.class);
      assertFalse(fields.getFirst().isEditable());
      descendants(editor, AbstractButton.class).stream()
          .filter(b -> "Copy type".equals(b.getText()))
          .findFirst()
          .orElseThrow()
          .doClick(0);
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals(ROAD, change.expectedText());
      assertTrue(change.text().contains("type = market_copy # market"));
      assertTrue(change.text().contains("road_type market_copy {"));
    });
  }

  @Test
  void keepsTheRoadEditableWhenTheEnvelopeContainsADamagedDetail() throws Exception {
    byte[] file = solvedFile();
    file[file.length - 1] ^= 1;
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", file));
    for (var state : List.of(Workspace.SolveState.CURRENT, Workspace.SolveState.STALE)) {
      select(state);
      onUi(() -> {
        assertTrue(context.actionUnavailableReason("type").isEmpty());
        assertTrue(context.actionUnavailableReason("solve").isEmpty());
        var lines =
            descendants(inspector, JTextArea.class).stream().map(JTextArea::getText).toList();
        assertTrue(lines.stream().anyMatch(text -> text.contains("damaged or unreadable")));
        assertFalse(
            lines.stream()
                .anyMatch(text -> text.contains("Length") || text.contains("Steepest climb")));
      });
    }
  }

  private static byte[] fixtureDetail(String directory) throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures", directory, "detail.hex"));
    return HexFormat.of().parseHex(hex.replaceAll("\\s+", ""));
  }

  private static byte[] solvedFile() throws IOException {
    return envelope(fixtureDetail("v1"));
  }

  static byte[] envelope(byte[] detail) {
    byte[] context =
        "{\"bounds\":[[0,0,0],[1,1,1]],\"groups\":[],\"member\":\"detail\",\"protections\":[]}"
            .getBytes(java.nio.charset.StandardCharsets.US_ASCII);
    var file = ByteBuffer.allocate(13 + context.length + detail.length);
    file.put("AEJOBDAT".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    file.put((byte) 1).putInt(context.length).put(context).put(detail);
    return file.array();
  }

  private static final String ROUTE =
      """
      route ridge {
        through = [[-64, 64, -80], [72, 70, 0]]
        width = 7
        type = std_lane
        choice = follow_ground
        avoid = [{ box = { min = [0, 0, 0] max = [1, 1, 1] } }]
        start_road = lane
      }
      """;

  private void selectRoute(String design, Workspace.SolveState state, byte[] solution)
      throws Exception {
    var element = new Workspace.Element("ridge", Optional.of("roads.ae"), Map.of("solved", state));
    onUi(() -> {
      context.setDesignBuffer("roads.ae", design);
      context.setBinaryFile("data/solved/ridge.solved", solution);
      context.select(new Workspace.Selected(List.of(element)));
    });
    settle();
  }

  private List<String> routeLines() {
    return descendants(routeInspector, JTextArea.class).stream().map(JTextArea::getText).toList();
  }

  private static byte[] plan(String name) throws IOException {
    String hex = Files.readString(Path.of("../docs/fixtures/v1/" + name + ".plan.hex"));
    return envelope(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
  }

  @Test
  void offersOnlyRoadTypesAndReassignsTheSelectedRoute() throws Exception {
    String design = ROUTE.replace("std_lane", "market");
    selectRoute(design, Workspace.SolveState.ABSENT, new byte[0]);
    onUi(() -> {
      assertTrue(context.runAction("type").isEmpty());
      var editor = descendants(routeInspector, TypeEditor.class).getFirst();
      var choices = descendants(editor, JComboBox.class).getFirst();
      assertEquals(2, choices.getItemCount());
      choices.setSelectedItem("local");
      click(editor, "Use type");
      var proposal = context.proposedChanges().getFirst();
      var change = (ProposedEdits.Replace) proposal.changes().getFirst();
      assertEquals(design, change.expectedText());
      assertEquals(design.replace("type = market", "type = local"), change.text());
    });
  }

  @Test
  void cancelsAnActiveRouteSearchWithoutPublishingAStopOrAPlan() throws Exception {
    selectRoute(ROUTE, Workspace.SolveState.ABSENT, new byte[0]);
    onUi(() -> {
      assertTrue(context.runAction("solve").isEmpty());
      assertTrue(routeLines().contains("Test job started"));
      var cancel = descendants(routeInspector, AbstractButton.class).getFirst();
      assertEquals("Cancel search", cancel.getText());
      cancel.doClick();
    });
    settle();
    onUi(() -> {
      assertTrue(routeLines().contains("No saved line"));
      assertFalse(routeLines().stream().anyMatch(text -> text.contains("Search stopped")));
      assertTrue(descendants(routeInspector, AbstractButton.class).isEmpty());
      assertTrue(context.actionUnavailableReason("solve").isEmpty());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void showsOnlyExactPointsOnTheAcceptedRouteAndKeepsRoadActionsSeparate() throws Exception {
    var file = plan("route-editable");
    selectRoute(ROUTE, Workspace.SolveState.CURRENT, file);
    onUi(() -> {
      assertTrue(routeInspector.isVisible());
      assertFalse(inspector.isVisible());
      assertTrue(context.actionUnavailableReason("type").isPresent());
      assertTrue(context.actionUnavailableReason("kit").isPresent());
      assertTrue(context.actionUnavailableReason("solve").isEmpty());
      var rows = routeLines();
      assertTrue(rows.contains("Preferred line · Follow the ground"));
      assertTrue(rows.contains("2 exact points · Avoid 1 box"));
      assertTrue(rows.contains("Start road · lane"));
      assertTrue(rows.contains("Saved line"));
      assertTrue(rows.contains("Point 1 · (-64, 64, -80)"));
      assertTrue(rows.contains("Corner 2 · (0, 64, -80) · Radius 16"));
      assertTrue(rows.contains("Point 2 · (72, 70, 0)"));
      assertFalse(rows.stream().anyMatch(text -> text.contains("steepest grade")));
    });

    String edited =
        ROUTE
            .replace("[72, 70, 0]", "[0, 64, -80], [72, 70, 0]")
            .replace("follow_ground", "favor_shorter");
    selectRoute(edited, Workspace.SolveState.STALE, file);
    onUi(() -> {
      var rows = routeLines();
      assertTrue(rows.contains("Preferred line · Favor a shorter road"));
      assertTrue(rows.contains("Previous line · Solve again to update it"));
      assertTrue(rows.contains("Points on the previous line · 1, 3"));
      assertTrue(rows.contains("Corner 2 · (0, 64, -80) · Radius 16"));
      assertTrue(rows.contains("Point 3 · (72, 70, 0)"));
      assertFalse(rows.stream().anyMatch(text -> text.contains("Point 2")));
    });
    select(Workspace.SolveState.ABSENT);
    onUi(() -> assertFalse(routeInspector.isVisible()));
  }

  @Test
  void checksTheWalkEvenWithARepairedChecksumAndKeepsEarlierPointsSeparate() throws Exception {
    var hex = Files.readString(Path.of("../docs/fixtures/v2/route/trace.plan.hex"));
    var payload = HexFormat.of().parseHex(hex.replaceAll("\\s+", ""));
    String source =
        "route ridge { type = std_lane width = 7 through = [[0, 65, 0], [1, 65, 0], [2, 65, 0]] }";
    var file = envelope(payload);
    var plan = RoutePlan.fromFile(file, "ridge");
    assertEquals(List.of(0, 1, 2), plan.trace().held());
    assertThrows(IllegalArgumentException.class, () -> RoutePlan.fromFile(file, "other"));
    selectRoute(source, Workspace.SolveState.CURRENT, file);
    onUi(() -> {
      assertTrue(routeLines().contains("Saved line"));
      var drawing = context.readOverlay("saved-plan");
      assertEquals("Saved route · 2 blocks", drawing.caption());
      assertEquals(8, drawing.primitives().size());
    });
    selectRoute(source.replace("[1, 65, 0], ", ""), Workspace.SolveState.CURRENT, file);
    onUi(() -> {
      assertTrue(routeLines().contains("Previous line · Solve again to update it"));
      assertTrue(context.readOverlay("saved-plan").caption().startsWith("Stale route"));
    });

    for (var entry :
        Map.of(
                5, 2, 245, 8193, 249, -1, 269, 9, 277, 67, 281, 2048, 285, 64, 309, 65, 317, 0, 321,
                1)
            .entrySet()) {
      var damaged = ByteBuffer.wrap(payload.clone());
      damaged.putInt(entry.getKey(), entry.getValue());
      var checksum = new CRC32();
      checksum.update(damaged.array(), 0, damaged.capacity() - 4);
      damaged.putInt(damaged.capacity() - 4, (int) checksum.getValue());
      var broken = envelope(damaged.array());
      assertThrows(IllegalArgumentException.class, () -> RoutePlan.fromFile(broken, "ridge"));
      selectRoute(source, Workspace.SolveState.STALE, broken);
      onUi(() ->
          assertTrue(
              routeLines().stream().anyMatch(text -> text.contains("damaged or unreadable"))));
    }
  }

  @Test
  void hidesUnsupportedAndDamagedPlansAndMarksTheEarlierRevisionAsPrevious() throws Exception {
    selectRoute(ROUTE, Workspace.SolveState.CURRENT, plan("route"));
    onUi(() -> {
      assertTrue(routeLines().contains("Previous line · Solve again to update it"));
      assertTrue(context.readOverlay("saved-plan").caption().startsWith("Stale route"));
    });
    var bytes = plan("route-editable");
    bytes[bytes.length - 1] ^= 1;
    selectRoute(ROUTE, Workspace.SolveState.CURRENT, bytes);
    onUi(() -> {
      assertTrue(routeLines().stream().anyMatch(text -> text.contains("damaged or unreadable")));
      assertFalse(routeLines().stream().anyMatch(text -> text.contains("Point 1")));
      assertTrue(context.overlayIds().isEmpty());
    });
    selectRoute(ROUTE, Workspace.SolveState.ABSENT, plan("route-editable"));
    onUi(() -> {
      assertTrue(routeLines().contains("No saved line"));
      assertTrue(context.overlayIds().isEmpty());
    });
  }

  @Test
  void readsTheAcceptedStations() throws Exception {
    byte[] file = solvedFile();
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", file));
    select(Workspace.SolveState.CURRENT);
    var saved = RoadDetail.fromFile(file, "lane");
    assertEquals(List.of(0, 1), saved.stations().stream().map(s -> s.x()).toList());
    assertEquals(0, saved.stations().getFirst().ground());
    assertEquals(
        new RoadMeasurements("none", "0/1"),
        RoadMeasurements.of(Design.blocks(ROAD).getFirst().fields(), saved).orElseThrow());
  }

  @Test
  void readsOnlyTheSelectedDesignAndDetailAcrossTwoHundredRoads() throws Exception {
    var files = new java.util.LinkedHashMap<String, String>();
    for (int i = 0; i < 200; i++) {
      String name = "r%03d".formatted(i);
      files.put(name + ".ae", ROAD.replace("lane", name));
    }
    var site = new StrictSite(Map.of("", List.copyOf(files.keySet())), Map.of());
    var network = new FakeStudioContext("dark", files);
    var roads = new RoadwaysStudio();
    byte[] fixture = fixtureDetail("v2/road");
    try {
      onUi(() -> roads.start(site.wrap(network)));
      network.runBackgroundTasks();
      int initialReads = site.reads().size();
      var expected = new ArrayList<String>();
      for (int i = 0; i < 200; i++) {
        String name = "r%03d".formatted(i);
        String detail = "data/solved/" + name + ".detail";
        String file = name + ".ae";
        var element =
            new Workspace.Element(
                name, Optional.of(file), Map.of("detail", Workspace.SolveState.CURRENT));
        System.arraycopy(
            name.getBytes(java.nio.charset.StandardCharsets.US_ASCII), 0, fixture, 15, 4);
        onUi(() -> {
          network.setBinaryFile(detail, checkedFile(fixture));
          network.select(new Workspace.Selected(List.of(element)));
          if (!expected.isEmpty()) {
            assertEquals(List.of("road-section"), network.profileIds());
            assertTrue(network.readProfile("road-section").lines().isEmpty());
          }
        });
        network.runBackgroundTasks();
        onUi(() -> assertEquals(Optional.of(name), network.readProfile("road-section").element()));
        expected.add(file);
        expected.add(detail);
      }
      assertEquals(List.of(""), site.listed());
      assertEquals(expected, site.reads().subList(initialReads, site.reads().size()));
      onUi(() -> {
        network.select(new Workspace.Selected(List.of()));
        assertTrue(network.profileIds().isEmpty());
      });
    } finally {
      onUi(() -> {
        roads.close();
        network.close();
      });
    }
  }

  @Test
  void aNewerDesignSupersedesThePendingWalkEvenForTheSameSelection() throws Exception {
    byte[] saved = solvedBend(0);
    var element =
        new Workspace.Element(
            "lane", Optional.of("roads.ae"), Map.of("detail", Workspace.SolveState.STALE));
    onUi(() -> {
      context.setBinaryFile("data/solved/lane.detail", saved);
      context.select(new Workspace.Selected(List.of(element)));
      context.setDesignBuffer("roads.ae", ROAD.replace("width = 3", "width = 5"));
    });
    // Let the catalog finish, then supersede its pending selection with the next buffer.
    context.runBackgroundTasks();
    onUi(() -> {
      assertNoRoadProfile();
      context.setDesignBuffer("roads.ae", ROAD.replace("width = 3", "width = 7"));
      context.setBinaryFile("data/solved/lane.detail", new byte[9]);
    });
    settle();
    onUi(() -> {
      assertNoRoadProfile();
      assertTrue(inspectorLines().contains("market · 7 blocks wide"));
    });
  }

  @Test
  void picksTheSavedWalkAndIgnoresSupersededMarks() throws Exception {
    byte[] bend = solvedBend(0);
    onUi(() -> {
      context.setDesignBuffer("roads.ae", ROAD.replace("[1, 0, 0]", "[12, 0, 0], [12, 0, 12]"));
      context.setBinaryFile("data/solved/lane.detail", bend);
    });
    select(Workspace.SolveState.CURRENT);
    var old = new AtomicReference<Viewport.Pickable>();
    var oldMarker = new AtomicReference<ProfileSource.Marker>();
    onUi(() -> {
      assertEquals(List.of("road-center", "road-hanging"), context.overlayIds());
      assertEquals(List.of("road-section"), context.profileIds());
      assertEquals(Optional.of("lane"), context.readProfile("road-section").element());
      assertTrue(context.runAction("road-profile").isEmpty());
      assertEquals(1, context.profileRequests());
      context.pickProfileDistance(10.6);
      assertEquals(new Workspace.Point(10.5, 0.5, 1.5), context.camera().current().target());
      context.pickOverlayItem("road-center", "Corner 2 · S12");
      assertEquals(new Workspace.Point(11.5, 0.5, 1.5), context.camera().current().target());
      old.set((Viewport.Pickable) context.readOverlay("road-center").primitives().getLast());
      oldMarker.set(context.readProfile("road-section").markers().getLast());
      assertEquals(12, context.readProfile("road-section").selectedAt().orElseThrow());
      context.setDesignBuffer("roads.ae", ROAD.replace("[1, 0, 0]", "[60, 0, 0]"));
      assertTrue(context.overlayIds().isEmpty());
      assertEquals(List.of("road-section"), context.profileIds());
      assertTrue(context.readProfile("road-section").lines().isEmpty());
      assertTrue(context.readProfile("road-section").selectedAt().isEmpty());
      sources.getFirst().picked(new ProfileSource.Pick(24, Optional.empty()));
      old.get().picked().run();
      assertEquals(new Workspace.Point(11.5, 0.5, 1.5), context.camera().current().target());
    });
    select(Workspace.SolveState.STALE);
    onUi(() -> {
      var profile = context.readProfile("road-section");
      assertTrue(profile.selectedAt().isEmpty());
      assertEquals("Stale deck", profile.lines().getFirst().label());
      assertEquals(1, sources.size());
      assertEquals("Stale road", context.readOverlay("road-center").caption());
      var previous = oldMarker.get();
      sources
          .getFirst()
          .picked(new ProfileSource.Pick(previous.distance(), Optional.of(previous.id())));
      assertTrue(profile.selectedAt().isEmpty());
      assertTrue(context.readProfile("road-section").selectedAt().isEmpty());
      assertEquals(new Workspace.Point(11.5, 0.5, 1.5), context.camera().current().target());
      context.pickProfileMarker("road-section", profile.markers().getLast().id());
      assertEquals(new Workspace.Point(12.5, 0.5, 12.5), context.camera().current().target());
      context.pickOverlayItem("road-center", "Stale Corner 2 · S12");
      assertEquals(new Workspace.Point(11.5, 0.5, 1.5), context.camera().current().target());
      old.get().picked().run();
      assertEquals(12, context.readProfile("road-section").selectedAt().orElseThrow());
      context.select(new Workspace.Selected(List.of()));
      assertTrue(context.profileIds().isEmpty());
      assertTrue(context.overlayIds().isEmpty());
    });
  }

  @Test
  void replacesOldGeometryAndClearsDamagedAndWithdrawnWalks() throws Exception {
    byte[] first = solvedFile();
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", first));
    select(Workspace.SolveState.STALE);
    onUi(() -> {
      var profile = context.readProfile("road-section");
      assertTrue(profile.markers().isEmpty());
      assertEquals(3, context.readOverlay("road-center").primitives().size());
      context.pickProfileDistance(1);
      assertEquals(new Workspace.Point(1.5, 0.5, 0.5), context.camera().current().target());
    });
    byte[] hanging = fixtureDetail("v2/road");
    ByteBuffer.wrap(hanging).putInt(5, 8).putInt(253, Integer.MIN_VALUE).put(257, (byte) 1);
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", checkedFile(hanging)));
    select(Workspace.SolveState.CURRENT);
    onUi(() -> {
      var profile = context.readProfile("road-section");
      assertTrue(profile.selectedAt().isEmpty());
      assertEquals("Deck", profile.lines().getFirst().label());
      assertEquals(
          List.of(new ProfileSource.Point(0.5, 0), new ProfileSource.Point(1, 0)),
          profile.lines().get(1).points());
      assertEquals("Unknown ground · Station 0", profile.markers().get(1).label());
      assertEquals(3, context.readOverlay("road-hanging").primitives().size());
      context.setBinaryFile("data/solved/lane.detail", new byte[80]);
    });
    select(Workspace.SolveState.STALE);
    onUi(this::assertNoRoadProfile);
    var removed = java.util.Arrays.copyOf(hanging, 237 + 8 + 20 + 4);
    ByteBuffer.wrap(removed).put(19, (byte) 1).putInt(237, 0).putInt(241, 0);
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", checkedFile(removed)));
    select(Workspace.SolveState.CURRENT);
    onUi(() -> {
      assertNoRoadProfile();
      assertTrue(inspectorLines().contains("The last solve removed this road."));
    });
  }

  private void assertNoRoadProfile() {
    assertTrue(context.profileIds().isEmpty());
    assertTrue(context.overlayIds().isEmpty());
    assertTrue(context.actionUnavailableReason("road-profile").isPresent());
  }

  private static byte[] checkedFile(byte[] detail) {
    var checksum = new CRC32();
    checksum.update(detail, 0, detail.length - 4);
    ByteBuffer.wrap(detail).putInt(detail.length - 4, (int) checksum.getValue());
    return envelope(detail);
  }

  @Test
  void keepsTheLastStretchesAndHidesMeasurementsUntilTheEditedRoadIsSolved() throws Exception {
    String bend =
        """
        road lane {
          line = [[0, 0, 0], [12, 0, 0], [12, 0, 12]]
          radius = [4]
          width = 3
          type = market
        }
        """;
    byte[] flat = solvedBend(0);
    onUi(() -> {
      context.setDesignBuffer("roads.ae", bend);
      context.setBinaryFile("data/solved/lane.detail", flat);
    });
    select(Workspace.SolveState.CURRENT);
    String stretch =
        "Stations 0 to 24. Stands on ground within the fill and cut limits. Ground at 0.";
    onUi(() -> {
      var lines = inspectorLines();
      assertTrue(lines.contains("Tightest curve 4 blocks · Steepest climb 0/1"));
      assertTrue(lines.contains(stretch));
      context.setDesignBuffer("roads.ae", bend.replace("[12, 0, 12]", "[12, 2, 12]"));
    });

    select(Workspace.SolveState.STALE);
    onUi(() -> {
      var lines = inspectorLines();
      assertTrue(lines.contains("Last solve, before your changes"));
      assertTrue(lines.contains("Length 24 blocks"));
      assertTrue(lines.contains(stretch));
      assertFalse(
          lines.stream()
              .anyMatch(
                  text -> text.contains("Tightest curve") || text.contains("Steepest climb")));
      assertTrue(context.runAction("solve-stale").isEmpty());
      assertEquals(1, context.outOfDateSolves());
    });

    // The testkit records the request. Supply the accepted detail and the host's new state.
    byte[] climbed = solvedBend(2);
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", climbed));
    select(Workspace.SolveState.CURRENT);
    onUi(() -> {
      var lines = inspectorLines();
      assertFalse(lines.contains("Last solve, before your changes"));
      assertTrue(lines.contains("Tightest curve 4 blocks · Steepest climb 2/12"));
      assertTrue(lines.contains(stretch));
    });
    assertTrue(context.actionFailures().isEmpty());
  }

  private List<String> inspectorLines() {
    return descendants(inspector, JTextArea.class).stream().map(JTextArea::getText).toList();
  }

  /// Keep the v2 lane header and supply the station prefix the Inspector reads for a right turn.
  static byte[] solvedBend(int rise) throws IOException {
    byte[] fixture = fixtureDetail("v2/road");
    var detail = ByteBuffer.allocate(fixture.length);
    // The lane station count starts at byte 237. Each step adds one block east or south.
    detail.put(fixture, 0, 237);
    int[] east = {
      0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 10, 11, 11, 12, 12, 12, 12, 12, 12, 12, 12, 12, 12, 12
    };
    detail.putInt(east.length);
    for (int station = 0; station < east.length; station++) {
      int x = east[station];
      int y = rise * Math.max(0, station - 12) / 12;
      detail.putInt(x).putInt(station - x).putInt(y).putInt(0).putShort((short) 0);
    }
    detail.putInt(3).putInt(0).putInt(12).putInt(24);
    // The Inspector skips the five sections after the corners.
    for (int section = 0; section < 5; section++) detail.putInt(0);
    var checksum = new CRC32();
    checksum.update(detail.array(), 0, detail.position());
    detail.putInt((int) checksum.getValue());
    return envelope(java.util.Arrays.copyOf(detail.array(), detail.position()));
  }

  @Test
  void reopensTheRoundedApproachUsingItsAcceptedCornerIndices() {
    var fields =
        Design.blocks(
                """
                road lane {
                  line = [[14, 64, 50], [50, 66, 50], [80, 66, 71]]
                  radius = [20]
                  width = 7
                  type = std_lane
                }
                """)
            .getFirst()
            .fields();
    // The real worker regression in tests/roads.py saves 88 stations and indices 0, 37, 87.
    var stations = new ArrayList<RoadDetail.Station>();
    for (int index = 0; index < 88; index++) {
      stations.add(new RoadDetail.Station(index, 64, 50, 64, 0, ""));
    }
    var detail = new RoadDetail(stations, List.of(0, 37, 87));
    assertEquals(
        new RoadMeasurements("20 blocks", "2/37"),
        RoadMeasurements.of(fields, detail).orElseThrow());
    assertTrue(RoadMeasurements.of(fields, new RoadDetail(stations, List.of())).isEmpty());
    assertTrue(RoadMeasurements.of(fields, new RoadDetail(stations, List.of(0, 87))).isEmpty());
    assertTrue(RoadMeasurements.of(fields, new RoadDetail(List.of(), List.of())).isEmpty());
  }

  @Test
  void readsEarlierSolverRevisionsAndRefusesUnknownOnes() throws Exception {
    byte[] bytes = fixtureDetail("v2/road");
    var data = ByteBuffer.wrap(bytes);
    for (int revision = 0; revision <= 13; revision++) {
      data.putInt(5, revision);
      var checksum = new CRC32();
      checksum.update(bytes, 0, bytes.length - 4);
      data.putInt(bytes.length - 4, (int) checksum.getValue());
      if (revision >= 1 && revision <= 10) {
        assertEquals(List.of(0, 1), RoadDetail.read(data.duplicate(), "lane").cornerStations());
      } else {
        org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class, () -> RoadDetail.read(data.duplicate(), "lane"));
      }
    }
  }

  @Test
  void readsVersionFourBridgeInputs() throws Exception {
    var hex = Files.readString(Path.of("../docs/fixtures/v6/road/bridge.hex"));
    var data = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    assertEquals(List.of(0, 1), RoadDetail.read(data, "lane").cornerStations());
  }

  @Test
  void readsVersionFiveCarrierInputs() throws Exception {
    var bytes = fixtureDetail("v7/road");
    assertEquals(List.of(0, 1), RoadDetail.read(ByteBuffer.wrap(bytes), "lane").cornerStations());
  }

  @Test
  void readsVersionSixAdjoiningBridges() throws Exception {
    var bytes = fixtureDetail("v8/road");
    assertEquals(List.of(0, 1), RoadDetail.read(ByteBuffer.wrap(bytes), "lane").cornerStations());
  }

  @Test
  void readsVersionThreeCornerStations() throws Exception {
    var bytes = fixtureDetail("v3/road");
    var data = ByteBuffer.wrap(bytes);
    for (int revision : List.of(10, 11, 12, 13, 14, 15, 16, 17)) {
      data.putInt(5, revision);
      var checksum = new CRC32();
      checksum.update(bytes, 0, bytes.length - 4);
      data.putInt(bytes.length - 4, (int) checksum.getValue());
      if (revision >= 11 && revision <= 16) {
        assertEquals(List.of(0, 1), RoadDetail.read(data.duplicate(), "lane").cornerStations());
      } else {
        org.junit.jupiter.api.Assertions.assertThrows(
            IllegalArgumentException.class, () -> RoadDetail.read(data.duplicate(), "lane"));
      }
    }
  }

  @Test
  void readsVersionTwoIndicesAndChecksThemBeforeMeasuring() throws Exception {
    byte[] bytes = fixtureDetail("v2/road");
    var data = ByteBuffer.wrap(bytes);
    assertEquals(List.of(0, 1), RoadDetail.read(data.duplicate(), "lane").cornerStations());
    for (int value : List.of(-1, 0, 2, Integer.MAX_VALUE)) {
      data.putInt(285, value);
      var checksum = new CRC32();
      checksum.update(bytes, 0, bytes.length - 4);
      data.putInt(bytes.length - 4, (int) checksum.getValue());
      org.junit.jupiter.api.Assertions.assertThrows(
          IllegalArgumentException.class, () -> RoadDetail.read(data.duplicate(), "lane"));
    }
  }

  static <T> List<T> descendants(Container root, Class<T> kind) {
    var found = new ArrayList<T>();
    for (Component child : root.getComponents()) {
      if (kind.isInstance(child)) found.add(kind.cast(child));
      if (child instanceof Container nested) found.addAll(descendants(nested, kind));
    }
    return found;
  }
}
