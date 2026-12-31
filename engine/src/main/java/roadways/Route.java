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
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// A route supplies a single line. Only a following road can use it to build a deck.
final class Route implements Lowerer {
  private static final Name POINTS = new Name("points");
  private static final Name PLAN = new Name("plan");
  private static final Name SOLUTION = new Name("solution");
  private static final Name THROUGH = new Name("through");
  private static final Name TYPE = new Name("type");
  private static final Name WIDTH = new Name("width");
  private static final Name START = new Name("start_road");
  private static final Name END = new Name("end_road");
  private static final Name SOLVED = new Name("solved");

  /// The route depends on its type and any endpoint roads. A following road depends on the route.
  static ElementKind declaration() {
    var members = members();
    var groups =
        List.of(
            new Group(POINTS, "Points"),
            new Group(Declarations.SURFACE, "Surface"),
            new Group(PLAN, "Route"),
            new Group(SOLUTION, "Solution"));
    List<Read> reads =
        List.of(new Read.OfDigest(TYPE), new Read.OfDigest(START), new Read.OfDigest(END));
    return ElementKind.noCells(new Name("route"), Declarations.members(members), reads, new Route())
        .withPresentation(new Kind(members, groups));
  }

  private static List<Declaration> members() {
    return List.of(
        new Member(THROUGH, Member.Type.POSITIONS)
            .withPresentation(
                Declarations.facts(
                        POINTS,
                        "Through",
                        "Exact deck positions in travel order, in blocks on x, y and z.")
                    .singular("Point")
                    .footprint()
                    .build()),
        new Member(TYPE, Member.Type.ELEMENT)
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Road type",
                        "Strips, markings and limits for this route.")
                    .build()),
        new Member(WIDTH, Member.Type.INTEGER)
            .withPresentation(
                Declarations.facts(
                        Declarations.SURFACE,
                        "Width",
                        "Odd width of the whole deck, including edges and walks.")
                    .unit("blocks")
                    .minimum(1)
                    .build()),
        avoid(),
        endpoint(START, "Start road", "Road to meet or cross at the first point."),
        endpoint(END, "End road", "Road to meet or cross at the last point."),
        Member.optional(Member.choice(new Name("choice"), "follow_ground", "favor_shorter"))
            .withPresentation(
                Declarations.facts(
                        PLAN,
                        "Preferred line",
                        "Leave empty to compare the available lines before choosing.")
                    .choice(
                        "follow_ground", "Follow the ground", "Prefer less bridge and tunnel work.")
                    .choice(
                        "favor_shorter",
                        "Favor a shorter road",
                        "Allow more bridge and tunnel work.")
                    .build()),
        Member.optional(Member.definesName(new Name("road"), new Name("road")))
            .withPresentation(
                Declarations.facts(
                        PLAN,
                        "Road name",
                        "Unused name for the first proposal. Defaults to the route name followed by _road.")
                    .build()),
        Member.solvedDataFile(SOLVED)
            .withPresentation(
                Declarations.facts(
                        SOLUTION, "Plan", "One line for the road that follows this route.")
                    .build()));
  }

  private static Declaration avoid() {
    var box =
        new Member(new Name("box"), Member.Type.BOX)
            .withPresentation(
                Declarations.facts(
                        PLAN, "Box", "Keep the entire deck and its clearance out of this box.")
                    .build());
    var member = Member.optional(Member.records(new Name("avoid"), box.member()));
    return new Declaration(
        member,
        Declarations.facts(PLAN, "Avoid", "Places to keep clear of the road.")
            .singular("Box")
            .build(),
        List.of(box));
  }

  private static Declaration endpoint(Name member, String label, String description) {
    return Member.optional(member, Member.Type.ELEMENT)
        .withPresentation(Declarations.facts(POINTS, label, description).build());
  }

  @Override
  public List<Form> lower(Element route) throws LoweringRefusal {
    if (!route.has(SOLVED)) {
      throw new LoweringRefusal("missing_solution");
    }
    var plan = RoadPlan.read(route.dataFile(SOLVED));
    if (!plan.route()) {
      throw new LoweringRefusal("stale_solution");
    }
    plan.requireCurrent(route);
    return List.of();
  }

  static void checkInputs(Element route, RoadPlan plan) throws LoweringRefusal {
    List<Name> inputs = plan.inputs();
    int expected = 0;
    for (Name member : List.of(START, END)) {
      if (!route.has(member)) {
        continue;
      }
      Name name = route.element(member);
      int index = 0;
      while (index < inputs.size() && !inputs.get(index).equals(name)) {
        index++;
      }
      if (index == inputs.size()
          || !RoadDetail.same(plan.inputDigest(index), route.digestOf(member))) {
        throw new LoweringRefusal("stale_solution");
      }
      if (member.equals(START) || !route.has(START) || !route.element(START).equals(name)) {
        expected++;
      }
    }
    if (inputs.size() != expected) {
      throw new LoweringRefusal("stale_solution");
    }
  }

  private static void checkHeld(List<Position> points, List<Position> held) throws LoweringRefusal {
    if (held.size() != points.size()) {
      throw new LoweringRefusal("The route trace does not match its required points.");
    }
    for (int i = 0; i < points.size(); i++) {
      if (!held.get(i).equals(points.get(i))) {
        throw new LoweringRefusal("The route trace does not match its required points.");
      }
    }
  }

  /// Each required point is an exact corner of the line. A rounded corner would miss it.
  static void checkLine(Element route, RoadPlan.Line line, @Nullable List<Position> held)
      throws LoweringRefusal {
    List<Position> points = route.positions(THROUGH);
    List<Position> corners = line.corners();
    List<Long> radii = line.radii();
    int last = corners.size() - 1;
    if (held != null) checkHeld(points, held);
    if (points.size() < 2
        || points.size() > 64
        || line.width() != route.integer(WIDTH)
        || !corners.get(0).equals(points.get(0))
        || !corners.get(last).equals(points.get(points.size() - 1))) {
      throw new LoweringRefusal("The route plan does not match its width or endpoints.");
    }
    int next = 1;
    for (int i = 1; i < last && next < points.size() - 1; i++) {
      if (corners.get(i).equals(points.get(next)) && radii.get(i - 1) == 0L) {
        next++;
      }
    }
    if (next != points.size() - 1) {
      throw new LoweringRefusal("The route plan misses a required point.");
    }
  }
}
