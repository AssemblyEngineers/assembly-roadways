package roadways.studio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.LinkedHashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/// The bounded part of AERD used by the meeting drawing. Only a winning column can supply physical
/// layers. The saved deck height of a losing column is still its own station height.
record RoadColumns(String name, int clearance, Map<Long, Column> columns) {
  static final int LIMIT = 262_144;

  record Column(int x, int z, int station, int base, int top, String winner) {
    long key() {
      return plan(x, z);
    }

    boolean built() {
      return top >= base;
    }
  }

  static long plan(int x, int z) {
    return ((long) x << 32) | Integer.toUnsignedLong(z);
  }

  /// A damaged column table leaves the station prefix useful, but cannot establish surrender.
  static @Nullable RoadColumns checked(String name, RoadDetail detail) throws InterruptedException {
    try {
      return read(name, detail);
    } catch (RuntimeException damaged) {
      return null;
    }
  }

  static RoadColumns read(String name, RoadDetail detail) throws InterruptedException {
    var reader = new Reader(detail.records().duplicate(), name);
    reader.steps(detail);
    reader.columns(detail);
    reader.cells();
    reader.tail(detail);
    return new RoadColumns(name, detail.clearance(), reader.columns);
  }

  private static final class Reader {
    private final ByteBuffer data;
    private final String name;
    private final Map<Long, Column> columns = new LinkedHashMap<>();
    private final BitSet walks = new BitSet();
    private boolean hasLanes;

    Reader(ByteBuffer data, String name) {
      this.data = data;
      this.name = name;
    }

    private void steps(RoadDetail detail) throws InterruptedException {
      var walk = detail.stations();
      int count = count(10, walk.size());
      for (int i = 1; i < walk.size(); i++) {
        checkCancelled();
        int before = walk.get(i - 1).y();
        int after = walk.get(i).y();
        if (before == after) continue;
        require(count-- > 0);
        require(data.getInt() == (before < after ? i - 1 : i));
        require(data.getInt() == (before < after ? i : i - 1));
        token();
      }
      require(count == 0);
    }

    /// Keep the file's signed x, z order. Every center has to be covered by the deck.
    private void columns(RoadDetail detail) throws InterruptedException {
      int count = count(21, LIMIT);
      var walk = detail.stations();
      Column previous = null;
      for (int i = 0; i < count; i++) {
        checkCancelled();
        int x = coordinate();
        int z = coordinate();
        int station = data.getInt();
        int base = height();
        require(station >= 0 && station < walk.size() && walk.get(station).y() == base);
        int use = Byte.toUnsignedInt(data.get());
        require(use <= 2);
        RoadDetail.name(data);
        var column = new Column(x, z, station, base, base - 1, RoadDetail.name(data));
        require(previous == null || x > previous.x() || x == previous.x() && z > previous.z());
        if (use == 0) hasLanes = true;
        if (use == 2 && column.winner().equals(name)) walks.set(i);
        columns.put(column.key(), column);
        previous = column;
      }
      for (var station : walk) {
        checkCancelled();
        require(columns.containsKey(plan(station.x(), station.z())));
      }
    }

    /// A continuous stack of non-air placements begins at the winning base. Clears, restorations
    /// and claims can extend above the deck or lie entirely outside it.
    private void cells() throws InterruptedException {
      int count = count(27, Integer.MAX_VALUE);
      Position previous = null;
      for (int i = 0; i < count; i++) {
        checkCancelled();
        var at = position(previous);
        previous = at;
        int action = data.get();
        String role = token();
        state();
        String target = state();
        if (action == 0) {
          require(!target.equals("minecraft:air"));
          place(at);
        } else if (action == 1) {
          require(role.equals("clear") && target.equals("minecraft:air"));
        } else {
          require(action == 2 && role.equals("restore"));
        }
      }
      for (var column : columns.values()) {
        require(column.built() == column.winner().equals(name));
      }
    }

    private void place(Position at) {
      long key = plan(at.x, at.z);
      var column = columns.get(key);
      if (column == null)
        throw new IllegalArgumentException("Invalid or oversized saved road records.");
      require(column.winner().equals(name) && at.y == column.top() + 1);
      columns.put(key, new Column(at.x, at.z, column.station(), column.base(), at.y, name));
    }

    /// Walk the remaining tables to the checked boundary, including the variable-length states.
    private void tail(RoadDetail detail) throws InterruptedException {
      int claims = count(19, Integer.MAX_VALUE);
      Position previous = null;
      for (int i = 0; i < claims; i++) {
        checkCancelled();
        previous = position(previous);
        int holding = data.get();
        require(holding == 0 || holding == 1 || holding == 3);
        state();
      }

      int slots = count(6, 65_536);
      String last = "";
      for (int i = 0; i < slots; i++) {
        checkCancelled();
        String strip = RoadDetail.name(data);
        require(strip.compareTo(last) > 0);
        last = strip;
        int points = count(17, detail.stations().size());
        int station = -1;
        for (int j = 0; j < points; j++) {
          checkCancelled();
          int next = data.getInt();
          require(next > station && next < detail.stations().size());
          station = next;
          var at = position(null);
          var column = columns.get(plan(at.x, at.z));
          require(column != null && column.built() && at.y > column.base());
          require(Byte.toUnsignedInt(data.get()) <= 3);
        }
      }
      if (detail.hasConnectedWalks()) connectedWalks();
      require(!data.hasRemaining());
    }

    /// AERD 3 and later append ordered indices of winning sidewalks on mixed roads.
    private void connectedWalks() throws InterruptedException {
      int count = count(Integer.BYTES, columns.size());
      int previous = -1;
      for (int i = 0; i < count; i++) {
        checkCancelled();
        int index = data.getInt();
        require(hasLanes && index > previous && index < columns.size() && walks.get(index));
        previous = index;
      }
    }

    private record Position(int x, int z, int y) {
      boolean after(Position before) {
        if (x != before.x) return x > before.x;
        if (z != before.z) return z > before.z;
        return y > before.y;
      }
    }

    private Position position(@Nullable Position previous) {
      var at = new Position(coordinate(), coordinate(), height());
      require(previous == null || at.after(previous));
      return at;
    }

    private int coordinate() {
      int value = data.getInt();
      require(Math.abs((long) value) <= 33_554_432);
      return value;
    }

    private int height() {
      int value = data.getInt();
      require(value >= -2048 && value <= 2047);
      return value;
    }

    private int count(int minimum, int maximum) {
      int value = data.getInt();
      require(value >= 0 && value <= maximum && value <= data.remaining() / minimum);
      return value;
    }

    private String state() {
      String block = token();
      int count = count(4, 64);
      String previous = "";
      for (int i = 0; i < count; i++) {
        String key = token();
        require(key.compareTo(previous) > 0);
        previous = key;
        token();
      }
      return block;
    }

    private String token() {
      int length = Byte.toUnsignedInt(data.get());
      require(length > 0 && length <= data.remaining());
      byte[] bytes = new byte[length];
      data.get(bytes);
      for (byte value : bytes) {
        require(
            value >= 'a' && value <= 'z'
                || value >= '0' && value <= '9'
                || value == '_'
                || value == '.'
                || value == '/'
                || value == ':'
                || value == '-');
      }
      return new String(bytes, StandardCharsets.US_ASCII);
    }

    private static void require(boolean valid) {
      if (!valid) throw new IllegalArgumentException("Invalid or oversized saved road records.");
    }

    private static void checkCancelled() throws InterruptedException {
      if (Thread.interrupted()) throw new InterruptedException();
    }
  }
}
