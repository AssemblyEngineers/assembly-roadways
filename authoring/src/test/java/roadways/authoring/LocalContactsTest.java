package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.element;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.type;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Refusal;

/// Conservative answers can contain an entire chain of crossings. Check both reconstructed layouts
/// and the questions themselves, including the raw points supplied to the Engine.
final class LocalContactsTest {
  private final Element lane = type(remainder("way", 0));
  private final Element path = element("path", Map.of("strips", List.of(remainder("walk", 2))));
  private final Element style = element("crossing", Map.of());
  private final List<Name> endSubjects = new ArrayList<>();
  private final List<List<Box>> questions = new ArrayList<>();

  @Test
  void touchingRemoteOutlinesStopTheirOwnParticipantsOnly() {
    var west = road("west", -24, 24, 3, lane);
    var east = road("east", 28, 90, 3, lane);
    var first = junction("first", 0, west);
    var second = junction("second", 54, east);
    var third = junction("third", 57, east);
    var members = List.of(west, east);
    var crossings = List.of(first, second, third);

    var subject = problem(first, members, crossings);
    var local = RoadPeers.nearby(subject, true);
    var answer = RoadMeetings.readJunction(subject, List.of(lane), 4);
    var checked = new CheckedJunctions(subject, true, () -> false, local);
    assertEquals(
        answer.junctionColumns(first.name()),
        checked.outline(first.name()).columns().stream()
            .map(c -> GroundWire.column(c.at()))
            .collect(java.util.stream.Collectors.toSet()));

    var remote = problem(second, members, crossings);
    var conflict =
        assertThrows(Refusal.class, () -> RoadMeetings.readJunction(remote, List.of(lane), 4));
    assertTrue(conflict.stop().reason().contains("second and third touch"));
    var other = problem(third, members, crossings);
    var rejected =
        assertThrows(
            Refusal.class,
            () -> new CheckedJunctions(other, true, () -> false, RoadPeers.nearby(other, true)));
    assertEquals(conflict.stop(), rejected.stop());
  }

  @Test
  void aCrownReachesTheClearanceAboveAnAdjacentWalkStep() {
    var target = road("target", 0, 12, 1, lane);
    var low =
        element(
            "low",
            Map.of(
                "line", List.of(new Position(0, 65, 40), new Position(0, 65, 50)),
                "width", 1L,
                "type", path.name()));
    var raisedType =
        element(
            "raised_type",
            Map.of(
                "strips",
                List.of(
                    RoadMembers.strip(
                        Map.of(
                            "name",
                            new Name("walk"),
                            "use",
                            2,
                            "up",
                            1L,
                            "paint",
                            new Name("stone"))))));
    var raised =
        element(
            "raised",
            Map.of(
                "line", List.of(new Position(1, 65, 40), new Position(1, 65, 50)),
                "width", 1L,
                "type", raisedType.name()));
    var types = List.of(lane, path, raisedType);
    var roads = List.of(low, raised);
    var problem = problem(target, roads, List.of(), List.of(), types);
    var initial = RoadPeers.nearby(problem, false);
    assertTrue(initial.roads().isEmpty());
    var crown = new Position(0, 70, 45);
    var local = RoadPeers.atClears(problem, false, java.util.Set.of(crown), initial);
    assertEquals(roads, local.roads());
    var full = new RoadPeers.Neighborhood(roads, List.of());
    var bare = RoadDeck.lay(target, lane);
    var step = new Position(0, 66, 45);
    for (var scope : List.of(local, full)) {
      var meetings = RoadMeetings.read(problem, bare, types, 4, null, () -> false, scope);
      var clearance = new java.util.LinkedHashMap<Position, RoadMeetings.Clearance>();
      var owners = meetings.coverage(java.util.Set.of(step, crown), 4, clearance);
      assertEquals(Map.of(step, low.name()), owners);
      assertEquals(low.name(), clearance.get(crown).road());
    }
  }

