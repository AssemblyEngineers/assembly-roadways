package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;

/// An ungraded proposal. Each end has a run held to the parent deck. A flyover has a second pair of
/// fixed corners holding the crossing level. All the lengths come from the rounded walk.
record TurnPath(List<Position> corners, List<Long> radii, int leave, int join) {
  static TurnPath from(List<Position> corners, int leave, int join, long radius) {
    var radii = new ArrayList<Long>();
    for (int i = 1; i + 1 < corners.size(); i++) {
      radii.add(RoadLine.turn(corners, i) ? radius : 0L);
    }
    return new TurnPath(List.copyOf(corners), List.copyOf(radii), leave, join);
  }

  /// A corner consumes r tan(angle / 2) along each incident leg. Sum the two ends of each leg
  /// before rounding the shortage up to a whole block. The road walk still decides actual fit,
  /// including the band and fixed-point rounding.
  private void checkTangents(TurnMove move, TurnLimits limits) {
    double previous = 0;
    for (int i = 1; i < corners.size(); i++) {
      var a = TurnPoint.of(corners.get(i - 1));
      var b = TurnPoint.of(corners.get(i));
      var incoming = b.minus(a);
      double next = 0;
      if (i + 1 < corners.size() && radii.get(i - 1) != 0) {
        var outgoing = TurnPoint.of(corners.get(i + 1)).minus(b);
        double angle = StrictMath.atan2(Math.abs(incoming.cross(outgoing)), incoming.dot(outgoing));
        next = radii.get(i - 1) * StrictMath.tan(angle / 2);
      }
      long missing = (long) Math.ceil(previous + next - incoming.length());
      if (missing > 0) {
        throw new InterchangeGeometry.Stop(
            move.name(),
            corners.get(i),
            "needs "
                + missing
                + (missing == 1 ? " more block" : " more blocks")
                + " on leg "
                + i
                + " for min_radius "
                + limits.radius()
                + ".",
            InterchangeGeometry.Stop.Advice.EXTEND);
      }
      previous = next;
    }
  }

  /// Walk the level version first. The grade of a corner is fixed by the station the host assigns
  /// to that corner, even when the actual arc cuts the corner off.
  RoadDeck lay(TurnMove move, TurnLimits limits, @Nullable Long over) {
    var flat = corners.stream().map(p -> new Position(p.x(), 0, p.z())).toList();
    for (var corner : corners) {
      limits.checkBounds(move, new Position(corner.x(), corners.getFirst().y(), corner.z()));
    }
    checkTangents(move, limits);
    RoadLine line;
    try {
      line = RoadLine.proposed(move.name(), limits.type(), flat, radii);
    } catch (Refusal fault) {
      throw move.stop(
          "cannot fit min_radius " + limits.radius() + " blocks. " + fault.getMessage());
    }
    if (line.line().crossing().isPresent()
        || line.walk().getFirst().equals(line.walk().getLast())) {
      throw move.stop("would pass over itself. A second circuit cannot supply more room.");
    }

    var profile = new TurnProfile(move, limits, line.cornerStations(), corners);
    profile.hold(0, leave, corners.getFirst().y());
    profile.hold(join, corners.size() - 1, corners.getLast().y());
    if (over == null) {
      profile.climb(leave, join);
    } else {
      profile.hold(leave + 1, join - 1, over);
      profile.climb(leave, leave + 1);
      profile.climb(join - 1, join);
    }

    for (var corner : profile.corners()) {
      limits.checkBounds(move, corner);
    }
    try {
      var deck =
          RoadDeck.proposed(move.name(), limits.width(), limits.type(), profile.corners(), radii);
      for (var column : deck.columns()) {
        limits.checkBounds(move, column.at());
        limits.checkBounds(move, new Position(column.at().x(), column.top(), column.at().z()));
      }
      deck.requireWithin(limits.site());
      return deck;
    } catch (Refusal fault) {
      throw move.stop("cannot fit the deck at width " + limits.width() + ". " + fault.getMessage());
    }
  }
}
