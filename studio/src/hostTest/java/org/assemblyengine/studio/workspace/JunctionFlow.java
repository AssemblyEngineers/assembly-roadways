package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.event.FocusEvent;
import java.awt.event.MouseEvent;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.swing.AbstractButton;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.kit.NumberField;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.assemblyengine.studio.ui.kit.RoadReferences;
import org.assemblyengine.studio.workspace.editor.FileTabs;

/// Exercise the installed module and Studio's design review, solve review and selection controls.
final class JunctionFlow {
  private final RoadWindow window;
  private final boolean keyboard;
  private final Path design;
  private final Path solved;
  private static final Path JUNCTION_FILE = Path.of("roads/junction_1.ae");

  JunctionFlow(RoadWindow window, boolean keyboard) {
    this.window = window;
    this.keyboard = keyboard;
    design = window.site.resolve(JUNCTION_FILE);
    solved = window.site.resolve("roads/data/solved/junction_1.solved");
  }

  private void actionButton(String title, String id) throws Exception {
    if (keyboard) window.choose(title, action(id));
    else window.press(id);
  }

  private void question(String title, String id) throws Exception {
    actionButton(title, id);
    window.await(() -> window.question != null && !window.question.dismissed(), title);
    SwingUtilities.invokeAndWait(() -> {
      window.question.setSize(window.question.getPreferredSize());
      RoadWindow.layout(window.question);
      RoadWindow.layout(window.question);
    });
  }

  private static void pressKey(AbstractButton button) {
    RoadWindow.key(button, "pressed SPACE");
    RoadWindow.key(button, "released SPACE");
  }