  @Test
  void aSharedWalkNeedsItsFarWinnerAndBareEndButNotTheWinnersRoute() {
    var target = road("target", 0, 12, 3, lane);
    var walk = road("walk", 10, 80, 3, path);
    var winner = road("winner", 65, 98, 7, lane);
    var end = road("end", 98, 125, 3, lane);
    var remote = road("remote", 115, 135, 3, path);
    var problem = problem(target, List.of(walk, winner, end, remote), List.of());

    var neighbors = RoadPeers.nearby(problem, false);
    assertEquals(List.of(walk, winner), neighbors.roads());
    assertEquals(List.of(end), neighbors.ends());
    assertTrue(askedAt(80));
    assertEquals(List.of(walk.name(), winner.name()), endSubjects);
    assertFalse(askedAt(125));
    var meetings = RoadMeetings.read(problem, RoadDeck.lay(target, lane), List.of(lane, path), 4);
    assertEquals(
        List.of(walk.name(), winner.name()),
        meetings.others().stream().map(RoadDeck::name).toList());

    // The unrestricted search sees the continuation and its distant crossing as full roads.
    // Compare the target and the complete walk, including clearance at its far contact.
    var all = new RoadPeers.Neighborhood(List.of(walk, winner, end, remote), List.of());
    var full =
        RoadMeetings.read(
            problem, RoadDeck.lay(target, lane), List.of(lane, path), 4, null, () -> false, all);
    var localDeck = java.util.Objects.requireNonNull(meetings.deck());
    var fullDeck = java.util.Objects.requireNonNull(full.deck());
    assertEquals(fullDeck.columns(), localDeck.columns());
    assertEquals(fullDeck.ownedColumns(), localDeck.ownedColumns());
    var positions = new java.util.LinkedHashSet<Position>();
    for (var deck : List.of(localDeck, meetings.others().getFirst())) {
      for (var column : deck.columns()) {
        positions.add(column.at());
        positions.add(new Position(column.at().x(), column.top() + 1, column.at().z()));
        assertEquals(fullDeck.winner(column), localDeck.winner(column));
      }
    }
    var localClearance = new java.util.LinkedHashMap<Position, RoadMeetings.Clearance>();
    var fullClearance = new java.util.LinkedHashMap<Position, RoadMeetings.Clearance>();
    assertEquals(
        full.coverage(positions, 4, fullClearance),
        meetings.coverage(positions, 4, localClearance));
    assertEquals(fullClearance, localClearance);
  }

  @Test
  void aNamedFormerParticipantTakesPrecedenceOverTheBareEndRole() {
    var target = road("target", 0, 12, 3, lane);
    var wide = road("wide", 12, 80, 7, lane);
    var keeper = road("keeper", 80, 112, 3, lane);
    var problem = problem(target, List.of(wide, keeper), List.of());
    var neighbors = RoadPeers.nearby(problem, false, List.of(), List.of(keeper.name()));

    assertEquals(List.of(wide, keeper), neighbors.roads());
    assertEquals(List.of(), neighbors.ends());
    assertEquals(List.of(wide.name()), endSubjects);
    assertFalse(askedAt(112));
  }

  @Test
  void theWiderPeerNeedsTheWholeTaperWhenTheSubjectIsNarrower() {
    var target = road("target", 0, 12, 3, lane);
    var wide = road("wide", 12, 80, 7, lane);
    var contender = road("contender", 20, 45, 3, lane);
    var problem = problem(target, List.of(wide, contender), List.of());

    var neighbors = RoadPeers.nearby(problem, false);
    assertEquals(List.of(wide, contender), neighbors.roads());
    assertTrue(askedAt(20));
    assertTrue(askedAt(21));
    assertFalse(askedAt(22));
  }

  @Test
  void aMovedFormerJunctionNeedsItsCurrentArmAndTheArmEnd() {
    var target = road("target", -24, 24, 3, lane);
    var remote = road("remote", 65, 105, 7, lane);
    var narrow = road("narrow", 105, 135, 3, lane);
    var former = junction("former", 85, remote);
    var problem = problem(target, List.of(remote, narrow), List.of(former), List.of());
    var local =
        RoadPeers.nearby(problem, false, List.of(new Position(0, 64, 0)), List.of(former.name()));

    assertEquals(List.of(remote), local.roads());
    assertEquals(List.of(narrow), local.ends());
    assertEquals(List.of(remote.name()), endSubjects);
    assertFalse(askedAt(135));
    var answer =
        RoadMeetings.read(
            problem, RoadDeck.lay(target, lane), List.of(lane), 4, null, () -> false, local);
    assertTrue(answer.junctions().containsKey(former.name()));
    assertTrue(
        new CheckedJunctions(problem, false, () -> false, local).road(remote.name()).tapered());
  }

