package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.junit.jupiter.api.Test;

/// Count the actual market and cross columns in the installed city, including the corners where the
/// ownership changes. Exercise the selected road's marks through the public testkit.
class CityMeetingTest {
  private final Path city = Path.of(System.getProperty("roadways.city"), "roads");
  private final String market = "data/solved/market.detail";
  private final String cross = "data/solved/cross.detail";

  @Test
  void drawsEachSharedColumnAndRefreshesOnlyTheSelectedMember() throws Exception {
    var files =
        new StrictSite(
            Map.of("", List.of("streets.ae", "data"), "data/solved", List.of(market, cross)),
            Map.of());
    var context =
        new FakeStudioContext(
            "dark", Map.of("streets.ae", Files.readString(city.resolve("streets.ae"))));
    var module = new RoadwaysStudio();
    var marketBytes = Files.readAllBytes(city.resolve(market));
    var crossBytes = Files.readAllBytes(city.resolve(cross));
    SwingUtilities.invokeAndWait(() -> {
      context.setBinaryFile(market, marketBytes);
      context.setBinaryFile(cross, crossBytes);
      module.start(files.wrap(context));
    });
    try {
      context.runBackgroundTasks();
      select(context, "market", SolveState.CURRENT);
      SwingUtilities.invokeAndWait(() -> {
        var overlay = context.readOverlay("road-meetings");
        assertEquals(119, count(overlay, "cross"));
        assertEquals(50, count(overlay, "market"));
        var pick = (Viewport.Pickable) overlay.primitives().getFirst();
        context.pickOverlayItem("road-meetings", pick.description());
        var profile = context.readProfile("road-section");
        var mark =
            profile.markers().stream()
                .filter(m -> m.label().equals(pick.description()))
                .findFirst()
                .orElseThrow();
        assertEquals(mark.distance(), profile.selectedAt().orElseThrow());
        var at = mark.cells().orElseThrow().min();
        assertEquals(
            new Workspace.Point(at.x() + 0.5, at.y() + 0.5, at.z() + 0.5),
            context.camera().current().target());
      });
      select(context, "market", SolveState.STALE);
      SwingUtilities.invokeAndWait(() -> {
        var overlay = context.readOverlay("road-meetings");
        assertEquals(119, count(overlay, "cross"));
        assertTrue(overlay.caption().contains("Stale"));
        assertTrue(
            overlay.primitives().stream()
                .allMatch(item -> ((Viewport.Pickable) item).description().startsWith("Stale")));
      });
      assertEquals(1, files.reads().stream().filter(cross::equals).count());
      assertEquals(2, files.reads().stream().filter(market::equals).count());
      assertEquals(List.of("", "data/solved"), files.listed());

      // Losing columns can still name their saved winner, but its absent details can no
      // longer establish a measured shared patch.
      select(context, "cross", SolveState.ABSENT);
      select(context, "market", SolveState.CURRENT);
      SwingUtilities.invokeAndWait(() -> {
        var profile = context.readProfile("road-section");
        assertTrue(
            profile.markers().stream()
                .noneMatch(mark -> mark.label().startsWith("cross · Saved owner")));
      });
    } finally {
      SwingUtilities.invokeAndWait(() -> {
        module.close();
        context.close();
      });
    }
  }

  private static long count(Viewport.Overlay overlay, String owner) {
    return overlay.primitives().stream()
        .map(Viewport.Pickable.class::cast)
        .filter(item -> item.description().contains("Saved owner " + owner))
        .flatMap(item -> item.parts().stream())
        .filter(Viewport.Outline.class::isInstance)
        .count();
  }

  private static void select(FakeStudioContext context, String name, SolveState state)
      throws Exception {
    var element = new Workspace.Element(name, Optional.of("streets.ae"), Map.of("detail", state));
    SwingUtilities.invokeAndWait(() -> context.select(new Workspace.Selected(List.of(element))));
    context.runBackgroundTasks();
  }
}
