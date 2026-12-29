package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/// Drive the same actions, controls and guarded proposals as the host.
class JunctionStudioTest {
  private static final String DESIGN =
      """
      road market { line = [[0, 65, 20], [40, 65, 20]] type = lane }
      road mill { line = [[20, 65, 1], [20, 65, 40]] type = lane remove = no }
      road old { line = [[20, 65, 1], [20, 65, 40]] remove = yes }
      junction_type plaza { corner = 3 parts = [{ part = lantern back = 3 }] }
      junction_type loop { ring = [{ shape = square radius = 8 width = 5 }] }
      junction gate { roads = [market, mill] at = [20, 65, 20] type = plaza # plaza
      }
      """;
  private final FakeStudioContext context =
      new FakeStudioContext("dark", Map.of("town.ae", DESIGN));
  private final RoadwaysStudio studio = new RoadwaysStudio();

  @BeforeEach
  void start() throws Exception {
    ui(() -> studio.start(context));
    settle();
  }

  @AfterEach
  void stop() throws Exception {
    ui(() -> {
      studio.close();
      assertEquals(List.of(), context.outstandingRegistrations());
      context.close();
    });
  }

  private static void ui(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }

  private void settle() throws Exception {
    context.runBackgroundTasks();
    ui(() -> {});
    context.runBackgroundTasks();
    ui(() -> {});
  }

  private void select(String... names) throws Exception {
    var elements =
        java.util.Arrays.stream(names)
            .map(name -> new Workspace.Element(name, Optional.of("town.ae")))
            .toList();
    ui(() -> context.select(new Workspace.Selected(elements)));
    settle();
  }

  private void ask(String action) {
    assertTrue(context.runAction(action).isEmpty());
  }

  private Container dialog() {
    return context.openQuestion().orElseThrow().content();
  }

  private String refusal() {
    return context.openQuestion().orElseThrow().refusal().get().orElse("");
  }

  private static <T> List<T> controls(Container container, Class<T> kind) {
    var result = new ArrayList<T>();
    for (var child : container.getComponents()) {
      if (kind.isInstance(child)) result.add(kind.cast(child));
      if (child instanceof Container nested) result.addAll(controls(nested, kind));
    }
    return result;
  }

  private void click(String text) {
    controls(dialog(), AbstractButton.class).stream()
        .filter(button -> text.equals(button.getText()))
        .findFirst()
        .orElseThrow()
        .doClick(0);
  }

  private void enter(String field, String text) {
    var input =
        controls(dialog(), JTextField.class).stream()
            .filter(item -> field.equals(item.getAccessibleContext().getAccessibleName()))
            .findFirst()
            .orElseThrow();
    input.setText(text);
    input.postActionEvent();
  }

  @Test
  void fillsOneCrossingAndReviewsTheUserType() throws Exception {
    select("market", "mill");
    ui(() -> {
      assertTrue(context.pictures("junction", "type"));
      assertFalse(context.picture("plaza").equals(context.picture("loop")));
      ask("junction");
      click("plaza");
    });
    settle();
    ui(() -> {
      assertEquals("", refusal());
      context.confirmQuestion();
      assertEquals(
          new ProposedEdits.Create(
              "junction_1.ae",
              """
              junction junction_1 {
                roads = [market, mill]
                at = [20, 65, 20]
                type = plaza
              }
              """),
          context.proposedChanges().getFirst().changes().getFirst());
    });
  }

  @Test
  void cancelReleasesTheViewportAndSearchBeforeTheNextQuestion() throws Exception {
    select("market", "mill");
    ui(() -> {
      ask("junction");
      var mount = new JPanel();
      var list = controls(dialog(), JComboBox.class).getFirst();
      mount.add(dialog());
      assertTrue(refusal().contains("meeting search"));
      click("Pick from view");
      assertEquals(1, context.pendingPicks().size());
      assertTrue(context.outstandingRegistrations().contains("background task"));
      context.cancelQuestion();
      mount.removeAll();
      assertTrue(context.pendingPicks().isEmpty());
      assertFalse(context.outstandingRegistrations().contains("background task"));

      ask("junction");
      assertSame(list, controls(dialog(), JComboBox.class).getFirst());
      click("Pick from view");
      assertEquals(1, context.pendingPicks().size());
      click("Pick from view");
      click("plaza");
    });
    settle();
    ui(() -> {
      assertEquals("", refusal());
      context.confirmQuestion();
      assertEquals(1, context.proposedChanges().size());
    });
  }

