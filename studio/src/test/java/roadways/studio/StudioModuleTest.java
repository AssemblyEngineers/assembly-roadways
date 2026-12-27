package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.testkit.StudioModuleChecks;
import org.assemblyengine.studio.testkit.TokenLint;
import org.junit.jupiter.api.Test;

/// Runs the module against Studio's published testkit.
class StudioModuleTest {
  @Test
  void usesTheStudioApiWithSafeFileListing() {
    assertEquals("2.2.1", StudioModule.API_VERSION);
  }

  @Test
  void startsAndClosesInTheStudioContext() {
    StudioModuleChecks.assertClosesCleanly(new RoadwaysStudio());
  }

  @Test
  void usesStudioDesignTokens() throws IOException {
    TokenLint.assertUsesTokens(Path.of("src/main/java"));
  }
}
