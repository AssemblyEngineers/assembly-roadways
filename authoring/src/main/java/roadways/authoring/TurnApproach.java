package roadways.authoring;

import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Use;

/// An approach is oriented by traffic. The departure looks back from the crossing and the arrival
/// looks forward. The endpoint is a real lane column on the chosen side of that road.
record TurnApproach(
    TurnMove move, RoadDeck road, int index, int crossing, int travel, int end, int drive) {
  record Mouth(Position at, TurnPoint direction) {}

  /// Only an ordinary crossroad meeting takes traffic across the other side of its parent.
  boolean crossesTraffic(TurnApproach other) {
    return move.form() == TurnMove.Form.DIRECT && heading().cross(other.heading()) * drive < 0;
  }

  int trafficSide() {
    return drive * travel;
  }

  TurnPoint origin() {
    return TurnPoint.of(road.stations().get(crossing));
  }

  TurnPoint heading() {
    var along = tangent(road, crossing);
    return travel < 0 ? along.rotate(Math.PI) : along;
  }

  /// A chord over several walked stations avoids treating a diagonal as alternating right turns.
  static TurnPoint tangent(RoadDeck road, int station) {
    var walk = road.stations();
    int before = Math.max(0, station - 12);
    int after = Math.min(walk.size() - 1, station + 12);
    return TurnPoint.of(walk.get(after)).minus(TurnPoint.of(walk.get(before))).unit();
  }

  int available(int direction) {
    return direction > 0 ? road.stations().size() - 1 - crossing : crossing;
  }

  /// The position along a curved approach is measured on the actual walk, rather than by extending
  /// the direction of the road at the crossing indefinitely.
  Mouth mouth(double distance, int direction, long radius) {
    int step = travel * direction;
    int station = crossing;
    double reached = 0;
    for (int i = 1; i <= available(step); i++) {
      station = crossing + i * step;
      reached = TurnPoint.of(road.stations().get(station)).minus(origin()).length();
      if (reached >= distance) {
        break;
      }
    }
    if (reached < distance) {
      long missing = (long) Math.ceil(distance - reached);
      throw new InterchangeGeometry.Stop(
          move.name(),
          road.stations().get(station),
          "needs "
              + missing
              + " more blocks of approach on "
              + road.name().text()
              + " to fit min_radius "
              + radius
              + ".",
          InterchangeGeometry.Stop.Advice.SHORTEN);
    }
    var lane = lane(station);
    var along = tangent(road, lane.station());
    return new Mouth(lane.at(), travel < 0 ? along.rotate(Math.PI) : along);
  }

  /// The band offset is signed in written order. Keep the nearest outer driving column, using a
  /// center lane for a one-lane road. A raised edge is never a traffic lane.
  private Column lane(int station) {
    int side = trafficSide();
    Column best = null;
    for (var column : road.columns()) {
      int difference = Math.abs(column.station() - station);
      if (difference > 2 || column.offset() * side < 0 || column.strip().use() != Use.DRIVE) {
        continue;
      }
      if (best == null
          || column.offset() * side > best.offset() * side
          || column.offset() == best.offset() && difference < Math.abs(best.station() - station)) {
        best = column;
      }
    }
    if (best == null) {
      throw move.stop(
          road.stations().get(station),
          "needs a drive strip on the traffic side of " + road.name().text() + ".");
    }
    return best;
  }
}
