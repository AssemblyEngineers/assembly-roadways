package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;

/// The member-only inputs to the unmarked outline. These reads work on a peer without its files.
record JunctionSpec(Name name, Position at, List<Name> roads, long corner) {
  private static final Name AT = new Name("at");
  private static final Name ROADS = new Name("roads");
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");
  private static final Name CORNER = new Name("corner");

  static boolean removed(Element junction) {
    return junction.has(REMOVE) && junction.choice(REMOVE) == 1;
  }

  static List<Name> roads(Element junction) {
    var result = new ArrayList<Name>();
    for (int i = 0; i < junction.count(ROADS); i++) {
      result.add(junction.element(ROADS, i));
    }
    return List.copyOf(result);
  }

  static Element type(Element junction, List<Element> types, Box bounds) {
    Name name = junction.element(TYPE);
    return types.stream()
        .filter(type -> type.name().equals(name))
        .findFirst()
        .orElseThrow(() ->
            new Refusal(
                new StopSubject(junction.name(), TYPE),
                bounds,
                name.text() + " must be a junction_type."));
  }

  /// Resolve the type by kind before reading its members. Leave the meeting and all arm geometry to
  /// the common outline calculation.
  static JunctionSpec read(Element junction, List<Element> types, Box bounds) {
    var type = type(junction, types, bounds);
    var coordinates = junction.integers(AT);
    if (coordinates.size() != 3) {
      throw new Refusal(
          new StopSubject(junction.name(), AT),
          bounds,
          "Write exactly three coordinates in at, in x, y, z order.");
    }
    var at = new Position(coordinates.get(0), coordinates.get(1), coordinates.get(2));
    for (String field : List.of("marks", "parts", "ring", "island")) {
      Name member = new Name(field);
      if (type.has(member) && type.count(member) != 0) {
        throw new Refusal(
            new StopSubject(type.name(), member),
            at,
            "Junction "
                + junction.name().text()
                + " needs an unmarked type without "
                + field
                + " in this version.");
      }
    }
    long corner = type.has(CORNER) ? type.integer(CORNER) : 0;
    if (corner < 0 || corner > RoadLine.MAX_RADIUS) {
      throw new Refusal(
          new StopSubject(type.name(), CORNER),
          at,
          "Set corner from 0 to " + RoadLine.MAX_RADIUS + " blocks.");
    }
    return new JunctionSpec(junction.name(), at, roads(junction), corner);
  }
}
