package roadways.authoring;

import java.util.ArrayList;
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
    return road(owner, name, line, true);
  }

  /// A route has one line, so even an existing follower with a move blocks its first addition.
  static DesignEdit.NewElement route(Problem problem, RoadPlan.Line line) {
    var owner = problem.element();
    String text = owner.has(ROAD) ? owner.name(ROAD).text() : owner.name().text() + "_road";
    if (text.length() > 255) {
      throw new IllegalArgumentException("Give a shorter name in road.");
    }
    var name = new Name(text);
    problem.requireUnused(name);
    problem.requireUnlinked(followers(owner), List.of(name));
    return road(owner, name, line, false);
  }

  private static DesignEdit.NewElement road(
      Element owner, Name name, RoadPlan.Line line, boolean ramp) {
    var edits = new ArrayList<Edit>();
    edits.add(new Edit(RoadTool.LINE, RoadLine.cornerText(line.corners())));
    edits.add(new Edit(RoadTool.RADIUS, line.radii().toString()));
    edits.add(new Edit(new Name("width"), Integer.toString(line.width())));
    edits.add(Edit.word(new Name("type"), line.type()));
    edits.add(Edit.word(FOLLOWS, owner.name()));
    if (ramp) {
      edits.add(Edit.word(MOVE, line.name()));
    }
    return new DesignEdit.NewElement("roadways", ROAD, name, edits);
  }

  static void reportRoute(Problem problem, RoadPlan.Proposal previous) {
    problem.reportPrevious(followers(problem.element()), previous.road());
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
