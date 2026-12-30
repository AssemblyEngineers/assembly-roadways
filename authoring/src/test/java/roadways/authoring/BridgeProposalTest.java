package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import earthworks.authoring.Refusal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadPlan;
import urban_infrastructure.Bridge;
import urban_infrastructure.authoring.Host;
import urban_infrastructure.authoring.StructureLine;
import urban_infrastructure.authoring.Supports;
import urban_infrastructure.authoring.TypeDeck;

/// Exercise the candidate and edit independently of support placement.
final class BridgeProposalTest {
  private static final Name TYPE = new Name("custom_bridge");
  private final FollowerSite site = new FollowerSite();

  @Test
  void theEditedLineSuppliesThePlacesAndTheWholeRoadwayBelow() {
    var target = straight("west", at(-12, 65, 0), at(12, 65, 0));
    var lower = straight("below", at(-12, 65, -12), at(12, 67, 12));
    var upper = straight("above", at(-3, 90, -12), at(-3, 90, 12));
    var source = site.problem(target);
    var captured = source.element();
    var problem = crossings(source, lower.name, upper.name);
    var edited =
        CapturedView.forward(
            Element.class,
            captured,
            (method, args) ->
                switch (method) {
                  case "positions" -> List.of(at(-12, 80, 6), at(12, 80, 6));
                  case "has" -> new Name("bridge_type").equals(args[0]) ? Boolean.TRUE : null;
                  case "element" -> new Name("bridge_type").equals(args[0]) ? TYPE : null;
                  default -> null;
                });
    var view =
        CapturedView.forward(
            Problem.class, problem, (method, args) -> method.equals("element") ? edited : null);
    var roadType = source.named(FollowerSite.TYPE);
    var deck = RoadDeck.lay(edited, roadType);
    var history = RoadHistory.open(view, roadType, List.of(), deck);
    var ground = new RoadGround(view, history, 6, 8);
    ground.survey(deck, site.job, captured, new BitSet());
    var peer = problem.peer(new Name("road"), lower.name).orElseThrow();
    var higher = problem.peer(new Name("road"), upper.name).orElseThrow();
    var raised =
        RoadMembers.type(
            RoadMembers.strip(
                Map.of("name", new Name("walk"), "use", 2, "up", 1L, "paint", new Name("stone"))));
    var lowerDeck = RoadDeck.lay(peer, raised);
    var meetings = new RoadMeetings(deck, List.of(lowerDeck, RoadDeck.lay(higher, roadType)));
    var claims =
        List.of(
            new Formation.Claim(
                -12, 6, 80, 81, FollowerSite.AIR, Formation.Holding.HELD, false, false));
    var asked = new ArrayList<BridgeProposal>();
    var review =
        BridgeReview.read(
            problem,
            edited,
            meetings,
            ground,
            claims,
            (candidate, bridgeType) -> {
              assertEquals(TYPE, bridgeType.name());
              asked.add(candidate);
            });

    assertEquals(1, asked.size());
    assertTrue(review.edits().isEmpty());
    var candidate = asked.getFirst();
    assertEquals(Set.of(at(-12, 80, 6)), candidate.carriedCells());
    assertEquals(Host.read(problem, peer).surface(), candidate.below().getFirst().cells());
    checkSupply(candidate, lowerDeck);
    assertEquals(Set.of(new Name("lower_span"), new Name("upper_span")), candidate.bridges());
    checkEdit(candidate, problem, edited);
  }

  private static Problem crossings(Problem source, Name lower, Name upper) {
    var captured = source.element();
    var type = RoadMembers.element(TYPE.text(), Map.of("abutment", new Name("pier")));
    return CapturedView.forward(
        Problem.class,
        source,
        (method, args) ->
            switch (method) {
              case "incoming" -> {
                var link = (DesignLink) args[0];
                if (link.subject().name().equals(lower)) {
                  yield List.of(span(link, "lower_span", 0));
                }
                if (link.subject().name().equals(upper)) {
                  yield List.of(span(link, "upper_span", 0));
                }
                assertSame(captured, link.subject());
                yield List.of();
              }
              case "named" -> TYPE.equals(args[0]) ? type : null;
              case "protectionsForNewElement" -> List.of();
              case "firstUnused", "predictLinks" -> throw new AssertionError(method);
              default -> null;
            });
  }

