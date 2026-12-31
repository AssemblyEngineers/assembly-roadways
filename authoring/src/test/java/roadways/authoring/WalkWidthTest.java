package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static roadways.authoring.RoadMembers.remainder;
import static roadways.authoring.RoadMembers.road;
import static roadways.authoring.RoadMembers.strip;
import static roadways.authoring.RoadMembers.type;

import java.util.ArrayDeque;
import java.util.BitSet;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Use;

/// Compare the warning with actual rail positions and a separate face-connected route check.
final class WalkWidthTest {
  private static final Part WALL =
      Part.of(RoadForms.role(3), "railing", new BlockState("minecraft:stone_brick_wall", Map.of()));

  @Test
  void bothBendsHaveSingleCellCutsEvenWithASecondEdgeRow() {
    for (long edge : List.of(1L, 2L)) {
      var deck = bend(edge);
      assertTrue(deck.columns().stream().anyMatch(column -> column.step().isPresent()));
      var parts = rails(RoadMeetings.join(deck, List.of(), 4));
      var warnings = report(deck, parts, fullRun(deck));
      assertEquals(2, warnings.size());
      for (int side : List.of(-1, 1)) {
        var name = side < 0 ? "west" : "east";
        var warning = warnings.get(side < 0 ? 0 : 1);
        assertTrue(warning.contains("requests 2 blocks on walk strip " + name));
        assertTrue(warning.contains("leaves 1 block clear. The walk narrows at ("));
        var open = new HashMap<Position, Long>();
        int covered = 0;
        for (var column : deck.columns()) {
          if (column.strip().use() != Use.WALK || column.offset() * side < 0) {
            continue;
          }
          if (parts.containsKey(RoadRailings.above(column))) {
            covered++;
          } else {
            open.put(GroundWire.column(column.at()), column.top());
          }
        }
        assertEquals(edge == 2 ? 0 : side < 0 ? 11 : 4, covered);
        assertTrue(reachesEnd(open.keySet()));
        var at = reportedPlace(warning);
        assertEquals(Long.valueOf(at.y()), open.remove(GroundWire.column(at)));
        assertFalse(reachesEnd(open.keySet()), warning);
      }
    }
  }

  private static Position reportedPlace(String warning) {
    var match = Pattern.compile("\\((-?\\d+), (-?\\d+), (-?\\d+)\\)\\.$").matcher(warning);
    assertTrue(match.find(), warning);
    return new Position(
        Long.parseLong(match.group(1)),
        Long.parseLong(match.group(2)),
        Long.parseLong(match.group(3)));
  }

  @Test
  void anAxialClimbKeepsBothRowsAndTheGuardOnItsOwnStrip() {
    var line = List.of(new Position(12, 75, 24), new Position(60, 79, 24));
    var deck = RoadDeck.lay(road(15, line), section(1));
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    assertEquals(98, parts.size());
    assertTrue(deck.columns().stream().anyMatch(column -> column.step().isPresent()));
    assertTrue(report(deck, parts, fullRun(deck)).isEmpty());
  }

  @Test
  void aRisingSlantStillHasOnlyOneFaceConnectedRouteOnEachSide() {
    var line = List.of(new Position(12, 75, 24), new Position(44, 79, 56));
    var deck = RoadDeck.lay(road(15, line), section(1));
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    var warnings = report(deck, parts, fullRun(deck));
    assertEquals(2, warnings.size());
    assertTrue(warnings.stream().allMatch(warning -> warning.contains("leaves 1 block clear.")));
  }

  @Test
  void aDiagonalContactBetweenTheCurbAndTheGuardBlocksAOneBlockWalk() {
    var line = List.of(new Position(12, 75, 24), new Position(44, 75, 56));
    var type =
        type(
            strip("guard", 1, 1),
            strip("walk", 2, 1),
            strip("curb", 1, 1),
            remainder("drive", 0),
            strip("bank", 1, 1));
    var deck = RoadDeck.lay(road(15, line), type);
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    var warnings = report(deck, parts, fullRun(deck));
    assertEquals(1, warnings.size());
    assertTrue(warnings.getFirst().contains("leaves 0 blocks clear. The walk is blocked at ("));
  }

  @Test
  void anUnrailedBendAndAnOpenApproachDoNotWarn() {
    var deck = bend(1);
    assertTrue(report(deck, Map.of(), fullRun(deck)).isEmpty());
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    var standing = new BitSet();
    standing.set(0, 12);
    assertTrue(report(deck, parts, standing).isEmpty());
  }

