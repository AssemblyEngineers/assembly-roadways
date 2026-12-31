package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.studio.RoadwaysStudioTest.descendants;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Controls.Reference;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Use the public question, picks and Inspector against the real library and the archived AERP 1.
class InterchangeStudioTest {
  private static final String ROADS =
      """
      # Preserve the builder's work
      road route_3 { line = [[-500, 72, 0], [500, 72, 0]] width = 13 type = std_freeway }
      road mill_road { line = [[0, 64, -500], [0, 64, 500]] width = 7 type = std_lane }
      road removed { line = [[0, 64, 0], [0, 64, 500]] width = 7 type = std_lane remove = yes }
      route route_plan {}
      """;
  private static final String INTERCHANGE =
      """
      interchange valley {
        roads = [route_3, mill_road]
        at = [0, 64, 0]
        type = std_half_diamond
        ramp = std_ramp
      }
      """;
  private final RoadwaysStudio module = new RoadwaysStudio();
  private FakeStudioContext context;
  private RoadInspector roadInspector;

  @BeforeEach
  void start() throws Exception {
    String hash = "a".repeat(64);
    String library = ".ae/libraries/" + hash + "/";
    String patterns = Files.readString(Path.of("../library/interchanges.ae"));
    var example = Design.blocks(patterns).getFirst().source();
    String local = example.replace("std_diamond", "renamed").replace("first_right", "northbound");
    String custom = example.replace("std_diamond", "custom").replace("level = 0", "level = 4");
    context =
        new FakeStudioContext(
            "dark",
            Map.of(
                "roads.ae",
                ROADS,
                "local.ae",
                local + "\n" + custom + "\ninterchange_type invalid { moves = [] }",
                "ae.lock",
                "{\"libraries\":{\"roadways\":\"sha256:" + hash + "\"}}",
                library + "interchanges.ae",
                patterns,
                library + "roads.ae",
                Files.readString(Path.of("../library/roads.ae"))));
    onUi(() ->
        module.start(
            (StudioContext)
                Proxy.newProxyInstance(
                    StudioContext.class.getClassLoader(),
                    new Class<?>[] {StudioContext.class},
                    (_, method, args) -> {
                      if (method.getName().equals("inspector")) {
                        var section = (Contributions.InspectorSection) args[0];
                        var panel = section.content().get();
                        roadInspector = descendants(panel, RoadInspector.class).getFirst();
                        new JPanel().add(panel);
                      }
                      return method.invoke(context, args);
                    })));
    context.runBackgroundTasks();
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
    assertTrue(context.runAction("interchange").isEmpty());
    return context.openQuestion().orElseThrow();
  }

  private void pick(String road) {
    var button =
        descendants(context.openQuestion().orElseThrow().content(), AbstractButton.class).stream()
            .filter(b -> b.getText().equals("Pick from view"))
            .findFirst()
            .orElseThrow();
    button.doClick(0);
    assertTrue(context.pickElement(new Reference(road, "road", "", false)));
  }

  private void choose(Contributions.Question question) {
    var patterns =
        descendants(question.content(), JList.class).stream()
            .filter(
                list -> "Interchange type".equals(list.getAccessibleContext().getAccessibleName()))
            .findFirst()
            .orElseThrow();
    assertEquals(9, patterns.getModel().getSize());
    for (int i = 0; i < patterns.getModel().getSize(); i++) {
      var type = (InterchangeType) patterns.getModel().getElementAt(i);
      if (type.name().equals("std_diamond")) patterns.setSelectedIndex(i);
    }
    var ramps =
        descendants(question.content(), JComboBox.class).stream()
            .filter(combo -> "Ramp type".equals(combo.getAccessibleContext().getAccessibleName()))
            .findFirst()
            .orElseThrow();
    ramps.setSelectedItem("std_ramp");
  }

