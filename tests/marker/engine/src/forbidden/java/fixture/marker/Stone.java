package fixture.marker;

import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;

/// A clock-dependent material that the loader must reject.
final class Stone {
  private Stone() {}

  static BlockState block() {
    var material = System.nanoTime() < 0 ? "minecraft:dirt" : "minecraft:stone";
    return new BlockState(material, Map.of());
  }
}
