package roadways.authoring;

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

    /// Keep the road's minimum gap and the assembly's clear blocks below the lowest deck layer.
    long bridgeFloor(int clearOverWater, boolean center) {
      return (long) water + Math.max(center ? 2 : 1, clearOverWater + 1);
    }

    /// The deck alone must clear the water. A bridge may need additional room below it.
    String waterRefusal(int clearOverWater, boolean center) {
      return "water at Y"
          + water
          + " needs the bridge deck at Y"
          + bridgeFloor(clearOverWater, center)
          + " or higher with clear_over_water = "
          + clearOverWater;
    }
  }

  /// The caller checks assembly bounds before asking for a column.
  Column column(int x, int z);

  /// Validate the full interval and return the first plant warning, if any. The top includes a
  /// railing where one is needed. Support is the station's standing, bridge or tunnel code.
  String checkDeck(RoadDeck.Column column, int support, long low, long top, long high);
}
