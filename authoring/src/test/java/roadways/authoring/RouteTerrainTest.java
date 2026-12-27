package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Open the real ground records without opening a writable history or asking for peers.
class RouteTerrainTest {
  private final RouteFixture site = new RouteFixture();

  @Test
  void buriedWaterAndWaterloggingBothBlockTheFittedDeck() {
    site.height = (x, z) -> 90;
    var at = new Position(0, 65, 0);
    for (var state :
        List.of(
            new BlockState("minecraft:water", Map.of()),
            new BlockState("minecraft:stone_brick_wall", Map.of("waterlogged", "true")))) {
      site.changed.put(at, state);
      var stopped =
          org.junit.jupiter.api.Assertions.assertInstanceOf(
              org.assemblyengine.authoring.api.Stopped.class, site.solve());
      assertTrue(stopped.summary().contains("water"), stopped.summary());
    }
  }

  @Test
  void anOwnedStoneOrAirCellUnderTheBearingNeedsOriginalEvidence() {
    site.height = (x, z) -> 90;
    var at = new Position(0, 65, 0);
    site.builders.put(at, new Builder(new Name("ridge_road"), true));
    for (String block : List.of("minecraft:stone", "minecraft:air")) {
      site.changed.put(at, new BlockState(block, Map.of()));
      var stopped =
          org.junit.jupiter.api.Assertions.assertInstanceOf(
              org.assemblyengine.authoring.api.Stopped.class, site.solve());
      assertTrue(stopped.summary().contains("ridge_road changed this column"), stopped.summary());
    }
  }

  @Test
  void aRaisedOwnedDeckWithoutOriginalGroundStopsTheWholeSolve() {
    var at = new Position(112, 72, 0);
    site.changed.put(at, new BlockState("minecraft:gray_concrete", Map.of()));
    site.builders.put(at, new Builder(new Name("ridge_road"), true));
    var stopped =
        org.junit.jupiter.api.Assertions.assertInstanceOf(
            org.assemblyengine.authoring.api.Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("ridge_road changed this column"), stopped.summary());
  }

  @Test
  void aBuiltDeckAndLaterFillUseTheOriginalColumn() throws Exception {
    site.bounds = new Box(new Position(0, -1, -1), new Position(1, 1, 1));
    site.members.put("through", List.of(new Position(0, 0, 0), new Position(1, 0, 0)));
    site.members.put("width", 3L);
    site.height = (x, z) -> 0;
    site.stores.put("ground.aer", fixture("ground.aer"));
    site.stores.put("ground.aeground", fixture("ground.aeground"));
    var fill = new Position(0, 1, 0);
    site.changed.put(fill, new BlockState("minecraft:dirt", Map.of()));
    site.builders.put(fill, new Builder(new Name("grade"), true));

    var problem = site.problem();
    var request = new RouteRequest(problem, site);
    var terrain = new RouteTerrain(request, problem);

    assertEquals(0, terrain.column(0, 0).ground());
    assertEquals(0, terrain.column(0, 1).ground());
    assertEquals(0, terrain.column(1, 0).ground());
    assertEquals(0, terrain.column(1, -1).ground());

    site.builders.clear();
    var changed = new RouteTerrain(request, problem);
    var stopped = assertThrows(RouteRequest.Failure.class, () -> changed.column(0, 0));
    assertTrue(stopped.getMessage().contains("Cannot verify"));
  }

  @Test
  void aDownstreamCutWithoutEvidenceStopsInsteadOfInventingGround() throws Exception {
    site.builders.put(new Position(0, 65, 0), new Builder(new Name("grade"), true));
    var problem = site.problem();
    var terrain = new RouteTerrain(new RouteRequest(problem, site), problem);
    var stopped = assertThrows(RouteRequest.Failure.class, () -> terrain.column(0, 0));

    assertTrue(stopped.getMessage().contains("grade changed this column"));
    assertTrue(stopped.getMessage().contains("Restore the matching ground files"));
  }

  private static ByteBuffer fixture(String name) throws Exception {
    var text = Files.readString(Path.of("../docs/fixtures/v1", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }
}
