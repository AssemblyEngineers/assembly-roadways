package roadways.authoring;

import static roadways.authoring.GroundWire.column;
import static roadways.authoring.GroundWire.require;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BiConsumer;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.authoring.GroundWire.Reader;
import roadways.authoring.GroundWire.Writer;

/// AEGS 4 to 6. Only Earthworks decides what a write does. This view selects and merges its encoded
/// evidence while keeping the original or witness of every recorded write.
final class GroundFile {
  private static final int MAGIC = 0x41454753;
  private static final BlockState WATER = new BlockState("minecraft:water", Map.of("level", "0"));

  /// A saved target, its witness and the optional applied state, including owed air.
  record Write(BlockState target, BlockState witness, @Nullable BlockState applied) {
    Write {
      require(applied == null || applied.block().equals(target.block()), "applied block mismatch");
    }

    int version(BlockState original) {
      if (applied != null) {
        return 6;
      }
      return witness.equals(original) && target.equals(legacy(target.block())) ? 4 : 5;
    }
  }

  /// Run starts index the full column without expanding it to the assembly's height.
  private record Column(
      NavigableMap<Integer, BlockState> runs, NavigableMap<Integer, Write> writes) {
    BlockState original(int y) {
      return runs.floorEntry(y).getValue();
    }

    /// A fresh column may sample a building above it. Replace just that unwritten elevation with
    /// the block the building found, splitting the run on either side as needed.
    void remember(int y, int maxY, BlockState first) {
      require(!writes.containsKey(y), "cannot change the original of a write");
      if (y < maxY) {
        runs.put(y + 1, original(y + 1));
      }
      runs.put(y, first);
      compact(runs);
    }

    /// Overlay only the new writes' original elevations. The intervening context and every retained
    /// original come from the accepted runs.
    Column merge(Column fresh, int maxY) {
      var combined = new TreeMap<>(runs);
      fresh.writes.forEach((y, write) -> {
        combined.put(y, fresh.original(y));
        if (y < maxY && !fresh.writes.containsKey(y + 1)) {
          combined.put(y + 1, original(y + 1));
        }
      });

      compact(combined);
      var merged = new TreeMap<>(writes);
      merged.putAll(fresh.writes);
      return new Column(combined, merged);
    }

    private static void compact(NavigableMap<Integer, BlockState> runs) {
      BlockState previous = null;
      var entries = runs.values().iterator();
      while (entries.hasNext()) {
        var state = entries.next();
        if (state.equals(previous)) {
          entries.remove();
        }
        previous = state;
      }
    }
  }

  private final int minY;
  private final int maxY;
  private final Map<Position, Column> columns = new TreeMap<>(GroundWire.ORDER);

  private GroundFile(int minY, int maxY) {
    require(minY <= maxY && (long) maxY - minY < Integer.MAX_VALUE, "invalid ground heights");
    this.minY = minY;
    this.maxY = maxY;
  }

  private static BlockState legacy(String block) {
    return block.equals(WATER.block()) ? WATER : new BlockState(block, Map.of());
  }

  /// Validate the bound file independently of the public history reader before splitting it.
  static GroundFile read(ByteBuffer bytes, ByteBuffer detail) {
    var in = new Reader(bytes, MAGIC);
    int version = in.octet();
    require(version >= 4 && version <= 6, "unsupported AEGS version");
    require(Arrays.equals(in.digest(), RoadFiles.digest(detail)), "ground anchor mismatch");
    var file = new GroundFile(in.word(), in.word());
    require(in.word() == 0, "unexpected grading survey");

    var palette = new Palette(in);
    Position previous = null;
    for (int left = in.count(30); left > 0; left--) {
      Position at = in.column();
      require(previous == null || GroundWire.ORDER.compare(previous, at) < 0, "column order");
      file.columns.put(at, file.readColumn(in, palette, version));
      previous = at;
    }
    require(palette.used == palette.states.size(), "unused palette state");
    in.end();
    return file;
  }

  /// Palette indices must introduce states in first-use order.
  private static final class Palette {
    private final ArrayList<BlockState> states = new ArrayList<>();
    private int used;

