package roadways.authoring;

import org.assemblyengine.extension.api.space.Position;

/// A column of original terrain. The grid and the fitted deck share the same observations.
interface RouteSurface {
  int NONE = Integer.MIN_VALUE;

  /// The original bearing and water surface.
  record Column(int ground, int water) {
    /// The support at a given deck height. Water takes priority over high or low ground.
    int support(long height, RoadSettings settings) {
      if (water != NONE || ground == NONE || height - ground > settings.fill()) {
        return 1;
      }
      return ground - height > settings.cut() ? 2 : 0;
    }

    /// A wet column needs room for the road above the water.
    boolean submerged(long height) {
      return water != NONE && height < (long) water + 2;
    }
  }

  /// The caller checks site bounds before asking for a column.
  Column column(int x, int z);

  /// Validate occupied cells and the space to be cleared on the actual deck.
  void check(int x, int z, int low, int high);

  /// Standing work extends from the bearing through the pin and the finished clearance.
  default void checkStanding(int x, int z, int low, int pin, int high) {
    check(x, z, low, high);
    if (column(x, z).water() >= pin) {
      throw new RouteTerrain.Obstruction(
          new Position(x, pin, z), "water occupies the standing pin");
    }
  }

  /// A prepared surface represents solid ground through its bearing. A capture can have an opening
  /// below that bearing, so its reader checks the exact cells instead.
  default void checkBridge(int x, int z, int low, int top, int high) {
    check(x, z, low, high);
    if (top < high && column(x, z).ground() > top) {
      throw new RouteTerrain.Obstruction(
          new Position(x, top + 1L, z), "ground blocks the bridge clearance");
    }
  }
}
