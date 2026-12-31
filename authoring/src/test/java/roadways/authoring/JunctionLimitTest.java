package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Refusal;
import urban_infrastructure.Solved;

/// Check size before painting, without a capture, kit or store.
final class JunctionLimitTest {
  private static final Name MEETING = new Name("meeting");
  private static final Position CENTER = new Position(0, 64, 0);
  private static final Box SITE =
      new Box(new Position(-6000, 0, -6000), new Position(6000, 100, 6000));

  private static RoadDeck road(String name, int x, int z) {
    var line = List.of(new Position(-x, 64, -z), new Position(x, 64, z));
    return RoadDeck.lay(
        RoadMembers.element(name, Map.of("width", 1L, "line", line)),
        RoadMembers.type(RoadMembers.remainder("lane", 0)));
  }

  @Test
  void aLargeCornerStopsDuringTheDiskFill() {
    var roads = List.of(road("east", 5000, 0), road("north", 0, 5000));
    var names = roads.stream().map(RoadDeck::name).toList();
    var refusal =
        assertThrows(
            Refusal.class, () -> JunctionOutline.lay(MEETING, CENTER, names, 2000, roads, SITE, 4));
    assertTrue(refusal.getMessage().contains("16 MiB"));
    assertEquals(CENTER, refusal.stop().box().min());
  }

  @Test
  void aLargeRaiseStopsBeforeReadingTheKitOrExpandingTheLayers() {
    var road = road("east", 10, 0);
    var strip =
        new RoadDeck.Strip(new Name("a"), RoadDeck.Use.DRIVE, 0, 1, Long.MAX_VALUE, new Name("b"));
    var column =
        new JunctionOutline.Column(CENTER, road, 10, 0, strip, Optional.empty(), Optional.empty());
    var outline = new JunctionOutline(MEETING, CENTER, 0, List.of(), Map.of(CENTER, column));
    var refusal =
        assertThrows(
            Refusal.class,
            () ->
                JunctionSurface.paint(
                    RoadMembers.element("meeting", Map.of()), outline, List.of()));
    assertTrue(refusal.getMessage().contains("16 MiB"));
  }

  @Test
  void aRoadWithinTheHostLimitCanStillExceedTheJunctionLayerBudget() {
    var raised =
        RoadMembers.strip(
            Map.of("name", new Name("lane"), "use", 0, "paint", new Name("asphalt"), "up", 1000L));
    var element =
        RoadMembers.element(
            "east",
            Map.of(
                "line", List.of(new Position(-120, 64, 0), new Position(120, 64, 0)), "width", 3L));
    var site = new Box(SITE.min(), new Position(6000, 1500, 6000));
    var deck = RoadSolver.deck(element, RoadMembers.type(raised), site);
    var refusal =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    MEETING, CENTER, List.of(deck.name()), 110, List.of(deck), site, 4));
    assertTrue(refusal.getMessage().contains("16 MiB"));
  }

  @Test
  void theMinimumCountsEveryColumnAndPlacementOnce() {
    var limit = new JunctionLimit(MEETING, CENTER, () -> false);
    int maximum = Solved.MAX_BYTES / 56;
    limit.columns(maximum);
    assertThrows(Refusal.class, () -> limit.columns(maximum + 1));
    var roads = List.of(road("east", 10, 0), road("north", 0, 10));
    var outline =
        JunctionOutline.lay(
            MEETING, CENTER, roads.stream().map(RoadDeck::name).toList(), 4, roads, SITE, 4);
    assertTrue(outline.owns(new Position(1, 64, 1)));
    assertTrue(outline.owns(CENTER));
  }

  @Test
  void aRoadSolveCanCancelWhileCheckingAnAlternativeJunction() {
    var site = new FollowerSite();
    var road =
        site.road(
            "lane",
            List.of(new Position(16, 65, 40), new Position(40, 65, 40), new Position(40, 65, 60)),
            null);
    road.follows = false;
    road.width = 7;
    road.radii = List.of(8L);
    var mark =
        RoadMembers.strip(
            Map.of(
                "name",
                new Name("school"),
                "back",
                1L,
                "deep",
                3L,
                "on",
                1L,
                "off",
                1L,
                "paint",
                new Name("white")));
    var type = RoadMembers.element("marked", Map.of("marks", List.of(mark)));
    var junction =
        RoadMembers.element(
            "meeting",
            Map.of("roads", List.of(road.name), "at", List.of(38L, 65L, 42L), "type", type.name()));
    var trial = new AtomicBoolean();
    var queries = new AtomicInteger();
    var problem =
        CapturedView.forward(
            Problem.class,
            site.problem(road),
            (method, args) -> {
              if (method.equals("peersNear") && args[0].equals(new Name("junction"))) {
                if (queries.incrementAndGet() > 1) {
                  trial.set(true);
                }
                return List.of(junction);
              }
              if (method.equals("peers") && args[0].equals(new Name("junction_type"))) {
                return List.of(type);
              }
              return null;
            });
    var job =
        CapturedView.forward(
            Job.class, site.job, (method, args) -> method.equals("cancelled") ? trial.get() : null);
    var result = assertInstanceOf(Stopped.class, new RoadSolver().solve(problem, job));
    assertTrue(trial.get(), result.summary());
    assertTrue(result.summary().contains("canceled"), result.summary());
  }

  @Test
  void cancellationStopsTheCornerAndAnAlreadyCanceledJobReturnsNoOffer() {
    var roads = List.of(road("east", 50, 0), road("north", 0, 50));
    var names = roads.stream().map(RoadDeck::name).toList();
    var polls = new AtomicInteger();
    var refusal =
        assertThrows(
            Refusal.class,
            () ->
                JunctionOutline.lay(
                    MEETING,
                    CENTER,
                    names,
                    25,
                    roads,
                    SITE,
                    4,
                    () -> polls.incrementAndGet() == 800));
    assertTrue(refusal.getMessage().contains("canceled"));
    var target = RoadMembers.element("meeting", Map.of());
    var problem =
        (Problem)
            Proxy.newProxyInstance(
                Problem.class.getClassLoader(),
                new Class<?>[] {Problem.class},
                (_, method, args) ->
                    switch (method.getName()) {
                      case "element" -> target;
                      case "bounds" -> SITE;
                      default -> throw new AssertionError(method);
                    });
    var job =
        (Job)
            Proxy.newProxyInstance(
                Job.class.getClassLoader(),
                new Class<?>[] {Job.class},
                (_, method, args) -> {
                  if (method.getName().equals("cancelled")) {
                    return true;
                  }
                  throw new AssertionError(method);
                });
    var result = assertInstanceOf(Stopped.class, new JunctionSolver().solve(problem, job));
    assertTrue(result.stops().getFirst().reason().contains("canceled"));
  }
}
