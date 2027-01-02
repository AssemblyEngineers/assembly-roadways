package roadways;

import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import urban_infrastructure.StructureMembers;

/// Declares a road's full host line and its inputs. A road can name the types it proposes without
/// requiring a structure library in assemblies that have no structures.
final class Road implements Lowerer {
  private static final Name LINE = new Name("line");
  private static final Name STRUCTURES = new Name("structures");
  private static final Name PLAN = new Name("plan");
  private static final Name BUILD = new Name("build");
  private static final Name SOLUTION = new Name("solution");
  private static final Name TYPE = new Name("type");
  private static final Name BRIDGE_TYPE = new Name("bridge_type");
  private static final Name TUNNEL_TYPE = new Name("tunnel_type");
  private static final Name FOLLOWS = new Name("follows");

  /// Digest reads give the solver the named elements and order the road after its plan.
  static ElementKind declaration() {
    var members = members();

    var groups =
        List.of(
            new Group(LINE, "Line"),
            new Group(Declarations.SURFACE, "Surface"),
            new Group(Declarations.LIMITS, "Limits"),
            new Group(STRUCTURES, "Structures"),
            new Group(PLAN, "Plan"),
            new Group(BUILD, "Build"),
            new Group(SOLUTION, "Solution"));
    List<Read> reads =
        List.of(
            new Read.OfDigest(TYPE),
            new Read.OfDigest(BRIDGE_TYPE),
            new Read.OfDigest(RoadDetail.BRIDGES),
            new Read.OfDigest(TUNNEL_TYPE),
            new Read.OfDigest(FOLLOWS, RoadDetail.SOLVED));
    return new ElementKind(
        new Name("road"),
        Declarations.members(members),
        List.of(),
        reads,
        new Road(),
        new Kind(members, groups));
  }

