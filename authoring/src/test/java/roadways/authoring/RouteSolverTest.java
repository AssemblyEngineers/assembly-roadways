package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadPlan;

/// Exercise the actual solver entry point, including previews, checks and repeated solves.
class RouteSolverTest {
  private final RouteFixture site = new RouteFixture();

  @Test
  void bridgeClearanceUsesTheHighestWaterAcrossTheDeck() throws Exception {
    bridge();
    site.clearOverWater = 6;
    site.water = (x, z) -> z == 2 ? 62 : 58;
    site.height = (x, z) -> 56;
    var problem = site.problem();
    var request = new RouteRequest(problem, site);
    var terrain = new RouteTerrain(request, problem);
    var grid = new RouteGrid(request, terrain, RouteWeights.GROUND);
    var failure = assertThrows(RouteRequest.Failure.class, grid::search);
    assertEquals(2, failure.stop.box().min().z());
    var fit = new RouteFit(request, terrain, new RouteEndpoints(request, problem));
    assertNull(fit.direct());
    assertEquals(2, fit.failure().stop.box().min().z());

    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("water at Y62"), stopped.summary());
    assertTrue(stopped.summary().contains("at Y69 or higher"), stopped.summary());
    assertEquals(2, stopped.stops().getFirst().box().min().z());

