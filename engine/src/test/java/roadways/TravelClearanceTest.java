package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import urban_infrastructure.Solved;

/// Record the exact cells each registered rule asks to see.
final class TravelClearanceTest {
  private static PositionedRule rule(String kind) {
    var rules = new ArrayList<FinishedRuleDeclaration>();
    new Engine()
        .register(
            (Registry)
                Proxy.newProxyInstance(
                    Registry.class.getClassLoader(),
                    new Class<?>[] {Registry.class},
                    (_, method, args) -> {
                      if (method.getName().equals("finishedRule")) {
                        rules.add((FinishedRuleDeclaration) args[0]);
                      }
                      return null;
                    }));
    var declaration =
        rules.stream().filter(r -> r.kind().text().equals(kind)).findFirst().orElseThrow();
    assertEquals(64, declaration.height());
    return (PositionedRule) declaration.rule();
  }

  private static Element saved(String file, Name member, int height, int offset)
      throws IOException {
    var hex = Files.readString(Path.of("../docs/fixtures", file));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s+", "")));
    bytes.putInt(offset, height);
    return saved(bytes, member);
  }

  private static Element saved(ByteBuffer bytes, Name member) {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
    return (Element)
        Proxy.newProxyInstance(
            Element.class.getClassLoader(),
            new Class<?>[] {Element.class},
            (_, method, args) -> {
              assertEquals("dataFile", method.getName());
              assertEquals(member, args[0]);
              return bytes.duplicate();
            });
  }

  @Test
  void readsOnlyTheRequestedHeightAboveWinningDrives() throws IOException {
    var rule = rule("road");
    for (int height : List.of(0, 4, 64)) {
      var element = saved("v2/road/detail.hex", RoadDetail.DETAIL, height, 168);
      var reads = new ArrayList<Position>();
      var problems =
          rule.problems(
              element,
              (x, y, z) -> {
                reads.add(new Position(x, y, z));
                return y == 64 ? "minecraft:stone" : "minecraft:cave_air";
              });
      assertEquals(4 * height, reads.size());
      assertTrue(reads.stream().allMatch(at -> at.z() >= 0 && at.y() >= 1 && at.y() <= height));
      assertEquals(height == 64 ? 4 : 0, problems.size());
      for (var problem : problems) {
        assertEquals(64, problem.positions().getFirst().y());
      }
    }
  }

  @Test
  void keepsOneBlockAboveConnectedWalksEvenWithZeroClearance() throws IOException {
    var element = saved("v3/road/detail.hex", RoadDetail.DETAIL, 0, 168);
    var problems = rule("road").problems(element, (x, y, z) -> "minecraft:stone");
    assertEquals(
        List.of(new Position(0, 1, -1), new Position(1, 1, -1)),
        problems.stream().map(problem -> problem.positions().getFirst()).toList());
  }

  @Test
  void skipsPostBasesAndLooksBelowOverhangingHeads() throws IOException {
    var element = saved("v3/junction/post.hex", JunctionDetail.SOLVED, 4, 175);
    var reads = new ArrayList<Position>();
    var problems =
        rule("junction")
            .problems(
                element,
                (x, y, z) -> {
                  reads.add(new Position(x, y, z));
                  return y == 5 && x == -2 ? "minecraft:stone" : "minecraft:void_air";
                });
    assertEquals(23, reads.size());
    assertTrue(reads.stream().allMatch(at -> at.z() == 0 && at.y() >= 1));
    assertTrue(reads.contains(new Position(2, 6, 0)));
    assertEquals(1, problems.size());
    assertEquals(List.of(new Position(-2, 5, 0)), problems.getFirst().positions());
    assertTrue(problems.getFirst().text().contains("Junction meeting"));

    var covered = rule("junction").problems(element, (x, y, z) -> "minecraft:air");
    assertTrue(covered.isEmpty());
  }

  @Test
  void blocksTheFirstUnreadableGapCellWithoutGoingOutsideTheView() throws IOException {
    var rule = rule("junction");
    for (int height : List.of(65, 66)) {
      var element = saved(JunctionFormsTest.overhang(height), JunctionDetail.SOLVED);
      var problems =
          rule.problems(
              element,
              (x, y, z) -> {
                assertTrue(y <= 64);
                return "minecraft:air";
              });
      if (height == 65) {
        assertTrue(problems.isEmpty());
      } else {
        assertEquals(1, problems.size());
        assertEquals(List.of(new Position(-2, 65, 0)), problems.getFirst().positions());
        assertTrue(problems.getFirst().text().contains("Shorten the gap"));
      }
    }
  }