  @Test
  void picksDistinctRoadsAndReviewsTheCompleteFirstFile() throws Exception {
    onUi(() -> {
      var question = ask();
      assertTrue(question.refusal().get().isPresent());
      pick("route_3");
      var button =
          descendants(question.content(), AbstractButton.class).stream()
              .filter(b -> b.getText().equals("Pick from view"))
              .findFirst()
              .orElseThrow();
      button.doClick(0);
      for (var rejected :
          List.of(
              new Reference("route_3", "road", "", false),
              new Reference("removed", "road", "", false),
              new Reference("route_plan", "route", "", false),
              new Reference("unknown", "road", "", false),
              new Reference("mill_road", "road", "", true))) {
        assertFalse(context.pickElement(rejected));
      }
      assertTrue(context.pickElement(new Reference("mill_road", "road", "", false)));
      assertTrue(context.pendingPicks().isEmpty());
      assertTrue(question.refusal().get().isPresent());
      choose(question);
    });
    context.runBackgroundTasks();
    onUi(() -> {
      var question = context.openQuestion().orElseThrow();
      assertTrue(question.refusal().get().isEmpty(), question.refusal().get().toString());
      context.confirmQuestion();
      var proposal = context.proposedChanges().getFirst();
      assertEquals(
          List.of(
              new ProposedEdits.Replace(
                  "roads.ae",
                  ROADS,
                  ROADS
                      + "\n"
                      + """
                      interchange interchange_1 {
                        roads = [route_3, mill_road]
                        at = [0, 64, 0]
                        type = std_diamond
                        ramp = std_ramp
                        width = 7
                      }
                      """)),
          proposal.changes());
    });
  }