  private static void checkSupply(BridgeProposal candidate, RoadDeck lowerDeck) {
    assertEquals(Set.of(lowerDeck.name()), candidate.supplies().keySet());
    var supply = candidate.supplies().get(lowerDeck.name());
    assertTrue(supply.shown().isEmpty());
    assertTrue(lowerDeck.fullColumns().stream().anyMatch(column -> column.step().isPresent()));
    for (var column : lowerDeck.fullColumns()) {
      var base = column.at();
      assertTrue(supply.taken().contains(base));
      assertTrue(supply.taken().contains(at(base.x(), base.y() + 1, base.z())));
      column.step().ifPresent(step -> assertTrue(supply.taken().contains(step)));
    }
  }

  private FollowerSite.Road straight(String name, Position start, Position end) {
    var road = site.road(name, List.of(start, end), null);
    road.follows = false;
    road.width = 3;
    road.radii = List.of();
    return road;
  }

  private static void checkEdit(BridgeProposal candidate, Problem problem, Element host) {
    assertEquals(new Rational(1, 6), candidate.maxGrade());
    assertEquals(new Name("west_bridge_0"), candidate.names().getFirst());
    assertEquals(new Name("west_bridge_0_2"), candidate.names().get(1));
    assertEquals(candidate.names(), candidate.names());
    assertEquals(candidate.names().size(), Set.copyOf(candidate.names()).size());
    var edit = candidate.edit(problem, host, candidate.names().get(1));
    assertEquals(Bridge.KIND, edit.kind());
    assertEquals(
        List.of(
            field("carries", "west"),
            field("type", "custom_bridge"),
            field("from_at", "[-12, 80, 6]"),
            field("to_at", "[12, 80, 6]"),
            field("crosses", "[below]")),
        edit.members());
  }

  @Test
  void onlyAGreaterBridgeOnTheSharedDeckJoinsTheProposal() {
    var target = site.road("west", List.of(at(-12, 80, 0), at(12, 80, 0)), null);
    var other = site.road("east", List.of(at(0, 80, 0), at(24, 80, 0)), null);
    var remote = site.road("remote", List.of(at(0, 80, 8), at(24, 80, 8)), null);
    var diagonal = site.road("diagonal", List.of(at(13, 80, 1), at(25, 80, 1)), null);
    var raised = site.road("raised", List.of(at(0, 81, 1), at(24, 81, 1)), null);
    for (var road : List.of(target, other, remote, diagonal, raised)) {
      road.follows = false;
      road.radii = List.of();
    }
    var source = site.problem(target);
    var type = RoadMembers.element(TYPE.text(), Map.of("abutment", new Name("pier")));
    var problem =
        CapturedView.forward(
            Problem.class,
            source,
            (method, args) ->
                switch (method) {
                  case "incoming" -> {
                    var link = (DesignLink) args[0];
                    if (link.subject() == source.element()) {
                      yield List.of(span(link, "earlier", "to", 2));
                    }
                    assertEquals(other.name, link.subject().name());
                    yield List.of(
                        span(link, "zeta", 0), span(link, "other", 14), span(link, "alpha", 13));
                  }
                  case "named" -> TYPE.equals(args[0]) ? type : null;
                  default -> null;
                });
    var edited =
        CapturedView.forward(
            Element.class,
            source.element(),
            (method, args) ->
                switch (method) {
                  case "has" -> new Name("bridge_type").equals(args[0]) ? Boolean.TRUE : null;
                  case "element" -> new Name("bridge_type").equals(args[0]) ? TYPE : null;
                  default -> null;
                });
    var roadType = source.named(FollowerSite.TYPE);
    var deck = RoadDeck.lay(edited, roadType);
    var history = RoadHistory.open(problem, roadType, List.of(), deck);
    var ground = new RoadGround(problem, history, 6, 8);
    ground.survey(deck, site.job);
    var greater =
        RoadMembers.type(Map.of("rank", 1L, "strips", List.of(RoadMembers.remainder("way", 0))));
    var peers =
        problem.peers(new Name("road")).stream()
            .map(peer -> RoadDeck.lay(peer, peer.name().equals(other.name) ? greater : roadType))
            .toList();
    var candidates = new ArrayList<BridgeProposal>();
    BridgeReview.read(
        problem,
        edited,
        new RoadMeetings(deck, peers),
        ground,
        List.of(),
        (candidate, bridgeType) -> candidates.add(candidate));
    var candidate = candidates.getFirst();
    assertTrue(candidate.below().isEmpty());
    assertTrue(candidate.supplies().isEmpty());
    assertEquals(List.of(new Name("alpha"), new Name("zeta")), candidate.beside());
    assertEquals(3, candidate.line().first());
    assertEquals(
        Set.of(new Name("earlier"), new Name("alpha"), new Name("zeta")), candidate.bridges());
    var members = candidate.edit(problem, edited, new Name("new_span")).members();
    assertTrue(members.contains(field("beside", "[alpha, zeta]")));
    assertFalse(members.stream().anyMatch(member -> member.member().text().equals("crosses")));
  }

