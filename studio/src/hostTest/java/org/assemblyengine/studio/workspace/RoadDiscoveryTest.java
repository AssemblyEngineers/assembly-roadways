package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// Verify the installed component's identity and toolbar registration in the real workspace.
@Timeout(120)
class RoadDiscoveryTest {
  @TempDir Path temporary;

  @Test
  void loadsAllThreeModules() throws Exception {
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      var names = List.of("earthworks", "urban_infrastructure", "roadways");
      assertEquals(names, window.modules);
      var loaded = RoadWindow.edt(() -> window.view.extensionSession().loadedModules());
      assertEquals(names, loaded.stream().map(module -> module.name()).toList());
      var jar = Files.readAllBytes(Path.of(System.getProperty("roadways.jar")));
      assertEquals(
          "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar)),
          loaded.getLast().fingerprint());
      var groups = RoadWindow.edt(() -> window.view.workspaceToolbar().extensionGroups());
      assertEquals("Roadways", groups.getLast().title());
      var actions =
          List.of("road", "street-grid", "type", "kit", "solve", "solve-stale").stream()
              .map(RoadWindow::action)
              .toList();
      assertEquals(
          actions, groups.getLast().commands().stream().map(command -> command.id()).toList());
      for (String action : actions)
        assertTrue(RoadWindow.edt(() -> window.view.siteActions().has(action)));
    }
  }
}
