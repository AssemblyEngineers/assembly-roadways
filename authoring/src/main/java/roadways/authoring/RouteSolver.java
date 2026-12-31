package roadways.authoring;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import roadways.RoadPlan;

/// Solve a route as one reviewed plan. A preview carries no payload, edits or store changes.
final class RouteSolver implements Solver {
  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      if (job.cancelled()) {
        return new Stopped("The route search was canceled.", List.of());
      }
      return propose(problem, job);
    } catch (RouteRequest.Failure failure) {
      return new Stopped(Objects.requireNonNull(failure.getMessage()), List.of(failure.stop));
    } catch (RoadDeck.Refusal failure) {
      return new Stopped(Objects.requireNonNull(failure.getMessage()), List.of(failure.stop()));
    } catch (IllegalStateException
        | IllegalArgumentException
        | ArithmeticException
        | LoweringRefusal failure) {
      String message = "Route " + problem.element().name().text() + ". " + failure.getMessage();
      return new Stopped(message, List.of(new Stop(message, problem.bounds())));
    }
  }

  private Outcome propose(Problem problem, Job job) throws LoweringRefusal {
    var request = new RouteRequest(problem, job);
    var previous = PlanOffer.saved(request.route, true);
    var endpoints = new RouteEndpoints(request, problem);
    var terrain = new RouteTerrain(request, problem);
    var comparison = RouteComparison.search(request, terrain, endpoints);
    var route = request.route;
    int choice = route.has(RouteRequest.CHOICE) ? route.choice(RouteRequest.CHOICE) : -1;
    var selected = comparison.select(choice);
    String review = comparison.review(choice);
    request.poll();
    if (selected == null) {
      return new Stopped(review, List.of());
    }
    if (selected.line() == null) {
      return new Stopped(review, List.of(Objects.requireNonNull(selected.failure()).stop));
    }
    var deck = selected.line().deck();
    var type = new PlanWriter.Input(request.type.name(), route.digestOf(RouteRequest.TYPE));
    var line =
        new RoadPlan.Line(
            RoadPlan.MAIN, request.width, type.name(), deck.corners(), deck.innerRadii());
    var history = previous == null ? List.<RoadPlan.Proposal>of() : previous.proposals();
    List<DesignEdit> edits = List.of();
    if (history.isEmpty()) {
      var road = PlanOffer.route(problem, line);
      edits = List.of(road);
      history = List.of(new RoadPlan.Proposal(line.name(), road.name()));
      review += "\nProposes road " + road.name().text() + " following " + route.name().text() + ".";
    } else {
      var prior = history.getLast();
      PlanOffer.reportRoute(problem, prior);
      review += "\nLast proposed road " + prior.road().text() + ".";
    }
    if (previous != null) {
      review += RouteChange.describe(request.points, previous.lines().getFirst(), line);
    }

    var plan =
        new PlanWriter.Plan(
            route.name(),
            route.digest(),
            request.settings,
            null,
            type,
            endpoints.inputs(),
            List.of(line),
            history);
    var trace = RouteTrace.selected(request, terrain, selected.line());
    request.poll();
    return new Solution(
        RouteRequest.SOLVED, PlanWriter.write(plan, trace), review, List.of(), List.of(), edits);
  }
}
