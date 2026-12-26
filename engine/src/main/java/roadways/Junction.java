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

/// A designed meeting reads the roads it joins. Roads discover it through peers.
final class Junction implements Lowerer {
  private static final Name MEETING = new Name("meeting");
  private static final Name BUILD = new Name("build");
  private static final Name SOLUTION = new Name("solution");
  private static final Name ROADS = new Name("roads");
  private static final Name TYPE = new Name("type");

  /// A junction has a standing formation but no host line for a carrier.
  static ElementKind declaration() {
    var members = members();
    var groups =
        List.of(
            new Group(MEETING, "Meeting"),
            new Group(Declarations.SURFACE, "Surface"),
            new Group(BUILD, "Build"),
            new Group(SOLUTION, "Solution"));
    List<Read> reads = List.of(new Read.OfDigest(ROADS), new Read.OfDigest(TYPE));

    return new ElementKind(
        new Name("junction"),
        Declarations.members(members),
        List.of(),
        reads,
        new Junction(),
        new Kind(members, groups));
  }

  /// The design writes a single coordinate triple as an integer list, in x, y, z order.
  private static List<Declaration> members() {
    return List.of(
        Member.elements(ROADS)
            .withPresentation(
                Declarations.facts(
                        MEETING,
                        "Roads",
                        "Roads at this meeting. Choose one for a midblock crossing.")
                    .singular("Road")
                    .build()),
        Member.integers(new Name("at"))
            .withPresentation(
                Declarations.facts(
                        MEETING,
                        "Meeting point",
                        "Three coordinates in x, y, z order at deck height.")
                    .singular("Coordinate")
                    .unit("blocks")
                    .build()),
        new Member(TYPE, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Junction type",
                        "Corners, markings, parts and any ring.")
                    .build()),
        Member.optional(Member.kitFile(new Name("kit")))
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Kit",
                        "Roles and parts. Leave out for the plain kit.")
                    .build()),
        Member.optional(Member.choice(new Name("remove"), "no", "yes"))
            .withPresentation(
                Declarations.facts(
                        BUILD,
                        "Take out",
                        "Solve and apply the removal before deleting the junction.")
                    .defaultValue("no")
                    .build()),
        Member.solvedDataFile(new Name("solved"))
            .withPresentation(
                Declarations.facts(
                        SOLUTION,
                        "Junction solution",
                        "The junction's cells and ground record binding.")
                    .build()),
        Member.solvedDataFile(new Name("formation"))
            .withPresentation(
                Declarations.facts(SOLUTION, "Formation", "The standing deck for Earthworks.")
                    .build()));
  }

  @Override
  public List<Form> lower(Element junction) throws LoweringRefusal {
    throw new LoweringRefusal(
        "Junctions need a solution before planning. The junction solver is not available yet.");
  }
}
