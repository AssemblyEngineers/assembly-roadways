package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolvedMember;
import org.assemblyengine.authoring.api.Solver;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.Solved;
import urban_infrastructure.authoring.SolvedWriter;

/// Solve a standing road or take it out. Publish the guarded deck, the host projection, the
/// formation and both private ground files in one offer.
final class RoadSolver implements Solver {
  static final Comparator<Position> ORDER =
      Comparator.comparingLong(Position::x)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::y);
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");

  @Override
  public Outcome solve(Problem problem, Job job) {
    try {
      return propose(problem, job);
    } catch (RoadDeck.Refusal refused) {
      return new Stopped(refused.getMessage(), List.of(refused.stop()));
    } catch (Refusal refused) {
      return refused.at(new StopSubject(problem.element().name(), new Name("line"))).stopped();
    } catch (LoweringRefusal
        | IllegalArgumentException
        | ArithmeticException
        | SolvedWriter.TooLarge
        | SolvedWriter.Unlayable refused) {
      String reason = "Road " + problem.element().name().text() + ". " + refused.getMessage();
      return new Stopped(reason, List.of(new Stop(reason, problem.bounds())));
    }
  }

  private Outcome propose(Problem problem, Job job) throws LoweringRefusal {
    Element road = problem.element();
    Name typeName = road.element(TYPE);
    List<Element> types = problem.peers(new Name("road_type"));
    if (types.stream().noneMatch(peer -> peer.name().equals(typeName))) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), TYPE),
          problem.bounds(),
          typeName.text() + " must be a road_type.");
    }
    Element type = problem.named(typeName);

    int side = road.setting(new Name("drive_on")).choiceOrDefault();
    long fill = limit(problem, "max_fill");
    long cut = limit(problem, "max_cut");
    long clearance =
        problem
            .setting(new Name("urban_infrastructure"), new Name("clear_over_road"))
            .integerOrDefault();
    if (clearance < 0 || clearance > 64) {
      throw new IllegalArgumentException("Set clear_over_road from 0 to 64 blocks.");
    }
    ByteBuffer settings = RoadFiles.settings(side, fill, cut, (int) clearance);
    boolean removed = road.has(REMOVE) && road.choice(REMOVE) == 1;
    var bare = removed ? null : deck(road, type, problem.bounds());
    var meetings = RoadMeetings.read(problem, bare, types, (int) clearance);
    RoadDeck deck = meetings.deck();
    var history = RoadHistory.open(problem, type, NaturalGround.vegetation());
    var handover = history.meetings(meetings, types, (int) clearance);
    var ground = new RoadGround(problem, history, fill, cut);
    ground.survey(deck, job);

    var host = new RoadHost(problem, deck);
    var writes =
        new RoadChanges(problem, history, host, handover).finish(meetings, (int) clearance);
    var claims = history.claims();
    ByteBuffer formation = formation(deck, claims, (int) clearance);
    ByteBuffer solved = host.encode(formation, writes);
    List<Name> slots = slots(deck);
    ByteBuffer detail =
        RoadWriter.write(
            road, deck, settings, solved, formation, ground.stations(), writes, claims, slots);
    var accepted = RoadDetail.read(detail);
    var expectedStations =
        deck == null
            ? new int[0]
            : deck.cornerStations().stream().mapToInt(Integer::intValue).toArray();
    if (!Arrays.equals(accepted.cornerStations(), expectedStations)) {
      throw new IllegalArgumentException("The saved corner stations differ from the road.");
    }
    var verified = RoadFiles.verify(accepted, solved, formation);
    var stops =
        RoadCheck.check(
            problem,
            RoadForms.forms(accepted).stream().map(RoadSolver::unguarded).toList(),
            Map.of(),
            verified,
            meeting(accepted, meetings, history, types, handover));
    if (!stops.isEmpty()) {
      return new Stopped(stops.getFirst().reason(), stops);
    }

    var stores = history.save(detail, ground.stations());
    if (deck != null) {
      ground.measure(deck);
    }
    String summary = RoadSummary.of(road.name(), deck, ground, slots) + handover.notice();
    return new Solution(
        RoadDetail.DETAIL,
        detail,
        summary,
        List.of(),
        stores,
        List.of(),
        List.of(
            new SolvedMember(RoadDetail.SOLVED, solved),
            new SolvedMember(RoadDetail.FORMATION, formation)));
  }

  /// A withdrawal has no current deck, but still needs precise historical witnesses for every
  /// restoration. Supply all low-side steps independently of the peer's kit.
  private static RoadMeeting meeting(
      RoadDetail detail,
      RoadMeetings meetings,
      RoadHistory history,
      List<Element> types,
      RoadHandover handover) {
    var columns =
        detail.columns().stream()
            .map(column -> new RoadMeeting.Column(column.at(), column.winner()))
            .toList();
    var peers = new LinkedHashMap<Name, List<Position>>();
    var steps = new LinkedHashMap<Name, List<Position>>();
    for (var peer : meetings.others()) {
      peers.put(peer.name(), peer.columns().stream().map(RoadDeck.Column::at).toList());
      steps.put(
          peer.name(), peer.columns().stream().flatMap(column -> column.step().stream()).toList());
    }
    return new RoadMeeting(
        columns,
        peers,
        history.surfaces(peers.keySet(), types),
        guardedClears(detail),
        handover.witnesses(),
        steps);
  }

  /// Lowering omits guards. Retain the exact predecessor of each clear in the saved detail so the
  /// independent check can verify vegetation above a neighboring road.
  private static Map<Position, BlockState> guardedClears(RoadDetail detail) {
    var clears = new LinkedHashMap<Position, BlockState>();
    for (var cell : detail.cells()) {
      if (cell.action() == 1
          && cell.role().equals("clear")
          && cell.target().block().equals("minecraft:air")) {
        clears.put(cell.at(), cell.predecessor());
      }
    }
    return clears;
  }

  /// Problem.lower evaluates the shapes and parts without consulting the capture. Preserve the
  /// lowerer's order and let the check judge each changed block against the capture.
  private static Form unguarded(Form form) {
    return switch (form) {
      case Form.GuardedSolid solid -> new Form.Solid(solid.box(), solid.part());
      case Form.Removal removal -> new Form.Clear(removal.box());
      default -> form;
    };
  }

  private static long limit(Problem problem, String name) {
    long value = problem.element().setting(new Name(name)).integerOrDefault();
    if (value < 0) {
      throw new IllegalArgumentException("Set " + name + " to at least zero.");
    }
    return value;
  }

  /// Check the site and the wire range before expanding the walked band or raised strips.
  static RoadDeck deck(Element road, Element type, Box bounds) {
    var width = new Name("width");
    long span =
        Math.max(bounds.max().x() - bounds.min().x(), bounds.max().z() - bounds.min().z()) + 1;
    if (road.integer(width) > span) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), width),
          bounds,
          "The road's width exceeds the site's horizontal span of " + span + ".");
    }
    if (road.has(new Name("follows")) || road.has(new Name("move"))) {
      throw new IllegalArgumentException("A followed road needs a route or interchange solver.");
    }
    Name taper = new Name("taper");
    if (type.has(taper) && type.integer(taper) < 1) {
      throw new RoadDeck.Refusal(
          new StopSubject(type.name(), taper), bounds, "The taper must be at least one block.");
    }

    var deck = RoadDeck.lay(road, type);
    deck.requireWithin(bounds);
    RoadSurface.validateMarks(type, deck);
    long cells = 0;
    for (var column : deck.columns()) {
      Position at = column.at();
      long top = column.top();
      if (at.y() <= bounds.min().y()
          || at.y() < Solved.MIN_HEIGHT
          || top > Solved.MAX_HEIGHT
          || Math.abs(at.x()) > Solved.MAX_COORDINATE
          || Math.abs(at.z()) > Solved.MAX_COORDINATE) {
        throw new RoadDeck.Refusal(
            new StopSubject(road.name(), new Name("line")),
            at,
            "The road needs a pin below its deck and a column within the host range at "
                + at
                + ".");
      }
      cells += top - at.y() + 1;
      if (cells > Solved.MAX_BYTES / 20) {
        throw new RoadDeck.Refusal(
            new StopSubject(road.name(), width),
            at,
            "The host file exceeds 16 MiB. Split the road.");
      }
    }
    return deck;
  }

  private List<Name> slots(RoadDeck deck) {
    var names = new TreeSet<Name>(Comparator.comparing(Name::text));
    if (deck != null) {
      for (var strip : deck.strips()) {
        if (strip.use() != Use.DRIVE) {
          names.add(strip.name());
        }
      }
    }
    return List.copyOf(names);
  }

  /// Every winning column stands one block above the pin. Room starts above the actual top,
  /// including any step and the full height of the raised strip.
  private static ByteBuffer formation(RoadDeck deck, List<Formation.Claim> claims, int clear) {
    var builder = Formation.builder();
    if (deck != null) {
      for (var column : deck.ownedColumns()) {
        Position at = column.at();
        long top = column.top();
        builder.column(
            Math.toIntExact(at.x()),
            Math.toIntExact(at.z()),
            Math.toIntExact(at.y() - 1),
            Math.toIntExact(top - at.y() + 1 + clear));
      }
    }
    for (var claim : claims) {
      switch (claim.holding()) {
        case HELD ->
            builder.hold(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
        case GIVING_BACK ->
            builder.giveBack(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
        case OWED ->
            builder.owe(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
      }
    }

    var bytes = new ByteArrayOutputStream();
    try {
      builder.writeTo(bytes);
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    return ByteBuffer.wrap(bytes.toByteArray());
  }
}