    site.members.put("through", List.of(new Position(0, 69, 0), new Position(16, 69, 0)));
    var accepted = assertInstanceOf(Solution.class, site.solve());
    assertTrue(accepted.summary().contains("over water is 6 blocks"), accepted.summary());
    assertTrue(accepted.summary().contains("Check the carrier"), accepted.summary());
    assertEquals(accepted.summary(), assertInstanceOf(Solution.class, site.solve()).summary());
  }

  @Test
  void zeroClearanceKeepsTheRoadMinimumAtTheCenterAndEdges() {
    bridge();
    site.water = (x, z) -> z == 3 ? 64 : 63;
    var accepted = assertInstanceOf(Solution.class, site.solve());
    assertTrue(accepted.summary().contains("over water is 0 blocks"), accepted.summary());

    site.water = (x, z) -> 64;
    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("at Y66 or higher"), stopped.summary());
  }

  @Test
  void wetStandingEdgesKeepTheirPinsAndReportTheFill() {
    wetEdge();
    site.clearOverWater = 6;
    var accepted = assertInstanceOf(Solution.class, site.solve());
    assertTrue(
        accepted.summary().contains("Standing fill reaches water in 1 deck column"),
        accepted.summary());
    assertTrue(accepted.summary().contains("0 blocks on bridges"), accepted.summary());
    assertTrue(
        accepted.summary().contains("between water and the deck is 2 blocks"), accepted.summary());
  }

  @Test
  void aWetStandingEdgeChecksOwnershipFromBearingThroughPin() {
    wetEdge();
    var pin = new Position(8, 64, 3);
    site.builders.put(pin, new Builder(new Name("grade"), true));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("grade changed this column"), result.summary());
    assertTrue(result.summary().contains("original record"));

    site.builders.clear();
    site.builders.put(new Position(8, 63, 3), new Builder(new Name("grade"), true));
    var gap = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(gap.summary().contains("grade changed this column"), gap.summary());
  }

  @Test
  void aWetStandingEdgeRejectsObstructionsAndWaterAtThePin() {
    wetEdge();
    var pin = new Position(8, 64, 3);
    for (var block :
        List.of(
            new BlockState("minecraft:chest", Map.of()),
            new BlockState("minecraft:gray_concrete", Map.of()),
            new BlockState("minecraft:oak_fence", Map.of("waterlogged", "true")),
            new BlockState("minecraft:water", Map.of()))) {
      site.changed.put(pin, block);
      var stopped = assertInstanceOf(Stopped.class, site.solve());
      assertEquals(pin, stopped.stops().getFirst().box().min(), stopped.summary());
    }
    site.changed.clear();
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void onlyAStandingEdgeNeedsThePinBelowTheDeck() {
    wetEdge();
    var pin = new Position(8, 64, 3);
    site.protections.add(new Box(pin, pin));
    assertInstanceOf(Stopped.class, site.solve());
    bridge();
    assertInstanceOf(Solution.class, site.solve());
  }

  private void wetEdge() {
    bridge();
    site.height = (x, z) -> x == 8 && z == 3 ? 60 : 64;
    site.water = (x, z) -> x == 8 && z == 3 ? 62 : -64;
  }

  @Test
  void aBridgeReservesClearanceAboveTheRailing() {
    bridge();
    var at = new Position(8, 70, 3);
    site.protections.add(new Box(at, at));
    var protectedRoad = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(protectedRoad.summary().contains("protection"), protectedRoad.summary());

    site.protections.clear();
    site.changed.put(
        at,
        new org.assemblyengine.extension.api.space.BlockState(
            "minecraft:gray_concrete", java.util.Map.of()));
    var obstructed = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(obstructed.summary().contains("gray_concrete"), obstructed.summary());
    site.changed.clear();
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void aBridgeRailingMustFitTheHostEvenInsideATallerSite() {
    bridge();
    site.bounds = new Box(new Position(0, 2040, -3), new Position(16, 2055, 3));
    site.members.put("through", List.of(new Position(0, 2047, 0), new Position(16, 2047, 0)));
    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("railing exceeds the host height"), stopped.summary());

    site.members.put("through", List.of(new Position(0, 2046, 0), new Position(16, 2046, 0)));
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void aBridgeCannotClearRockAboveItsDriveWithAStandingPin() {
    bridge();
    site.height = (x, z) -> z == 1 ? 67 : 60;
    site.water = (x, z) -> z == 1 ? -64 : 63;
    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("bridge clearance"), stopped.summary());
  }

  private void bridge() {
    site.bounds = new Box(new Position(0, 40, -3), new Position(16, 100, 3));
    site.members.put("width", 7L);
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(16, 65, 0)));
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.height = (x, z) -> 60;
    site.water = (x, z) -> 63;
  }

  @Test
  void aBridgeWarnsWhenItCoversOnlyTheUpperHalfOfTallGrass() {
    bridge();
    site.height = (x, z) -> 58;
    site.water = (x, z) -> -64;
    site.changed.put(
        new Position(8, 64, 0), new BlockState("minecraft:tall_grass", Map.of("half", "lower")));
    site.changed.put(
        new Position(8, 65, 0), new BlockState("minecraft:tall_grass", Map.of("half", "upper")));
    var report = assertInstanceOf(Solution.class, site.solve());
    assertTrue(report.summary().contains("16 blocks on bridges"), report.summary());
    assertTrue(
        report
            .summary()
            .contains(
                "Warning. The road covers only the top of minecraft:tall_grass at (8, 65, 0)."),
        report.summary());
  }

  @Test
  void aBridgeDoesNotTreatAPlantSupportAsAnOccupiedPin() {
    bridge();
    site.changed.put(new Position(8, 64, 0), new BlockState("minecraft:gray_concrete", Map.of()));
    site.changed.put(new Position(8, 65, 0), new BlockState("minecraft:poppy", Map.of()));
    var report = assertInstanceOf(Solution.class, site.solve());
    assertFalse(report.summary().contains("Warning."), report.summary());
  }

  @Test
  void tiedRoadsDescribeTheirDifferentEarthwork() {
    site.bounds = new Box(new Position(0, 40, -3), new Position(96, 100, 3));
    site.members.put("width", 7L);
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(96, 65, 0)));
    site.height = (x, z) -> 64 + Math.min(5, (Math.min(x, 96 - x) + 4) / 8);
    var preview = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(preview.summary().contains("Estimated cut is"), preview.summary());
    assertTrue(preview.summary().contains("fill is"), preview.summary());
    assertFalse(preview.summary().contains("different course"));
  }

  @Test
  void impossibleWidthsStopBeforeAnyTerrainReadOrDeckFit() {
    site.members.put("width", 4095L);
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(8, 65, 0)));
    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("horizontal span"), stopped.summary());
    assertEquals(0, site.reads);
    site.bounds = new Box(new Position(0, 40, -2047), new Position(8, 100, 2047));
    var wide = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(wide.summary().contains("deck fitting limit"), wide.summary());
  }

  @Test
  void aNarrowPathCanStandButCannotCarryRailingsOverWater() {
    site.type = RoadMembers.type(RoadMembers.remainder("path", 2));
    site.members.put("width", 1L);
    assertInstanceOf(Solution.class, site.solve());

    site.height = (x, z) -> 60;
    site.water = (x, z) -> 63;
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("railings"), result.summary());

    site.members.put("width", 3L);
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void aDriveOnlyDeckNeedsSeparateRailingStripsOverWater() {
    site.type = RoadMembers.type(RoadMembers.remainder("drive", 0));
    site.height = (x, z) -> 60;
    site.water = (x, z) -> 63;
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("railings"), result.summary());

    site.type = RouteFixture.type(6, new Rational(1, 8));
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void theTunnelSettingControlsWhetherTheNarrowPathNeedsRails() {
    site.height = (x, z) -> 90;
    site.members.put("width", 1L);
    var strip = RoadMembers.remainder("path", 2);
    site.type = RoadMembers.type(strip);
    assertInstanceOf(Solution.class, site.solve());

    site.type = RoadMembers.type(java.util.Map.of("strips", List.of(strip), "tunnel_railings", 1));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("railings"), result.summary());
  }

  @Test
  void eachHangingWalkGroupMustConnectEvenWithoutTunnelRails() {
    site.members.put("width", 5L);
    site.height = (x, z) -> 60;
    site.water = (x, z) -> 63;
    var left = RoadMembers.strip("left", 2, 2);
    var raised =
        RoadMembers.strip(
            java.util.Map.of(
                "name",
                new Name("right"),
                "use",
                2,
                "width",
                3L,
                "up",
                3L,
                "paint",
                new Name("stone")));
    site.type = RoadMembers.type(left, raised);
    var bridge = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(bridge.summary().contains("disconnected"), bridge.summary());
    site.water = (x, z) -> -64;
    site.height = (x, z) -> 90;
    var tunnel = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(tunnel.summary().contains("disconnected"), tunnel.summary());

    site.type = RoadMembers.type(left, RoadMembers.strip("right", 2, 3));
    assertInstanceOf(Solution.class, site.solve());
    site.water = (x, z) -> 63;
    site.height = (x, z) -> 60;
    assertInstanceOf(Solution.class, site.solve());
  }

  @Test
  void aRailingFailureNamesTheDestinationOfTheSecondLeg() {
    site.members.put("width", 1L);
    site.members.put(
        "through",
        List.of(new Position(0, 65, 0), new Position(112, 65, 0), new Position(224, 65, 0)));
    site.type =
        RoadMembers.type(
            java.util.Map.of(
                "max_grade",
                new Rational(0, 1),
                "strips",
                List.of(RoadMembers.remainder("path", 2))));
    site.height = (x, z) -> x == 120 ? 60 : 64;
    site.water = (x, z) -> x == 120 ? 63 : -64;
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Point 3"), result.summary());
    assertTrue(result.summary().contains("railings"), result.summary());
    assertEquals(2, result.stops().getFirst().subject().orElseThrow().row().orElseThrow());
  }

  @Test
  void buriedWaterInTheSecondLegNamesItsDestination() {
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.height = (x, z) -> 90;
    site.members.put(
        "through",
        List.of(new Position(0, 65, 0), new Position(112, 65, 0), new Position(224, 65, 0)));
    site.changed.put(
        new Position(120, 65, 0),
        new org.assemblyengine.extension.api.space.BlockState(
            "minecraft:water", java.util.Map.of()));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Point 3"), result.summary());
    assertTrue(result.summary().contains("water"), result.summary());
    assertEquals(2, result.stops().getFirst().subject().orElseThrow().row().orElseThrow());
  }

  @Test
  void aShortSteepLegReportsTheGradeRatherThanDiscardedLateralMoves() {
    site.bounds = new Box(new Position(0, 40, -6), new Position(16, 100, 6));
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(16, 70, 0)));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("grade"), result.summary());
    assertFalse(result.summary().contains("bounds"));
  }

  @Test
  void aRoundedApproachPassesThroughAnExactRightAngleWaypoint() throws Exception {
    var point = new Position(96, 65, 0);
    site.members.put("through", List.of(new Position(0, 65, 0), point, new Position(96, 65, 96)));
    var result = assertInstanceOf(Solution.class, site.solve());
    var line = PlanWriter.read(result.data()).lines().getFirst();
    var deck =
        RoadDeck.proposed(new Name("ridge"), line.width(), site.type, line.corners(), line.radii());
    assertTrue(deck.stations().contains(point));
    assertTrue(line.radii().stream().anyMatch(radius -> radius > 6));
    assertTrue(result.summary().contains("The straight attempt failed"), result.summary());
    assertTrue(result.summary().contains("min_radius"), result.summary());
    assertTrue(line.radii().stream().allMatch(radius -> radius == 0 || radius >= 6));
    checkTrace(result.data(), deck, point);

    site.members.put("solved", result.data());
    var diagonal =
        List.of(new Position(0, 65, 0), new Position(48, 65, 48), new Position(96, 65, 96));
    site.members.put("through", diagonal);
    var changed = assertInstanceOf(Solution.class, site.solve());
    assertEquals(diagonal, PlanWriter.read(changed.data()).lines().getFirst().corners());
    assertTrue(
        changed.summary().contains("stretch between points 1 and 3 changed because"),
        changed.summary());
    assertTrue(changed.edits().isEmpty());
  }

  /// Read the published trailing lists independently of the writer. A chord between control corners
  /// would miss many of these positions, including stations on the rounded approach.
  private static void checkTrace(ByteBuffer bytes, RoadDeck deck, Position point) {
    var walk = deck.stations();
    var data = bytes.duplicate();
    assertEquals(2, data.get(4));
    assertEquals(3, data.getInt(5));
    data.position(data.limit() - 4 - 16 - 4 - 20 * walk.size());
    assertEquals(walk.size(), data.getInt());
    for (var at : walk) {
      assertEquals(at.x(), data.getInt());
      assertEquals(at.z(), data.getInt());
      assertEquals(at.y(), data.getInt());
      assertEquals(64, data.getInt());
      assertEquals(RouteSurface.NONE, data.getInt());
    }
    assertEquals(3, data.getInt());
    assertEquals(0, data.getInt());
    assertEquals(walk.indexOf(point), data.getInt());
    assertEquals(walk.size() - 1, data.getInt());
  }

  @Test
  void aHangingApproachNeedsNoStandingPin() throws Exception {
    site.height = (x, z) -> 90;
    site.members.put(
        "through",
        List.of(new Position(0, 65, 0), new Position(96, 65, 0), new Position(96, 65, 96)));
    site.protections.add(new Box(new Position(0, 64, 0), new Position(0, 64, 0)));
    var result = assertInstanceOf(Solution.class, site.solve());
    var line = PlanWriter.read(result.data()).lines().getFirst();
    assertTrue(line.radii().stream().anyMatch(radius -> radius >= 6));
  }

  @Test
  void aZeroGradeCannotBeBlamedOnTheSidesOfANarrowSite() {
    site.bounds = new Box(new Position(0, 40, -6), new Position(224, 100, 6));
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(224, 66, 0)));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("grade"), result.summary());
    assertFalse(result.summary().contains("bounds"));
  }

  @Test
  void anInteriorBarrierReportsTheDestinationOfTheFailedLeg() {
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.members.put(
        "through",
        List.of(new Position(0, 65, 0), new Position(112, 65, 0), new Position(224, 65, 0)));
    site.protections.add(new Box(new Position(120, 65, -112), new Position(120, 65, 112)));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Point 3"), result.summary());
    assertTrue(result.summary().contains("protection"), result.summary());
    assertEquals(2, result.stops().getFirst().subject().orElseThrow().row().orElseThrow());
  }

  @Test
  void theFirstBlockedDeckCellNamesPointOne() {
    site.protections.add(new Box(new Position(0, 65, 0), new Position(0, 65, 0)));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Point 1"), result.summary());
    assertEquals(0, result.stops().getFirst().subject().orElseThrow().row().orElseThrow());
  }

  @Test
  void theTransitionBudgetCountsIncomingStatesSeparately() throws Exception {
    var problem = site.problem();
    var request = new RouteRequest(problem, site);
    var grid = new RouteGrid(request, new RouteTerrain(request, problem), RouteWeights.GROUND, 10);
    var failure = assertThrows(RouteRequest.Failure.class, grid::search);
    assertTrue(failure.getMessage().contains("10 transitions"));
    assertFalse(failure.recoverable);
  }

  @Test
  void aFlatRoadNeedsNoChoiceAndProducesStableBytes() throws Exception {
    var result = assertInstanceOf(Solution.class, site.solve());
    var plan = PlanWriter.read(result.data());
    var line = plan.lines().getFirst();

    assertEquals(RoadPlan.MAIN, line.name());
    assertEquals(site.members.get("through"), line.corners());
    assertEquals(List.of(), line.radii());
    assertEquals(new Name("custom"), line.type());
    assertEquals(13, line.width());
    assertTrue(result.summary().contains("The road is 224 blocks long"));
    assertTrue(result.summary().contains("Estimated cut is 0 blocks and fill is 0 blocks"));
    assertTrue(result.summary().contains("Its steepest grade is 0.00%"));
    assertTrue(result.summary().contains("The straight line costs 4480.00"));
    assertEquals(List.of(members(line)), offered(result.summary()));
    assertFalse(result.summary().contains("choice"));
    var road = assertInstanceOf(DesignEdit.NewElement.class, result.edits().getFirst());
    assertEquals(new Name("ridge_road"), road.name());
    assertEquals(new Name("road"), road.kind());
    assertEquals(
        List.of("line", "radius", "width", "type", "follows"),
        road.members().stream().map(edit -> edit.member().text()).toList());
    assertEquals("ridge", road.members().getLast().text());
    assertEquals(road.name(), plan.proposals().getFirst().road());
    assertEquals(List.of("requireUnused", "requireUnlinked"), site.checks);
    site.members.put("solved", result.data());
    var repeat = assertInstanceOf(Solution.class, site.solve());
    assertTrue(repeat.edits().isEmpty());
    assertEquals("reportPrevious", site.checks.getLast());
    assertTrue(result.storeFiles().isEmpty());
    assertTrue(site.progress.size() > 2);
    assertEquals(result.data(), assertInstanceOf(Solution.class, site.solve()).data());
  }

  @Test
  void aPlantWarningFollowsOnlyTheOfferThatSplitsTheStem() throws Exception {
    site.height = (x, z) -> x >= 84 && x <= 140 && Math.abs(z) < 36 ? 90 : 64;
    site.members.put("choice", 0);
    var original = assertInstanceOf(Solution.class, site.solve());
    var ground = PlanWriter.read(original.data()).lines().getFirst();
    var cane = new BlockState("minecraft:sugar_cane", Map.of("age", "0"));
    site.changed.put(new Position(112, 65, 48), cane);
    site.changed.put(new Position(112, 66, 48), cane);
    site.members.remove("choice");

    var preview = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(preview.stops().isEmpty());
    assertTrue(
        preview
            .summary()
            .contains(
                members(ground)
                    + "\nWarning. Cannot give back the plant minecraft:sugar_cane at (112, 66, 48)"),
        preview.summary());
    assertEquals(1, preview.summary().lines().filter(row -> row.startsWith("Warning.")).count());

    site.members.put("choice", 0);
    var selected = assertInstanceOf(Solution.class, site.solve());
    assertEquals(original.data(), selected.data());
    assertTrue(
        selected.summary().contains("Warning. Cannot give back the plant minecraft:sugar_cane"));
  }

  @Test
  void theDeckCannotCoverOnlyTheUpperHalfOfAPlant() {
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.height = (x, z) -> x == 8 && z == 0 ? 63 : 64;
    site.changed.put(
        new Position(8, 64, 0), new BlockState("minecraft:tall_grass", Map.of("half", "lower")));
    site.changed.put(
        new Position(8, 65, 0), new BlockState("minecraft:tall_grass", Map.of("half", "upper")));
    var report = assertInstanceOf(Solution.class, site.solve());
    assertTrue(
        report
            .summary()
            .contains(
                "Warning. The road covers only the top of minecraft:tall_grass at (8, 65, 0)."),
        report.summary());
  }

  @Test
  void aPlantBelowTheRoadAndAKeptPairDoNotNeedWarnings() {
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.height = (x, z) -> x == 8 && z == 0 ? 63 : 64;
    site.changed.put(
        new Position(8, 64, 0), new BlockState("minecraft:sugar_cane", Map.of("age", "0")));
    site.changed.put(
        new Position(10, 65, 0), new BlockState("minecraft:tall_grass", Map.of("half", "lower")));
    site.changed.put(
        new Position(10, 66, 0), new BlockState("minecraft:tall_grass", Map.of("half", "upper")));
    site.changed.put(new Position(12, 66, 0), new BlockState("minecraft:poppy", Map.of()));
    var report = assertInstanceOf(Solution.class, site.solve());
    assertFalse(report.summary().contains("Warning."), report.summary());
  }

  @Test
  void aChosenRoadThatBecomesUnavailableNeedsAnotherDecision() throws Exception {
    site.type = RouteFixture.type(6, new Rational(0, 1));
    site.height = (x, z) -> x >= 84 && x <= 140 && Math.abs(z) < 36 ? 90 : 64;
    site.members.put("choice", 1);
    var original = assertInstanceOf(Solution.class, site.solve());
    site.members.put("solved", original.data());
    site.changed.put(
        new Position(112, 65, 0),
        new org.assemblyengine.extension.api.space.BlockState(
            "minecraft:water", java.util.Map.of()));

    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("chosen line is unavailable"), stopped.summary());
    assertTrue(stopped.summary().contains("The available road is "));
    site.members.remove("choice");
    var available = assertInstanceOf(Solution.class, site.solve());
    var line = PlanWriter.read(available.data()).lines().getFirst();
    assertEquals(List.of(members(line)), offered(stopped.summary()));
    assertEquals(List.of(members(line)), offered(available.summary()));
  }

  @Test
  void aRidgeOffersBothLinesWithoutWritingAnythingUntilTheBuilderChooses() throws Exception {
    site.height = (x, z) -> x >= 84 && x <= 140 && Math.abs(z) < 36 ? 90 : 64;
    var preview = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(preview.summary().contains("Follow the ground for the first road"));
    assertTrue(preview.summary().contains("Favor a shorter road for the second"));
    assertTrue(preview.summary().contains("choice = follow_ground"), preview.summary());
    assertTrue(preview.summary().contains("choice = favor_shorter"));
    assertEquals(2, preview.summary().split("steepest grade", -1).length - 1);
    assertTrue(preview.stops().isEmpty());
    assertTrue(site.checks.isEmpty());

    site.members.put("choice", 0);
    var ground = assertInstanceOf(Solution.class, site.solve());
    site.members.put("choice", 1);
    var shorter = assertInstanceOf(Solution.class, site.solve());
    var first = PlanWriter.read(ground.data()).lines().getFirst();
    var second = PlanWriter.read(shorter.data()).lines().getFirst();
    assertNotEquals(first.corners(), second.corners());
    var expected = List.of(members(first), members(second));
    assertEquals(expected, offered(preview.summary()));
    assertEquals(expected, offered(ground.summary()));
    assertEquals(expected, offered(shorter.summary()));
    assertTrue(ground.summary().contains("first road is selected"));
    assertTrue(ground.summary().contains("when following the ground"));
    assertTrue(ground.summary().contains("when favoring a shorter road"));
    assertFalse(ground.summary().contains("follow_ground"));
    assertFalse(ground.summary().contains("favor_shorter"));
    assertTrue(first.corners().size() <= 10, first.corners().toString());
    assertTrue(shorter.summary().contains("second road is selected"));

    var problem = site.problem();
    var request = new RouteRequest(problem, site);
    var comparison =
        RouteComparison.search(
            request, new RouteTerrain(request, problem), new RouteEndpoints(request, problem));
    var line = comparison.ground().line();
    assertTrue(
        ground.summary().contains("Its cost is " + line.cost(RouteWeights.GROUND).decimal(2)));
    assertTrue(
        ground
            .summary()
            .contains(
                "The straight line costs "
                    + comparison.straight().line().cost(RouteWeights.GROUND).decimal(2)));
    assertTrue(line.length() > comparison.shorter().line().length());
    assertTrue(line.tunnel() < comparison.shorter().line().tunnel());
    assertTrue(
        line.cost(RouteWeights.GROUND)
                .compareTo(comparison.straight().line().cost(RouteWeights.GROUND))
            < 0);
  }

  /// Compare the review with the saved plan independently of the road editor's formatter.
  private static String members(RoadPlan.Line line) {
    var corners = line.corners().stream().map(p -> List.of(p.x(), p.y(), p.z())).toList();
    return "line = " + corners + "\nradius = " + line.radii();
  }

  private static List<String> offered(String summary) {
    var rows = summary.lines().toList();
    var offers = new java.util.ArrayList<String>();
    for (int i = 0; i < rows.size(); i++) {
      if (rows.get(i).startsWith("line = ")) {
        offers.add(rows.get(i) + "\n" + rows.get(i + 1));
      }
    }
    return offers;
  }

  @Test
  void aNegativeDirectionAndIntermediateHeightArePreservedExactly() throws Exception {
    site.members.put(
        "through",
        List.of(new Position(224, 65, 0), new Position(112, 68, 0), new Position(0, 65, 0)));
    site.members.put("choice", 0);
    var result = assertInstanceOf(Solution.class, site.solve());
    var line = PlanWriter.read(result.data()).lines().getFirst();
    assertEquals(List.of(members(line)), offered(result.summary()));
    var deck =
        RoadDeck.proposed(new Name("ridge"), line.width(), site.type, line.corners(), line.radii());

    assertTrue(deck.stations().contains(new Position(112, 68, 0)));
    assertEquals(new Position(224, 65, 0), deck.stations().getFirst());
    assertEquals(new Position(0, 65, 0), deck.stations().getLast());
  }

  @Test
  void aProtectedOuterEdgeAndAnAvoidBoxCannotBeIgnored() {
    site.protections.add(new Box(new Position(224, 65, 6), new Position(224, 65, 6)));
    var blocked = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(blocked.summary().contains("protection"), blocked.summary());
    site.protections.clear();
    site.avoid(new Box(new Position(224, 69, 6), new Position(224, 69, 6)));
    var avoid = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(avoid.summary().contains("avoid"), avoid.summary());
  }

  @Test
  void missingTerrainStopsBothAlternativesWithTheBoxToFetch() {
    site.missing = new Position(2, 97, 6);
    var result = assertInstanceOf(Stopped.class, site.solve());

    assertTrue(result.summary().contains("Fetch the box"));
    assertEquals(
        new Box(new Position(2, 40, 6), new Position(2, 100, 6)), result.stops().getFirst().box());
  }

  @Test
  void anImpossibleGradeReportsThePointAndTheLimit() {
    site.type = RouteFixture.type(0, new Rational(0, 1));
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(224, 66, 0)));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Point 2"), result.summary());
    assertTrue(result.summary().contains("grade"), result.summary());
  }

  @Test
  void aCancellationDuringTheSearchLeavesNoOffer() {
    site.cancelAfter = 12;
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("canceled"));
    assertEquals(12, site.progress.size());
  }

  @Test
  void aPreviewOnlyPlanStillNeedsItsFirstRoad() throws Exception {
    String bytes = Files.readString(Path.of("../docs/fixtures/v1/route.plan.hex"));
    var prior = ByteBuffer.wrap(HexFormat.of().parseHex(bytes.replaceAll("\\s", "")));
    prior.putInt(241, 0);
    var crc = new java.util.zip.CRC32();
    crc.update(prior.array(), 0, 245);
    prior.putInt(245, (int) crc.getValue()).limit(249);
    site.members.put("solved", prior);
    site.members.put("road", new Name("orchard"));

    var result = assertInstanceOf(Solution.class, site.solve());
    var road = assertInstanceOf(DesignEdit.NewElement.class, result.edits().getFirst());
    assertEquals(new Name("orchard"), road.name());
    assertEquals(road.name(), PlanWriter.read(result.data()).proposals().getFirst().road());
    site.members.put("solved", result.data());
    site.members.put("road", new Name("other"));
    var repeated = assertInstanceOf(Solution.class, site.solve());
    assertTrue(repeated.edits().isEmpty());
    assertEquals(road.name(), PlanWriter.read(repeated.data()).proposals().getFirst().road());
  }

  @Test
  void aRefitExplainsChangesBetweenRetainedAnchors() throws Exception {
    var points = List.of(new Position(0, 65, 0), new Position(64, 65, 0), new Position(224, 65, 0));
    site.members.put("through", points);
    site.members.put("choice", 0);
    var original = assertInstanceOf(Solution.class, site.solve());
    site.members.put("solved", original.data());
    site.members.put("through", List.of(new Position(0, 66, 0), points.get(1), points.getLast()));
    var local = assertInstanceOf(Solution.class, site.solve());
    assertFalse(local.summary().contains("leg between points"), local.summary());

    var old = PlanWriter.read(original.data());
    var bend =
        new RoadPlan.Line(
            RoadPlan.MAIN,
            13,
            old.type(),
            List.of(
                points.getFirst(),
                points.get(1),
                new Position(128, 65, 0),
                new Position(144, 65, 16),
                new Position(208, 65, 16),
                points.getLast()),
            List.of(0L, 8L, 8L, 8L));
    var detour =
        new PlanWriter.Plan(
            old.owner(),
            ByteBuffer.wrap(old.design()),
            new RoadSettings(0, 6, 8, 4),
            null,
            new PlanWriter.Input(old.type(), ByteBuffer.wrap(old.typeDigest())),
            List.of(),
            List.of(bend),
            old.proposals());
    site.members.put("solved", PlanWriter.write(detour));
    var changed = assertInstanceOf(Solution.class, site.solve());
    assertTrue(
        changed.summary().contains("leg between points 2 and 3 changed because"),
        changed.summary());
    assertTrue(changed.edits().isEmpty());
  }

  @Test
  void movingTheSecondPointAlsoReportsARefitAtTheFarEnd() {
    var points =
        List.of(
            new Position(0, 65, 0),
            new Position(32, 65, 0),
            new Position(64, 65, 0),
            new Position(224, 65, 0));
    var type = new Name("custom");
    var previous =
        new RoadPlan.Line(
            RoadPlan.MAIN,
            13,
            type,
            List.of(
                points.getFirst(),
                new Position(32, 66, 0),
                points.get(2),
                new Position(128, 65, 0),
                new Position(144, 65, 16),
                new Position(208, 65, 16),
                points.getLast()),
            List.of(0L, 0L, 8L, 8L, 8L));
    var current = new RoadPlan.Line(RoadPlan.MAIN, 13, type, points, List.of(0L, 0L));

    var explanation = RouteChange.describe(points, previous, current);
    assertTrue(explanation.contains("stretch between points 1 and 4 changed because"), explanation);
  }

  @Test
  void aNewSearchKeepsThePreviousProposalEvenWhenTheTypeChanges() throws Exception {
    String bytes = Files.readString(Path.of("../docs/fixtures/v1/route-editable.plan.hex"));
    site.members.put(
        "solved", ByteBuffer.wrap(HexFormat.of().parseHex(bytes.replaceAll("\\s", ""))));
    var result = assertInstanceOf(Solution.class, site.solve());
    assertEquals(2, result.data().get(4));
    assertEquals(3, result.data().getInt(5));
    var plan = PlanWriter.read(result.data());
    assertEquals(new Name("ridge_road"), plan.proposals().getFirst().road());
    assertEquals(1, plan.proposals().size());
    assertTrue(result.edits().isEmpty());
  }

  @Test
  void aLongRouteKeepsTheFullDeckAndBoundedSnapshotReads() throws Exception {
    checkProfile(2000);
  }

  @Test
  void aFullHeightFiveHundredBlockProfileFitsTheReadBudget() throws Exception {
    checkProfile(500);
  }

  private void checkProfile(int length) throws Exception {
    site.bounds = new Box(new Position(0, -64, 0), new Position(length + 31, 319, 191));
    site.height = (x, z) -> surface(x) - (wet(x) ? 6 : 0);
    site.water = (x, z) -> wet(x) ? surface(x) - 2 : -64;
    var end = new Position(length + 16, surface(length + 16) + 1, 96);
    site.members.put("through", List.of(new Position(16, 69, 96), end));
    site.members.put("choice", 0);

    var outcome = site.solve();
    var result = assertInstanceOf(Solution.class, outcome, outcome.toString());
    var line = PlanWriter.read(result.data()).lines().getFirst();
    var deck =
        RoadDeck.proposed(new Name("ridge"), line.width(), site.type, line.corners(), line.radii());
    assertEquals(length + 1, deck.stations().size());
    assertEquals(end, deck.stations().getLast());
    assertTrue(site.reads < 16777216);
  }

  private static int surface(int x) {
    int valley = 64 - Math.max(0, 16 - Math.abs(x % 256 - 128) / 4);
    return valley + Math.abs(x % 96 - 48) / 12 + 2;
  }

  private static boolean wet(int x) {
    return (x - 16) % 256 >= 24 && (x - 16) % 256 < 40;
  }

  @Test
  void aLongerRequestStopsBeforeReadingTerrain() {
    site.bounds = new Box(new Position(-8, 40, -112), new Position(5000, 100, 112));
    site.members.put("through", List.of(new Position(0, 65, 0), new Position(4097, 65, 0)));

    var stopped = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(stopped.summary().contains("4,096-block search limit"));
    assertEquals(0, site.reads);
  }

  @Test
  void aMissingHistoryFileStopsInsteadOfGuessingAtOriginalGround() {
    site.stores.put("ground.aer", ByteBuffer.allocate(32));
    var result = assertInstanceOf(Stopped.class, site.solve());
    assertTrue(result.summary().contains("Restore both ground.aer and ground.aeground"));
  }
}
