package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RoadWindow.action;
import static org.assemblyengine.studio.workspace.RoadWindow.edt;
import static org.assemblyengine.studio.workspace.RoadWindow.find;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// Draw against the synthetic ground, choose the surface, then pass through preview and review.
@Timeout(180)
class RoadHostTest {
  @TempDir Path temporary;

  @Test
  void ignoresConfinedAliasesToNonDesignFilesAndLinkedDirectories() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      Files.writeString(window.site.resolve("roads/README.txt"), "A note for the builder");
      Files.writeString(window.site.resolve("roads/notes"), "road_type ignored {}");
      Files.createSymbolicLink(window.site.resolve("roads/alias.ae"), Path.of("README.txt"));
      Files.createSymbolicLink(window.site.resolve("roads/notes.ae"), Path.of("notes"));
      var district = Files.createDirectory(window.site.resolve("roads/district"));
      Files.createSymbolicLink(district.resolve("again.ae"), Path.of(".."));
      Files.createSymbolicLink(district.resolve("sibling.ae"), Path.of("../README.txt"));
      draw(window, true);
      window.choose("Type", action("type"));
      namedButton(window, "Copy type");
      assertTrue(edt(() -> window.view.unavailableReason(action("solve")) == null));
    }
  }

  @Test
  void recoversTheInspectorAfterAnInvalidLimitInTheOpenRoad() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      var area =
          edt(() -> {
            var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
            return (javax.swing.text.JTextComponent) editor.component().getViewport().getView();
          });
      String source = edt(area::getText);
      SwingUtilities.invokeAndWait(
          () -> area.setText(source.replace("width = 7", "width = 7\n  max_grade = []")));
      window.await(
          () ->
              find(
                      window.view.elementInspector(),
                      JTextArea.class,
                      text -> text.getText().contains("Check minimum radius"))
                  != null,
          "the malformed limit warning");
      SwingUtilities.invokeAndWait(() -> area.setText(source));
      window.await(
          () ->
              find(
                      window.view.elementInspector(),
                      JTextArea.class,
                      text -> text.getText().contains("Maximum grade"))
                  != null,
          "the repaired limits");
      window.choose("Type", action("type"));
      namedButton(window, "Copy type");
      assertTrue(edt(() -> window.view.unavailableReason(action("solve")) == null));
    }
  }

  @Test
  void drawsWithThePointer() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, false);
      solve(window, false);
    }
  }

  @Test
  void reportsAndUndoesThePointerDrawing() throws Exception {
    try (var window = crossing(temporary, Theme.DARK)) {
      drawLine(window, false);
      checkFeedback(window);
      undoDrawing(window);
    }
  }

  static RoadWindow crossing(Path temporary, Theme theme) throws Exception {
    var site = temporary.resolve("site");
    RoadWindow.install(site, false);
    Files.writeString(
        site.resolve("roads/west.ae"),
        "road west { line = [[7, -63, 1], [7, -63, 13]] width = 3 type = std_lane }\n");
    return new RoadWindow(temporary, theme, true);
  }

  static void checkFeedback(RoadWindow window) throws Exception {
    window.await(
        () ->
            find(
                    window.view,
                    JTextArea.class,
                    area ->
                        area.getText()
                            .equals(
                                "Written Y -61.\nwest at Y -63. Gap 2 blocks. Decks clash. Need 4 clear blocks."))
                != null,
        "the finished road");
  }

  static void undoDrawing(RoadWindow window) throws Exception {
    edt(window.view::undoDesignEdit).get();
    window.await(
        () ->
            window
                    .view
                    .editorPanel()
                    .openDesignText(Path.of("roads/roads.ae"))
                    .orElse("")
                    .equals("# Roads\n")
                && find(window.view, JTextArea.class, area -> area.getText().contains("Written Y"))
                    == null,
        "undo of the drawing and removal of the feedback");
  }

  @Test
  void drawsWithTheKeyboard() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      solve(window, true);
    }
  }

  @Test
  void opensTheRoadForRepairAfterDamageToTheAcceptedDetail() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      solve(window, true);
    }
    var detail = temporary.resolve("site/roads/data/solved/road_1.detail");
    byte[] bytes = Files.readAllBytes(detail);
    bytes[bytes.length - 1] ^= 1;
    Files.write(detail, bytes);
    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.road_1"));
      window.choose("Inspector", "view.inspector");
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("damaged or unreadable"))
                  != null,
          "a damaged solution");
      assertTrue(edt(() -> window.view.unavailableReason(action("type")) == null));
      assertTrue(edt(() -> window.view.unavailableReason(action("solve")) == null));
      assertFalse(
          edt(() ->
              find(window.view, JTextArea.class, area -> area.getText().contains("Steepest climb"))
                  != null));
    }
  }

  @Test
  void reopensTheSavedBendWithoutTheLiveSolveReport() throws Exception {
    String grade;
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      Files.writeString(
          window.site.resolve("roads/bend.ae"),
          """
          road road_1 {
            line = [[3, -61, 3], [11, -60, 3], [11, -60, 12]]
            radius = [4]
            width = 7
            type = std_lane
          }
          """);
      selectRoad(window, Path.of("roads/bend.ae"));
      solve(window, true);
      window.await(
          () ->
              find(window.view, JTextArea.class, area -> area.getText().contains("Steepest climb"))
                  != null,
          "the accepted grade");
      grade =
          edt(() ->
              find(window.view, JTextArea.class, area -> area.getText().contains("Steepest climb"))
                  .getText()
                  .split("Steepest climb ")[1]
                  .split("\\.")[0]);
    }
    try (var window = new RoadWindow(temporary, Theme.DARK, true)) {
      selectRoad(window, Path.of("roads/bend.ae"));
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area ->
                          area.getText().contains("Tightest curve 4 blocks")
                              && area.getText().contains("Steepest climb " + grade))
                  != null,
          "the reopened grade " + grade);
    }
  }

  private static void selectRoad(RoadWindow window, Path file) throws Exception {
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(file));
    window.await(() -> window.view.editorPanel().openDesignText(file).isPresent(), "the road file");
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.road_1"));
    window.choose("Inspector", "view.inspector");
    window.await(() -> window.view.unavailableReason(action("solve")) == null, "the selected road");
  }

  @ParameterizedTest
  @CsvSource({
    "-60, Fill 0 blocks. Cut 0 blocks. No earthwork needed.",
    "-59, Fill 12 blocks. Cut 0 blocks. Needs an earthwork."
  })
  void reportsSupportInTheInspector(int height, String expected) throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      var file = Path.of("roads/path.ae");
      Files.writeString(
          window.site.resolve(file),
          "road road_1 { line = [[2, %d, 7], [13, %d, 7]] width = 1 type = std_path }\n"
              .formatted(height, height));
      selectRoad(window, file);
      solve(window, true);
      window.await(
          () ->
              find(
                      window.view.elementInspector(),
                      JTextArea.class,
                      area -> area.getText().contains(expected))
                  != null,
          expected);
    }
  }

  @Test
  void usesTheBatchResultAfterReturningToTheFirstRoad() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      solve(window, true);
      window.await(
          () ->
              find(
                      window.view.elementInspector(),
                      JTextArea.class,
                      area ->
                          area.getText()
                              .contains(
                                  "Fill 0 blocks. Cut 84 blocks, all replaced by the deck. No earthwork needed."))
                  != null,
          "the original accepted report");
      var orphan =
          Files.createDirectories(window.site.resolve("roads/data/stores/roadways/missing_road"));
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "the retry preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.await(() -> orphanFailure(window), "the failed retry of an accepted road");
      Files.delete(orphan);
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "the cancelled retry");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ESCAPE"));
      window.await(
          () -> preview(window) == null && window.view.unavailableReason(action("solve")) == null,
          "the cancelled preview");
      assertTrue(edt(() -> orphanFailure(window)));
      editUnselectedRoad(window);
      window.choose("Solve stale", action("solve-stale"));
      window.await(() -> preview(window) != null, "batch preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.choose("Accept changes", "proposal.accept");
      window.await(
          () ->
              Files.exists(window.site.resolve("roads/data/solved/other.detail"))
                  && !window.view.editorPanel().isBusy(),
          "batch accepted");
      SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(Path.of("roads/roads.ae")));
      window.await(
          () -> window.view.editorPanel().openDesignText(Path.of("roads/roads.ae")).isPresent(),
          "the revised road file");
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.road_1"));
      window.choose("Inspector", "view.inspector");
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("Steepest climb 1/8"))
                  != null,
          "the new grade");
      assertFalse(edt(() -> orphanFailure(window)));
      assertTrue(
          edt(() ->
              find(window.view, JTextArea.class, area -> area.getText().contains("Length 8 blocks"))
                  != null));
      assertFalse(
          edt(() ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("Length 11 blocks"))
                  != null));
    }
  }

  private static boolean orphanFailure(RoadWindow window) {
    return find(
            window.view.elementInspector(),
            JTextArea.class,
            area -> area.getText().contains("no longer match an element"))
        != null;
  }

  /// Leave the first road unselected while changing its open buffer and saving both designs.
  private static void editUnselectedRoad(RoadWindow window) throws Exception {
    var roads = window.site.resolve("roads/roads.ae");
    var newRoad = window.site.resolve("roads/other.ae");
    Files.writeString(
        newRoad, "road other { line = [[2, -61, 1], [13, -61, 1]] width = 1 type = std_path }\n");
    SwingUtilities.invokeAndWait(() -> window.view.editorPanel().open(Path.of("roads/other.ae")));
    window.await(
        () -> window.view.editorPanel().openDesignText(Path.of("roads/other.ae")).isPresent(),
        "other road");
    SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.other"));
    window.await(
        () ->
            find(
                    window.view,
                    JTextArea.class,
                    area -> area.getText().contains("std_path · 1 blocks wide"))
                != null,
        "the other road");
    SwingUtilities.invokeAndWait(() -> {
      var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
      var area = (javax.swing.text.JTextComponent) editor.component().getViewport().getView();
      area.setText(area.getText().replace("[13, -61, 7]", "[10, -60, 7]"));
    });
    window.choose("Save all", "file.save-all");
    window.await(
        () ->
            !window.view.editorPanel().hasUnsavedDesignFiles()
                && Files.readString(roads).contains("[10, -60, 7]"),
        "the moved road");
    // Batch solves bind the closed files on disk. Studio requires their tabs closed for
    // acceptance.
    SwingUtilities.invokeAndWait(() -> {
      var editor = window.view.editorPanel();
      for (String file : new String[] {"roads.ae", "other.ae"}) {
        editor.selectPath(Path.of("roads", file));
        editor.closeCurrent();
      }
    });
    window.await(
        () ->
            window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")) == null
                && window.view.editorPanel().tabOfFile(Path.of("roads/other.ae")) == null,
        "closed design tabs");
  }

  @Test
  void assignsARoadTypeFromTheFilteredList() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      draw(window, true);
      window.choose("Save all", "file.save-all");
      window.await(() -> window.view.unavailableReason("checkpoint.save") == null, "saved source");
      window.choose("World", "view.site");
      window.await(
          () -> {
            String reason = window.view.unavailableReason(action("type"));
            return reason != null && reason.contains("Open the Inspector");
          },
          "the instruction to open the Inspector");
      window.choose("Inspector", "view.inspector");
      window.choose("Type", action("type"));
      var choices =
          edt(() ->
              find(
                  window.view,
                  JComboBox.class,
                  combo ->
                      "Choose road type".equals(combo.getAccessibleContext().getAccessibleName())));
      SwingUtilities.invokeAndWait(() -> choices.setSelectedItem("std_street"));
      window.click(namedButton(window, "Use type"));
      window.choose("Accept changes", "proposal.accept");
      window.await(
          () ->
              window
                  .view
                  .editorPanel()
                  .openDesignText(Path.of("roads/roads.ae"))
                  .orElse("")
                  .contains("type = std_street"),
          "new street type");
    }
  }

  @Test
  void opensAndCopiesTheSelectedTypeAndOffersAKitCopy() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      try (var libraries = Files.list(window.site.resolve(".ae-world/libraries"))) {
        var locked =
            libraries
                .map(path -> path.resolve("roads.ae"))
                .filter(Files::isRegularFile)
                .findFirst()
                .orElseThrow();
        Files.createSymbolicLink(
            window.site.resolve("roads/alias.ae"), window.site.resolve("roads").relativize(locked));
      }
      draw(window, true);
      window.choose("Save all", "file.save-all");
      window.await(() -> window.view.unavailableReason("checkpoint.save") == null, "saved source");
      window.choose("Type", action("type"));
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().startsWith("road_type std_path") && !area.isEditable())
                  != null,
          "the locked type");
      var choices =
          edt(() ->
              find(
                  window.view,
                  JComboBox.class,
                  combo ->
                      "Choose road type".equals(combo.getAccessibleContext().getAccessibleName())));
      assertTrue(
          edt(() -> choices.getItemCount() == 6 && "std_path".equals(choices.getSelectedItem())));
      var copy = namedButton(window, "Copy type");
      SwingUtilities.invokeAndWait(() -> {
        RoadWindow.layout(window.view);
        RoadWindow.layout(window.view);
        copy.scrollRectToVisible(copy.getVisibleRect());
        copy.doClick(0);
      });
      window.await(() -> window.view.unavailableReason("proposal.accept") == null, "copy review");
      window.choose("Accept changes", "proposal.accept");
      window.await(
          () ->
              window
                  .view
                  .editorPanel()
                  .openDesignText(Path.of("roads/roads.ae"))
                  .orElse("")
                  .contains("road_type std_path_copy {"),
          "the local type");
      window.choose("Type", action("type"));
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area ->
                          area.getText().startsWith("road_type std_path_copy") && area.isEditable())
                  != null,
          "an editable type");
      reviewAfterChangingRoadWidth(window);
      window.choose("World", "view.site");
      window.choose("Kit", action("kit"));
      namedButton(window, "Copy kit…");
    }
  }

  /// Change the road in the host's design editor while the copied type has a draft.
  private static void reviewAfterChangingRoadWidth(RoadWindow window) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var type =
          find(
              window.view,
              JTextArea.class,
              area -> area.getText().startsWith("road_type std_path_copy") && area.isEditable());
      type.setText(type.getText().replace("max_grade = 1/3", "max_grade = 1/4"));
      var editor = window.view.editorPanel().tabOfFile(Path.of("roads/roads.ae")).editor;
      var area = (javax.swing.text.JTextComponent) editor.component().getViewport().getView();
      area.setText(area.getText().replace("width = 7", "width = 9"));
    });
    window.choose("Save all", "file.save-all");
    window.await(
        () ->
            !window.view.editorPanel().hasUnsavedDesignFiles()
                && find(
                        window.view.elementInspector(),
                        JTextArea.class,
                        area -> area.getText().contains("std_path_copy · 9 blocks wide"))
                    != null,
        "the changed road width");
    var review = namedButton(window, "Review changes");
    SwingUtilities.invokeAndWait(() -> review.doClick(0));
    window.choose("Accept changes", "proposal.accept");
    window.await(
        () -> {
          String text =
              window.view.editorPanel().openDesignText(Path.of("roads/roads.ae")).orElse("");
          return text.contains("max_grade = 1/4") && text.contains("width = 9");
        },
        "the reviewed type and changed road width");
  }

  @Test
  void showsTheStopAndFramesTheOffendingCorner() throws Exception {
    try (var window =
        RoadWindow.withDesign(
            temporary,
            Theme.DARK,
            false,
            "roads/blocked.ae",
            """
            road blocked {
              line = [[2, -61, 5], [9, -61, 5], [9, -61, 12]]
              width = 7
              type = std_lane
            }
            """)) {
      window.openChecked(Path.of("roads/blocked.ae"), "roads.blocked");
      SwingUtilities.invokeAndWait(() -> window.view.selectElementForTest("roads.blocked"));
      window.choose("Inspector", "view.inspector");
      var orphan =
          Files.createDirectories(window.site.resolve("roads/data/stores/roadways/missing_road"));
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "the blocked solve preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.await(() -> orphanFailure(window), "the orphan store warning");
      Files.delete(orphan);
      window.choose("Solve", action("solve"));
      window.await(
          () -> preview(window) != null && !orphanFailure(window), "the retry without a warning");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("below min_radius 4"))
                  != null,
          "the radius refusal");
      assertFalse(edt(() -> orphanFailure(window)));
      window.await(() -> window.view.unavailableReason(action("solve")) == null, "retry available");
      window.choose("Solve", action("solve"));
      window.await(() -> preview(window) != null, "second preview");
      SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ESCAPE"));
      window.await(
          () -> preview(window) == null && window.view.unavailableReason(action("solve")) == null,
          "cancelled preview");
      window.await(
          () ->
              find(
                      window.view,
                      JTextArea.class,
                      area -> area.getText().contains("below min_radius 4"))
                  != null,
          "retained refusal");
      assertFalse(edt(() -> orphanFailure(window)));
      window.click(namedButton(window, "Show stop"));
      window.await(
          () ->
              Math.abs(window.view.view3dPane().camera().x() - 9.5) < 0.01
                  && Math.abs(window.view.view3dPane().camera().z() - 5.5) < 0.01,
          "the corner in view");
      assertFalse(Files.exists(window.site.resolve("roads/data/solved/blocked.detail")));
    }
  }

  private static AbstractButton namedButton(RoadWindow window, String text) throws Exception {
    window.await(
        () -> find(window.view, AbstractButton.class, b -> text.equals(b.getText())) != null, text);
    return edt(() -> find(window.view, AbstractButton.class, b -> text.equals(b.getText())));
  }

  static void draw(RoadWindow window, boolean keyboard) throws Exception {
    draw(window, keyboard, "std_path");
  }

  static void draw(RoadWindow window, boolean keyboard, String type) throws Exception {
    drawPath(window, keyboard, "road", type);
  }

  static void drawLine(RoadWindow window, boolean keyboard) throws Exception {
    drawPath(window, keyboard, "road", null);
  }

  /// Both tools use the same sequence gestures and the host's road type tiles.
  static void drawPath(RoadWindow window, boolean keyboard, String tool, String type)
      throws Exception {
    if (!keyboard) {
      if (tool.equals("route")) window.clickControl("Top");
      else window.choose("Top", "scene.mode-plan");
      SwingUtilities.invokeAndWait(() -> window.view.view3dPane().sliceView().setLayerY(-61));
    }
    if (keyboard) window.choose(tool, action(tool));
    else window.press(tool);
    window.await(
        () ->
            window.view.toolsForTest().session().tool() != null
                && !window.view.toolsForTest().session().busy(),
        tool + " tool");
    for (int x : new int[] {2, 13}) {
      if (keyboard) {
        window.choose("Enter drawing coordinates", "tools.draw");
        SwingUtilities.invokeAndWait(() -> {
          var field =
              find(
                  window.view,
                  JTextField.class,
                  f -> f.getClass().getSimpleName().equals("ToolDrawingEditor"));
          field.setText(x + ", -61, 7");
          field.postActionEvent();
        });
      } else {
        SwingUtilities.invokeAndWait(() -> {
          RoadWindow.layout(window.view);
          RoadWindow.layout(window.view);
          var slice = window.view.view3dPane().sliceView();
          slice.setLayerY(-61);
          var pixel = slice.placementPixel(x, -61, 7);
          assertTrue(
              slice.drawingBounds().contains((int) pixel[0], (int) pixel[1]),
              "Outside the Top view");
          var point =
              SwingUtilities.convertPoint(slice, (int) pixel[0], (int) pixel[1], window.view);
          var hit = SwingUtilities.getDeepestComponentAt(window.view, point.x, point.y);
          assertTrue(hit == slice, "The clicked cell must be visible in Top");
          RoadWindow.clickAt(slice, (int) pixel[0], (int) pixel[1]);
        });
      }
    }
    window.await(() -> window.view.toolsForTest().session().drawing().size() == 2, "both corners");
    if (keyboard) window.choose("Finish drawing", "tools.commit");
    else window.click(window.button("drawingFinish"));
    window.await(() -> window.view.toolsForTest().session().tool() == null, "finished drawing");
    window.await(() -> window.view.unavailableReason(action("solve")) == null, "selected " + tool);
    if (!keyboard && tool.equals("route")) window.clickControl("view.inspector");
    else window.choose("Inspector", "view.inspector");
    if (type == null) return;
    window.await(() -> picker(window) != null, "type pictures");
    var tile =
        edt(() -> {
          var picker = picker(window);
          int index = 0;
          for (var choice : picker.choices()) {
            if (choice.name().equals("roads." + type)) return picker.tile(index);
            index++;
          }
          throw new AssertionError("Missing " + type);
        });
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadWindow.key(tile, "ENTER"));
    else window.click(tile);
    window.await(
        () ->
            window
                .view
                .editorPanel()
                .openDesignText(Path.of("roads/roads.ae"))
                .orElse("")
                .contains("type = " + type),
        "type assignment");
  }

  private static PicturePicker picker(RoadWindow window) {
    return find(
        window.view.elementInspector(),
        PicturePicker.class,
        picker ->
            picker.choices().stream()
                .anyMatch(c -> c.name().equals("roads.std_path") && c.picture().isPresent()));
  }

  static void solve(RoadWindow window, boolean keyboard) throws Exception {
    if (keyboard) window.choose("Solve", action("solve"));
    else window.press("solve");
    window.await(() -> preview(window) != null, "solve preview");
    var detail = window.site.resolve("roads/data/solved/road_1.detail");
    assertFalse(Files.exists(detail));
    if (keyboard) SwingUtilities.invokeAndWait(() -> RoadWindow.key(preview(window), "ENTER"));
    else
      window.click(
          edt(() -> find(preview(window), AbstractButton.class, b -> "Solve".equals(b.getText()))));
    window.await(() -> window.view.unavailableReason("proposal.accept") == null, "review");
    assertFalse(Files.exists(detail));
    if (keyboard) window.choose("Accept changes", "proposal.accept");
    else window.click(window.button("reviewSolveAccept"));
    window.await(
        () ->
            Files.exists(detail)
                && Files.exists(window.site.resolve("roads/data/solved/road_1.formation"))
                && Files.exists(window.site.resolve("roads/data/solved/road_1.solved")),
        "accepted detail and companions");
    // The files can appear before acceptance finishes. Wait for the decision before the caller
    // closes the window and reads the accepted detail.
    window.await(() -> !window.view.proposals().isOpen(), "the accepted review to close", 30);
    assertTrue(Files.exists(window.site.resolve("roads/data/solved/road_1.formation")));
    assertTrue(Files.exists(window.site.resolve("roads/data/solved/road_1.solved")));
  }

  private static SolvePreviewCard preview(RoadWindow window) {
    return find(window.view, SolvePreviewCard.class, card -> true);
  }
}
