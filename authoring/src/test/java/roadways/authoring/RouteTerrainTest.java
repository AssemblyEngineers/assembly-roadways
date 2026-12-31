package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Open the real ground records without opening a writable history or asking for peers.
class RouteTerrainTest {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private final RouteFixture site = new RouteFixture();
  private Box workArea;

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
    var problem = following(recorded(), Map.of());
    var fill = new Position(0, 1, 0);
    site.changed.put(fill, new BlockState("minecraft:dirt", Map.of()));
    site.builders.put(fill, new Builder(new Name("grade"), true));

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
  void aNaturalPierNeedsAReceiptEvenOnTheFollowingRoad() throws Exception {
    var problem = recorded();
    var pier = new Position(0, -1, 0);
    site.changed.put(pier, new BlockState("minecraft:stone", Map.of()));
    site.builders.put(pier, new Builder(new Name("span"), true));
    var prior = new BlockState("minecraft:dirt", Map.of());

    var built = terrain(following(problem, Map.of(pier, prior)));
    var column =
        RoadDeck.proposed(
                new Name("lane"),
                3,
                site.type,
                List.of(new Position(0, 0, 0), new Position(1, 0, 0)),
                List.of())
            .columns()
            .stream()
            .filter(c -> c.at().equals(new Position(0, 0, 0)))
            .findFirst()
            .orElseThrow();
    assertEquals("", built.checkDeck(column, 1, -1, 0, 1));
    for (var receipt :
        List.of(
            Map.<Position, BlockState>of(),
            Map.of(pier, new BlockState("minecraft:air", Map.of())))) {
      var terrain = terrain(following(problem, receipt));
      var stopped =
          assertThrows(RouteRequest.Failure.class, () -> terrain.checkDeck(column, 1, -1, 0, 1));
      assertTrue(stopped.getMessage().contains("(0, -1, 0)"));
    }
  }

  @Test
  void aFitMustIncludeTheChangedCellInItsWrittenArea() throws Exception {
    var problem = following(recorded(), Map.of());
    var at = new Position(0, 1, 0);
    site.changed.put(at, new BlockState("minecraft:dirt", Map.of()));
    site.builders.put(at, new Builder(new Name("grade"), true));
    workArea = new Box(new Position(0, -1, -1), new Position(1, 0, 1));
    var terrain = terrain(problem);
    var stopped = assertThrows(RouteRequest.Failure.class, () -> terrain.column(0, 0));
    assertTrue(stopped.getMessage().contains("(0, 1, 0)"));
  }

  private RouteTerrain terrain(Problem problem) throws Exception {
    return new RouteTerrain(new RouteRequest(problem, site), problem);
  }

  /// The accepted lane has a bridge over both stations and an earthwork fitting the lane.
  private Problem following(Problem problem, Map<Position, BlockState> first) {
    var lane = new Name("lane");
    var type = new Name("custom");
    var road =
        RoadMembers.element(
            "lane",
            Map.of(
                "line",
                site.members.get("through"),
                "radius",
                List.of(),
                "width",
                3L,
                "type",
                type));
    var catalog =
        GroundCatalog.read(site.stores.get("ground.aer"), site.stores.get("ground.aeground"));
    var member = catalog.members.get(lane.text());
    var peer =
        CapturedView.forward(
            Element.class,
            road,
            (method, args) -> method.equals("digest") ? ByteBuffer.wrap(member.road()) : null);
    var named =
        CapturedView.forward(
            Element.class,
            site.type,
            (method, args) -> method.equals("digest") ? ByteBuffer.wrap(member.type()) : null);
    return CapturedView.forward(
        Problem.class,
        problem,
        (method, args) ->
            switch (method) {
              case "named" -> named;
              case "peer" -> Optional.of(peer);
              case "incoming" -> incoming((DesignLink) args[0]);
              case "firstBlocks" -> first;
              default -> null;
            });
  }