  private static DesignRow span(DesignLink link, String name, int start) {
    return span(link, name, "from", start);
  }

  private static DesignRow span(DesignLink link, String name, String end, int station) {
    return new DesignRow(
        link.component(),
        link.kind(),
        new Name(name),
        link.reference(),
        List.of(link.subject().name()),
        false,
        Map.of(new Name(end), new DesignValue.IntegerValue(station)));
  }

  @Test
  void aGradeUsesTheWholeLegAndIsWrittenOnlyWhereItExceedsOneInSix() {
    var corners = List.of(at(0, 65, 0), at(12, 69, 0), at(24, 71, 0));
    var road = RoadMembers.road(3, corners, 0L);
    var type =
        RoadMembers.type(
            Map.of(
                "max_grade",
                new Rational(1, 3),
                "strips",
                List.of(RoadMembers.remainder("lane", 0))));
    var deck = RoadDeck.lay(road, type);
    assertEquals(new Rational(1, 6), BridgeProposal.grade(deck, 12, 24));
    var grade = BridgeProposal.grade(deck, 10, 13);
    assertEquals(new Rational(1, 3), grade);
    var problem = site.problem(site.road("west", corners, null));
    var host = Host.read(problem, road);
    var candidate =
        new BridgeProposal(
            road.name(),
            TYPE,
            host.line(),
            TypeDeck.carried(3, 1),
            Set.of(),
            List.of(),
            Map.of(),
            List.of(),
            Set.of(),
            grade,
            true);
    var members = candidate.edit(problem, road, new Name("arch")).members();
    assertTrue(members.contains(field("max_grade", "1/3")));
    assertTrue(members.contains(field("in_water", "yes")));
    assertFalse(members.stream().anyMatch(member -> member.member().text().equals("crosses")));
  }

  @Test
  void aFollowingRoadWritesStationsEvenWhenAnEndPlaceRepeats() {
    var road = site.road("west", List.of(at(0, 80, 0), at(12, 80, 0)), null);
    road.radii = List.of();
    var problem = site.problem(road);
    var host = problem.element();
    var whole = Host.read(problem, host).line();
    var stations = new ArrayList<>(whole.stations());
    stations.set(12, stations.getFirst());
    var line =
        new StructureLine(
            whole.corners(), whole.radii(), whole.line(), stations, 3, 12, whole.source());
    var candidate =
        new BridgeProposal(
            road.name,
            TYPE,
            line,
            TypeDeck.carried(1, 1),
            Set.of(),
            List.of(),
            Map.of(),
            List.of(),
            Set.of(),
            new Rational(1, 6),
            false);
    var checked =
        CapturedView.forward(
            Problem.class,
            problem,
            (method, args) -> method.equals("firstUnused") ? new Name("arch") : null);
    var answer = new Supports.Answer.Placed(List.of(), 0, Map.of(), Map.of(), Set.of());
    var edit = candidate.offer(checked, host, answer, new StringBuilder()).orElseThrow();
    assertEquals(
        List.of(
            field("carries", "west"),
            field("type", "custom_bridge"),
            field("from", "3"),
            field("to", "12")),
        edit.members());
  }

