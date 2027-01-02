package roadways;

import java.util.List;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// A type supplies the road's shape. Strip names are local to the type and roles belong to the kit
/// that each road chooses.
final class RoadType {
  private static final Name STRIP = new Name("strip");
  private static final Name ROLE = new Name("role");
  private static final Name STRIPS = new Name("strips");
  private static final Name MARKINGS = new Name("markings");
  private static final Name LINES = new Name("lines");
  private static final Name MEETINGS = new Name("meetings");

  private RoadType() {}

  /// The Engine checks local names and record shapes. The solver checks the width and limits.
  static ElementKind declaration() {
    var members =
        List.of(
            strips(),
            lines(),
            role("step", "Step role", "Role on the low side of a step. Leave out for step."),
            role(
                "railing",
                "Railing role",
                "Role for the outer edges of a railed deck. Leave out for railing."),
            Member.optional(Member.choice(new Name("tunnel_railings"), "no", "yes"))
                .withPresentation(
                    Declarations.facts(
                            Declarations.SURFACE,
                            "Railings in tunnels",
                            "Apply the railing rule inside tunnels.")
                        .defaultValue("no")
                        .build()),
            Member.optional(new Name("standing_rail_limit"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(
                            Declarations.SURFACE,
                            "Standing railing limit",
                            "Keep railings across this many standing stations between railed runs. Zero leaves standing ground open.")
                        .unit("blocks")
                        .minimum(0)
                        .defaultValue(0)
                        .build()),
            Member.optional(new Name("rank"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(
                            MEETINGS,
                            "Meeting rank",
                            "Higher ranks win between strips of the same use.")
                        .defaultValue(0)
                        .build()),
            Member.optional(Member.choice(new Name("merge_only"), "no", "yes"))
                .withPresentation(
                    Declarations.facts(
                            MEETINGS,
                            "Merges only",
                            "Warn when an interchange move uses a junction on this road.")
                        .defaultValue("no")
                        .build()),
            Member.optional(new Name("taper"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(
                            MEETINGS,
                            "Taper length",
                            "Length over which the wider road narrows at an end.")
                        .unit("blocks")
                        .minimum(1)
                        .defaultValue(8)
                        .build()),
            Declarations.minimumRadius(true),
            Declarations.maximumGrade(true));
    var groups =
        List.of(
            new Group(Declarations.SURFACE, "Surface"), new Group(MARKINGS, "Markings"),
            new Group(MEETINGS, "Meetings"), new Group(Declarations.LIMITS, "Limits"),
            new Group(STRIPS, "Strips"), new Group(LINES, "Painted lines"));
    return ElementKind.dataOnly(new Name("road_type"), Declarations.members(members))
        .withPresentation(new Kind(members, groups));
  }

  /// One strip can take the width left over after the fixed strips have been counted.
  private static Declaration strips() {
    var fields =
        List.of(
            Member.definesName(new Name("name"), STRIP)
                .withPresentation(
                    Declarations.facts(STRIPS, "Strip name", "Unique name within this type.")
                        .build()),
            Member.choice(new Name("use"), "drive", "edge", "walk")
                .withPresentation(
                    Declarations.facts(
                            STRIPS,
                            "Use",
                            "Lanes and their edges open walks. Walks win over other edges.")
                        .build()),
            Member.optional(Member.choice(new Name("opens_walk"), "no", "yes"))
                .withPresentation(
                    Declarations.facts(
                            STRIPS, "Open a walk", "Let this edge open another road's walk.")
                        .defaultValue("no")
                        .build()),
            Member.optional(Member.choice(new Name("fixtures"), "no", "yes"))
                .withPresentation(
                    Declarations.facts(
                            STRIPS,
                            "Fixture row",
                            "Use a full block at road level on an edge. The strip name gives the slot.")
                        .defaultValue("no")
                        .build()),
            Member.optional(Member.choice(new Name("auxiliary"), "no", "yes"))
                .withPresentation(
                    Declarations.facts(
                            STRIPS,
                            "Auxiliary lane",
                            "One drive strip without a width. A road can add it outside the through lanes on either side.")
                        .defaultValue("no")
                        .build()),
            Member.optional(new Name("width"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(
                            STRIPS,
                            "Strip width",
                            "Leave out on one through strip to take the remaining width. Set to 0 to turn off a fixture row.")
                        .unit("blocks")
                        .minimum(0)
                        .build()),
            Member.optional(new Name("up"), Member.Type.NUMBER)
                .withPresentation(
                    Declarations.facts(
                            STRIPS,
                            "Raise",
                            "Extra height above the deck. Leave out on a walk to allow a meeting step.")
                        .unit("blocks")
                        .minimum(new Rational(0, 1))
                        .defaultValue(new Rational(0, 1))
                        .build()),
            paint(STRIPS, "Surface role", "Kit role for the strip."));
    var list =
        new Member(
            STRIPS,
            Member.Type.RECORDS,
            Member.Presence.REQUIRED,
            List.of(),
            Declarations.members(fields));
    return new Declaration(
        list,
        Declarations.facts(
                Declarations.SURFACE,
                "Strips",
                "List strips from left to right looking along the road.")
            .singular("Strip")
            .build(),
        fields);
  }

  /// A line names a strip of this type and gives a fraction across its width.
  private static Declaration lines() {
    var fields =
        List.of(
            Member.refersToName(new Name("on_strip"), STRIP)
                .withPresentation(
                    Declarations.facts(LINES, "Strip", "Strip to mark along its length.").build()),
            Member.number(new Name("at"))
                .withPresentation(
                    Declarations.facts(
                            LINES,
                            "Across strip",
                            "Zero is the left edge and one is the right edge.")
                        .unit("fraction of width")
                        .minimum(new Rational(0, 1))
                        .maximum(new Rational(1, 1))
                        .build()),
            paint(LINES, "Line role", "Kit role for the visible top of a marked column."),
            Member.optional(new Name("on"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(LINES, "Painted length", "Length of each painted run.")
                        .unit("blocks")
                        .minimum(1)
                        .defaultValue(1)
                        .build()),
            Member.optional(new Name("off"), Member.Type.INTEGER)
                .withPresentation(
                    Declarations.facts(
                            LINES,
                            "Gap length",
                            "Length between painted runs. Zero gives a solid line.")
                        .unit("blocks")
                        .minimum(0)
                        .defaultValue(0)
                        .build()));
    var list =
        new Member(
            LINES,
            Member.Type.RECORDS,
            Member.Presence.OPTIONAL,
            List.of(),
            Declarations.members(fields));
    return new Declaration(
        list,
        Declarations.facts(MARKINGS, "Painted lines", "Markings along the named strips.")
            .singular("Painted line")
            .build(),
        fields);
  }

  private static Declaration role(String name, String label, String description) {
    return Member.optional(Member.openName(new Name(name), ROLE))
        .withPresentation(Declarations.facts(Declarations.SURFACE, label, description).build());
  }

  private static Declaration paint(Name group, String label, String description) {
    return Member.openName(new Name("paint"), ROLE)
        .withPresentation(Declarations.facts(group, label, description).build());
  }
}
