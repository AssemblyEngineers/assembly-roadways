package roadways;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// Checked, absolute reads of the Engine's position-zero payload. The lowerer can use neither
/// ByteBuffer's typed reads nor java.util.zip.CRC32.
final class RoadWire {
  /// A private copy keeps the comparison independent of the caller's buffer.
  private static final class Token {
    private final byte[] bytes;
    private final String text;

    private Token(ByteBuffer source, int start, int length) {
      bytes = new byte[length];
      String value = "";
      for (int i = 0; i < length; i++) {
        bytes[i] = source.get(start + i);
        value = value + (char) bytes[i];
      }
      text = value;
    }

    private boolean matches(ByteBuffer source, int start, int length) {
      if (bytes.length != length) {
        return false;
      }
      for (int i = 0; i < length; i++) {
        if (bytes[i] != source.get(start + i)) {
          return false;
        }
      }
      return true;
    }
  }

  private final @Nullable Token[] recent = new Token[64];
  private final ByteBuffer bytes;
  private final String source;
  private final int end;
  private int cursor;

  RoadWire(ByteBuffer bytes) throws LoweringRefusal {
    this(bytes, "road detail");
  }

  RoadWire(ByteBuffer bytes, String source) throws LoweringRefusal {
    this.bytes = bytes;
    this.source = source;
    end = bytes.remaining() - 4;
    if (end < 5 || bytes.remaining() > Solved.MAX_BYTES || checksum() != wordAt(end)) {
      throw invalid("size or checksum");
    }
  }

  /// CRC-32 over the header and body, ending just before the stored checksum.
  private int checksum() {
    int[] table = new int[256];
    for (int index = 0; index < table.length; index++) {
      int value = index;
      for (int bit = 0; bit < 8; bit++) {
        value = (value >>> 1) ^ (0xedb88320 & -(value & 1));
      }
      table[index] = value;
    }

    int crc = -1;
    for (int index = 0; index < end; index++) {
      crc = (crc >>> 8) ^ table[(crc ^ bytes.get(index)) & 255];
    }
    return ~crc;
  }

  static LoweringRefusal broken(String field) {
    return invalid("road detail", field);
  }

  LoweringRefusal invalid(String field) {
    return invalid(source, field);
  }

  private static LoweringRefusal invalid(String source, String field) {
    return new LoweringRefusal(
        "Damaged " + source + ". Check the " + field + " and restore its matching files.");
  }

  private int wordAt(int offset) {
    return (bytes.get(offset) << 24)
        | ((bytes.get(offset + 1) & 255) << 16)
        | ((bytes.get(offset + 2) & 255) << 8)
        | (bytes.get(offset + 3) & 255);
  }

  private void require(int length) throws LoweringRefusal {
    if (length > end - cursor) {
      throw invalid("length");
    }
  }

  int word() throws LoweringRefusal {
    require(4);
    int value = wordAt(cursor);
    cursor += 4;
    return value;
  }

  long limit() throws LoweringRefusal {
    long value = ((long) word() << 32) | (word() & 0xffffffffL);
    if (value < 0) {
      throw invalid("ground limits");
    }
    return value;
  }

  int choice(int maximum) throws LoweringRefusal {
    require(1);
    int value = bytes.get(cursor++) & 255;
    if (value > maximum) {
      throw invalid("code");
    }
    return value;
  }

  int count(int minimumBytes, int limit) throws LoweringRefusal {
    int count = word();
    if (count < 0 || count > limit || count > (end - cursor) / minimumBytes) {
      throw invalid("list length");
    }
    return count;
  }

  byte[] digest() throws LoweringRefusal {
    require(32);
    byte[] digest = new byte[32];
    for (int i = 0; i < digest.length; i++) {
      digest[i] = bytes.get(cursor++);
    }
    return digest;
  }

  /// A token's length byte gives its full extent even for the last item in a list.
  private String token(boolean name) throws LoweringRefusal {
    int length = choice(255);
    if (length == 0) {
      throw invalid("empty token");
    }
    require(length);

    int start = cursor;
    int slot = scanToken(name, length);
    Token cached = recent[slot];
    if (cached != null && cached.matches(bytes, start, length)) {
      return cached.text;
    }
    Token decoded = new Token(bytes, start, length);
    recent[slot] = decoded;
    return decoded.text;
  }

  /// Check every occurrence against its own grammar before reusing any decoded text.
  private int scanToken(boolean name, int length) throws LoweringRefusal {
    int hash = 0;
    for (int i = 0; i < length; i++) {
      int value = bytes.get(cursor++);
      boolean letter = value >= 'a' && value <= 'z';
      boolean basic = letter || value == '_' || value >= '0' && value <= '9';
      boolean extra = value == '.' || value == '/' || value == ':' || value == '-';
      if (name ? !basic || i == 0 && !letter : !basic && !extra) {
        throw invalid("token");
      }
      hash = 31 * hash + value;
    }
    return hash & (recent.length - 1);
  }

  Name name() throws LoweringRefusal {
    return new Name(token(true));
  }

  /// The element name is the last token read. Its ASCII bytes permit a bounded prefix even though
  /// the component can only compare strings and read their lengths.
  String label(Name name) {
    String text = name.text();
    if (text.length() <= 64) {
      return text;
    }
    String prefix = "";
    int start = cursor - text.length();
    for (int i = 0; i < 61; i++) {
      prefix = prefix + (char) bytes.get(start + i);
    }
    return prefix + "...";
  }

  String role() throws LoweringRefusal {
    return token(false);
  }

  /// Compare the ASCII bytes directly. The lowerer cannot call String.compareTo.
  private boolean before(int left, int right) {
    int a = bytes.get(left) & 255;
    int b = bytes.get(right) & 255;
    for (int i = 1; i <= a && i <= b; i++) {
      int first = bytes.get(left + i);
      int second = bytes.get(right + i);
      if (first != second) {
        return first < second;
      }
    }
    return a < b;
  }

  /// Read an ordered key and return its offset for comparison with the next key.
  int ordered(int previous) throws LoweringRefusal {
    if (previous >= 0 && !before(previous, cursor)) {
      throw invalid("name order");
    }
    return cursor;
  }

  BlockState state() throws LoweringRefusal {
    return state(null);
  }

  /// Keep the property names for comparing a resolved placement with an explicit kit role.
  BlockState state(@Nullable List<String> keys) throws LoweringRefusal {
    String block = token(false);
    int count = count(4, 64);
    var properties = new TreeMap<String, String>();
    int previous = -1;
    for (int i = 0; i < count; i++) {
      int offset = cursor;
      String key = token(false);
      if (previous >= 0 && !before(previous, offset)) {
        throw invalid("property order");
      }
      properties.put(key, token(false));
      if (keys != null) {
        keys.add(key);
      }
      previous = offset;
    }
    return new BlockState(block, properties);
  }

  int height() throws LoweringRefusal {
    int height = word();
    if (height < Solved.MIN_HEIGHT || height > Solved.MAX_HEIGHT) {
      throw invalid("height");
    }
    return height;
  }

  private int coordinate() throws LoweringRefusal {
    int value = word();
    if (value < -Solved.MAX_COORDINATE || value > Solved.MAX_COORDINATE) {
      throw invalid("coordinate");
    }
    return value;
  }

  Position position() throws LoweringRefusal {
    int x = coordinate();
    int z = coordinate();
    return new Position(x, height(), z);
  }

  Position column() throws LoweringRefusal {
    return new Position(coordinate(), 0, coordinate());
  }

  void finish() throws LoweringRefusal {
    if (cursor != end) {
      throw invalid("trailing bytes");
    }
  }
}
