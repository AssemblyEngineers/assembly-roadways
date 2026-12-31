package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.junit.jupiter.api.Test;

final class RoadWireTest {
  private static RoadWire wire(String... tokens) throws LoweringRefusal {
    int length = 0;
    for (String token : tokens) {
      length += 1 + token.length();
    }
    var bytes = ByteBuffer.allocate(length + 4);
    for (String token : tokens) {
      bytes.put((byte) token.length()).put(token.getBytes(StandardCharsets.ISO_8859_1));
    }
    return checked(bytes);
  }

  private static RoadWire checked(ByteBuffer bytes) throws LoweringRefusal {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.position());
    bytes.putInt((int) crc.getValue()).flip();
    return new RoadWire(bytes);
  }

  @Test
  void reusesRepeatedTextOnlyWithinOneReader() throws LoweringRefusal {
    String block = "minecraft:stone";
    var wire = wire(block, "lane", block);
    String first = wire.role();
    assertEquals(block, first);
    assertEquals("lane", wire.name().text());
    assertSame(first, wire.role());
    wire.finish();
    assertNotSame(first, wire(block).role());
  }

  @Test
  void comparesAllBytesWhenTokensShareACacheSlot() throws LoweringRefusal {
    // With a multiplier of 31, these hashes differ by exactly 64.
    var wire = wire("ab", "cd", "cd", "ab");
    assertEquals("ab", wire.role());
    String second = wire.role();
    assertEquals("cd", second);
    assertSame(second, wire.role());
    assertEquals("ab", wire.role());
    wire.finish();
  }

  @Test
  void validatesEachNameEvenAfterReadingTheSameOrdinaryToken() throws LoweringRefusal {
    for (String token : List.of("_lane", "2lane", "stone:slab", "a.b", "a/b", "a-b")) {
      var wire = wire(token, token);
      assertEquals(token, wire.role());
      var refusal = assertThrows(LoweringRefusal.class, wire::name);
      assertEquals(RoadWire.broken("token").getMessage(), refusal.getMessage());
    }
  }

  @Test
  void checksLengthAndAlphabetBeforeReusingText() throws LoweringRefusal {
    String longest = "a".repeat(255);
    var wire = wire(longest, longest);
    assertEquals(longest, wire.role());
    assertEquals(longest, wire.role());
    wire.finish();

    for (String token : List.of("", "aA", "a\0", "a\u00ff")) {
      var damaged = wire("abc", token);
      assertEquals("abc", damaged.role());
      var refusal = assertThrows(LoweringRefusal.class, damaged::role);
      String field = token.isEmpty() ? "empty token" : "token";
      assertEquals(RoadWire.broken(field).getMessage(), refusal.getMessage());
    }

    var bytes = ByteBuffer.allocate(9);
    bytes.put(new byte[] {2, 'a', 'b', 2, 'a'});
    var truncated = checked(bytes);
    assertEquals("ab", truncated.role());
    var refusal = assertThrows(LoweringRefusal.class, truncated::role);
    assertEquals(RoadWire.broken("length").getMessage(), refusal.getMessage());
  }
}
