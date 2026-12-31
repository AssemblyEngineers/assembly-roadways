package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.RouteReviewHostTest.ink;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// Compare a solved diagonal with a new rounded route through a required right-angle point.
@Timeout(240)
class RouteReviewScreenshotTest {
  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsEachSideOnTheMapAndProfile(Theme theme) throws Exception {
    try (var window = RoadWindow.grid(temporary, theme)) {
      RouteReviewHostTest.offerChange(window);
      var proposed = RouteReviewHostTest.top(window);
      assertTrue(ink(proposed, "cad-selection") > 50, "The selected through shape");
      assertTrue(ink(proposed, "cad-role-4") > 50, "The measured proposal");
      save(window, theme, "proposed");
      RouteReviewHostTest.compare(window, false, false);
      assertTrue(ink(RouteReviewHostTest.top(window), "cad-role-2") > 50, "The saved line");
      save(window, theme, "before");
      RouteReviewHostTest.profile(window);
      assertTrue(ink(window.picture(), "cad-role-2") > 50, "The saved profile");
      save(window, theme, "before-profile");
      RouteReviewHostTest.compare(window, true, true);
      assertTrue(ink(window.picture(), "cad-role-4") > 50, "The proposed profile");
      save(window, theme, "proposed-profile");
      window.choose("Reject changes", "proposal.reject");
      RouteReviewHostTest.closed(window);
    }
  }

  private static void save(RoadWindow window, Theme theme, String side) throws Exception {
    var directory = Path.of(System.getProperty("roadways.screenshots"));
    Files.createDirectories(directory);
    var file = directory.resolve("route-review-" + side + "-" + theme.id() + ".png");
    ImageIO.write(window.picture(), "png", file.toFile());
  }
}