  @Test
  void aCrossingOpensTheMouthWithoutBreakingTheSidewalk() {
    var line = List.of(new Position(12, 75, 40), new Position(80, 75, 40));
    var deck = RoadDeck.lay(road(15, line), section(1));
    var crossing = List.of(new Position(46, 75, 12), new Position(46, 75, 76));
    var peer = RoadMembers.element("cross", Map.of("width", 15L, "line", crossing));
    var meeting = RoadMeetings.join(deck, List.of(RoadDeck.lay(peer, section(1))), 4);
    var joined = Objects.requireNonNull(meeting.deck());
    var parts = rails(meeting);
    assertFalse(parts.isEmpty());
    assertFalse(parts.keySet().stream().anyMatch(at -> at.x() == 46));
    assertTrue(report(joined, parts, fullRun(joined)).isEmpty());
  }

  @Test
  void aBlockedWalkIsNamedAndADistantWalkIsUnaffected() {
    var section =
        type(
            strip("outer", 2, 1),
            strip("curb", 1, 1),
            strip("inner", 2, 2),
            remainder("drive", 0),
            strip("border", 1, 1));
    var line = List.of(new Position(12, 75, 24), new Position(60, 75, 24));
    var deck = RoadDeck.lay(road(11, line), section);
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    var warnings = report(deck, parts, fullRun(deck));
    assertEquals(1, warnings.size());
    assertTrue(warnings.getFirst().contains("requests 1 block on walk strip outer."));
    assertTrue(warnings.getFirst().contains("The walk is blocked at (12, 75, 19)."));
  }

  @Test
  void aSingleWalkWithTwoIntentionalRailsLosesBothRows() {
    var line = List.of(new Position(12, 75, 24), new Position(60, 75, 24));
    var deck = RoadDeck.lay(road(5, line), type(remainder("path", 2)));
    var parts = rails(RoadMeetings.join(deck, List.of(), 4));
    var warnings = report(deck, parts, fullRun(deck));
    assertEquals(1, warnings.size());
    assertTrue(warnings.getFirst().contains("requests 5 blocks on walk strip path."));
    assertTrue(warnings.getFirst().contains("leaves 3 blocks clear."));
  }

  private static RoadDeck bend(long edge) {
    var line =
        List.of(new Position(12, 75, 24), new Position(56, 78, 24), new Position(56, 81, 76));
    return RoadDeck.lay(road(13 + 2 * edge, line, 16L), section(edge));
  }

  private static Element section(long edge) {
    return type(
        strip("left", 1, edge),
        strip("west", 2, 2),
        strip("first", 1, 1),
        remainder("drive", 0),
        strip("second", 1, 1),
        strip("east", 2, 2),
        strip("right", 1, edge));
  }

  private static BitSet fullRun(RoadDeck deck) {
    var result = new BitSet();
    result.set(0, deck.stations().size());
    return result;
  }

  private static Map<Position, Part> rails(RoadMeetings meeting) {
    var deck = Objects.requireNonNull(meeting.deck());
    var walls =
        RoadRailings.exposedRails(
            deck, Collections.nCopies(deck.stations().size(), 1), meeting.winningFaces());
    var result = new HashMap<Position, Part>();
    walls.forEach(at -> result.put(at, WALL));
    return result;
  }

  private static List<String> report(RoadDeck deck, Map<Position, Part> parts, BitSet railed) {
    var summary = new StringBuilder();
    RoadRailings.warnAboutWidth(summary, deck, parts, railed);
    return summary.toString().lines().filter(line -> !line.isEmpty()).toList();
  }

  /// Follow the two written terminal faces without using strip offsets or the width algorithm.
  private static boolean reachesEnd(Set<Position> open) {
    var reached = new HashSet<Position>();
    var queue = new ArrayDeque<Position>();
    for (var at : open) {
      if (at.x() == 12) {
        queue.add(at);
        reached.add(at);
      }
    }
    while (!queue.isEmpty()) {
      var at = queue.remove();
      if (at.z() == 76) {
        return true;
      }
      for (var next : RoadLanes.neighbors(at)) {
        if (open.contains(next) && reached.add(next)) {
          queue.add(next);
        }
      }
    }
    return false;
  }
}
