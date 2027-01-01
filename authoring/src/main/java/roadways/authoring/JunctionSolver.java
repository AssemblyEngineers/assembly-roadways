package roadways.authoring;

import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import roadways.JunctionDetail;

/// A junction stands on its own pins. Its two members and shared ground store form one offer.
final class JunctionSolver implements Solver {
  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The junction solve was canceled.");
      }
      return propose(problem, job);
    } catch (RoadDeck.Refusal refused) {
      return new Stopped(Objects.requireNonNull(refused.getMessage()), List.of(refused.stop()));
    } catch (Refusal refused) {
      return refused.at(new StopSubject(problem.element().name(), new Name("at"))).stopped();
    } catch (LoweringRefusal | IllegalArgumentException | ArithmeticException refused) {
      String reason = "Junction " + problem.element().name().text() + ". " + refused.getMessage();
      return new Stopped(reason, List.of(new Stop(reason, problem.bounds())));
    }
  }

  private Outcome propose(Problem problem, Job job) throws LoweringRefusal {
    var junction = problem.element();
    var type =
        JunctionSpec.type(junction, problem.peers(new Name("junction_type")), problem.bounds());
    var types = problem.peers(new Name("road_type"));
    var settings = RoadSettings.read(problem);
    int clearance = settings.clearance();
    var current = RoadMeetings.readJunction(problem, types, clearance, job::cancelled);
    var history =
        RoadHistory.openJunction(
            problem,
            problem.named(type.name()),
            NaturalGround.vegetation(),
            current.junctions().get(junction.name()));
    var meetings =
        RoadMeetings.read(
            problem, null, types, clearance, junction, job::cancelled, history.neighbors());
    var outline = meetings.junctions().get(junction.name());
    var placement = JunctionSurface.paint(junction, outline, types, job::cancelled);

    JunctionFit.check(problem, meetings, placement, clearance, job::cancelled);
    var handover =
        history.meetings(meetings, types, clearance, placement.fittings().keySet(), job::cancelled);
    var ground = new RoadGround(problem, history, settings.fill(), settings.cut());
    ground.surveyJunction(placement.columns(), job);
    var writes =
        new RoadChanges(problem, history, placement, handover, new Name("at"))
            .finish(meetings, clearance);
    var claims = history.claims();
    var formation = RoadFormation.write(placement, claims, clearance);
    var solved =
        JunctionWriter.write(
            junction,
            outline,
            settings.bytes(),
            formation,
            ground.stations(),
            writes,
            claims,
            placement.fittings());

    var accepted = JunctionDetail.read(solved);
    accepted.requireInputs(junction);
    var verified = JunctionFiles.verify(accepted, formation);
    history.verifyClaims(verified);
    var meeting =
        RoadEvidence.meeting(
            accepted.columns().stream()
                .map(column -> new RoadMeeting.Column(column.at(), accepted.name()))
                .toList(),
            accepted.cells(),
            meetings,
            history,
            types,
            handover,
            false);
    var check =
        JunctionCheck.check(
            problem, accepted, verified, meeting, job::cancelled, history.neighbors());
    if (!check.stops().isEmpty()) {
      return new Stopped(check.stops().getFirst().reason(), check.stops());
    }

    var stores = history.save(solved, ground.stations());
    ground.measure(placement.columns());
    String summary =
        RoadSummary.junction(junction.name(), outline, ground, check)
            + handover.notice()
            + String.join("", placement.notices());
    return new Solution(
        JunctionDetail.SOLVED,
        solved,
        summary,
        List.of(),
        stores,
        List.of(),
        List.of(new SolvedMember(JunctionDetail.FORMATION, formation)));
  }
}
