package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.type;

import java.util.BitSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.IntUnaryOperator;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Check the station rule independently of offset walks and meeting openings.
final class RoadRailingsTest {
  private final Position start = new Position(0, 65, 0);

  @Test
  void aNegativeLimitStopsAtTheTypeMember() {
    var invalid = type(Map.of("standing_rail_limit", -1L));
    var refusal = assertThrows(RoadDeck.Refusal.class, () -> RoadRailings.rule(invalid, start));
    assertEquals(new Name("standing_rail_limit"), refusal.stop().subject().orElseThrow().member());
  }

  @Test
  void onlyBoundedRunsWithinTheLimitKeepTheRail() {
    var rule = RoadRailings.rule(type(Map.of("standing_rail_limit", 2L)), start);
    var support = List.of(0, 1, 0, 2, 0, 0, 1, 0, 0, 0, 2, 0);
    assertEquals(
        List.of(1, 2, 3, 4, 5, 6, 10),
        rule.stations(support.size(), support::get).stream().boxed().toList());
  }

  @Test
  void writtenBanksBoundTheRunAndLeaveAnOpenTunnelClear() {
    var banks = new BitSet();
    banks.set(1);
    banks.set(4, 6);
    var support = List.of(0, 0, 0, 0, 0, 3, 0, 1);
    var rule = RoadRailings.rule(type(Map.of("standing_rail_limit", 2L)), start);
    assertEquals(
        List.of(1, 2, 3, 4, 7),
        rule.stations(support.size(), support::get, banks).stream().boxed().toList());
  }

  @Test
  void aPeerReadsOnlyTheStationsNeededToBoundTheCandidate() {
    var rule = RoadRailings.rule(type(Map.of("standing_rail_limit", 3L)), start);
    var support = List.of(1, 0, 0, 0, 2);
    var banks = new BitSet();
    assertTrue(rule.railedAt(2, 20, support::get, banks));
    assertFalse(rule.railedAt(3, 20, List.of(0, 0, 0, 0)::get, banks));
    assertFalse(rule.railedAt(0, 20, List.of(0)::get, banks));
  }

  @Test
  void anOpenEndRulesOutTheRailInEitherDirectionDespiteMissingStations() {
    var rule = RoadRailings.rule(type(Map.of("standing_rail_limit", 3L)), start);
    var banks = new BitSet();
    var standing = List.of(0, 0, 0, 0);
    assertFalse(rule.railedAt(16, 20, i -> standing.get(19 - i), banks));
    assertFalse(rule.railedAt(16, 20, capturedFrom(14, 18), banks));
    assertThrows(RoadDeck.Refusal.class, () -> rule.railedAt(16, 20, capturedFrom(16, 18), banks));
  }

  /// Only stations from the given index onward are captured.
  private IntUnaryOperator capturedFrom(int first, int hanging) {
    return i -> {
      if (i < first) {
        throw new RoadDeck.Refusal(
            new StopSubject(new Name("lane"), new Name("line")), start, "Missing survey.");
      }
      return i == hanging ? 1 : 0;
    };
  }

  @Test
  void anUnrailedTunnelBreaksTheRun() {
    var support = List.of(1, 0, 3, 0, 2);
    var open = RoadRailings.rule(type(Map.of("standing_rail_limit", 1L)), start);
    var closed =
        RoadRailings.rule(type(Map.of("standing_rail_limit", 1L, "tunnel_railings", 1)), start);
    assertEquals(
        List.of(0, 4), open.stations(support.size(), support::get).stream().boxed().toList());
    assertEquals(
        List.of(0, 1, 2, 3, 4),
        closed.stations(support.size(), support::get).stream().boxed().toList());
  }

