package roadways.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignKey;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;

/// Recover only the accepted proposal history. Changed design inputs invalidate the old lines.
final class PlanOffer {
  static final Name SOLVED = new Name("solved");
  private static final Name ROAD = new Name("road");
  private static final Name FOLLOWS = new Name("follows");
  private static final Name MOVE = new Name("move");

  private PlanOffer() {}

  static List<RoadPlan.Proposal> history(Element owner, boolean route) throws LoweringRefusal {
    var saved = saved(owner, route);
    return saved == null ? List.of() : saved.proposals();
  }

  /// Read a prior plan without treating its old inputs as current.
  static @Nullable RoadPlan saved(Element owner, boolean route) throws LoweringRefusal {
    if (!owner.has(SOLVED)) {
      return null;
    }
    var saved = PlanWriter.read(owner.dataFile(SOLVED));
    if (saved.route() != route || !saved.owner().equals(owner.name())) {
      throw new IllegalArgumentException(
          "Restore the last accepted plan for " + owner.name().text() + ".");
    }
    return saved;
  }

  /// A keyed creation condition checks the turn without making a later handover stale the plan.
  static DesignEdit.NewElement ramp(Problem problem, Name name, RoadPlan.Line line) {
    var owner = problem.element();
    problem.requireUnused(name);
    problem.requireUnlinked(followers(owner), key(line.name()), name);
    return new DesignEdit.NewElement(
        "roadways",
        ROAD,
        name,
        List.of(
            new Edit(RoadTool.LINE, RoadLine.cornerText(line.corners())),
            new Edit(RoadTool.RADIUS, line.radii().toString()),
            new Edit(new Name("width"), Integer.toString(line.width())),
            Edit.word(new Name("type"), line.type()),
            Edit.word(FOLLOWS, owner.name()),
            Edit.word(MOVE, line.name())));
  }

  static void report(Problem problem, RoadPlan.Proposal previous) {
    problem.reportPrevious(followers(problem.element()), previous.road(), key(previous.line()));
  }

  private static DesignLink followers(Element owner) {
    return new DesignLink(owner, "roadways", ROAD, FOLLOWS, List.of());
  }

  private static DesignKey key(Name turn) {
    return new DesignKey(MOVE, new DesignValue.Word(turn));
  }
}