  @Test
  void theInteriorOfANamedOutlineCanContainAnUnlistedRoadAwayFromTheSubject() {
    var target = road("target", -24, 24, 1, lane);
    var arm = alongZ("arm", -24, 24, 7, 64);
    var inside = alongZ("inside", 2, 3, 1, 64);
    var crossing =
        element(
            "meeting",
            Map.of(
                "at",
                List.of(0L, 64L, 0L),
                "roads",
                List.of(target.name(), arm.name()),
                "type",
                style.name()));
    var problem = problem(target, List.of(arm, inside), List.of(crossing));
    var local = RoadPeers.nearby(problem, false);
    var proposed =
        assertThrows(
            Refusal.class,
            () -> RoadMeetings.read(problem, RoadDeck.lay(target, lane), List.of(lane), 4));
    assertTrue(proposed.stop().reason().contains("inside meets junction meeting"));
    var checked =
        assertThrows(Refusal.class, () -> new CheckedJunctions(problem, false, () -> false, local));
    assertEquals(proposed.stop(), checked.stop());
  }

  @Test
  void theInteriorOfANamedOutlineChecksPassageAtAnotherHeight() {
    var target = road("target", -24, 24, 1, lane);
    var arm = alongZ("arm", -24, 24, 7, 64);
    var above = alongZ("above", 2, 3, 1, 67);
    var crossing =
        element(
            "meeting",
            Map.of(
                "at",
                List.of(0L, 64L, 0L),
                "roads",
                List.of(target.name(), arm.name()),
                "type",
                style.name()));
    var problem = problem(target, List.of(arm, above), List.of(crossing));
    var failure =
        assertThrows(
            Refusal.class,
            () -> RoadMeetings.read(problem, RoadDeck.lay(target, lane), List.of(lane), 4));
    assertTrue(failure.stop().reason().contains("above and junction meeting need clearance"));
    var all = new RoadPeers.Neighborhood(List.of(arm, above), List.of(crossing));
    var full =
        assertThrows(
            Refusal.class,
            () ->
                RoadMeetings.read(
                    problem, RoadDeck.lay(target, lane), List.of(lane), 4, null, () -> false, all));
    assertEquals(full.stop(), failure.stop());
  }

  @Test
  void aFormerClaimNeedsTheRoadOpeningTheSuccessorsRim() {
    var target = road("target", 70, 90, 1, lane);
    var successor = road("successor", -24, 24, 3, path);
    var edge =
        element(
            "edge",
            Map.of(
                "line",
                List.of(new Position(-12, 64, 2), new Position(12, 64, 2)),
                "type",
                lane.name(),
                "width",
                1L));
    var problem = problem(target, List.of(successor, edge), List.of());
    var previous = new Position(0, 65, 1);
    var local = RoadPeers.nearby(problem, false, List.of(previous), List.of(successor.name()));
    assertEquals(List.of(successor, edge), local.roads());
    var election =
        RoadMeetings.read(
            problem, RoadDeck.lay(target, lane), List.of(lane, path), 4, null, () -> false, local);
    assertTrue(election.winningFaces().containsKey(new Position(0, 0, 2)));
    assertFalse(askedAt(24 + 1));
  }

