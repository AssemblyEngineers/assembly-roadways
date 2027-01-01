package roadways.authoring;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Checked primitives shared by the private catalog and Earthworks history layouts.
final class GroundWire {
  static final Comparator<Position> ORDER =
      Comparator.comparingLong(Position::x)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::y);
  private static final int LIMIT = 64 * 1024 * 1024;
  private static final Pattern TOKEN = Pattern.compile("[a-z0-9_./:-]{1,255}");

  private GroundWire() {}

  static Position column(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  static void require(boolean valid, String reason) {
    if (!valid) {
      throw new IllegalArgumentException(reason);
    }
  }

  /// Verify the entire file before trusting its fields. Never consume the caller's buffer.
  static final class Reader {
    private final ByteBuffer data;

    Reader(ByteBuffer file, int magic) {
      data = file.slice();
      require(data.remaining() >= 9 && data.remaining() <= LIMIT, "invalid store file size");
      int end = data.limit() - Integer.BYTES;
      int checksum = data.getInt(end);
      data.limit(end);
      var crc = new CRC32();
      crc.update(data.duplicate());
      require(checksum == (int) crc.getValue(), "checksum mismatch");
      require(word() == magic, "wrong file header");
    }

    int word() {
      require(data.remaining() >= Integer.BYTES, "truncated integer");
      return data.getInt();
    }

    int octet() {
      require(data.hasRemaining(), "truncated byte");
      return Byte.toUnsignedInt(data.get());
    }

    boolean flag() {
      int value = octet();
      require(value <= 1, "invalid flag");
      return value == 1;
    }

    int count(int minimum) {
      int count = word();
      require(count >= 0 && count <= data.remaining() / minimum, "invalid count or length");
      return count;
    }

    ByteBuffer blob() {
      int size = count(1);
      var bytes = data.slice(data.position(), size).asReadOnlyBuffer();
      data.position(data.position() + size);
      return bytes;
    }

    byte[] digest() {
      require(data.remaining() >= 32, "truncated digest");
      var bytes = new byte[32];
      data.get(bytes);
      return bytes;
    }

    String token() {
      int size = octet();
      require(size <= data.remaining(), "truncated token");
      var bytes = new byte[size];
      data.get(bytes);
      var text = new String(bytes, StandardCharsets.US_ASCII);
      require(TOKEN.matcher(text).matches(), "invalid token");
      return text;
    }

    Name name() {
      return new Name(token());
    }

    Position column() {
      return new Position(word(), 0, word());
    }

    Position position() {
      int x = word();
      int z = word();
      return new Position(x, word(), z);
    }

    BlockState state() {
      String block = token();
      var properties = new TreeMap<String, String>();
      for (int left = count(4); left > 0; left--) {
        String key = token();
        require(properties.isEmpty() || properties.lastKey().compareTo(key) < 0, "property order");
        properties.put(key, token());
      }
      return new BlockState(block, properties);
    }

    int remaining() {
      return data.remaining();
    }

    void end() {
      require(!data.hasRemaining(), "trailing bytes");
    }
  }

  /// Bound the output as it grows, reserving space for its final checksum.
  static final class Writer {
    private final ByteArrayOutputStream data = new ByteArrayOutputStream();

    Writer(int magic, int version) {
      word(magic);
      octet(version);
    }

    private void reserve(int length) {
      require(
          length <= LIMIT - Integer.BYTES - data.size(),
          "store exceeds 64 MiB. Split the road or assembly.");
    }

    void word(int value) {
      reserve(Integer.BYTES);
      putWord(value);
    }

    private void putWord(int value) {
      data.write(value >>> 24);
      data.write(value >>> 16);
      data.write(value >>> 8);
      data.write(value);
    }

    void octet(int value) {
      reserve(1);
      data.write(value);
    }

    void flag(boolean value) {
      octet(value ? 1 : 0);
    }

    void bytes(byte[] bytes) {
      reserve(bytes.length);
      data.writeBytes(bytes);
    }

    void blob(ByteBuffer payload) {
      word(payload.remaining());
      reserve(payload.remaining());
      var copy = new byte[payload.remaining()];
      payload.duplicate().get(copy);
      data.writeBytes(copy);
    }

    void token(String text) {
      require(TOKEN.matcher(text).matches(), "invalid store token");
      octet(text.length());
      bytes(text.getBytes(StandardCharsets.US_ASCII));
    }

    void column(Position at) {
      word(Math.toIntExact(at.x()));
      word(Math.toIntExact(at.z()));
    }

    void position(Position at) {
      column(at);
      word(Math.toIntExact(at.y()));
    }

    void state(BlockState state) {
      token(state.block());
      word(state.properties().size());
      state
          .properties()
          .forEach((key, value) -> {
            token(key);
            token(value);
          });
    }

    ByteBuffer finish() {
      var crc = new CRC32();
      crc.update(data.toByteArray());
      putWord((int) crc.getValue());
      return ByteBuffer.wrap(data.toByteArray()).asReadOnlyBuffer();
    }
  }
}