  @Test
  void filtersPicksAndRequiresAPlaceForOneRoad() throws Exception {
    ui(() -> {
      ask("junction");
      assertTrue(refusal().contains("at least one"));
      assertEquals(2, controls(dialog(), JComboBox.class).getFirst().getItemCount());
      click("Pick from view");
      assertFalse(context.pickElement(new Controls.Reference("old", "road", "", false)));
      assertTrue(refusal().contains("at least one"));
      assertTrue(context.pickElement(new Controls.Reference("market", "road", "", false)));
      click("loop");
      assertTrue(refusal().contains("meeting point"));
      enter("Meeting point X", "0");
      enter("Meeting point Y", "65");
      enter("Meeting point Z", "20");
      enter("Junction name", "gate");
      assertTrue(refusal().contains("free"));
      enter("Junction name", "crossing");
      assertTrue(refusal().contains("more than one road"));
      click("plaza");
      assertEquals("", refusal());
      context.confirmQuestion();
      var change = (ProposedEdits.Create) context.proposedChanges().getFirst().changes().getFirst();
      assertTrue(change.text().contains("roads = [market]"));
      assertTrue(change.text().contains("at = [0, 65, 20]"));
    });
  }

  @Test
  void rejectsDuplicateRoadsAndChangedDesigns() throws Exception {
    select("market");
    ui(() -> {
      ask("junction");
      click("Add element");
      assertTrue(refusal().contains("only once"));
      context.setDesignBuffer("town.ae", DESIGN + "# Changed");
      assertTrue(refusal().contains("design changed"));
      context.cancelQuestion();
      assertTrue(context.proposedChanges().isEmpty());
    });
  }

  @Test
  void keepsTheLatestSelectionAfterTwoDesignChangesDuringAScan() throws Exception {
    select("market");
    ui(() -> {
      context.setDesignBuffer("town.ae", DESIGN.replace("type = plaza", "type = loop"));
      context.setDesignBuffer(
          "town.ae", DESIGN.replace("type = plaza", "type = loop") + "# Last edit");
      context.select(
          new Workspace.Selected(List.of(new Workspace.Element("gate", Optional.of("town.ae")))));
      assertTrue(context.actionUnavailableReason("take-out").isPresent());
    });
    settle();
    settle();
    ui(() -> {
      ask("type");
      click("plaza");
      context.confirmQuestion();
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertTrue(change.expectedText().endsWith("# Last edit"));
      assertTrue(change.text().contains("type = plaza # plaza"));
    });
  }

  @Test
  void changesOnlyTheTypeReferenceAndMarksTheJunctionForRemoval() throws Exception {
    select("gate");
    ui(() -> {
      ask("type");
      click("loop");
      context.confirmQuestion();
      var change =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals(DESIGN, change.expectedText());
      assertEquals(DESIGN.replace("type = plaza", "type = loop"), change.text());
      ask("take-out");
      String words = ((JTextArea) dialog()).getText();
      assertTrue(words.contains("plain meeting"));
      assertTrue(words.contains("current name"));
      context.confirmQuestion();
      var removal =
          (ProposedEdits.Replace) context.proposedChanges().getLast().changes().getFirst();
      assertEquals(DESIGN, removal.expectedText());
      assertTrue(removal.text().contains("type = plaza # plaza"));
      assertTrue(removal.text().contains("remove = yes"));
    });
  }

  @Test
  void guardsRoadRemovalAgainstAChangedSelectionAndAnExistingMark() throws Exception {
    select("old");
    ui(() -> assertTrue(context.actionUnavailableReason("take-out").isPresent()));
    select("market");
    ui(() -> ask("take-out"));
    select("mill");
    ui(() -> {
      assertTrue(refusal().contains("selection changed"));
      context.cancelQuestion();
      ask("take-out");
      String words = ((JTextArea) dialog()).getText();
      assertTrue(words.contains("Before solving, edit each junction that names this road"));
      assertTrue(words.contains("mark that junction for removal"));
      assertTrue(words.contains("Recapture and solve again"));
      assertTrue(words.contains("no further writes"));
      context.confirmQuestion();
      var removal =
          (ProposedEdits.Replace) context.proposedChanges().getFirst().changes().getFirst();
      assertEquals(DESIGN.replace("remove = no", "remove = yes"), removal.text());
    });
  }
}