  @Test
  void aMixedRimCanNeedTheNextFacesWinnerOutsideTheSharedBand() {
    var mixed =
        element(
            "mixed",
            Map.of(
                "strips",
                List.of(
                    RoadMembers.strip("left", 2, 1),
                    remainder("lane", 0),
                    RoadMembers.strip("right", 2, 1))));
    var shoulder =
        element(
            "shoulder",
            Map.of(
                "line",
                List.of(new Position(-18, 64, -18), new Position(18, 64, 18)),
                "width",
                3L,
                "type",
                mixed.name()));
    var band = new RoadBand(shoulder, mixed);
    var footprint = band.footprint();
    var contact =
        footprint.keySet().stream()
            .filter(at ->
                band.outside(at).stream()
                    .anyMatch(next ->
                        !footprint.containsKey(next) && !RoadLanes.neighbors(at).contains(next)))
            .findFirst()
            .orElseThrow();
    var outside =
        band.outside(contact).stream()
            .filter(next ->
                !footprint.containsKey(next) && !RoadLanes.neighbors(contact).contains(next))
            .findFirst()
            .orElseThrow();
    var target =
        element(
            "target",
            Map.of(
                "line",
                List.of(
                    new Position(contact.x(), 64, contact.z()),
                    new Position(
                        contact.x() - Long.signum(outside.x() - contact.x()),
                        64,
                        contact.z() - Long.signum(outside.z() - contact.z()))),
                "width",
                1L,
                "type",
                lane.name()));
    var edge =
        element(
            "edge",
            Map.of(
                "line",
                List.of(
                    new Position(outside.x(), 64, outside.z()),
                    new Position(
                        outside.x() + Long.signum(outside.x() - contact.x()),
                        64,
                        outside.z() + Long.signum(outside.z() - contact.z()))),
                "width",
                1L,
                "type",
                lane.name()));
    var problem =
        problem(target, List.of(shoulder, edge), List.of(), List.of(), List.of(lane, mixed));
    var local = RoadPeers.nearby(problem, false);
    assertEquals(List.of(shoulder, edge), local.roads());
    assertTrue(local.faces().contains(outside));
  }

  private static Element alongZ(String name, long first, long last, long width, long height) {
    return element(
        name,
        Map.of(
            "line",
            List.of(new Position(0, height, first), new Position(0, height, last)),
            "width",
            width,
            "type",
            new Name("custom")));
  }

  private boolean askedAt(long x) {
    return questions.stream().flatMap(List::stream).anyMatch(box -> box.min().x() == x);
  }

  private static Element road(String name, long first, long last, long width, Element type) {
    return element(
        name,
        Map.of(
            "line",
            List.of(new Position(first, 64, 0), new Position(last, 64, 0)),
            "type",
            type.name(),
            "width",
            width));
  }

  private Element junction(String name, long x, Element road) {
    return element(
        name,
        Map.of("at", List.of(x, 64L, 0L), "roads", List.of(road.name()), "type", style.name()));
  }

  /// Return a deliberately wide answer to each raw question. A full peer neighborhood or an
  /// unbounded member read would fail immediately.
  private Problem problem(Element target, List<Element> roads, List<Element> crossings) {
    return problem(target, roads, crossings, crossings);
  }

  private Problem problem(
      Element target, List<Element> roads, List<Element> crossings, List<Element> near) {
    return problem(target, roads, crossings, near, List.of(lane, path));
  }

  private Problem problem(
      Element target,
      List<Element> roads,
      List<Element> crossings,
      List<Element> near,
      List<Element> types) {
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" -> target;
                  case "bounds" ->
                      new Box(new Position(-150, 0, -150), new Position(150, 100, 150));
                  case "peersAtEnds" -> {
                    endSubjects.add(((Element) args[0]).name());
                    yield RoadMembers.atEnds(roads, target.name(), args);
                  }
                  case "peersNear" -> {
                    assertTrue(args[0] instanceof Name);
                    questions.add(((List<?>) args[1]).stream().map(Box.class::cast).toList());
                    yield RoadMembers.nearby(roads, near, args).stream()
                        .filter(peer -> !peer.name().equals(target.name()))
                        .toList();
                  }
                  case "peer" -> RoadMembers.named(roads, crossings, args);
                  case "peers" ->
                      switch (((Name) args[0]).text()) {
                        case "road_type" -> types;
                        case "junction_type" -> List.of(style);
                        default -> throw new AssertionError(args[0]);
                      };
                  case "setting" ->
                      Proxy.newProxyInstance(
                          Setting.class.getClassLoader(),
                          new Class<?>[] {Setting.class},
                          (_, read, _) -> {
                            assertEquals("integerOrDefault", read.getName());
                            return 4L;
                          });
                  default -> throw new AssertionError(method);
                });
  }
}
