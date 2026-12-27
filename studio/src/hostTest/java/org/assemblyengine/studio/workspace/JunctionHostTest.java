package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/// Exercise both input routes through Studio's own review surfaces on a private, offline site.
@Timeout(360)
class JunctionHostTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void changesTheCrossingAndWithdrawsIt(boolean keyboard) throws Exception {
    try (var window = RoadWindow.junction(temporary, Theme.DARK)) {
      var flow = new JunctionFlow(window, keyboard);
      if (!keyboard) {
        flow.cancelPick();
        flow.manualPlace();
      }
      flow.ask();
      flow.signals();
      flow.roundabout();
      flow.takeOut();
    }
  }
}
