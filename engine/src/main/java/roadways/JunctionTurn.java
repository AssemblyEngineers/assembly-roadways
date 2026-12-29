package roadways;

import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Turn a fitting's written block properties, leaving omitted ones for the registry. The worker
/// compares these guarded cells with an actual Engine stamp, including its directional defaults.
final class JunctionTurn {
  private static final List<String> SIDES = List.of("east", "south", "west", "north");

  private JunctionTurn() {}

  /// Locate the rotated offset in world coordinates.
  static Position position(JunctionDetail.Fitting fitting) {
    var offset = fitting.offset();
    long x = offset.x();
    long z = offset.z();
    for (int i = 0; i < fitting.turn(); i++) {
      long old = x;
      x = -z;
      z = old;
    }
    var origin = fitting.origin();
    return new Position(origin.x() + x, origin.y() + offset.y(), origin.z() + z);
  }

  /// Inspect the ordered keys in the saved complete state. A side might have moved to another key,
  /// so reverse its turn when looking for the corresponding explicit property.
  static BlockState state(BlockState paint, @Nullable List<String> keys, int turn)
      throws LoweringRefusal {
    if (turn == 0 || keys == null) {
      return paint;
    }
    var original = new TreeMap<String, String>();
    var turned = new TreeMap<String, String>();
    for (String key : keys) {
      String source = side(key, 4 - turn);
      String value = paint.property(source, "");
      if (!value.equals("")) {
        original.put(source, value);
        turned.put(key, value(key, value, turn));
      }
    }
    if (!paint.equals(new BlockState(paint.block(), original))) {
      throw new LoweringRefusal("The saved fitting lacks a kit property.");
    }
    return new BlockState(paint.block(), turned);
  }

  private static String side(String value, int turn) {
    for (int i = 0; i < 4; i++) {
      if (SIDES.get(i).equals(value)) {
        return SIDES.get((i + turn) % 4);
      }
    }
    return value;
  }

  private static String value(String key, String value, int turn) throws LoweringRefusal {
    if (key.equals("facing")) {
      return side(value, turn);
    }
    if (key.equals("axis") && turn % 2 != 0) {
      if (value.equals("x")) {
        return "z";
      }
      if (value.equals("z")) {
        return "x";
      }
    }
    if (key.equals("rotation")) {
      for (int i = 0; i < 16; i++) {
        if (value.equals("" + i)) {
          return "" + ((i + turn * 4) % 16);
        }
      }
      throw new LoweringRefusal("The fitting has an unknown rotation.");
    }
    return value;
  }
}
