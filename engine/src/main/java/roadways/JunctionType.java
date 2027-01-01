package roadways;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// A junction type describes an ordinary meeting or a ring and its island. Marks and parts apply to
/// every arm in either shape.
final class JunctionType {
  private static final Name CORNERS = new Name("corners");
  private static final Name ARMS = new Name("arms");
  private static final Name CENTER = new Name("center");
  private static final Name MARKS = new Name("marks");
  private static final Name PARTS = new Name("parts");
  private static final Name RING = new Name("ring");
  private static final Name ISLAND = new Name("island");
  private static final Name ROLE = new Name("role");
  private static final Name PART = new Name("part");

  private JunctionType() {}

  /// Record lists keep the fields of each mark, part, ring and island strip together.
  static ElementKind declaration() {
    var members =
        List.of(
            Member.optional(new Name("corner"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(CORNERS, "Curb radius", "Radius between neighboring arms.")
                        .unit("blocks")
                        .minimum(0)
                        .maximum(Declarations.MAX_RADIUS)
                        .defaultValue(0)
                        .build()),
            marks(),
            parts(),
            ring(),
            island());
    var groups =
        List.of(
            new Group(CORNERS, "Corners"),
            new Group(ARMS, "Arms"),
            new Group(CENTER, "Center"),
            new Group(MARKS, "Marks"),
            new Group(PARTS, "Parts"),
            new Group(RING, "Ring"),
            new Group(ISLAND, "Island strips"));
    return ElementKind.dataOnly(new Name("junction_type"), Declarations.members(members))
        .withPresentation(new Kind(members, groups));
  }

  /// A mark runs across the selected lanes. Its depth runs along the arm.
  private static Declaration marks() {
    var fields =
        List.of(
            Member.definesName(new Name("name"), new Name("mark"))
                .withPresentation(
                    Declarations.facts(MARKS, "Mark name", "Unique name within this type.")
                        .build()),
            back(MARKS),
            length(MARKS, "deep", "Depth", "Length along the arm.", "stations"),
            Member.optional(Member.choice(new Name("lanes"), "all", "entering"))
                .withPresentation(
                    Declarations.facts(MARKS, "Lanes", "Mark all lanes or only arriving traffic.")
                        .defaultValue("all")
                        .build()),
            distance(MARKS, "on", "Painted width", "Painted columns across the lanes.", 1, 1),
            distance(MARKS, "off", "Gap width", "Columns between painted runs.", 0, 0),
            role(MARKS, "paint", "Mark role", "Kit role for the visible marking."),
            Member.optional(new Name("up"), Member.Type.NUMBER)
                .withPresentation(
                    Declarations.facts(
                            MARKS, "Raise", "Raise the whole crossing by up to one block.")
                        .unit("blocks")
                        .minimum(new Rational(0, 1))
                        .maximum(new Rational(1, 1))
                        .defaultValue(new Rational(0, 1))
                        .build()));
    return records(MARKS, ARMS, "Marks", "Paint across each arm in list order.", "Mark", fields);
  }

  /// The near side is the traffic side for a driver approaching the meeting.
  private static Declaration parts() {
    var fields =
        List.of(
            Member.openName(PART, PART)
                .withPresentation(
                    Declarations.facts(PARTS, "Kit part", "Part facing the arriving traffic.")
                        .build()),
            back(PARTS),
            Member.optional(Member.choice(new Name("side"), "near", "far", "both"))
                .withPresentation(
                    Declarations.facts(PARTS, "Side", "Near is the driver's traffic side.")
                        .defaultValue("near")
                        .build()));
    return records(PARTS, ARMS, "Parts", "Stand kit parts on each arm.", "Part", fields);
  }

  /// A single ring gives the island's size and each band outside it.
  private static Declaration ring() {
    var fields =
        List.of(
            Member.optional(Member.choice(new Name("shape"), "round", "square"))
                .withPresentation(
                    Declarations.facts(RING, "Shape", "Round or square in plan.")
                        .defaultValue("round")
                        .build()),
            length(
                RING,
                "radius",
                "Island radius",
                "Distance from the center to the island edge.",
                "blocks"),
            Member.optional(new Name("lanes"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(RING, "Lanes", "Number of circulating lanes.")
                        .unit("lanes")
                        .minimum(1)
                        .defaultValue(1)
                        .build()),
            length(RING, "width", "Lane width", "Width of one circulating lane.", "blocks"),
            distance(RING, "walk", "Sidewalk width", "Walk outside the outer curb.", 0, 0),
            distance(
                RING,
                "splitter",
                "Splitter width",
                "Island between entering and leaving traffic.",
                0,
                0),
            raise(RING, "Height of the outer sidewalk above the deck.", 1),
            role(RING, "paint", "Lane role", "Kit role for the circulating lanes."),
            role(RING, "curb", "Curb role", "Kit role for both curbs and splitters."),
            Member.optional(Member.openName(new Name("sidewalk"), ROLE))
                .withPresentation(
                    Declarations.facts(RING, "Sidewalk role", "Kit role required with a sidewalk.")
                        .build()));
    return records(RING, CENTER, "Ring", "Give one ring around an island.", "Ring", fields);
  }

  /// The innermost strip fills the remainder and may carry a centered part.
  private static Declaration island() {
    var fields =
        List.of(
            Member.optional(new Name("width"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(ISLAND, "Strip width", "Leave out on the last strip.")
                        .unit("blocks")
                        .minimum(1)
                        .build()),
            role(ISLAND, "paint", "Surface role", "Kit role for this strip."),
            raise(ISLAND, "Extra height above the deck.", 0),
            Member.optional(Member.openName(PART, PART))
                .withPresentation(
                    Declarations.facts(ISLAND, "Center part", "Kit part on the innermost strip.")
                        .build()));
    return records(ISLAND, CENTER, "Island", "List strips from the edge inward.", "Strip", fields);
  }

  private static Declaration records(
      Name name,
      Name group,
      String label,
      String description,
      String singular,
      List<Declaration> fields) {
    var list =
        new Member(
            name,
            Member.Type.RECORDS,
            Member.Presence.OPTIONAL,
            List.of(),
            Declarations.members(fields));
    return new Declaration(
        list, Declarations.facts(group, label, description).singular(singular).build(), fields);
  }

  private static Declaration back(Name group) {
    return length(
        group, "back", "Setback", "Stations back from the edge of the meeting.", "stations");
  }

  private static Declaration length(
      Name group, String name, String label, String description, String unit) {
    return new Member(new Name(name), Member.Type.INTEGER)
        .withPresentation(
            Declarations.facts(group, label, description).unit(unit).minimum(1).build());
  }

  private static Declaration distance(
      Name group, String name, String label, String description, long minimum, long fallback) {
    return Member.optional(new Name(name), Member.Type.INTEGER)
        .withPresentation(
            Declarations.facts(group, label, description)
                .unit("blocks")
                .minimum(minimum)
                .defaultValue(fallback)
                .build());
  }

  private static Declaration raise(Name group, String description, long fallback) {
    return Member.optional(new Name("up"), Member.Type.NUMBER)
        .withPresentation(
            Declarations.facts(group, "Raise", description)
                .unit("blocks")
                .minimum(new Rational(0, 1))
                .defaultValue(new Rational(fallback, 1))
                .build());
  }

  private static Declaration role(Name group, String name, String label, String description) {
    return Member.openName(new Name(name), ROLE)
        .withPresentation(Declarations.facts(group, label, description).build());
  }
}
