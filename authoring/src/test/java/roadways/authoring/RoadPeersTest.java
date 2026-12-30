package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The Engine supplies the neighborhoods. Check which places and references the solver asks for.
final class RoadPeersTest {
  private final Position start = new Position(4, 70, 6);
  private final Position bend = new Position(24, 65, 6);
  private final Position end = new Position(24, 62, -12);
  private final Element target = element("target", Map.of("line", List.of(start, bend, end)));
  private final Element crossing =
      element(
          "crossing",
          Map.of("type", new Name("street"), "line", List.of(bend, new Position(24, 65, 42))));
  private final Element continuation =
      element(
          "continuation",
          Map.of("type", new Name("street"), "line", List.of(end, new Position(24, 62, -35))));
  private final Element distant =
      element(
          "distant",
          Map.of(
              "type",
              new Name("street"),
              "line",
              List.of(new Position(24, 65, 42), new Position(66, 65, 42))));
  private final List<Box> asked = new ArrayList<>();
  private final List<Box> junctionBoxes = new ArrayList<>();
  private final List<Name> endSubjects = new ArrayList<>();

  @Test
  void asksForEveryLegAndFormerCellAndOnlyTheCrossingsEnds() {
    var previous = new Position(90, 65, 12);
    var high = element("high", Map.of("line", List.of(new Position(24, 66, 42))));
    var interior =
        element("interior", Map.of("line", List.of(start, new Position(24, 65, 42), end)));
    var problem =
        problem(
            target,
            List.of(crossing),
            List.of(),
            List.of(crossing, distant, high, interior),
            List.of());
    var roads = RoadPeers.read(problem, false, List.of(previous), List.of());
    assertEquals(List.of(crossing, distant), roads);
    assertEquals(List.of(crossing.name()), endSubjects);
    assertEquals(
        List.of(
            new Box(new Position(4, 65, 6), new Position(24, 70, 6)),
            new Box(end, bend),
            new Box(new Position(90, 0, 12), new Position(90, 100, 12))),
        asked);
  }

  @Test
  void addingARaisedLayerToAFormerColumnKeepsBothQuestionsIdentical() {
    var lower = new Position(90, 65, 12);
    var upper = new Position(90, 66, 12);
    var problem = problem(target, List.of(), List.of(), List.of(), List.of());
    RoadPeers.nearby(problem, false, List.of(lower), List.of());
    var first = List.copyOf(asked);
    asked.clear();
    junctionBoxes.clear();

    RoadPeers.nearby(problem, false, List.of(lower, upper), List.of());
    assertEquals(first, asked);
    assertEquals(first, junctionBoxes);
  }

  @Test
  void aContinuationOnlyNeedsItsOwnBareEnds() {
    var problem =
        problem(target, List.of(continuation), List.of(), List.of(continuation), List.of());
    assertEquals(List.of(continuation), RoadPeers.read(problem, false));
    assertEquals(List.of(continuation.name()), endSubjects);
  }

  @Test
  void aFormerKeeperCanStillBeNamedOutsideTheNewNeighborhood() {
    var problem = problem(target, List.of(), List.of(), List.of(distant), List.of());
    assertEquals(
        List.of(distant), RoadPeers.read(problem, false, List.of(), List.of(distant.name())));
    assertEquals(List.of(), endSubjects);
  }

  @Test
  void asksForNamedArmsAndTheirEndsWithoutFollowingTheNextCrossing() {
    var first = element("first", Map.of("roads", List.of(target.name(), crossing.name())));
    var second = element("second", Map.of("roads", List.of(distant.name())));
    var outside = element("outside", Map.of("roads", List.of(continuation.name())));
    var problem =
        problem(
            target,
            List.of(),
            List.of(first),
            List.of(crossing, distant, continuation),
            List.of(first, second, outside));
    var result = RoadPeers.nearby(problem, false);
    assertEquals(List.of(first), result.junctions());
    assertEquals(List.of(crossing), result.roads());
    assertEquals(List.of(distant), result.ends());
    assertEquals(List.of(crossing.name()), endSubjects);
  }

  @Test
  void aJunctionQueriesItsOwnPointFormerCellsAndBothKindsOfHistoricalParticipant() {
    var center = new Position(8, 64, 12);
    var previous = new Position(80, 64, 12);
    var meeting =
        element(
            "meeting",
            Map.of(
                "roads",
                List.of(crossing.name()),
                "at",
                List.of(center.x(), center.y(), center.z())));
    var former = element("former", Map.of("remove", 1));
    var problem =
        problem(meeting, List.of(), List.of(), List.of(crossing, distant), List.of(former));

    var result =
        RoadPeers.nearby(problem, true, List.of(previous), List.of(former.name(), distant.name()));
    var expected =
        List.of(
            new Box(center, center), new Box(new Position(80, 0, 12), new Position(80, 100, 12)));
    assertEquals(expected, asked);
    assertEquals(expected, junctionBoxes);
    assertEquals(List.of(former), result.junctions());
    assertEquals(List.of(crossing, distant), result.roads());
    assertEquals(List.of(crossing.name()), endSubjects);
  }

  /// Only direct answers and by-name peer lookups grant authority to ask about a road's ends.
  private Problem problem(
      Element subject,
      List<Element> directRoads,
      List<Element> directJunctions,
      List<Element> roads,
      List<Element> junctions) {
    var returned = new ArrayList<Element>();
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" -> subject;
                  case "bounds" ->
                      new Box(new Position(-100, 0, -100), new Position(100, 100, 100));
                  case "peers" -> {
                    assertEquals(new Name("road_type"), args[0]);
                    yield List.of();
                  }
                  case "peer" -> {
                    var peer = RoadMembers.named(roads, junctions, args);
                    peer.ifPresent(returned::add);
                    yield peer;
                  }
                  case "peersNear" -> {
                    var boxes = ((List<?>) args[1]).stream().map(Box.class::cast).toList();
                    if (new Name("junction").equals(args[0])) {
                      junctionBoxes.addAll(boxes);
                      yield directJunctions;
                    }
                    assertEquals(new Name("road"), args[0]);
                    asked.addAll(boxes);
                    returned.addAll(directRoads);
                    yield directRoads;
                  }
                  case "peersAtEnds" -> {
                    var road = (Element) args[0];
                    assertTrue(returned.stream().anyMatch(peer -> peer == road));
                    endSubjects.add(road.name());
                    yield RoadMembers.atEnds(roads, subject.name(), args);
                  }
                  default -> throw new AssertionError(method);
                });
  }
}