    Palette(Reader in) {
      var distinct = new java.util.HashSet<BlockState>();
      for (int left = in.count(6); left > 0; left--) {
        var state = in.state();
        require(distinct.add(state), "repeated palette state");
        states.add(state);
      }
    }

    BlockState use(int index) {
      require(index >= 0 && index <= used && index < states.size(), "bad palette index");
      if (index == used) {
        used++;
      }
      return states.get(index);
    }
  }

  private Column readColumn(Reader in, Palette palette, int version) {
    var runs = new TreeMap<Integer, BlockState>();
    long next = minY;
    for (int left = in.count(8); left > 0; left--) {
      int length = in.word();
      require(length > 0 && next + length <= (long) maxY + 1, "bad original run length");
      BlockState state = palette.use(in.word());
      require(
          runs.isEmpty() || !runs.lastEntry().getValue().equals(state), "repeated original run");
      runs.put((int) next, state);
      next += length;
    }
    require(next == (long) maxY + 1, "incomplete original runs");

    var writes = new TreeMap<Integer, Write>();
    var result = new Column(runs, writes);
    int count = in.count(version == 4 ? 6 : version == 5 ? 12 : 16);
    require(count > 0, "empty ground column");
    for (int i = 0; i < count; i++) {
      int y = in.word();
      require(y >= minY && y <= maxY && (writes.isEmpty() || y > writes.lastKey()), "write order");
      writes.put(
          y,
          version == 4
              ? new Write(legacy(in.token()), result.original(y), null)
              : exactWrite(in, palette, version));
    }
    return result;
  }

  private static Write exactWrite(Reader in, Palette palette, int version) {
    var target = palette.use(in.word());
    var witness = palette.use(in.word());
    int applied = version == 6 ? in.word() : -1;
    return new Write(target, witness, applied == -1 ? null : palette.use(applied));
  }

  /// Filter individual writes, retaining the entire original column wherever a write survives.
  GroundFile subset(Set<Position> selection, boolean include) {
    var result = new GroundFile(minY, maxY);
    if (include && selection.size() == 1) {
      var at = selection.iterator().next();
      var key = column(at);
      var source = columns.get(key);
      var write = write(at);
      if (source != null && write != null) {
        var writes = new TreeMap<Integer, Write>();
        writes.put(Math.toIntExact(at.y()), write);
        result.columns.put(key, new Column(source.runs, writes));
      }
      return result;
    }
    columns.forEach((at, column) -> {
      var writes = new TreeMap<Integer, Write>();
      column.writes.forEach((y, write) -> {
        if (selection.contains(new Position(at.x(), y, at.z())) == include) {
          writes.put(y, write);
        }
      });
      if (!writes.isEmpty()) {
        result.columns.put(at, new Column(column.runs, writes));
      }
    });
    return result;
  }

  /// Rejoin a finished selection with the unaffected part of the accepted store.
  GroundFile merge(Set<Position> selection, GroundFile fresh) {
    require(minY == fresh.minY && maxY == fresh.maxY, "changed ground heights");
    var result = subset(selection, false);
    fresh.columns.forEach(
        (at, column) -> result.columns.merge(at, column, (kept, added) -> kept.merge(added, maxY)));
    return result;
  }

  void forEach(BiConsumer<Position, Write> visit) {
    columns.forEach((at, column) ->
        column.writes.forEach((y, write) -> visit.accept(new Position(at.x(), y, at.z()), write)));
  }

  @Nullable Write write(Position at) {
    var column = columns.get(column(at));
    return column == null ? null : column.writes.get(Math.toIntExact(at.y()));
  }

  /// A catalog entry must have a corresponding saved write.
  Write requiredWrite(Position at) {
    var write = write(at);
    if (write == null) {
      throw new IllegalArgumentException("missing ground.aeground write at " + at);
    }
    return write;
  }

  /// Keep the exact ground and witness, changing only the target of a covered restoration.
  void cover(Position at) {
    var old = requiredWrite(at);
    require(
        old.target().equals(original(at)) && CoveredGround.changesUnderCover(old.target()),
        "invalid covered restoration at " + at);
    var dirt = new BlockState("minecraft:dirt", Map.of());
    Objects.requireNonNull(columns.get(column(at)))
        .writes
        .put(Math.toIntExact(at.y()), new Write(dirt, old.witness(), null));
  }

