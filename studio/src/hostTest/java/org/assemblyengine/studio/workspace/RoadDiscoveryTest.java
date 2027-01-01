package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.assemblyengine.studio.api.StudioModule;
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
    assertEquals("2.3.0", StudioModule.API_VERSION);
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
          List.of(
                  "road",
                  "route",
                  "avoid-box",
                  "junction",
                  "interchange",
                  "street-grid",
                  "type",
                  "kit",
                  "solve",
                  "solve-stale",
                  "take-out")
              .stream()
              .map(RoadWindow::action)
              .toList();
      assertEquals(
          actions, groups.getLast().commands().stream().map(command -> command.id()).toList());
      for (String action : actions)
        assertTrue(RoadWindow.edt(() -> window.view.siteActions().has(action)));
    }
  }

  @Test
  void listsRegularFilesAndRefusesBothKindsOfLink() throws Exception {
    assertEquals("2.3.0", StudioModule.API_VERSION);
    try (var window = new RoadWindow(temporary, Theme.DARK)) {
      var files =
          RoadWindow.edt(
              () -> window.view.extensionSession().loadedModules().getLast().context().siteFiles());
      var district = Files.createDirectory(window.site.resolve("roads/district"));
      Files.writeString(district.resolve("notes.txt"), "Builder notes");
      Files.writeString(district.resolve("empty"), "");
      Files.createSymbolicLink(district.resolve("alias"), Path.of("notes.txt"));
      Files.createSymbolicLink(district.resolve("outside"), Path.of("../.."));

      var entries = files.list("district");
      assertEquals(List.of("district/empty", "district/notes.txt"), entries);
      for (String entry : entries) {
        assertThrows(NotDirectoryException.class, () -> files.list(entry));
      }
      for (var link : List.of("district/alias", "district/outside")) {
        assertThrows(IllegalArgumentException.class, () -> files.list(link));
        assertThrows(IllegalArgumentException.class, () -> files.readText(link));
      }
      assertFalse(files.list("").isEmpty());
      assertEquals("Builder notes", files.readText("district/notes.txt"));
      assertEquals(0, files.readBytes("district/empty", 0).length);
    }
  }
}