  @Test
  void aRefusedOrdinaryBridgeAlsoReportsItsRepeatedPlace() {
    var road = straight("west", at(0, 80, 0), at(12, 80, 0));
    var problem = site.problem(road);
    var host = problem.element();
    var whole = Host.read(problem, host).line();
    var stations = new ArrayList<>(whole.stations());
    stations.set(12, stations.getFirst());
    var line =
        new StructureLine(
            whole.corners(), whole.radii(), whole.line(), stations, 3, 12, whole.source());
    var candidate =
        new BridgeProposal(
            road.name,
            TYPE,
            line,
            TypeDeck.carried(1, 1),
            Set.of(),
            List.of(),
            Map.of(),
            List.of(),
            Set.of(),
            new Rational(1, 6),
            false);
    var box = new Box(at(0, 80, 0), at(0, 80, 0));
    var rejection = new Supports.Rejection("clearance", box, 12, Optional.of(road.name));
    var summary = new StringBuilder();
    var edit =
        candidate.offer(problem, host, new Supports.Answer.Refused(List.of(rejection)), summary);
    assertTrue(edit.isEmpty());
    assertTrue(summary.toString().contains("would not clear the road or water (west)"));
    assertTrue(summary.toString().contains("end places resolve to stations 3 and 0"));
  }

  @Test
  void gradeRefusalKeepsTheBridgeDiagnosticAndDoesNotRewriteItsEnds() {
    var road = site.road("west", List.of(at(0, 80, 0), at(24, 84, 0)), null);
    road.radii = List.of();
    var source = site.problem(road);
    var host = source.element();
    var link = BridgeCover.link(host);
    var row =
        new DesignRow(
            link.component(),
            link.kind(),
            new Name("arch"),
            link.reference(),
            List.of(host.name()),
            false,
            Map.of(
                new Name("from"),
                new DesignValue.IntegerValue(0),
                new Name("to"),
                new DesignValue.IntegerValue(24),
                new Name("max_grade"),
                new DesignValue.NumberValue(new Rational(1, 12))));
    var review = reviewWithBridge(source, host, row);
    assertTrue(review.notice().contains("Check bridge arch"));
    assertTrue(review.notice().contains("steeper than the limit of 1 in 12"));
    assertFalse(review.notice().contains("Write from ="));
    assertTrue(review.need(0, 25).contains("Needs a bridge"));
  }

  @Test
  void aRadiusChangeAloneShortensTheFollowingBridge() throws LoweringRefusal {
    var corners = List.of(at(-16, 80, 0), at(0, 80, 0), at(-16, 80, 16));
    var road = site.road("west", corners, "first");
    road.radii = List.of(2L);
    var source = site.problem(road);
    var host = source.element();
    int originalLast = Host.read(source, host).line().last();
    var row = span(BridgeCover.link(host), "arch", "to", originalLast);
    assertEquals(originalLast, BridgeCover.read(source, host, row).line().last());
    site.interchange(
        new RoadPlan.Line(new Name("first"), 1, FollowerSite.TYPE, corners, List.of(4L)));
    var following = RoadFollower.read(source);
    var edited = following.problem().element();
    assertFalse(following.edits().isEmpty());
    var review = reviewWithBridge(source, edited, row);
    int last = Host.read(source, edited).line().last();
    assertTrue(last < originalLast);
    assertTrue(review.notice().contains("Write from = 0 to = " + last + " on bridge arch"));
  }