  /// The fitted fill still covers this return. Keep the exact target as its installed witness.
  void retainDirt(Position at) {
    var old = requiredWrite(at);
    require(CoveredGround.temporary(original(at), old.target()), "invalid soil at " + at);
    Objects.requireNonNull(columns.get(column(at)))
        .writes
        .put(Math.toIntExact(at.y()), new Write(old.target(), old.target(), null));
  }

  /// Recover a verified earlier clear in the working view using the unchanged original run.
  void recoverClear(Position at, BlockState original, BlockState air) {
    var column = Objects.requireNonNull(columns.get(column(at)));
    int y = Math.toIntExact(at.y());
    String position = "(" + at.x() + ", " + y + ", " + at.z() + ")";
    require(column.original(y).equals(original), "different original at " + position);
    require(
        column.writes.putIfAbsent(y, new Write(air, original, null)) == null,
        "existing clear at " + position);
  }

  /// A stored column only answers queries in the height interval it originally recorded.
  boolean covers(long floor, long ceiling) {
    return minY == floor && maxY == ceiling;
  }

  /// A single saved layer preserves the runs for the entire column, including its bearing soil.
  boolean hasColumn(Position at) {
    return columns.containsKey(column(at));
  }

  BlockState original(Position at) {
    return Objects.requireNonNull(columns.get(column(at))).original(Math.toIntExact(at.y()));
  }

  /// Supply the first block only for the unclaimed context of a newly sampled column.
  void remember(Position at, BlockState first) {
    Objects.requireNonNull(columns.get(column(at))).remember(Math.toIntExact(at.y()), maxY, first);
  }

  /// Use the earliest layout that preserves all of the evidence.
  private int version() {
    int version = 4;
    for (var column : columns.values()) {
      for (var entry : column.writes.entrySet()) {
        version = Math.max(version, entry.getValue().version(column.original(entry.getKey())));
      }
    }
    return version;
  }

  private Map<BlockState, Integer> palette(int version) {
    var states = new LinkedHashMap<BlockState, Integer>();
    for (var column : columns.values()) {
      column.runs.values().forEach(state -> states.putIfAbsent(state, states.size()));
      if (version >= 5) {
        for (var write : column.writes.values()) {
          states.putIfAbsent(write.target, states.size());
          states.putIfAbsent(write.witness, states.size());
          if (write.applied != null) {
            states.putIfAbsent(write.applied, states.size());
          }
        }
      }
    }
    return states;
  }

  ByteBuffer encode(ByteBuffer anchor) {
    int version = version();
    var out = new Writer(MAGIC, version);
    out.bytes(RoadFiles.digest(anchor));
    out.word(minY);
    out.word(maxY);
    out.word(0);

    var states = palette(version);
    out.word(states.size());
    states.keySet().forEach(out::state);
    out.word(columns.size());
    columns.forEach((at, column) -> {
      out.column(at);
      writeColumn(out, column, states, version);
    });
    return out.finish();
  }

  private void writeColumn(
      Writer out, Column column, Map<BlockState, Integer> states, int version) {
    out.word(column.runs.size());
    for (var run : column.runs.entrySet()) {
      int start = run.getKey();
      Integer next = column.runs.higherKey(start);
      long end = next == null ? (long) maxY + 1 : next;
      out.word(Math.toIntExact(end - start));
      out.word(Objects.requireNonNull(states.get(run.getValue())));
    }

    out.word(column.writes.size());
    column.writes.forEach((y, write) -> {
      out.word(y);
      if (version == 4) {
        out.token(write.target.block());
      } else {
        out.word(Objects.requireNonNull(states.get(write.target)));
        out.word(Objects.requireNonNull(states.get(write.witness)));
        if (version == 6) {
          out.word(write.applied == null ? -1 : Objects.requireNonNull(states.get(write.applied)));
        }
      }
    });
  }
}
