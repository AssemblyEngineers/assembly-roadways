package fixture.marker;

import java.util.Map;
import org.assemblyengine.extension.api.space.BlockState;

/// The marker's fixed material.
final class Stone {
  private Stone() {}

  static BlockState block() {
    return new BlockState("minecraft:stone", Map.of());
  }
}
