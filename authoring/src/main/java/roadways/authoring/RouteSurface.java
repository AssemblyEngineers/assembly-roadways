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

    /// A wet column needs room for the road above the water.
    boolean submerged(long height) {
      return water != NONE && height < (long) water + 2;
    }
  }

  /// The caller checks site bounds before asking for a column.
  Column column(int x, int z);

  /// Validate the full interval and return the first plant warning, if any. The top includes a
  /// railing where one is needed. Support is the station's standing, bridge or tunnel code.
  String checkDeck(RoadDeck.Column column, int support, long low, long top, long high);
}