  @Test
  void aParallelLeadCanMeetASingleStepButCannotJoinAnOverpass() {
    var strips =
        List.of(
            RoadMembers.strip("left", 1, 1),
            RoadMembers.remainder("lane", 0),
            RoadMembers.strip("right", 1, 1));
    var line = List.of(new Position(8, 84, 0), new Position(8, 84, 32), new Position(28, 84, 64));
    var highways =
        List.of(
            List.of(new Position(0, 83, -18), new Position(0, 84, 7), new Position(0, 84, 80)),
            List.of(new Position(0, 84, -18), new Position(0, 84, 7), new Position(0, 84, 80)),
            List.of(new Position(0, 85, -18), new Position(0, 84, 0), new Position(0, 84, 80)),
            List.of(new Position(0, 86, -39), new Position(0, 84, 1), new Position(0, 84, 80)),
            List.of(new Position(0, 90, -18), new Position(0, 90, 80)),
            // The return covers the outside of the rim at the tip.
            List.of(
                new Position(0, 90, -50),
                new Position(0, 90, 80),
                new Position(19, 90, 80),
                new Position(19, 90, -50)));
    for (var highway : highways) {
      for (var mainLine : List.of(highway, highway.reversed())) {
        var main =
            RoadDeck.lay(
                RoadMembers.road(19, mainLine), type(Map.of("rank", 4L, "strips", strips)));
        for (var written : List.of(line, line.reversed())) {
          var ramp =
              RoadDeck.lay(
                  RoadMembers.element(
                      "ramp", Map.of("width", 7L, "line", written, "radius", List.of(16L))),
                  type(Map.of("rank", 3L, "strips", strips)));
          var lead = MergeLead.find(ramp.mergeShape(), List.of(main.mergeShape()));
          assertEquals(highway.getLast().y() == 84, lead.present());
          if (lead.present()) {
            var meetings = RoadMeetings.join(ramp, List.of(main), 4);
            var deck = meetings.deck();
            var rails =
                RoadRailings.exposedRails(
                    deck, Collections.nCopies(deck.stations().size(), 1), meetings.winningFaces());
            assertTrue(rails.contains(new Position(10, 85, 42)));
            assertFalse(rails.contains(new Position(10, 85, 41)));
          }
        }
      }
    }
  }

  @Test
  void aSplitGuardsTheLastShoulderBeforeTheDecksPart() {
    var strips =
        List.of(
            RoadMembers.strip("left", 1, 1),
            RoadMembers.remainder("lane", 0),
            RoadMembers.strip("right", 1, 1));
    var main =
        RoadDeck.lay(
            RoadMembers.road(13, List.of(new Position(0, 80, -100), new Position(0, 80, 100))),
            type(Map.of("rank", 4L, "strips", strips)));
    for (int side : List.of(-1, 1)) {
      for (int end : List.of(-1, 1)) {
        var line =
            List.of(
                new Position(side * 5, 80, 0),
                new Position(side * 5, 80, end * 32),
                new Position(side * 22, 80, end * 64));
        for (var written : List.of(line, line.reversed())) {
          var ramp =
              RoadDeck.lay(
                  RoadMembers.element(
                      "ramp", Map.of("width", 7L, "line", written, "radius", List.of(16L))),
                  type(Map.of("rank", 3L, "strips", strips)));
          var meetings = RoadMeetings.join(ramp, List.of(main), 4);
          var deck = meetings.deck();
          var rails =
              RoadRailings.exposedRails(
                  deck, Collections.nCopies(deck.stations().size(), 1), meetings.winningFaces());
          assertTrue(rails.contains(new Position(side * 7, 81, end * 43)));
          assertFalse(rails.contains(new Position(side * 7, 81, end * 42)));
          assertTrue(rails.contains(new Position(side * 8, 81, end * 44)));
        }
      }
    }
  }

  @Test
  void bothTipsAreGuardedWhenTheRampRejoinsTheSameSide() {
    var strips =
        List.of(
            RoadMembers.strip("left", 1, 1),
            RoadMembers.remainder("lane", 0),
            RoadMembers.strip("right", 1, 1));
    var main =
        RoadDeck.lay(
            RoadMembers.road(13, List.of(new Position(0, 80, -100), new Position(0, 80, 100))),
            type(Map.of("rank", 4L, "strips", strips)));
    var line =
        List.of(
            new Position(5, 80, -80),
            new Position(5, 80, -48),
            new Position(22, 80, -16),
            new Position(22, 80, 16),
            new Position(5, 80, 48),
            new Position(5, 80, 80));
    for (var written : List.of(line, line.reversed())) {
      var ramp =
          RoadDeck.lay(
              RoadMembers.element(
                  "ramp",
                  Map.of("width", 7L, "line", written, "radius", List.of(16L, 16L, 16L, 16L))),
              type(Map.of("rank", 3L, "strips", strips)));
      var meetings = RoadMeetings.join(ramp, List.of(main), 4);
      var deck = meetings.deck();
      var rails =
          RoadRailings.exposedRails(
              deck, Collections.nCopies(deck.stations().size(), 1), meetings.winningFaces());
      for (int end : List.of(-1, 1)) {
        assertTrue(rails.contains(new Position(7, 81, end * 37)));
        assertFalse(rails.contains(new Position(7, 81, end * 38)));
      }
    }
  }
}