  /// Review a hanging follower with a bridge from the captured design and no new trial.
  private BridgeReview reviewWithBridge(Problem source, Element host, DesignRow row) {
    var type = RoadMembers.element(TYPE.text(), Map.of("abutment", new Name("pier")));
    var problem =
        CapturedView.forward(
            Problem.class,
            source,
            (method, args) ->
                switch (method) {
                  case "incoming" -> List.of(row);
                  case "named" -> TYPE.equals(args[0]) ? type : null;
                  default -> null;
                });
    var target =
        CapturedView.forward(
            Element.class,
            host,
            (method, args) ->
                switch (method) {
                  case "has" -> new Name("bridge_type").equals(args[0]) ? Boolean.TRUE : null;
                  case "element" -> new Name("bridge_type").equals(args[0]) ? TYPE : null;
                  default -> null;
                });
    var roadType = source.named(FollowerSite.TYPE);
    var deck = RoadDeck.lay(target, roadType);
    var history = RoadHistory.open(problem, roadType, List.of(), deck);
    var view =
        CapturedView.forward(
            Problem.class, problem, (method, args) -> method.equals("element") ? target : null);
    var ground = new RoadGround(view, history, 6, 8);
    ground.survey(deck, site.job, source.element(), new BitSet());
    return BridgeReview.read(
        problem,
        target,
        new RoadMeetings(deck, List.of()),
        ground,
        List.of(),
        (candidate, bridgeType) -> {
          throw new AssertionError("Duplicate offer");
        });
  }

  @Test
  void anExistingBridgeLeavesAnIndependentStretchAvailable() {
    var road = straight("west", at(0, 80, 0), at(24, 80, 0));
    var problem = site.problem(road);
    var host = problem.element();
    var row = span(BridgeCover.link(host), "arch", "to", 6);
    var advice = new BridgeAdvice();
    advice.resolved(BridgeCover.read(problem, host, row), row);
    var occupied = new BitSet();
    occupied.set(0, 7);
    var owned = new BitSet();
    owned.set(3, 6);
    owned.set(15, 18);
    var reserved = new BitSet();
    var summary = new StringBuilder();
    advice.check(
        List.of(new BridgeAdvice.Span(2, 6), new BridgeAdvice.Span(14, 18)),
        owned,
        occupied,
        reserved,
        summary);
    assertTrue(summary.isEmpty());
    assertTrue(reserved.isEmpty());
  }

  @Test
  void oneBridgeAcrossTwoStretchesHasNoUniqueReplacement() {
    var road = straight("west", at(0, 80, 0), at(24, 80, 0));
    var problem = site.problem(road);
    var link = BridgeCover.link(problem.element());
    var advice = new BridgeAdvice();
    var row = span(link, "arch", "to", 27);
    var refused =
        assertThrows(Refusal.class, () -> BridgeCover.read(problem, problem.element(), row));
    advice.refused(row, 24, refused);
    var owned = new BitSet();
    owned.set(3, 6);
    owned.set(15, 18);
    var reserved = new BitSet();
    var summary = new StringBuilder();
    advice.check(
        List.of(new BridgeAdvice.Span(2, 6), new BridgeAdvice.Span(14, 18)),
        owned,
        new BitSet(),
        reserved,
        summary);
    assertTrue(summary.toString().contains("replacement is ambiguous"));
    assertFalse(summary.toString().contains("Write from ="));
    assertTrue(reserved.get(3));
    assertTrue(reserved.get(15));
  }

  @Test
  void twoBridgesOnOneStretchLeaveTheReplacementAmbiguous() {
    var road = straight("west", at(0, 80, 0), at(24, 80, 0));
    var problem = site.problem(road);
    var host = problem.element();
    var link = BridgeCover.link(host);
    var advice = new BridgeAdvice();
    for (var row : List.of(span(link, "west_span", "to", 5), span(link, "east_span", 16))) {
      advice.resolved(BridgeCover.read(problem, host, row), row);
    }
    var owned = new BitSet();
    owned.set(1, 24);
    var reserved = new BitSet();
    var summary = new StringBuilder();
    advice.check(List.of(new BridgeAdvice.Span(0, 24)), owned, new BitSet(), reserved, summary);
    assertTrue(summary.toString().contains("west_span, east_span"));
    assertTrue(summary.toString().contains("replacement is ambiguous"));
    assertFalse(summary.toString().contains("Write from ="));
    assertEquals(25, reserved.cardinality());
  }

