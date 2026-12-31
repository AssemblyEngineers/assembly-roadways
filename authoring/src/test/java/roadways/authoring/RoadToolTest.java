package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Axis;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.SequencePreviewTool;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.ToolDeclaration;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Exercises the tool through the same registration as the worker.
class RoadToolTest implements AuthoringRegistry {
  private static final Name ROAD = new Name("road");
  private static final Name LINE = new Name("line");
  private static final Name RADIUS = new Name("radius");
  private static final List<Position> CORNERS =
      List.of(new Position(-2, 3, 4), new Position(10, 3, 4), new Position(10, 4, 20));

  private ToolDeclaration tool;
  private SurveyDeclaration survey;

  @Override
  public void survey(SurveyDeclaration declaration) {
    survey = declaration;
  }

  @Override
  public void tool(ToolDeclaration declaration) {
    if (declaration.name().equals(ROAD)) tool = declaration;
  }

  @Override
  public void solver(SolverDeclaration declaration) {}

  @Test
  void offersASequenceAndOneWholeBlockHandlePerCorner() throws IOException {
    var preset = new Properties();
    try (var reader = Files.newBufferedReader(Path.of("road-preset.properties"))) {
      preset.load(reader);
    }
    new Library().register(this);
    assertEquals(new Name("street_grid"), survey.name());
    assertEquals(ROAD, tool.name());
    assertEquals(List.of(ROAD), tool.kinds());
    assertEquals(new SequenceGesture(2, 1024, false), tool.gesture().orElseThrow());
    assertTrue(tool.tool() instanceof SequencePreviewTool);
    var handle = tool.handles().getFirst();
    assertEquals(LINE, handle.name());
    assertEquals(1000, handle.snap());
    assertEquals(List.of(Axis.X, Axis.Y, Axis.Z), handle.axes());

    var draft = tool.tool().scratch(ROAD, new Name("street"));
    assertTrue(draft instanceof SequencePreviewSession);
    assertTrue(draft.state().handles().isEmpty());
    var drawn = draft.gesture(new SequenceInput(CORNERS));
    assertEquals(List.of(0, 1, 2), drawn.handles().stream().map(p -> p.index()).toList());
    assertEquals(new Point(-2000, 3000, 4000), drawn.handles().getFirst().position());
    assertEquals(
        List.of(
            new Edit(LINE, "[[-2, 3, 4], [10, 3, 4], [10, 4, 20]]"),
            new Edit(RADIUS, "[" + preset.getProperty("radius") + "]"),
            new Edit(new Name("width"), preset.getProperty("width")),
            new Edit(new Name("type"), preset.getProperty("type"))),
        draft.commit().edits());
  }

  @Test
  void keepsExistingSurfaceAndRadiusWhenMovingOrInserting() {
    var draft = RoadTool.declaration().tool().begin(RoadMembers.road(13, CORNERS, 8L));
    draft.move(LINE, 1, new Point(12000, 3000, 4000));
    draft.insert(LINE, 0, new Point(-5000, 3000, 4000));
    assertEquals(
        List.of(
            new Edit(LINE, "[[-5, 3, 4], [-2, 3, 4], [12, 3, 4], [10, 4, 20]]"),
            new Edit(RADIUS, "[0, 8]")),
        draft.commit().edits());
    draft.remove(LINE, 0);
    assertEquals(new Edit(RADIUS, "[8]"), draft.commit().edits().getLast());
  }

  @Test
  void previewAndGestureKeepTheLiveRadiiAfterEditingBothEnds() {
    var draft =
        (SequencePreviewSession)
            RoadTool.declaration().tool().begin(RoadMembers.road(13, CORNERS, 8L));
    draft.insert(LINE, 0, new Point(-5000, 3000, 4000));
    var points = new java.util.ArrayList<>(CORNERS);
    points.addFirst(new Position(-5, 3, 4));
    var first = new SequenceInput(points);
    assertEquals(draft.state().overlay(), draft.preview(first, List.of()).overlay());
    assertEquals(draft.state(), draft.gesture(first, List.of()));
    assertEquals(new Edit(RADIUS, "[0, 8]"), draft.commit().edits().getLast());

    draft.remove(LINE, 3);
    points.removeLast();
    var second = new SequenceInput(points);
    assertEquals(draft.state().overlay(), draft.preview(second, List.of()).overlay());
    assertEquals(draft.state(), draft.gesture(second, List.of()));
    assertEquals(new Edit(RADIUS, "[0]"), draft.commit().edits().getLast());
  }

  @Test
  void refusesRedrawingAPlanOrLosingWrittenRadii() {
    var plan = RoadMembers.road(Map.of("line", CORNERS, "follows", new Name("route")));
    var draft = RoadTool.declaration().tool().begin(plan);
    assertThrows(ToolInputRefused.class, () -> draft.gesture(new SequenceInput(CORNERS)));
    var saved = RoadTool.declaration().tool().begin(RoadMembers.road(7, CORNERS, 4L));
    var before = saved.state();
    assertThrows(
        ToolInputRefused.class, () -> saved.gesture(new SequenceInput(CORNERS.subList(0, 2))));
    assertEquals(before, saved.state());
  }

  @Test
  void refusesRepeatedColumnsWithoutDiscardingTheDraft() {
    var draft = RoadTool.declaration().tool().scratch(ROAD, new Name("lane"));
    var before = draft.gesture(new SequenceInput(CORNERS));
    var repeated = new SequenceInput(List.of(CORNERS.getFirst(), new Position(-2, 5, 4)));
    assertThrows(ToolInputRefused.class, () -> draft.gesture(repeated));
    assertEquals(before, draft.state());
  }
}
