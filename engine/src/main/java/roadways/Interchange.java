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

/// An interchange supplies lines for ordinary roads and owns no cells.
final class Interchange implements Lowerer {
  private static final Name CROSSING = new Name("crossing");
  private static final Name RAMPS = new Name("ramps");
  private static final Name REQUESTS = new Name("requests");
  private static final Name SOLUTION = new Name("solution");
  private static final Name ROADS = new Name("roads");
  private static final Name TYPE = new Name("type");
  private static final Name RAMP = new Name("ramp");

  /// Only the main roads and the two types precede the plan. Followers depend on it.
  static ElementKind declaration() {
    var members = members();
    var groups =
        List.of(
            new Group(CROSSING, "Crossing"),
            new Group(RAMPS, "Ramps"),
            new Group(SOLUTION, "Solution"));
    List<Read> reads =
        List.of(new Read.OfDigest(ROADS), new Read.OfDigest(TYPE), new Read.OfDigest(RAMP));

    return ElementKind.noCells(
            new Name("interchange"), Declarations.members(members), reads, new Interchange())
        .withPresentation(new Kind(members, groups));
  }

  private static List<Declaration> members() {
    return List.of(
        Member.elements(ROADS)
            .withPresentation(
                Declarations.facts(
                        CROSSING,
                        "Roads",
                        "First and second roads, then their reverse carriageways if separate.")
                    .singular("Road")
                    .build()),
        Member.integers(new Name("at"))
            .withPresentation(
                Declarations.facts(
                        CROSSING, "Crossing point", "Three coordinates in x, y, z order.")
                    .singular("Coordinate")
                    .unit("blocks")
                    .build()),
        new Member(TYPE, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(CROSSING, "Interchange type", "Turns between the two roads.")
                    .build()),
        new Member(RAMP, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(RAMPS, "Ramp type", "Road type for new ramps and their limits.")
                    .build()),
        Member.optional(new Name("width"), Member.Type.INTEGER)
            .withPresentation(
                Declarations.facts(RAMPS, "Ramp width", "Odd width of each ramp deck.")
                    .unit("blocks")
                    .minimum(1)
                    .defaultValue(7)
                    .build()),
        Declarations.loopRadius(
            RAMPS, "Radius of the central bends of each loop unless set on the turn."),
        requests(),
        Member.solvedDataFile(new Name("solved"))
            .withPresentation(
                Declarations.facts(SOLUTION, "Plan", "Named lines for the turns in this crossing.")
                    .build()));
  }

  /// Local names let a builder request a new road without depending on its existence.
  private static Declaration requests() {
    var fields =
        List.of(
            Member.definesName(new Name("move"), new Name("move"))
                .withPresentation(
                    Declarations.facts(RAMPS, "Turn", "Turn name from the interchange type.")
                        .build()),
            Member.definesName(new Name("road"), new Name("road"))
                .withPresentation(
                    Declarations.facts(RAMPS, "Ramp name", "Unused road name for this request.")
                        .build()));
    var list =
        new Member(
            REQUESTS,
            Member.Type.RECORDS,
            Member.Presence.OPTIONAL,
            List.of(),
            Declarations.members(fields));
    return new Declaration(
        list,
        Declarations.facts(RAMPS, "Ramp requests", "Ask once for a road under a chosen name.")
            .singular("Ramp")
            .build(),
        fields);
  }

  @Override
  public List<Form> lower(Element interchange) throws LoweringRefusal {
    var solved = new Name("solved");
    if (interchange == null) {
      throw new LoweringRefusal("Interchanges need a solution before planning.");
    }
    if (!interchange.has(solved)) {
      throw new LoweringRefusal("missing_solution");
    }
    var plan = RoadPlan.read(interchange.dataFile(solved));
    if (plan.route() || interchange.has(REQUESTS) && interchange.count(REQUESTS) != 0) {
      throw new LoweringRefusal("stale_solution");
    }
    plan.requireCurrent(interchange);
    return List.of();
  }
}
