package roadways.authoring;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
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

  private static final Pattern MOVE =
      Pattern.compile(
          "\\{ name = (\\w+) from = (first|second) depart = (forward|backward) "
              + "to = (first|second) arrive = (forward|backward|near) form = (direct|loop|over) "
              + "(?:meeting = (junction) )?level = (-?\\d+) },?");

  private InterchangeFixture() {}

  /// Read the same turn rows the installed binding check compares with the published examples.
  static Element declared(String name) throws IOException {
    var file = name.equals("town_access") ? "../docs/types.md" : "../library/interchanges.ae";
    var lines = Files.readAllLines(Path.of(file));
    int start = lines.indexOf("interchange_type " + name + " {");
    if (start < 0 || !lines.get(start + 1).equals("  moves = [")) {
      throw new AssertionError(name);
    }
    var moves = new ArrayList<RecordValue>();
    for (int i = start + 2; !lines.get(i).equals("  ]"); i++) {
      var row = MOVE.matcher(lines.get(i).strip());
      if (!row.matches() || row.group(2).equals(row.group(4))) {
        throw new AssertionError(lines.get(i));
      }
      moves.add(
          move(
              row.group(1),
              List.of("first", "second").indexOf(row.group(2)),
              direction(row.group(3)),
              direction(row.group(5)),
              List.of("direct", "loop", "over").indexOf(row.group(6)),
              Long.parseLong(row.group(8)),
              row.group(7) != null));
    }
    return RoadMembers.element(name, Map.of("moves", moves));
  }

  private static int direction(String value) {
    return List.of("forward", "backward", "near").indexOf(value);
  }

  /// The library's 13-wide freeway and 21-wide avenue, including the raised median and walks.
  static List<RoadDeck> libraryRoads(boolean avenue, boolean stem, int firstHeight) {
    var freeway =
        RoadMembers.type(
            Map.of(
                "rank",
                4L,
                "merge_only",
                1,
                "min_radius",
                48L,
                "max_grade",
                new Rational(1, 16),
                "strips",
                List.of(
                    RoadMembers.strip("shoulder_left", 1, 1),
                    RoadMembers.remainder("lanes", 0),
                    RoadMembers.strip("shoulder_right", 1, 1))));
    var crossroad = avenue ? avenue("custom", Map.of()) : freeway;
    return List.of(
        RoadDeck.lay(
            RoadMembers.element(
                "highway",
                Map.of(
                    "width",
                    13L,
                    "line",
                    List.of(
                        new Position(-1200, firstHeight, 0), new Position(1200, firstHeight, 0)))),
            freeway),
        RoadDeck.lay(
            RoadMembers.element(
                "crossroad",
                Map.of(
                    "width",
                    avenue ? 21L : 13L,
                    "line",
                    List.of(new Position(0, 64, -1200), stem ? AT : new Position(0, 64, 1200)))),
            crossroad));
  }

  static Element avenue(String name, Map<String, ?> overrides) {
    var fields =
        new HashMap<String, Object>(
            Map.of(
                "rank",
                3L,
                "min_radius",
                12L,
                "max_grade",
                new Rational(1, 10),
                "strips",
                List.of(
                    raised("walk_left", 2, 2),
                    RoadMembers.strip("west", 0, 7),
                    raised("median", 1, 3),
                    RoadMembers.remainder("east", 0),
                    raised("walk_right", 2, 2))));
    fields.putAll(overrides);
    return RoadMembers.element(name, fields);
  }

  private static RecordValue raised(String name, int use, long width) {
    return RoadMembers.strip(
        Map.of(
            "name",
            new Name(name),
            "use",
            use,
            "width",
            width,
            "up",
            1L,
            "paint",
            new Name("stone")));
  }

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
    return RoadMembers.type(
        Map.of(
            "rank",
            3L,
            "min_radius",
            (long) MIN_RADIUS,
            "max_grade",
            MAX_GRADE,
            "strips",
            List.of(
                RoadMembers.strip("left", 1, 1),
                RoadMembers.remainder("lanes", 0),
                RoadMembers.strip("right", 1, 1))));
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
    return move(name, from, depart, arrive, form, level, false);
  }

  static RecordValue move(
      String name, int from, int depart, int arrive, int form, long level, boolean junction) {
    return RoadMembers.strip(
        Map.of(
            "meeting", junction ? 1 : 0,
            "name", new Name(name),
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
