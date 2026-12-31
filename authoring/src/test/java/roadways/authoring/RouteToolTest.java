package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.SequenceGesture;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// A route draft supplies exact anchors and carries no solved geometry or choice.
class RouteToolTest {
  private static final Name THROUGH = new Name("through");
  private static final List<Position> POINTS =
      List.of(new Position(2, 65, 4), new Position(22, 67, 4), new Position(24, 67, 7));

  @Test
  void drawsAPresetRouteAndCancelsWithoutAnEdit() {
    var declaration = RouteTool.declaration();
    var kind = new Name("route");
    assertEquals(List.of(kind), declaration.kinds());
    assertEquals(new SequenceGesture(2, 64, false), declaration.gesture().orElseThrow());
    assertEquals(THROUGH, declaration.handles().getFirst().name());
    assertEquals(1000, declaration.handles().getFirst().snap());
    var draft = declaration.tool().scratch(kind, new Name("ridge"));
    assertTrue(draft.state().handles().isEmpty());
    var drawing = draft.gesture(new SequenceInput(POINTS));
    assertEquals(new Point(22000, 67000, 4000), drawing.handles().get(1).position());
    assertEquals(
        List.of(
            new Edit(THROUGH, "[[2, 65, 4], [22, 67, 4], [24, 67, 7]]"),
            new Edit(RouteRequest.WIDTH, Long.toString(RoadPreset.VALUE.width())),
            Edit.word(RouteRequest.TYPE, RoadPreset.VALUE.type())),
        draft.commit().edits());
    draft.cancel();
    assertTrue(draft.commit().edits().isEmpty());
  }

  @Test
  void editsOnlyThroughAndKeepsThePreviousDraftOnInvalidInput() {
    var site = new RouteFixture();
    site.members.put("through", POINTS);
    site.members.put("choice", 1);
    var draft = RouteTool.declaration().tool().begin(site.problem().element());
    var before = draft.state();
    assertThrows(
        ToolInputRefused.class, () -> draft.move(THROUGH, 2, new Point(2000, 70000, 4000)));
    assertThrows(
        ToolInputRefused.class, () -> draft.insert(THROUGH, 1, new Point(2000, 65000, 4000)));
    assertEquals(before, draft.state());
    draft.insert(THROUGH, 1, new Point(12000, 66000, 4000));
    draft.remove(THROUGH, 2);
    assertEquals(
        List.of(new Edit(THROUGH, "[[2, 65, 4], [12, 66, 4], [24, 67, 7]]")),
        draft.commit().edits());
    draft.remove(THROUGH, 1);
    assertThrows(ToolInputRefused.class, () -> draft.remove(THROUGH, 0));
  }
}
