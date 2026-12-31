package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;

/// Keep the entire history, including absent turns. Only a request can reopen a proposed turn.
record InterchangeOffer(
    RoadSettings settings,
    PlanWriter.Input pattern,
    PlanWriter.Input type,
    List<PlanWriter.Input> inputs,
    List<RoadPlan.Proposal> proposals,
    List<RoadPlan.Arm> arms) {
  private static final Name REQUESTS = new Name("requests");

  Solution propose(Problem problem, int width, InterchangeGeometry.Plan fit)
      throws LoweringRefusal {
    var owner = problem.element();
    var turns = fit.turns();
    var requests = requests(owner, turns);
    var history = new ArrayList<>(proposals);
    var previous = new HashMap<Name, RoadPlan.Proposal>();
    for (var proposal : history) {
      previous.put(proposal.line(), proposal);
    }
    var edits = new ArrayList<DesignEdit>();
    var design = owner.digest();
    if (!requests.isEmpty()) {
      var clear = new DesignEdit.Members(List.of(new Edit(REQUESTS, "[]")));
      edits.add(clear);
      design = problem.digestWith(clear.edits());
    }

    var summary = new StringBuilder("Interchange ").append(owner.name().text()).append(".");
    var lines = new ArrayList<RoadPlan.Line>();
    var names = new HashSet<Name>();
    var ordered = turns.stream().sorted(Comparator.comparing(turn -> turn.name().text())).toList();
    for (var turn : ordered) {
      var line = new RoadPlan.Line(turn.name(), width, type.name(), turn.corners(), turn.radii());
      lines.add(line);
      var prior = previous.get(turn.name());
      var name = requests.get(turn.name());
      if (prior != null && name == null) {
        PlanOffer.report(problem, prior);
        describe(summary, turn, prior.road(), false, fit.loopRadii().get(turn.name()));
      } else {
        if (name == null) {
          String text = owner.name().text() + "_" + turn.name().text();
          if (text.length() > 255) {
            throw new IllegalArgumentException(
                "Give a shorter road name in requests for turn " + turn.name().text() + ".");
          }
          name = new Name(text);
        }
        if (!names.add(name)) {
          throw new IllegalArgumentException(
              "Choose distinct ramp names. Repeated " + name.text() + ".");
        }
        edits.add(PlanOffer.ramp(problem, name, line));
        history.add(new RoadPlan.Proposal(turn.name(), name));
        describe(summary, turn, name, true, fit.loopRadii().get(turn.name()));
      }
      var junction = fit.junctionWarnings().get(turn.name());
      if (junction != null) {
        summary
            .append("\nWarning. Move ")
            .append(turn.name().text())
            .append(" uses a junction on ")
            .append(junction.text())
            .append(", whose road type is meant for merges only.");
      }
    }

    var result =
        new PlanWriter.Plan(
            owner.name(), design, settings, pattern, type, inputs, lines, history, arms);
    return new Solution(
        PlanOffer.SOLVED,
        PlanWriter.write(result),
        summary.toString(),
        List.of(),
        List.of(),
        edits);
  }

  /// Check requests against this fit before consuming any of them.
  static Map<Name, Name> requests(Element owner, List<InterchangeGeometry.Turn> turns) {
    var requests = new HashMap<Name, Name>();
    if (!owner.has(REQUESTS)) {
      return requests;
    }
    for (int i = 0; i < owner.count(REQUESTS); i++) {
      var row = owner.record(REQUESTS, i);
      var turn = row.name(new Name("move"));
      var road = row.name(new Name("road"));
      if (turns.stream().noneMatch(current -> current.name().equals(turn))) {
        throw new IllegalArgumentException(
            "No current turn " + turn.text() + " for request " + road.text() + ".");
      }
      if (requests.putIfAbsent(turn, road) != null) {
        throw new IllegalArgumentException("Request turn " + turn.text() + " only once.");
      }
    }
    return requests;
  }

  private static void describe(
      StringBuilder summary,
      InterchangeGeometry.Turn turn,
      Name road,
      boolean added,
      @Nullable Long loopRadius) {
    summary
        .append("\n")
        .append(turn.name().text())
        .append(added ? " proposes " : " last proposed ")
        .append(road.text())
        .append(". ");
    if (loopRadius != null) {
      summary.append("Loop radius ").append(loopRadius).append(" blocks. ");
    }
    if (turn.tightest() == Long.MAX_VALUE) {
      summary.append("Straight");
    } else {
      summary.append("Tightest curve ").append(turn.tightest()).append(" blocks");
    }
    var grade = turn.steepest();
    summary
        .append(", steepest climb ")
        .append(grade.numerator())
        .append("/")
        .append(grade.denominator())
        .append(".");
  }
}