  private void choose(String type) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var tile =
          find(window.question, AbstractButton.class, button -> type.equals(button.getText()));
      assertTrue(tile.getIcon() != null, type);
      if (keyboard) pressKey(tile);
      else RoadWindow.clickAt(tile, tile.getWidth() / 2, tile.getHeight() / 2);
      assertTrue(tile.isSelected(), type);
    });
  }

  void ask() throws Exception {
    question("Junction", "junction");
    SwingUtilities.invokeAndWait(() -> {
      var references = find(window.question, ReferenceList.class, list -> true);
      for (String name : List.of("west", "north")) {
        if (!picked(references).contains(name)) RoadReferences.choose(references, name, keyboard);
        assertTrue(picked(references).contains(name), "Chosen roads " + picked(references));
      }
    });
    window.await(
        () ->
            coordinate("X").equals("48")
                && coordinate("Y").equals("65")
                && coordinate("Z").equals("48"),
        "the inferred meeting for "
            + edt(() -> picked(find(window.question, ReferenceList.class, list -> true)))
            + " starting at "
            + edt(() -> List.of(coordinate("X"), coordinate("Y"), coordinate("Z"))));
    choose("std_signals");
  }

  /// The off-screen host supplies a scaffold without a window. Give it the same Swing peer lifetime
  /// as a dialog to exercise the removal of the view pick on Cancel.
  void cancelPick() throws Exception {
    question("Junction", "junction");
    SwingUtilities.invokeAndWait(() -> {
      var dialog = window.question;
      dialog.addNotify();
      try {
        var pick =
            find(dialog, AbstractButton.class, button -> "Pick from view".equals(button.getText()));
        pick.doClick(0);
        assertTrue(window.view.view3dPane().isPickingElement());
        find(dialog, AbstractButton.class, button -> "dialogClose".equals(button.getName()))
            .doClick(0);
        assertTrue(dialog.dismissed());
      } finally {
        dialog.removeNotify();
      }
      assertFalse(window.view.view3dPane().isPickingElement());
    });
  }

  private static List<String> picked(ReferenceList references) {
    var list = find(references, JList.class, items -> true);
    if (list == null) return List.of();
    var names = new java.util.ArrayList<String>();
    for (int i = 0; i < list.getModel().getSize(); i++) {
      names.add(((ReferenceList.Reference) list.getModel().getElementAt(i)).name());
    }
    return names;
  }

  /// Use Studio's focus-loss path for a zero and for numbers that were previously inferred.
  void manualPlace() throws Exception {
    question("Junction", "junction");
    SwingUtilities.invokeAndWait(() -> {
      var list = find(window.question, ReferenceList.class, item -> true);
      if (!picked(list).contains("west")) RoadReferences.choose(list, "west", false);
      assertEquals(List.of("west"), picked(list));
    });
    choose("std_signals");
    SwingUtilities.invokeAndWait(() -> {
      enterPoint("0", "65", "20");
      var list = find(window.question, ReferenceList.class, item -> true);
      RoadReferences.choose(list, "north", false);
      assertEquals(List.of("west", "north"), picked(list));
    });
    window.await(() -> coordinate("X").equals("48"), "the inferred point");
    SwingUtilities.invokeAndWait(() -> {
      var list = find(window.question, ReferenceList.class, item -> true);
      var rows = find(list, JList.class, items -> true);
      rows.setSelectedIndex(1);
      RoadWindow.key(rows, "pressed DELETE");
      assertEquals(List.of("west"), picked(list));
      enterPoint("48", "65", "48");
      window.question.dismiss();
    });
  }

  private void enterPoint(String x, String y, String z) {
    assertFalse(Buttons.acts(window.question.primaryButton()));
    enterAxis("X", x);
    enterAxis("Y", y);
    enterAxis("Z", z);
    var review = window.question.primaryButton();
    assertTrue(
        Buttons.acts(review),
        () -> "Review blocked for [" + x + ", " + y + ", " + z + "]. " + review.getToolTipText());
  }

  private void enterAxis(String axis, String value) {
    var field = coordinateField(axis);
    assertEquals("", field.getText());
    field.setText(value);
    var event = new FocusEvent(field, FocusEvent.FOCUS_LOST);
    for (var listener : field.getFocusListeners()) listener.focusLost(event);
    var number = find(window.question, NumberField.class, item -> item.input() == field);
    assertEquals(
        Long.parseLong(value),
        number.value(),
        () -> "Uncommitted " + axis + ". " + window.question.primaryButton().getToolTipText());
  }

  private String coordinate(String axis) {
    return coordinateField(axis).getText();
  }

  private JTextField coordinateField(String axis) {
    return find(
        window.question,
        JTextField.class,
        field ->
            ("Meeting point " + axis).equals(field.getAccessibleContext().getAccessibleName()));
  }

  private void confirm() throws Exception {
    window.await(() -> Buttons.acts(window.question.primaryButton()), "confirmation");
    SwingUtilities.invokeAndWait(() -> {
      var button = window.question.primaryButton();
      if (keyboard) pressKey(button);
      else RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
    });
    accept(false);
  }

  private void accept(boolean solver) throws Exception {
    window.await(() -> window.view.unavailableReason("proposal.accept") == null, "review", 90);
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button(solver ? "reviewSolveAccept" : "reviewAccept"));
    window.await(
        () -> !window.view.proposals().isOpen() && !window.view.editorPanel().isBusy(),
        "the accepted changes",
        60);
  }

  void signals() throws Exception {
    confirm();
    assertTrue(Files.readString(design).contains("at = [48, 65, 48]"));
    assertTrue(Files.readString(design).contains("type = std_signals"));
    solve();
    assertTrue(contains(solved, "signal"));
    showArms();
  }

  /// Go to element opens a window in Studio. Use its real picker off screen, as for the palette.
  private void selectJunction() throws Exception {
    // A solve can close Review before Studio finishes the related editor operations.
    window.await(this::readyToNavigate, "the checked junction", 30);
    SwingUtilities.invokeAndWait(this::pickJunction);
    try {
      // A late caret notification from the closed source tab can clear the pick before the
      // editor opens its source. Repeat the navigation once after that transition settles.
      window.await(
          () ->
              junctionSelected()
                  || (window.view.selectedElementForTest() == null && readyToNavigate()),
          "the junction source or a cleared selection",
          20);
      if (!edt(this::junctionSelected)) SwingUtilities.invokeAndWait(this::pickJunction);
      window.await(this::junctionSelected, "selected junction", 20);
    } catch (AssertionError timeout) {
      var detail =
          edt(() ->
              "Selected element "
                  + window.view.selectedElementForTest()
                  + ", current file "
                  + window.view.editorPanel().currentFile()
                  + ", Solve refusal "
                  + window.view.unavailableReason(action("solve")));
      throw new AssertionError(detail, timeout);
    }
  }

  private boolean readyToNavigate() {
    return !window.view.editorPanel().fileOperationBlocked()
        && window.view.editorPanel().solveAdmission().reason() == null
        && window.model.lsp().designCurrent()
        && window.model.lsp().elements().stream()
            .anyMatch(element -> element.name().equals("roads.junction_1"));
  }

  private boolean junctionSelected() {
    return "roads.junction_1".equals(window.view.selectedElementForTest())
        && JUNCTION_FILE.equals(window.view.editorPanel().currentFile())
        && window.view.unavailableReason(action("solve")) == null;
  }

  private void pickJunction() {
    var picker =
        ElementNavigator.createPicker(
            window.model.lsp().elements(), window.view::goToElement, window.view);
    picker.search().setText("junction_1");
    assertEquals("roads.junction_1", picker.results().getSelectedValue().name());
    if (keyboard) {
      RoadKeys.enter(picker.search());
    } else {
      picker.setSize(picker.getPreferredSize());
      RoadWindow.layout(picker);
      var rows = picker.results();
      var bounds = rows.getCellBounds(0, 0);
      rows.dispatchEvent(
          new java.awt.event.MouseEvent(
              rows,
              java.awt.event.MouseEvent.MOUSE_RELEASED,
              1,
              0,
              bounds.x + 2,
              bounds.y + 2,
              1,
              false,
              java.awt.event.MouseEvent.BUTTON1));
    }
    assertEquals("roads.junction_1", window.view.selectedElementForTest());
  }

  /// A batch review requires its design files to be closed. Use the tab strip or Close tab, then
  /// navigate back to the saved junction after accepting the whole review.
  private void closeDesignTabs() throws Exception {
    for (int index = 0; index < 3; index++) {
      var file = edt(() -> window.view.editorPanel().currentFile());
      if (file == null) return;
      if (keyboard) window.choose("Close tab", "file.close-tab");
      else
        SwingUtilities.invokeAndWait(() -> {
          RoadWindow.layout(window.view);
          var tabs = find(window.view, FileTabs.class, strip -> strip.getSelectedIndex() >= 0);
          var bounds = tabs.getBoundsAt(tabs.getSelectedIndex());
          for (int id : List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED)) {
            tabs.dispatchEvent(
                new MouseEvent(
                    tabs,
                    id,
                    1,
                    0,
                    bounds.x + 4,
                    bounds.y + bounds.height / 2,
                    1,
                    false,
                    MouseEvent.BUTTON2));
          }
        });
      window.await(() -> !window.view.editorPanel().hasTab(file), "closed " + file);
    }
  }

  private void solve() throws Exception {
    closeDesignTabs();
    actionButton("Solve stale", "solve-stale");
    window.await(() -> preview() != null, "solve preview", 30);
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadKeys.enter(preview()));
    else window.click(window.button("solvePreviewStart"));
    accept(true);
    assertTrue(Files.isRegularFile(solved));
    assertTrue(Files.isRegularFile(window.site.resolve("roads/data/solved/junction_1.formation")));
  }

  private SolvePreviewCard preview() {
    return find(window.view, SolvePreviewCard.class, card -> true);
  }

  private void showArms() throws Exception {
    selectJunction();
    if (!edt(
        () ->
            find(window.view, JTextArea.class, area -> area.getText().startsWith("Junction ·"))
                != null)) window.choose("Inspector", "view.inspector");
    window.await(
        () ->
            inspector("Arms")
                && inspector("west · east")
                && inspector("west · west")
                && inspector("north · north")
                && inspector("north · south"),
        "the four arms");
  }

  private boolean inspector(String text) {
    return find(
            window.view.elementInspector(), JTextArea.class, area -> text.equals(area.getText()))
        != null;
  }

  void roundabout() throws Exception {
    question("Type", "type");
    if (keyboard) changeTypeWithArrow();
    else choose("std_roundabout");
    confirm();
    assertTrue(Files.readString(design).contains("type = std_roundabout"));
    solve();
    assertTrue(contains(solved, "ring_drive"));
    showArms();
  }

  /// Moving within the toggle group selects the new type without pressing Space.
  private void changeTypeWithArrow() throws Exception {
    window.await(
        () -> !Buttons.acts(window.question.primaryButton()), "the current type is refused");
    SwingUtilities.invokeAndWait(() -> {
      var signals =
          find(window.question, AbstractButton.class, tile -> "std_signals".equals(tile.getText()));
      var roundabout =
          find(
              window.question,
              AbstractButton.class,
              tile -> "std_roundabout".equals(tile.getText()));
      assertTrue(signals.isSelected());
      assertFalse(roundabout.isSelected());
      RoadWindow.key(signals, "pressed RIGHT");
      assertTrue(roundabout.isSelected());
      assertTrue(Buttons.acts(window.question.primaryButton()));
    });
  }

  void askRemoval() throws Exception {
    question("Take out", "take-out");
    assertTrue(
        edt(() ->
            find(
                    window.question,
                    JTextArea.class,
                    text ->
                        text.getText().contains("current name") && text.getText().contains("apply"))
                != null));
  }

  void takeOut() throws Exception {
    askRemoval();
    confirm();
    assertTrue(Files.readString(design).contains("remove = yes"));
    solve();
    var data = ByteBuffer.wrap(Files.readAllBytes(solved));
    int payload = 13 + data.getInt(9);
    assertEquals(0x4145524a, data.getInt(payload));
    int removed = payload + 9 + 1 + "junction".length() + 1 + "junction_1".length();
    assertEquals(1, data.get(removed));
    assertTrue(Files.exists(design));
  }

  /// The worker's saved placements must contain the fitting or ring strip for the chosen type.
  private static boolean contains(Path file, String token) throws Exception {
    return new String(Files.readAllBytes(file), java.nio.charset.StandardCharsets.ISO_8859_1)
        .contains(token);
  }
}
