package roadways.authoring;

/// Relative costs in the order of the two design choices. The final comparison uses the fitted
/// deck, never the grid's estimate for a direction change.
record RouteWeights(
    int cut,
    int fill,
    int climb,
    int bridge,
    int tunnel,
    int turn,
    int gradeChange,
    int spanStart) {
  static final RouteWeights GROUND = new RouteWeights(5, 5, 12, 80, 100, 65, 24, 180);
  static final RouteWeights SHORTER = new RouteWeights(1, 1, 20, 2, 3, 90, 40, 40);
  static final int LENGTH = 20;
}
