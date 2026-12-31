package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import javax.imageio.ImageIO;
import javax.swing.AbstractButton;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.view3d.View3dPane;

/// The pinned host has no public query for the module snapshots behind its painted switches. Read
/// the actual snapshots on the EDT, including layers that have no pickable geometry.
final class LayerChecks {
  private LayerChecks() {}

  static Map<String, Viewport.Overlay> snapshots(RoadWindow window)
      throws ReflectiveOperationException {
    var field = View3dPane.class.getDeclaredField("extensionOverlays");
    field.setAccessible(true);
    var overlays = field.get(window.view.view3dPane());
    var snapshot = overlays.getClass().getDeclaredMethod("snapshot", String.class);
    snapshot.setAccessible(true);
    var layers = overlays.getClass().getDeclaredMethod("layers");
    layers.setAccessible(true);
    var result = new LinkedHashMap<String, Viewport.Overlay>();
    for (var layer : (Iterable<?>) layers.invoke(overlays)) {
      var id = layer.getClass().getDeclaredMethod("id");
      id.setAccessible(true);
      String key = (String) id.invoke(layer);
      var drawing = (Viewport.Overlay) snapshot.invoke(overlays, key);
      if (drawing != null && !drawing.primitives().isEmpty()) result.put(key, drawing);
    }
    return result;
  }

  static boolean hasPlan(RoadWindow window, String caption) throws ReflectiveOperationException {
    var plan = snapshots(window).get("roadways/saved-plan");
    return plan != null && plan.caption().startsWith(caption);
  }

  static boolean keyVisible(RoadWindow window, Set<String> ids) {
    return ids.stream()
        .allMatch(id ->
            RoadWindow.find(
                    window.view,
                    AbstractButton.class,
                    button -> ("overlayLayer " + id).equals(button.getName()))
                != null);
  }

  /// The host's legend shelf can request another layout before the key fits. Capture after the
  /// checkboxes have been placed, without invalidating the layout again.
  static void save(RoadWindow window, Set<String> ids, String name) throws Exception {
    window.await(
        () -> {
          RoadWindow.layout(window.view);
          RoadProfileScreenshotTest.paint(window.view);
          return keyVisible(window, ids);
        },
        "visible switches for " + ids);
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    ImageIO.write(
        RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(window.view)),
        "png",
        directory.resolve(name + ".png").toFile());
  }

  /// Click the checkbox painted in the key, checking the host's saved switch state.
  static void toggle(RoadWindow window, String id) throws Exception {
    RoadWindow.edt(() -> RoadProfileScreenshotTest.paint(window.view));
    var button = window.button("overlayLayer " + id);
    var pane = window.view.view3dPane();
    RoadWindow.edt(() -> {
      assertTrue(button.getWidth() > 0 && button.getHeight() > 0, id);
      boolean shown = button.isSelected();
      RoadWindow.clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
      assertEquals(shown, pane.hiddenOverlays().contains(id), id);
      return null;
    });
  }
}
