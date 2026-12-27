package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.extensions.ExtensionCalls.Notice;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.extensions.ExtensionSession.LoadedModule;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/// The old host must reject the actual component before consent or module startup.
@Timeout(120)
class RoadRejectionTest implements ExtensionSession.Host {
  @TempDir Path temporary;
  private List<Notice> notices = List.of();

  @Test
  void rejectsRoadwaysOnStudio220() throws Exception {
    assertEquals("2.2.0", StudioModule.API_VERSION);
    var jar = Files.readAllBytes(Path.of(System.getProperty("roadways.jar")));
    var digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar));
    var site = temporary.resolve("site");
    var components = Files.createDirectories(site.resolve(".ae/components"));
    Files.write(components.resolve(digest + ".jar"), jar);
    Files.writeString(
        site.resolve("ae.lock"),
        "{\"components\":{\"roadways\":\"sha256:" + digest + "\"},\"libraries\":{}}");

    var session =
        new ExtensionSession(
            site,
            temporary.resolve("state"),
            (_, _) -> fail("An incompatible module must never request consent"),
            notice -> fail(notice.message()),
            notice -> fail(notice.message()));
    try {
      SwingUtilities.invokeAndWait(() -> session.start(this));
      session.ready().get(60, TimeUnit.SECONDS);
      assertTrue(RoadWindow.edt(session::loadedModules).isEmpty());
      assertEquals(1, notices.size());
      var notice = notices.getFirst();
      assertTrue(notice.message().contains("roadways"));
      assertTrue(notice.details().contains("Extension Studio API: 2.2.1"));
      assertTrue(notice.details().endsWith("2.2.0"));
    } finally {
      SwingUtilities.invokeAndWait(session::close);
    }
  }

  @Override
  public ModuleContext createContext(String componentId) {
    return fail("Unexpected context for " + componentId);
  }

  @Override
  public void started(LoadedModule module) {
    fail("Unexpected module " + module.name());
  }

  @Override
  public void stopped(LoadedModule module) {
    fail("Unexpected module " + module.name());
  }

  @Override
  public void loadNotices(List<Notice> messages) {
    notices = messages;
  }
}