  @Test
  void boundsBothJunctionDiagnosticsAtTheNegativeCoordinateLimit() {
    var junction = rule("junction");
    var element = distantSignal();
    var blocked = junction.problems(element, (x, y, z) -> "minecraft:stone").getFirst();
    var gap = junction.problems(element, (x, y, z) -> "minecraft:air").getFirst();
    for (var problem : List.of(blocked, gap)) {
      String text = problem.text();
      assertTrue(text.contains("Junction " + "a".repeat(61) + "..."));
      assertTrue(text.codePointCount(0, text.length()) <= 200, text);
    }
    assertEquals(List.of(new Position(-33554432, -2046, -33554432)), blocked.positions());
    assertTrue(blocked.text().contains("(-33554432, -2046, -33554432)"));
    assertTrue(blocked.text().contains("fits"));
    assertTrue(blocked.text().contains("adjust the line"));
    assertEquals(List.of(new Position(-33554432, -1982, -33554432)), gap.positions());
    assertTrue(gap.text().contains("(-33554432, -1982, -33554432)"));
    assertTrue(gap.text().contains("Shorten the gap"));
    assertTrue(gap.text().contains("64 blocks"));
  }

  /// A single post on the next column overhangs the lane, leaving a 65-block air gap.
  private static Element distantSignal() {
    int edge = -Solved.MAX_COORDINATE;
    int deck = Solved.MIN_HEIGHT + 1;
    var bytes = ByteBuffer.allocate(1024);
    bytes.putInt(0x4145524a).put((byte) 3).putInt(3);
    token(bytes, "junction");
    token(bytes, "a".repeat(255));
    bytes.put((byte) 0).put(new byte[128 + 24]).putInt(1);
    token(bytes, "lane");
    bytes.put(new byte[64]);
    bytes.putInt(edge).putInt(edge).putInt(deck).putInt(1).putInt(2);
    for (int use : List.of(0, 1)) {
      bytes.putInt(edge + use).putInt(edge).putInt(deck).putInt(0);
      token(bytes, "strip");
      bytes.put((byte) use).put((byte) (1 - use));
      bytes.putInt(deck).putInt(deck).put((byte) 0);
    }

    bytes.putInt(4);
    for (int x : List.of(edge, edge + 1)) {
      for (int y : List.of(deck, x == edge ? deck + 66 : deck + 1)) {
        bytes.putInt(x).putInt(edge).putInt(y).put((byte) 0);
        token(bytes, "stone");
        token(bytes, "minecraft:air");
        bytes.putInt(0);
        token(bytes, "minecraft:stone");
        bytes.putInt(0);
      }
    }

    bytes.putInt(0).putInt(2);
    for (int x : List.of(edge, edge + 1)) {
      int y = x == edge ? deck + 66 : deck + 1;
      bytes.putInt(x).putInt(edge).putInt(y);
      token(bytes, "post");
      bytes.putInt(edge + 1).putInt(edge).putInt(deck + 1).put((byte) 0);
      bytes.putInt(x - edge - 1).putInt(0).putInt(y - deck - 1);
    }
    return saved(bytes.putInt(0).flip(), JunctionDetail.SOLVED);
  }

  private static void token(ByteBuffer bytes, String text) {
    bytes.put((byte) text.length()).put(text.getBytes(StandardCharsets.US_ASCII));
  }

  @Test
  void boundsTheDiagnosticForALongElementName() throws IOException {
    var hex = Files.readString(Path.of("../docs/fixtures/v2/road/detail.hex"));
    var wire = hex.replaceAll("\\s+", "").replace("046c616e65", "ff" + "61".repeat(255));
    var element = saved(ByteBuffer.wrap(HexFormat.of().parseHex(wire)), RoadDetail.DETAIL);
    var problems = rule("road").problems(element, (x, y, z) -> "minecraft:stone");
    assertEquals(4, problems.size());
    var message = problems.getFirst().text();
    assertTrue(message.contains("a".repeat(61) + "..."));
    assertTrue(message.length() <= 200);
  }
}
