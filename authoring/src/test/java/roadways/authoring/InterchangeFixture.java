package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Main roads and turns in the same order as the interchange declarations.
final class InterchangeFixture {
  static final Box SITE = new Box(new Position(-1800, 0, -1800), new Position(1800, 180, 1800));
  static final Position AT = new Position(0, 64, 0);
  static final int CLEARANCE = 4;
  static final int WIDTH = 7;
  static final int DIRECT = 0;
  static final int LOOP = 1;
  static final int OVER = 2;
  static final int FIRST = 0;
  static final int SECOND = 1;
  static final int FORWARD = 0;
  static final int BACKWARD = 1;
  static final int MIN_RADIUS = 16;
  static final Rational MAX_GRADE = new Rational(2, 25);

  private InterchangeFixture() {}

  static Element type(long radius, Rational grade) {
    return RoadMembers.type(
        Map.of(
            "min_radius", radius,
            "max_grade", grade,
            "strips",
                List.of(
                    RoadMembers.strip("left", 1, 1),
                    RoadMembers.remainder("lanes", 0),
                    RoadMembers.strip("right", 1, 1))));
  }

  static Element ramp() {
    return type(MIN_RADIUS, MAX_GRADE);
  }

  static RoadDeck road(String name, long width, List<Position> corners, Long... radii) {
    var members = Map.of("line", corners, "width", width, "radius", List.of(radii));
    return RoadDeck.lay(RoadMembers.element(name, members), type(0, new Rational(1, 6)));
  }

  /// The slant uses the integer approximation of a 60-degree bearing.
  static List<RoadDeck> crossing(boolean slant, boolean stem) {
    int x = slant ? 600 : 0;
    int z = slant ? 1039 : 1200;
    return List.of(
        road("highway", 13, List.of(new Position(-1200, 72, 0), new Position(1200, 72, 0))),
        road("avenue", 9, List.of(new Position(-x, 64, -z), stem ? AT : new Position(x, 64, z))));
  }

  static RecordValue move(String name, int from, int depart, int arrive, int form, long level) {
    return RoadMembers.strip(
        Map.of(
            "name", new org.assemblyengine.extension.api.Name(name),
            "from", from,
            "depart", depart,
            "to", 1 - from,
            "arrive", arrive,
            "form", form,
            "level", level));
  }

  static Element pattern(List<RecordValue> moves) {
    return RoadMembers.element("pattern", Map.of("moves", moves));
  }

  static List<RecordValue> direct() {
    return List.of(
        move("first_right", FIRST, FORWARD, FORWARD, DIRECT, 0),
        move("first_left", SECOND, BACKWARD, FORWARD, DIRECT, 0),
        move("second_right", FIRST, BACKWARD, BACKWARD, DIRECT, 0),
        move("second_left", SECOND, FORWARD, BACKWARD, DIRECT, 0));
  }

  static Element trumpet() {
    return pattern(
        List.of(
            move("east_north", FIRST, FORWARD, BACKWARD, LOOP, 0),
            direct().get(2),
            direct().get(3),
            move("south_east", SECOND, FORWARD, FORWARD, OVER, 1)));
  }

  static Element clover() {
    var moves = new ArrayList<>(direct());
    moves.add(move("east_north", FIRST, FORWARD, BACKWARD, LOOP, 0));
    moves.add(move("west_south", FIRST, BACKWARD, FORWARD, LOOP, 0));
    moves.add(move("south_east", SECOND, FORWARD, FORWARD, LOOP, 0));
    moves.add(move("north_west", SECOND, BACKWARD, BACKWARD, LOOP, 0));
    return pattern(moves);
  }

  static List<InterchangeGeometry.Turn> solve(
      List<RoadDeck> roads, Element pattern, boolean right) {
    return InterchangeGeometry.plan(roads, AT, pattern, ramp(), WIDTH, right, CLEARANCE, SITE);
  }
}
