package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;

/// Fit the current main roads and offer their ramps with the plan as one reviewed change.
final class InterchangeSolver implements Solver {
  private static final Name ROADS = new Name("roads");
  private static final Name TYPE = new Name("type");
  private static final Name RAMP = new Name("ramp");
  private static final Name AT = new Name("at");
  private static final Name WIDTH = new Name("width");
  private static final Name ROAD_TYPE = new Name("road_type");

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return propose(problem, job);
    } catch (InterchangeGeometry.Stop failure) {
      var subject = new StopSubject(problem.element().name(), AT);
      var place = new Box(failure.at(), failure.at());
      var message = Objects.requireNonNull(failure.getMessage());
      return new Stopped(message, List.of(new Stop(message, place, subject)));
    } catch (RoadDeck.Refusal failure) {
      return new Stopped(Objects.requireNonNull(failure.getMessage()), List.of(failure.stop()));
    } catch (IllegalStateException
        | IllegalArgumentException
        | ArithmeticException
        | LoweringRefusal failure) {
      String message =
          "Interchange " + problem.element().name().text() + ". " + failure.getMessage();
      return new Stopped(message, List.of(new Stop(message, problem.bounds())));
    }
  }

  private Outcome propose(Problem problem, Job job) throws LoweringRefusal {
    checkJob(job);
    var owner = problem.element();
    var saved = PlanOffer.saved(owner, false);
    var settings = RoadSettings.read(problem);
    var at = crossing(owner, problem.bounds());
    var pattern = namedType(problem, TYPE, new Name("interchange_type"));
    var ramp = namedType(problem, RAMP, ROAD_TYPE);
    var inputs = new ArrayList<PlanWriter.Input>();
    var roads = mains(problem, settings, inputs);
    long width = owner.has(WIDTH) ? owner.integer(WIDTH) : 7;
    Long loopRadius = owner.has(TurnMove.LOOP_RADIUS) ? owner.integer(TurnMove.LOOP_RADIUS) : null;
    var history = new SavedTurns(saved, inputs, settings.side());
    var fit =
        InterchangeGeometry.plan(
            roads,
            at,
            pattern,
            ramp,
            width,
            settings.side() == 0,
            settings.clearance(),
            problem.bounds(),
            history,
            loopRadius);
    checkJob(job);

    var plan =
        new InterchangeOffer(
            settings,
            new PlanWriter.Input(pattern.name(), owner.digestOf(TYPE)),
            new PlanWriter.Input(ramp.name(), owner.digestOf(RAMP)),
            inputs,
            saved == null ? List.of() : saved.proposals(),
            history.arms());
    return plan.propose(problem, Math.toIntExact(width), fit);
  }

  private static void checkJob(Job job) {
    if (job.cancelled()) {
      throw new IllegalArgumentException("The interchange solve was canceled.");
    }
  }

  private static Position crossing(Element owner, Box site) {
    var values = owner.integers(AT);
    if (values.size() != 3) {
      throw new IllegalArgumentException("Give at as three coordinates in x, y, z order.");
    }
    var at = new Position(values.get(0), values.get(1), values.get(2));
    if (at.x() < site.min().x()
        || at.x() > site.max().x()
        || at.y() < site.min().y()
        || at.y() > site.max().y()
        || at.z() < site.min().z()
        || at.z() > site.max().z()) {
      throw new IllegalArgumentException("Place at inside the assembly.");
    }
    return at;
  }

  /// Named reads supply files and digests. Outgoing questions confirm the actual kinds without
  /// asking for road peers, which would prevent adding roads in this solve.
  private static Element namedType(Problem problem, Name member, Name kind) {
    var owner = problem.element();
    var name = owner.element(member);
    var link = new DesignLink(owner, "roadways", kind, member, List.of());
    var rows = problem.outgoing(link);
    if (rows.size() != 1 || !rows.getFirst().name().equals(name)) {
      throw new IllegalArgumentException(member.text() + " must name a " + kind.text() + ".");
    }
    return named(problem, name);
  }

  private static Element named(Problem problem, Name name) {
    var target = problem.named(name);
    if (target == null || !target.name().equals(name)) {
      throw new IllegalArgumentException("Check the reference to " + name.text() + ".");
    }
    return target;
  }

  private static List<RoadDeck> mains(
      Problem problem, RoadSettings settings, List<PlanWriter.Input> inputs)
      throws LoweringRefusal {
    var owner = problem.element();
    int count = owner.count(ROADS);
    if (count < 2 || count > 4) {
      throw new IllegalArgumentException("Name two to four main roads.");
    }
    var link = new DesignLink(owner, "roadways", new Name("road"), ROADS, List.of());
    var rows = problem.outgoing(link);
    var names = new HashSet<Name>();
    var decks = new ArrayList<RoadDeck>();
    for (int i = 0; i < count; i++) {
      var name = owner.element(ROADS, i);
      if (rows.size() != count || !rows.get(i).name().equals(name) || !names.add(name)) {
        throw new IllegalArgumentException("Name distinct main roads in roads.");
      }
      var road = named(problem, name);
      decks.add(deck(problem, road, settings));
      inputs.add(new PlanWriter.Input(name, owner.digestOf(ROADS, i)));
    }
    return decks;
  }

  /// Verify the saved road before laying its full written deck. A meeting may have trimmed the
  /// cells it owns, so the surviving cells alone cannot supply the approaches.
  private static RoadDeck deck(Problem problem, Element road, RoadSettings settings)
      throws LoweringRefusal {
    var follows = new Name("follows");
    if (road.has(follows) && road.element(follows).equals(problem.element().name())) {
      throw new IllegalArgumentException(
          "Road " + road.name().text() + " follows this interchange.");
    }
    var remove = new Name("remove");
    if (road.has(remove) && road.choice(remove) == 1) {
      throw new IllegalArgumentException("Road " + road.name().text() + " is being removed.");
    }
    var detail = RoadDetail.read(road.dataFile(RoadDetail.DETAIL));
    detail.requireCurrent(road);
    RoadFiles.verifyHost(
        detail, road.dataFile(RoadDetail.SOLVED), road.dataFile(RoadDetail.FORMATION));
    if (detail.removed() || detail.clearance() != settings.clearance()) {
      throw new IllegalArgumentException("Solve active road " + road.name().text() + " first.");
    }
    var name = road.element(TYPE);
    var type =
        problem
            .peer(ROAD_TYPE, name)
            .orElseThrow(() ->
                new IllegalArgumentException(
                    "Road " + road.name().text() + " needs road type " + name.text() + "."));
    var deck = RoadDeck.lay(road, type);
    deck.requireWithin(problem.bounds());
    return deck;
  }
}
