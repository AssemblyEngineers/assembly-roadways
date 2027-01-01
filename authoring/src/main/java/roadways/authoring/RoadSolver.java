package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.Refusal;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.DesignEdit;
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
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.RoadForms;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedSlotPoint;
import urban_infrastructure.StructureRoles;
import urban_infrastructure.authoring.SolvedWriter;
import urban_infrastructure.authoring.TypeTunnel;

/// Solve a road or take it out. Publish the guarded deck, the host projection, the formation and
/// both private ground files in one offer.
final class RoadSolver implements Solver {
  static final Comparator<Position> ORDER =
      Comparator.comparingLong(Position::x)
          .thenComparingLong(Position::z)
          .thenComparingLong(Position::y);
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");

  @Override
  public Outcome solve(Problem problem, Job job) {
    RoadFollower following = null;
    try {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The road solve was canceled.");
      }
      following = RoadFollower.read(problem);
      // Observe even empty answers on the captured road, before using a follower's edited line.
      var subject = problem.element();
      problem.incoming(CarrierLine.bridgeLink(subject));
      problem.incoming(CarrierLine.tunnelLink(subject));
      var result = propose(problem, following, job, null);
      return result instanceof Stopped stopped ? report(following, stopped) : result;
    } catch (RoadDeck.Refusal refused) {
      return report(
          following,
          new Stopped(Objects.requireNonNull(refused.getMessage()), List.of(refused.stop())));
    } catch (Refusal refused) {
      return report(following, groundStop(problem, refused));
    } catch (LoweringRefusal
        | IllegalStateException
        | UnsupportedOperationException
        | IllegalArgumentException
        | ArithmeticException
        | SolvedWriter.TooLarge
        | SolvedWriter.Unlayable refused) {
      String reason = "Road " + problem.element().name().text() + ". " + refused.getMessage();
      return report(following, new Stopped(reason, List.of(new Stop(reason, problem.bounds()))));
    }
  }

  /// A rollback can restore the road's former paving while the accepted ground still describes the
  /// move. Only a live ownership answer for this exact cell warrants recovery advice.
  private static Stopped groundStop(Problem problem, Refusal refused) {
    var name = problem.element().name();
    var stopped = refused.at(new StopSubject(name, new Name("line"))).stopped();
    var stop = stopped.stops().getFirst();
    var at = stop.box().min();
    var detail = new StopSubject(name, RoadDetail.DETAIL);
    if (!detail.equals(stop.subject().orElse(null))
        || !stop.box().equals(new Box(at, at))
        || !problem.ownBlocks(List.of(at)).contains(at)) {
      return stopped;
    }
    String reason =
        stop.reason()
            + " This is road "
            + name.text()
            + "'s own block from an earlier build. If you rolled back a build, restore the design"
            + " and the saved files under data/ together from before that build, then solve again.";
    return new Stopped(reason, List.of(new Stop(reason, stop.box(), detail)));
  }

  /// A proposed corner or radius may have no corresponding row in the captured design.
  private static Stopped report(@Nullable RoadFollower following, Stopped stopped) {
    if (following == null) {
      return stopped;
    }
    var road = following.problem().element();
    var follows = new Name("follows");
    if (!road.has(follows) || road.has(REMOVE) && road.choice(REMOVE) == 1) {
      return stopped;
    }
    var move = new Name("move");
    String key = road.has(move) ? road.name(move).text() : "main";
    String prefix =
        "Road "
            + road.name().text()
            + " following "
            + key
            + " in plan "
            + road.element(follows).text()
            + ". ";
    var stops =
        stopped.stops().stream()
            .map(stop -> {
              var subject = stop.subject().orElse(null);
              if (!following.edits().isEmpty()
                  && subject != null
                  && road.name().equals(subject.element())
                  && (RoadTool.LINE.equals(subject.member())
                      || RoadTool.RADIUS.equals(subject.member()))) {
                subject = new StopSubject(road.name(), subject.member());
              }
              return new Stop(prefix + stop.reason(), stop.box(), Optional.ofNullable(subject));
            })
            .toList();
    return new Stopped(prefix + stopped.summary(), stops);
  }

  /// Recheck the finished road with the successful trial's banks before publishing its offer.
  private Outcome propose(
      Problem captured, RoadFollower following, Job job, @Nullable BridgeReview trial)
      throws LoweringRefusal {
    var problem = following.problem();
    Element road = problem.element();
    List<Element> types = problem.peers(new Name("road_type"));
    Element type = type(problem, types);
    var settings = RoadSettings.read(problem);
    int clearance = settings.clearance();
    boolean removed = road.has(REMOVE) && road.choice(REMOVE) == 1;
    var bare = removed ? null : deck(road, type, problem.bounds());
    var history = RoadHistory.open(problem, type, NaturalGround.vegetation(), bare, job::cancelled);
    var meetings =
        RoadMeetings.read(
                problem, bare, types, clearance, null, job::cancelled, history.neighbors())
            .painted(road, type, history, types, history.neighbors().roads());
    RoadDeck deck = meetings.deck();
    var ground = new RoadGround(problem, history, settings.fill(), settings.cut());
    ground.survey(
        deck, job, captured.element(), trial == null ? new BitSet() : trial.offeredStations());

    var host = new RoadHost(problem, deck);
    var placement = host.placement(meetings, ground);
    var handover =
        history.meetings(
            meetings, types, clearance, placement.parts().keySet(), job::cancelled, following);
    var changes = new RoadChanges(problem, history, placement, handover, new Name("line"));
    var writes = changes.finish(meetings, clearance);
    var claims = history.claims();
    var standing = ground.standing(deck);
    var pinned = new RoadPlacement(standing, Map.of(), Map.of(), placement.peaks(), List.of());
    ByteBuffer formation = RoadFormation.write(pinned, claims, clearance);
    var slots = RoadSlots.places(problem, deck, writes, changes);
    var saved = encode(road, deck, settings, host, formation, ground, writes, claims, slots);
    verifyCorners(deck, saved.accepted());
    RoadStrips.requireSlots(saved.accepted(), type);
    ground.verify(deck, saved.accepted());
    history.verifyClaims(saved.verified());
    var check =
        check(problem, road, saved, formation, meetings, history, types, handover, ground, job);
    if (!check.stops().isEmpty()) {
      return new Stopped(check.stops().getFirst().reason(), check.stops());
    }

    var crossings = RoadCrossings.read(captured, road, meetings);
    var bridges =
        trial == null
            ? BridgeReview.read(captured, road, meetings, crossings, ground, claims)
            : trial.verifyOffer(claims);
    if (trial == null && bridges.addsRails()) {
      return propose(captured, following, job, bridges);
    }

    var tunnels =
        TunnelReview.read(captured, road, deck, placement, crossings, ground, history, clearance);
    // The seam check needs the lowered deck. If it reserves a place, rebuild the host and its
    // digest together before publishing the connected sidewalk indices.
    var memberEdit = bridges.referenceEdit(following.edits().isEmpty());
    road = withReferenceDigest(captured, road, memberEdit);
    if (RoadSlots.reserveWalks(slots, check.connectedWalks()) || memberEdit.isPresent()) {
      saved = encode(road, deck, settings, host, formation, ground, writes, claims, slots);
      checkedForms(problem, road, saved.accepted(), saved.solved(), formation, saved.verified());
    }
    var detail = saved.detail().withConnections(check.connectedWalks());
    var stores = history.save(detail, ground.stations());
    ground.measure(standing, placement.peaks());
    String summary =
        RoadSummary.of(road.name(), deck, ground, slots, check, bridges, tunnels, placement)
            + RoadFixtureAdvice.notice(captured, deck, slots, writes, types)
            + handover.notice()
            + following.notice(type, deck)
            + bridges.notice()
            + tunnels.notice();
    return new Solution(
        RoadDetail.DETAIL,
        detail.bytes(),
        summary,
        List.of(),
        stores,
        edits(captured, following.edits(), memberEdit, bridges, tunnels),
        List.of(
            new SolvedMember(RoadDetail.SOLVED, saved.solved()),
            new SolvedMember(RoadDetail.FORMATION, formation)));
  }

  /// Bind the edited digest to both saved files. All reference reads still use the capture.
  private static Element withReferenceDigest(
      Problem captured, Element road, Optional<DesignEdit.Members> memberEdit) {
    if (memberEdit.isEmpty()) {
      return road;
    }
    var digest = captured.digestWith(memberEdit.orElseThrow().edits());
    return CapturedView.forward(
        Element.class,
        road,
        (method, args) -> method.equals("digest") ? digest.asReadOnlyBuffer() : null);
  }

  /// The detail and host must agree on the exact ordered strip places and the guarded deck.
  private record Saved(ByteBuffer solved, RoadWriter.Detail detail, Formation.Decoded verified) {
    RoadDetail accepted() {
      return detail.accepted();
    }
  }

  private static Saved encode(
      Element road,
      @Nullable RoadDeck deck,
      RoadSettings settings,
      RoadHost host,
      ByteBuffer formation,
      RoadGround ground,
      Map<Position, RoadWriter.Write> writes,
      List<Formation.Claim> claims,
      Map<Name, List<SolvedSlotPoint>> slots)
      throws LoweringRefusal {
    var solved = host.encode(road, formation, writes, slots);
    var detail =
        RoadWriter.write(
            road, deck, settings.bytes(), solved, formation, ground, writes, claims, slots);
    var checked = new RoadWriter.Detail(detail);
    return new Saved(solved, checked, RoadFiles.verify(checked.accepted(), solved, formation));
  }

  /// Check the lowered deck against the same meeting and ground evidence used to place it.
  private static RoadCheck.Result check(
      Problem problem,
      Element road,
      Saved saved,
      ByteBuffer formation,
      RoadMeetings meetings,
      RoadHistory history,
      List<Element> types,
      RoadHandover handover,
      RoadGround ground,
      Job job)
      throws LoweringRefusal {
    var deck = meetings.deck();
    var accepted = saved.accepted();
    var verified = saved.verified();
    return RoadCheck.check(
        problem,
        unguarded(checkedForms(problem, road, accepted, saved.solved(), formation, verified)),
        Map.of(),
        verified,
        RoadEvidence.meeting(
            accepted.columns().stream()
                .map(column -> new RoadMeeting.Column(column.at(), column.winner()))
                .toList(),
            accepted.cells(),
            meetings,
            history,
            types,
            handover,
            accepted.stations().stream().anyMatch(station -> station.support() != 0)),
        null,
        ground.bases(deck),
        at -> deck != null && ground.slantedCliff(deck, at),
        job::cancelled,
        history.neighbors());
  }

  /// Both trials can ask about both kinds. Predict the full set of matches once for each
  /// Infrastructure question and each more detailed Roadways question.
  private static List<DesignEdit> edits(
      Problem problem,
      List<DesignEdit> following,
      Optional<DesignEdit.Members> memberEdit,
      BridgeReview bridges,
      TunnelReview tunnels) {
    var additions = new ArrayList<>(bridges.edits());
    additions.addAll(tunnels.edits());
    var all = new ArrayList<>(following);
    memberEdit.ifPresent(all::add);
    all.addAll(additions);
    if (!additions.isEmpty()) {
      var subject = problem.element();
      var links = new ArrayList<>(TypeTunnel.neighbors(subject));
      links.add(BridgeCover.link(subject));
      links.add(CarrierLine.tunnelLink(subject));
      for (var link : links) {
        var names =
            additions.stream()
                .filter(edit -> edit.kind().equals(link.kind()))
                .map(DesignEdit.NewElement::name)
                .toList();
        if (!names.isEmpty()) {
          problem.incoming(link);
          problem.predictLinks(link, names);
        }
      }
    }
    return all;
  }

  /// Check spans against the exact formation before checking the placement forms.
  private static List<Form> checkedForms(
      Problem problem,
      Element road,
      RoadDetail accepted,
      ByteBuffer solved,
      ByteBuffer formation,
      Formation.Decoded verified)
      throws LoweringRefusal {
    var projection =
        Solved.read(
            solved.duplicate(), StructureRoles.ALL, RoadForms.inputs(road), formation.duplicate());
    var forms = RoadForms.forms(accepted, projection);
    RoadSpanCheck.verify(accepted, forms, verified);
    RoadSlots.verify(problem, accepted, forms);
    return forms;
  }

  /// Compare the recorded turns with the stations of the original walk before checking its forms.
  private static void verifyCorners(@Nullable RoadDeck deck, RoadDetail accepted) {
    var expectedStations =
        deck == null
            ? new int[0]
            : deck.cornerStations().stream().mapToInt(Integer::intValue).toArray();
    if (!Arrays.equals(accepted.cornerStations(), expectedStations)) {
      throw new IllegalArgumentException("The saved corner stations differ from the road.");
    }
  }

  private static Element type(Problem problem, List<Element> types) {
    var road = problem.element();
    Name typeName = road.element(TYPE);
    if (types.stream().noneMatch(peer -> peer.name().equals(typeName))) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), TYPE),
          problem.bounds(),
          typeName.text() + " must be a road_type.");
    }
    return problem.named(typeName);
  }

  /// Spans were checked separately. Keep the order of the forms that place or clear blocks.
  private static List<Form> unguarded(List<Form> forms) {
    return forms.stream()
        .filter(form -> !(form instanceof Form.Span || form instanceof Form.Sweep))
        .map(RoadSolver::unguarded)
        .toList();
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

  /// Check the assembly and the wire range before expanding the walked band or raised strips.
  static RoadDeck deck(Element road, Element type, Box bounds) {
    return deck(road, type, bounds, road);
  }

  static RoadDeck deck(Element road, Element type, Box bounds, @Nullable Element heightOwner) {
    var width = new Name("width");
    long span =
        Math.max(bounds.max().x() - bounds.min().x(), bounds.max().z() - bounds.min().z()) + 1;
    if (road.integer(width) > span) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), width),
          bounds,
          "The road's width exceeds the assembly's horizontal span of " + span + ".");
    }
    var deck = RoadDeck.lay(road, type, span, heightOwner);
    requireBuildable(deck, type, bounds);
    return deck;
  }

  /// The full band must fit the host even when a taper will clip its edges. Every base needs room
  /// below it in the assembly. Only standing columns actually receive a formation pin.
  static void requireBuildable(RoadDeck deck, Element type, Box bounds) {
    deck.requireWithin(bounds);
    RoadSurface.validateMarks(type, deck);
    requireHost(deck, bounds);
  }

  /// A drawing can check the wire range and size without knowing the assembly's floor.
  static void requireHost(RoadDeck deck, @Nullable Box bounds) {
    long cells = 0;
    for (var column : deck.columns()) {
      cells += requireHost(deck.name(), column, bounds);
      if (cells > Solved.MAX_BYTES / 20) {
        throw new RoadDeck.Refusal(
            new StopSubject(deck.name(), new Name("width")),
            column.at(),
            "The host file exceeds 16 MiB. Split the road.");
      }
    }
  }

  /// Check a single occupied column, including a tentative center, and return its cell count.
  static long requireHost(Name road, RoadDeck.Column column, @Nullable Box bounds) {
    Position at = column.at();
    long top =
        column.step().isPresent() ? column.top() : Math.addExact(at.y(), column.strip().up());
    if (bounds != null && at.y() <= bounds.min().y()
        || at.y() < Solved.MIN_HEIGHT
        || top > Solved.MAX_HEIGHT
        || Math.abs(at.x()) > Solved.MAX_COORDINATE
        || Math.abs(at.z()) > Solved.MAX_COORDINATE) {
      throw new RoadDeck.Refusal(
          new StopSubject(road, new Name("line")),
          at,
          "The road needs a pin below its deck and a column within the host range at "
              + RoadDeck.Refusal.coordinates(at)
              + ".");
    }
    return top - at.y() + 1;
  }
}
