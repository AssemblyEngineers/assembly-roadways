package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import earthworks.authoring.Formation;
import earthworks.authoring.GroundHistory;
import org.junit.jupiter.api.Test;
import urban_infrastructure.SteppedHeights;
import urban_infrastructure.authoring.StructureLine;

/// Exercises the published classes that a road solver will use.
class LibraryTest {
  @Test
  void resolvesTheExportedGroundAndLineLibraries() {
    assertDoesNotThrow(() -> {
      Class.forName(GroundHistory.class.getName());
      Class.forName(Formation.class.getName());
      Class.forName(StructureLine.class.getName());
      Class.forName(SteppedHeights.class.getName());
    });
  }
}