  /// The host line, surface, limits, plan and solution are declared in Inspector order.
  private static List<Declaration> members() {
    return List.of(
        new Member(LINE, Member.Type.POSITIONS)
            .withPresentation(
                Declarations.facts(
                        LINE, "Corners", "Deck positions in travel order, in blocks on x, y and z.")
                    .singular("Corner")
                    .footprint()
                    .build()),
        Member.optional(new Name("radius"), Member.Type.INTEGERS)
            .withPresentation(
                Declarations.facts(
                        LINE,
                        "Corner radii",
                        "One radius per inner corner. Leave out for sharp corners.")
                    .singular("Radius")
                    .unit("blocks")
                    .minimum(0)
                    .maximum(Declarations.MAX_RADIUS)
                    .build()),
        new Member(new Name("width"), Member.Type.INTEGER)
            .withPresentation(
                Declarations.facts(
                        LINE, "Width", "Odd width of the through deck, including edges and walks.")
                    .unit("blocks")
                    .minimum(1)
                    .build()),
        addedWidth(),
        widening(),
        new Member(TYPE, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Road type",
                        "Strips, markings and limits for this road.")
                    .build()),
        Member.optional(Member.kitFile(new Name("kit")))
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Kit",
                        "Blocks for the type's roles. Leave out for the plain kit.")
                    .defaultDataFile("roadways:kits/plain.aekit")
                    .build()),
        walkEnds(),
        Declarations.minimumRadius(false),
        Declarations.maximumGrade(false),
        Member.optional(Member.choice(STRUCTURES, "auto", "none"))
            .withPresentation(
                Declarations.facts(
                        STRUCTURES,
                        "Structure proposals",
                        "Propose missing carriers or supply them by hand.")
                    .defaultValue("auto")
                    .build()),
        proposal(BRIDGE_TYPE, "Bridge type", "Type to propose over low ground or water."),
        structureKit(RoadDetail.BRIDGE_KIT, "Bridge kit", "Blocks for proposed bridge supports."),
        adjoiningBridges(),
        proposal(TUNNEL_TYPE, "Tunnel type", "Type and method to propose through high ground."),
        structureKit(RoadDetail.TUNNEL_KIT, "Tunnel kit", "Blocks for the proposed tunnel."),
        Member.optional(FOLLOWS, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(
                        PLAN, "Follow plan", "Route or interchange that supplies the line.")
                    .build()),
        Member.optional(Member.openName(new Name("move"), new Name("move")))
            .withPresentation(
                Declarations.facts(PLAN, "Turn", "Name of the turn when following an interchange.")
                    .build()),
        Member.optional(Member.choice(new Name("remove"), "no", "yes"))
            .withPresentation(
                Declarations.facts(
                        BUILD, "Take out", "Solve and apply the removal before deleting the road.")
                    .defaultValue("no")
                    .build()),
        solution(
            "solved", "Host solution", "The host line, slots and cells for Urban Infrastructure."),
        solution("formation", "Formation", "The standing deck for Earthworks."),
        solution("detail", "Road solution", "The road's decisions and ground record binding."));
  }

  private static Declaration addedWidth() {
    return Member.optional(new Name("widen_by"), Member.Type.INTEGER)
        .withPresentation(
            Declarations.facts(
                    LINE, "Added width", "Extra blocks for the type's auxiliary drive strip.")
                .unit("blocks")
                .minimum(0)
                .defaultValue(0)
                .build());
  }

  /// The endpoints are zero-width stations. The type sets the run of each taper.
  private static Declaration widening() {
    var fields =
        List.of(
            Member.choice(new Name("side"), "left", "right")
                .withPresentation(
                    Declarations.facts(LINE, "Side", "Look along the written line.").build()),
            station("from", "Start station"),
            station("to", "End station"));
    var list =
        new Member(
            new Name("widen"),
            Member.Type.RECORDS,
            Member.Presence.OPTIONAL,
            List.of(),
            Declarations.members(fields));
    return new Declaration(
        list,
        Declarations.facts(
                LINE, "Wider stretches", "Keep a gap between stretches. Count stations from zero.")
            .singular("Stretch")
            .build(),
        fields);
  }

  private static Declaration station(String name, String label) {
    return new Member(new Name(name), Member.Type.INTEGER)
        .withPresentation(
            Declarations.facts(LINE, label, "The auxiliary strip has zero width here.")
                .unit("stations")
                .minimum(0)
                .build());
  }

  private static Declaration adjoiningBridges() {
    return Member.optional(Member.elements(RoadDetail.BRIDGES))
        .withPresentation(
            Declarations.facts(
                    STRUCTURES,
                    "Adjoining bridges",
                    "Read the solved supports of these bridges before proposing a span.")
                .singular("Bridge")
                .build());
  }

  /// Each proposed carrier uses its own kit or the installed Infrastructure default.
  private static Declaration structureKit(Name member, String label, String description) {
    return Member.optional(Member.kitFile(member))
        .withPresentation(
            Declarations.facts(STRUCTURES, label, description)
                .appliesWhen(STRUCTURES, "auto")
                .defaultDataFile(StructureMembers.DEFAULT_KIT)
                .build());
  }

  private static Declaration walkEnds() {
    return Member.optional(new Name("walk_ends"), Member.Type.POSITIONS)
        .withPresentation(
            Declarations.facts(
                    Declarations.SURFACE,
                    "Walk ends",
                    "For each deliberate end give this walk's deck position, then the one across the face.")
                .singular("Position")
                .build());
  }

  /// A missing reference must stay absent even when the structure library is installed.
  private static Declaration proposal(Name member, String label, String description) {
    return Member.optional(member, Member.Type.ELEMENT)
        .withPresentation(
            Declarations.facts(STRUCTURES, label, description)
                .appliesWhen(STRUCTURES, "auto")
                .build());
  }

  private static Declaration solution(String name, String label, String description) {
    return Member.solvedDataFile(new Name(name))
        .withPresentation(Declarations.facts(SOLUTION, label, description).build());
  }

  @Override
  public List<Form> lower(Element road) throws LoweringRefusal {
    return RoadForms.lower(road);
  }
}
