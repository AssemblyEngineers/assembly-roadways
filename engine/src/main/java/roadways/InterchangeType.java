package roadways;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;

/// Turn names identify the lines a ramp can follow, independently of list order.
final class InterchangeType {
  private static final Name MOVES = new Name("moves");

  private InterchangeType() {}

  /// Each end selects a main road and a direction along it.
  static ElementKind declaration() {
    var fields =
        List.of(
            Member.definesName(new Name("name"), new Name("move"))
                .withPresentation(
                    Declarations.facts(MOVES, "Turn name", "Unique name within this type.")
                        .build()),
            road("from", "From road", "Main road the ramp leaves."),
            direction(
                "depart",
                "Departure",
                "Travel direction on the source road. For near, use the physical departure arm."),
            road("to", "To road", "Main road the ramp joins."),
            Member.choice(new Name("arrive"), "forward", "backward", "near")
                .withPresentation(
                    Declarations.facts(
                            MOVES,
                            "Arrival",
                            "Travel direction or a near-side turn on two undivided roads.")
                        .build()),
            Member.choice(new Name("form"), "direct", "loop", "over")
                .withPresentation(
                    Declarations.facts(MOVES, "Form", "Direct connection, loop or flyover.")
                        .build()),
            Declarations.loopRadius(
                MOVES, "Radius of the central bends of this loop, overriding the interchange."),
            Member.optional(Member.choice(new Name("meeting"), "auto", "junction"))
                .withPresentation(
                    Declarations.facts(
                            MOVES,
                            "Meeting",
                            "Use a junction on the second road for a direct turn.")
                        .defaultValue("auto")
                        .build()),
            new Member(new Name("level"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(MOVES, "Level", "Higher levels pass over lower ones.")
                        .build()));
    var list =
        new Member(
            MOVES,
            Member.Type.RECORDS,
            Member.Presence.REQUIRED,
            List.of(),
            Declarations.members(fields));
    var moves =
        new Declaration(
            list,
            Declarations.facts(MOVES, "Turns", "One line for each turn between the main roads.")
                .singular("Turn")
                .build(),
            fields);
    return ElementKind.dataOnly(new Name("interchange_type"), List.of(list))
        .withPresentation(new Kind(List.of(moves), List.of(new Group(MOVES, "Turns"))));
  }

  private static Declaration road(String name, String label, String description) {
    return Member.choice(new Name(name), "first", "second")
        .withPresentation(Declarations.facts(MOVES, label, description).build());
  }

  private static Declaration direction(String name, String label, String description) {
    return Member.choice(new Name(name), "forward", "backward")
        .withPresentation(Declarations.facts(MOVES, label, description).build());
  }
}