  private List<DesignRow> incoming(DesignLink link) {
    var name =
        new Name(
            switch (link.kind().text()) {
              case "road" -> "lane";
              case "bridge" -> "span";
              case "earthwork" -> "grade";
              default -> throw new AssertionError(link.kind());
            });
    Map<Name, DesignValue> written =
        link.kind().text().equals("earthwork")
            ? Map.of(
                new Name("areas"),
                new DesignValue.Records(
                    List.of(Map.of(new Name("box"), new DesignValue.BoxValue(workArea)))))
            : Map.of();
    return List.of(
        new DesignRow(
            link.component(),
            link.kind(),
            name,
            link.reference(),
            List.of(link.subject().name()),
            false,
            written));
  }

  @Test
  void aSettledWallReadsOnlyItsCellEvenWithAPendingReturnOutsideTheCapture() throws Exception {
    var problem = recorded();
    var wall = new Position(2, 0, 0);
    var pending = new Position(3, 0, 0);
    var target = new BlockState("minecraft:stone_brick_wall", Map.of("north", "none"));
    var road = new Name("west");
    var bytes = site.stores.get("ground.aeground");
    var catalog = GroundCatalog.read(site.stores.get("ground.aer"), bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    var extra = wallAndReturn(catalog.anchor, wall, pending, target);
    var merged = ground.merge(Set.of(wall, pending), extra).encode(catalog.anchor);
    catalog.members.put(
        road.text(),
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], false, List.of(wall), null));
    catalog.entries.put(wall, new GroundCatalog.Entry(road, road, target, 0));
    var other = new Name("east");
    catalog.members.put(
        other.text(),
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], true, List.of(), List.of()));
    catalog.entries.put(pending, new GroundCatalog.Entry(other, null, AIR, 1));
    site.stores.put("ground.aeground", merged);
    site.stores.put("ground.aer", catalog.encode(merged));
    site.height = (x, z) -> -1;
    site.changed.put(wall, new BlockState(target.block(), Map.of("north", "low")));
    site.builders.put(wall, new Builder(road, true));
    site.missing = pending;

    var request = new RouteRequest(problem, site);
    var terrain = new RouteTerrain(request, problem, 3);
    assertEquals(-1, terrain.column(2, 0).ground());
    assertEquals(3, site.reads);

    site.missing = wall;
    var missing = new RouteTerrain(request, problem);
    var stopped = assertThrows(RouteRequest.Failure.class, () -> missing.column(2, 0));
    assertTrue(stopped.getMessage().contains("snapshot misses (2, 0, 0)"));
    assertEquals(new Box(new Position(2, -1, 0), new Position(2, 1, 0)), stopped.stop.box());
  }

  /// Add a second road's exact wall write and an unrelated pending return to the accepted fixture.
  private static GroundFile wallAndReturn(
      ByteBuffer anchor, Position wall, Position pending, BlockState target) {
    var out = new GroundWire.Writer(0x41454753, 5);
    out.bytes(RoadFiles.digest(anchor));
    out.word(-1);
    out.word(1);
    out.word(0);
    out.word(4);
    out.state(new BlockState("minecraft:stone", Map.of()));
    out.state(AIR);
    out.state(target);
    out.state(new BlockState("minecraft:bricks", Map.of()));
    out.word(2);
    for (var at : List.of(wall, pending)) {
      out.column(at);
      out.word(2);
      out.word(1);
      out.word(0);
      out.word(2);
      out.word(1);
      out.word(1);
      out.word(0);
      out.word(at.equals(wall) ? 2 : 1);
      out.word(at.equals(wall) ? 1 : 3);
    }
    return GroundFile.read(out.finish(), anchor);
  }

  private Problem recorded() throws Exception {
    site.bounds = new Box(new Position(0, -1, -1), new Position(3, 1, 1));
    workArea = site.bounds;
    site.members.put("through", List.of(new Position(0, 0, 0), new Position(1, 0, 0)));
    site.members.put("width", 3L);
    site.members.put("solved", ByteBuffer.allocate(0));
    site.height = (x, z) -> 0;
    site.stores.put("ground.aer", fixture("ground.aer"));
    site.stores.put("ground.aeground", fixture("ground.aeground"));
    return site.problem();
  }

  @Test
  void aLaterSnowAndGrassPairCannotReplaceTheOriginalGround() throws Exception {
    var problem = following(recorded(), Map.of());
    site.changed.put(new Position(0, -1, 0), new BlockState("minecraft:dirt", Map.of()));
    var grass = new Position(0, 0, 0);
    var snow = new Position(0, 1, 0);
    site.changed.put(grass, new BlockState("minecraft:grass_block", Map.of("snowy", "true")));
    site.changed.put(snow, new BlockState("minecraft:snow", Map.of("layers", "1")));
    site.builders.put(grass, new Builder(new Name("grade"), true));
    site.builders.put(snow, new Builder(new Name("grade"), true));

    var request = new RouteRequest(problem, site);
    var terrain = new RouteTerrain(request, problem);
    var deck =
        RoadDeck.proposed(
            request.route.name(), request.width, site.type, request.points, List.of());
    var column =
        deck.columns().stream().filter(c -> c.at().equals(grass)).findFirst().orElseThrow();
    assertTrue(terrain.checkDeck(column, 0, -1, 0, 1).contains("minecraft:snow at (0, 1, 0)"));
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

  @Test
  void gridExhaustionNamesTheStartAnchorOrTheDestinationOfTheActiveLeg() throws Exception {
    // The flat capture takes seven reads per column. Each eight-block leg samples every
    // column across the 13-block width, reusing the shared anchor's cross-section.
    assertSnapshotLimit(1, true, 0, 0, -6);
    assertSnapshotLimit(13 * 7, true, 1, 1, -6);
    assertSnapshotLimit(9 * 13 * 7, true, 2, 9, -6);
  }

  @Test
  void fittedExhaustionNamesTheDestinationOrExactWaypoint() throws Exception {
    assertSnapshotLimit(5 * 7, false, 1, 5, 0);
    assertSnapshotLimit(8 * 7, false, 1, 8, 0);
    assertSnapshotLimit(10 * 7, false, 2, 10, 0);
  }

  @Test
  void aDeckCheckRetainsTheFullColumnAndTheAnchorOfItsStation() throws Exception {
    // Survey all 17 center stations and the first edge before checking its occupied layers.
    assertSnapshotLimit(18 * 7, false, 0, 0, -6);
  }

  /// Use the same read counter as a full solve with a small limit on a two-leg road.
  private void assertSnapshotLimit(int limit, boolean grid, int point, int x, int z)
      throws Exception {
    site.bounds = new Box(new Position(-8, 40, -112), new Position(240, 70, 112));
    var points = List.of(new Position(0, 65, 0), new Position(8, 65, 0), new Position(16, 65, 0));
    site.members.put("through", points);
    site.reads = 0;
    var problem = site.problem();
    var request = new RouteRequest(problem, site);
    var terrain = new RouteTerrain(request, problem, limit);
    var search = new RouteGrid(request, terrain, RouteWeights.GROUND);
    var fit = new RouteFit(request, terrain, new RouteEndpoints(request, problem));

    var failure = assertThrows(RouteRequest.Failure.class, grid ? search::search : fit::direct);

    assertFalse(failure.recoverable);
    assertEquals(limit, site.reads);
    assertEquals(new Box(new Position(x, 40, z), new Position(x, 70, z)), failure.stop.box());
    assertEquals(
        new StopSubject(request.route.name(), RouteRequest.THROUGH, point),
        failure.stop.subject().orElseThrow());
    assertTrue(
        failure
            .getMessage()
            .contains(
                "Point "
                    + (point + 1)
                    + " in through at "
                    + RoadDeck.Refusal.coordinates(points.get(point))));
    assertTrue(failure.getMessage().contains("limit of " + limit + " snapshot reads"));
    assertTrue(failure.getMessage().contains("Split the route"));
  }

  private static ByteBuffer fixture(String name) throws Exception {
    var text = Files.readString(Path.of("../docs/fixtures/v1", name + ".hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }
}