  @Test
  void rejectsAChangedRoadWhileTheQuestionIsOpen() throws Exception {
    onUi(() -> {
      var question = ask();
      pick("route_3");
      pick("mill_road");
      choose(question);
    });
    context.runBackgroundTasks();
    onUi(() -> {
      var question = context.openQuestion().orElseThrow();
      assertTrue(question.refusal().get().isEmpty());
      context.setDesignBuffer("roads.ae", ROADS.replace("500", "400"));
      assertTrue(question.refusal().get().isPresent());
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void matchesPicturesByDirectedTurnsIncludingTheNearSideDiamond() throws Exception {
    onUi(() -> {
      assertFalse(context.pictures("interchange", "type"));
      assertFalse(context.pictures("interchange", "ramp"));
      assertEquals(context.picture("std_diamond"), context.picture("renamed"));
      assertTrue(context.picture("std_diamond").isPresent());
      assertTrue(context.picture("custom").isEmpty());
      assertTrue(context.picture("invalid").isEmpty());
    });
  }

  private void select(String text, String name, SolveState state, String member) throws Exception {
    onUi(() -> {
      context.setDesignBuffer("roads.ae", text);
      var solved = state == null ? Map.<String, SolveState>of() : Map.of(member, state);
      context.select(
          new Workspace.Selected(
              List.of(new Workspace.Element(name, Optional.of("roads.ae"), solved))));
    });
    context.runBackgroundTasks();
    context.runBackgroundTasks();
  }

  private List<String> lines() {
    return descendants(roadInspector, JTextArea.class).stream().map(JTextArea::getText).toList();
  }

  @Test
  void detachesOnlyTheSelectedTurnAndGuardsTheWholeEffectiveFile() throws Exception {
    String design =
        ROADS
            + INTERCHANGE
            + """
            # follows = valley
            road orchard {
              line = [[1, 64, 2], [8, 64, 2]]
              radius = []
              type = std_lane
              width = 7
              follows = valley # retain this comment
              move = first_right
            }
            """;
    select(design, "orchard", SolveState.ABSENT, "detail");
    onUi(() -> {
      assertTrue(lines().contains(RampDetach.CONSEQUENCE));
      var button =
          descendants(roadInspector, AbstractButton.class).stream()
              .filter(b -> "Detach ramp".equals(b.getText()))
              .findFirst()
              .orElseThrow();
      button.doClick(0);
      var question = context.openQuestion().orElseThrow();
      assertTrue(((JTextArea) question.content()).getText().contains("keep this line"));
      context.confirmQuestion();
      var proposal = context.proposedChanges().getFirst();
      var expected = design.replace("follows = valley # retain", " # retain");
      assertEquals(
          List.of(new ProposedEdits.Replace("roads.ae", design, expected)), proposal.changes());
      assertTrue(context.runAction("detach-ramp").isEmpty());
      var next = context.openQuestion().orElseThrow();
      context.setDesignBuffer("roads.ae", design.replace("first_right", "first_left"));
      assertTrue(next.refusal().get().isPresent());
      assertEquals(1, context.proposedChanges().size());
    });
  }

  @Test
  void refusesUnverifiedAndAmbiguousLinks() throws Exception {
    String design = ROADS + INTERCHANGE + "road orchard { follows = valley move = first_right }";
    for (String invalid :
        List.of(
            design.replace("valley move", "route_plan move"),
            design.replace("first_right", "missing"),
            design.replace("move =", "remove = yes move ="),
            design + "\nroad orchard {}")) {
      select(invalid, "orchard", SolveState.ABSENT, "detail");
      onUi(() -> assertTrue(context.runAction("detach-ramp").isPresent()));
    }
  }

  @Test
  void distinguishesFormerTurnsDeletedRoadsDetachedRampsAndReplacements() throws Exception {
    String design =
        ROADS
            + INTERCHANGE
            + """
            road valley_first_left { move = first_left }
            road orchard_exit { follows = valley move = first_right }
            """;
    onUi(() -> context.setBinaryFile("data/solved/valley.solved", plan(2)));
    select(design, "valley", SolveState.CURRENT, "solved");
    onUi(() -> {
      var drawing = context.readOverlay("saved-plan");
      assertTrue(drawing.caption().startsWith("Saved interchange"));
      assertFalse(drawing.primitives().isEmpty());
      assertTrue(lines().contains("valley_first_left · Detached"));
      assertTrue(lines().contains("valley_1_right · Deleted"));
      assertTrue(lines().contains("orchard_exit · Follows this turn"));
      assertTrue(lines().contains("second_right · Former turn"));
      assertTrue(lines().contains("Tightest curve 24 blocks · Largest height change 10 blocks"));
      assertTrue(context.runAction("take-out").isPresent());
    });
    select(
        design.replace("std_half_diamond", "std_diamond"), "valley", SolveState.CURRENT, "solved");
    onUi(() -> assertTrue(lines().contains("Previous plan · Solve again to update it")));
    onUi(() -> context.setBinaryFile("data/solved/valley.solved", new byte[] {1}));
    select(design, "valley", SolveState.CURRENT, "solved");
    onUi(() -> {
      assertFalse(lines().contains("valley_1_right · Deleted"));
      assertFalse(lines().contains("No ramp proposed yet"));
      assertTrue(context.overlayIds().isEmpty());
      assertTrue(lines().contains("Ramp history unavailable"));
      assertTrue(lines().stream().anyMatch(line -> line.contains("damaged")));
    });
  }

  @Test
  void distinguishesMissingFromUnknownOrDamagedPlans() throws Exception {
    var target = new Workspace.Element("valley", Optional.of("roads.ae"));
    onUi(() -> context.setDesignBuffer("roads.ae", ROADS + INTERCHANGE));
    context.runBackgroundTasks();
    var previous = read(target);
    assertTrue(previous.firstReference());
    assertEquals(null, previous.state());
    onUi(() -> context.setBinaryFile("data/solved/valley.solved", new byte[] {1}));
    assertFalse(read(target).firstReference());
    select(ROADS + INTERCHANGE, "valley", null, "solved");
    onUi(() -> {
      assertFalse(lines().contains("No ramp proposed yet"));
      assertTrue(context.overlayIds().isEmpty());
      assertTrue(lines().contains("Ramp history unavailable"));
    });
  }

  @Test
  void detachesTheOnlyLiveFollowerOfARetiredTurnWithTwoHistoricalOffers() throws Exception {
    String design =
        ROADS
            + INTERCHANGE.replace("std_half_diamond", "renamed")
            + "road orchard_exit { follows = valley move = first_right }";
    onUi(() -> context.setBinaryFile("data/solved/valley.solved", plan(1)));
    select(design, "orchard_exit", SolveState.ABSENT, "detail");
    onUi(() -> {
      assertTrue(context.runAction("detach-ramp").isEmpty());
      context.confirmQuestion();
      assertEquals(
          List.of(
              new ProposedEdits.Replace(
                  "roads.ae", design, design.replace("follows = valley", ""))),
          context.proposedChanges().getFirst().changes());
    });
    select(
        design + "\nroad other { follows = valley move = first_right }",
        "orchard_exit",
        SolveState.ABSENT,
        "detail");
    onUi(() -> assertTrue(context.runAction("detach-ramp").isPresent()));
  }

  @Test
  void displaysOneLiveRowForRepeatedOffersWithoutDiscardingHistory() throws Exception {
    var original = plan(1);
    var bytes = java.util.Arrays.copyOf(original, original.length + 2);
    var data = RoadDetail.payload(bytes);
    // The final offer repeats the first_right road from the second offer.
    int offset = data.limit() - 4 - "valley_1_right".length() - 1;
    data.position(offset);
    data.put((byte) 14).put("valley_1_right".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    var checksum = new java.util.zip.CRC32();
    checksum.update(data.duplicate().position(0).limit(data.limit() - 4));
    data.putInt(data.limit() - 4, (int) checksum.getValue());
    var parsed = InterchangePlan.fromFile(bytes, "valley");
    assertEquals(4, parsed.history().size());
    onUi(() -> context.setBinaryFile("data/solved/valley.solved", bytes));
    select(
        ROADS + INTERCHANGE + "road valley_1_right { follows = valley move = first_right }",
        "valley",
        SolveState.CURRENT,
        "solved");
    onUi(() ->
        assertEquals(
            1, lines().stream().filter("valley_1_right · Follows this turn"::equals).count()));
  }

  private InterchangeSelection read(Workspace.Element target) throws Exception {
    var result = new java.util.concurrent.atomic.AtomicReference<InterchangeSelection>();
    onUi(() -> {
      var files = context.siteFiles();
      context
          .background()
          .submit(
              () -> InterchangeSelection.read(files, target, RoadTypes.read(files)),
              result::set,
              error -> {
                throw new AssertionError(error);
              });
    });
    context.runBackgroundTasks();
    return result.get();
  }

  @Test
  void measuresOnlyAMatchingFollowerUsingTheSavedCornerIndices() throws Exception {
    var line =
        new InterchangePlan.Line(
            "first_right",
            3,
            List.of(new Coordinate(0, 0, 0), new Coordinate(12, 0, 0), new Coordinate(12, 2, 12)),
            List.of(4));
    String design = "road lane { line = [[0, 0, 0], [12, 0, 0], [12, 2, 12]] radius = [4] }";
    var saved = RoadwaysStudioTest.solvedBend(2);
    onUi(() -> context.setBinaryFile("data/solved/lane.detail", saved));
    var grades = new java.util.ArrayList<String>();
    onUi(() -> {
      var files = context.siteFiles();
      context
          .background()
          .submit(
              () -> {
                var fields = Design.blocks(design).getFirst().fields();
                var changed = Design.blocks(design.replace("[4]", "[5]")).getFirst().fields();
                return java.util.Arrays.asList(
                    InterchangeSelection.grade(files, "lane", fields, line),
                    InterchangeSelection.grade(files, "lane", changed, line));
              },
              grades::addAll,
              error -> {
                throw new AssertionError(error);
              });
    });
    context.runBackgroundTasks();
    assertEquals("2/12", grades.getFirst());
    assertEquals(null, grades.getLast());
  }

  static byte[] plan(int version) {
    try {
      String path = version == 1 ? "v1" : "v2/interchange";
      String hex = Files.readString(Path.of("../docs/fixtures", path, "interchange.plan.hex"));
      return RoadwaysStudioTest.envelope(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    } catch (java.io.IOException failure) {
      throw new AssertionError(failure);
    }
  }
}