  @Test
  void aRefusalReportsTheReasonWithoutReservingAName() {
    var box = new Box(at(6, 65, 0), at(6, 79, 0));
    var summary =
        refusal(
            List.of(
                new Supports.Rejection("protected", box, 6, Optional.empty()),
                new Supports.Rejection("over_road", box, 7, Optional.of(new Name("below")))));
    assertFalse(summary.contains("remove = yes"));
    assertTrue(
        summary.contains(
            "At station 6, a support would enter a protected box from (6, 65, 0) to (6, 79, 0)."));
    assertTrue(
        summary.contains(
            "At station 7, a support would enter a road or its clearance (below) from (6, 65, 0) to (6, 79, 0)."));
  }

  @Test
  void aBlockOrStructureOnlySuggestsTakingOutAConfirmedPreviousBridge() {
    var box = new Box(at(6, 65, 0), at(6, 79, 0));
    var unnamed = new Supports.Rejection("unnamed", box, 6, Optional.empty());
    var built = new Supports.Rejection("built", box, 7, Optional.of(new Name("other")));
    String advice =
        " If a previous bridge might be in the way, check the last built design and the block's location."
            + " If you confirm it is that bridge, restore its design, solution files and solver store."
            + " Set remove = yes on the bridge, solve and review the plan, then apply the removal."
            + " Capture the result and verify the bridge is out before deleting it from the design."
            + " See the bridge removal example in docs/types.md.";
    String block = " At station 6, an unnamed block is in the way from (6, 65, 0) to (6, 79, 0).";
    String structure =
        " At station 7, a support would hit an existing structure (other) from (6, 65, 0) to (6, 79, 0).";
    String header = " Bridge custom_bridge cannot stand at stations 0 to 12.";
    assertEquals(header + block + advice, refusal(List.of(unnamed)));
    assertEquals(header + structure + advice, refusal(List.of(built)));
    assertEquals(header + block + structure + advice, refusal(List.of(unnamed, built)));
  }

  @Test
  void anUnknownBuilderLeavesTheNameFreeAndIdentifiesTheBlock() {
    var summary = withoutOffer(new Supports.Answer.Unknown(new Name("old_arch"), at(6, 79, 0)));
    assertTrue(
        summary.contains("Cannot check supports for bridge custom_bridge at stations 0 to 12."));
    assertTrue(summary.contains("old_arch built a block at (6, 79, 0)."));
    assertTrue(summary.contains("Check the last built design"));
    assertTrue(summary.contains("move the span"));
  }

  @Test
  void anUnknownCrossingLeavesTheNameFreeAndGivesTheHandwrittenMember() {
    var summary = withoutOffer(new Supports.Answer.Unknown(new Name("lower"), Optional.empty()));
    assertTrue(
        summary.contains("Cannot check supports for bridge custom_bridge at stations 0 to 12."));
    assertTrue(summary.contains("bridge by hand with crosses = [lower]"));
    assertFalse(summary.contains("built a block at"));
  }

  private String refusal(List<Supports.Rejection> rejections) {
    return withoutOffer(new Supports.Answer.Refused(rejections));
  }

  private String withoutOffer(Supports.Answer answer) {
    var road = site.road("west", List.of(at(0, 80, 0), at(12, 80, 0)), null);
    road.radii = List.of();
    var problem = site.problem(road);
    var host = Host.read(problem, problem.element());
    var candidate =
        new BridgeProposal(
            road.name,
            TYPE,
            host.line(),
            TypeDeck.carried(1, 1),
            Set.of(),
            List.of(),
            Map.of(),
            List.of(),
            Set.of(),
            new Rational(1, 6),
            false);
    var summary = new StringBuilder();
    var checked =
        CapturedView.forward(
            Problem.class,
            problem,
            (method, args) ->
                switch (method) {
                  case "firstUnused", "kitReference" -> throw new AssertionError(method);
                  default -> null;
                });
    var explicit = RoadMembers.element("west", Map.of("bridge_kit", "kits/bents.aekit"));
    var edit = candidate.offer(checked, explicit, answer, summary);
    assertTrue(edit.isEmpty());
    return summary.toString();
  }

  private static Edit field(String name, String text) {
    return new Edit(new Name(name), text);
  }

  private static Position at(long x, long y, long z) {
    return new Position(x, y, z);
  }
}
