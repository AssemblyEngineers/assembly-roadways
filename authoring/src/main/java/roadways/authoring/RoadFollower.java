package roadways.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;

/// The design seen by the entire solve, including the independent walk and the ground history.
record RoadFollower(
    Problem problem,
    List<DesignEdit> edits,
    @Nullable Element original,
    @Nullable RoadPlan interchange) {
  private static final Name FOLLOWS = new Name("follows");
  private static final Name MOVE = new Name("move");
  private static final Name SOLVED = new Name("solved");
  private static final Name REMOVE = new Name("remove");

  /// Removing a road needs its old ground, even when its turn has already disappeared.
  static RoadFollower read(Problem problem) throws LoweringRefusal {
    var road = problem.element();
    if (!road.has(FOLLOWS) || road.has(REMOVE) && road.choice(REMOVE) == 1) {
      return new RoadFollower(problem, List.of(), null, null);
    }

    var name = road.element(FOLLOWS);
    var source = source(problem, name);
    // The kind requires a current solved input. The Engine checks its full chain before
    // entering the worker and guards that same pre-edit capture through acceptance.
    var plan = PlanWriter.read(source.dataFile(SOLVED));
    var kind = new Name(plan.route() ? "route" : "interchange");
    if (problem.peer(kind, name).isEmpty()) {
      throw waitFor(problem, "Plan " + name.text() + " must be a " + kind.text() + ".");
    }
    plan.requireCurrent(source);
    if (!ByteBuffer.wrap(plan.settings())
        .equals(ByteBuffer.wrap(RoadFiles.digest(RoadSettings.read(problem).bytes())))) {
      throw waitFor(problem, "Solve plan " + name.text() + " again for the current settings.");
    }

    var line = select(problem, plan);
    if (road.integer(new Name("width")) != line.width()) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), new Name("width")),
          problem.bounds(),
          "Road "
              + road.name().text()
              + " needs width "
              + line.width()
              + " for "
              + line.name().text()
              + " in plan "
              + name.text()
              + ".");
    }
    return copy(problem, line, name, plan.route() ? null : plan);
  }

  private static Element source(Problem problem, Name name) {
    try {
      var source = problem.named(name);
      if (source != null && name.equals(source.name()) && source.has(SOLVED)) {
        return source;
      }
    } catch (IllegalArgumentException | IllegalStateException missing) {
      throw waitFor(problem, "Plan " + name.text() + " is unavailable. Solve it first.");
    }
    throw waitFor(problem, "Solve plan " + name.text() + " first.");
  }

  private static RoadDeck.Refusal waitFor(Problem problem, String message) {
    return new RoadDeck.Refusal(
        new StopSubject(problem.element().name(), FOLLOWS), problem.bounds(), message);
  }

  private static RoadPlan.Line select(Problem problem, RoadPlan plan) {
    var road = problem.element();
    var subject = new StopSubject(road.name(), MOVE);
    var name = plan.owner().text();
    if (plan.route()) {
      if (road.has(MOVE)) {
        throw new RoadDeck.Refusal(
            subject, problem.bounds(), "Leave out move when following route " + name + ".");
      }
      return plan.lines().getFirst();
    }
    if (!road.has(MOVE)) {
      throw new RoadDeck.Refusal(
          subject,
          problem.bounds(),
          "Name the turn in move when following interchange " + name + ".");
    }
    var turn = road.name(MOVE);
    for (var line : plan.lines()) {
      if (turn.equals(line.name())) {
        return line;
      }
    }
    throw new RoadDeck.Refusal(
        subject,
        problem.bounds(),
        "Plan "
            + name
            + " no longer has turn "
            + turn.text()
            + ". Detach or remove road "
            + road.name().text()
            + ".");
  }

  /// A main must be an input of the checked interchange. A sibling must already follow a distinct
  /// turn of that same plan with the exact line, width and radii.
  boolean sharesInterchange(Element peer) {
    if (interchange == null) {
      return false;
    }
    if (interchange.inputs().contains(peer.name())) {
      return true;
    }
    if (!peer.has(FOLLOWS)
        || !peer.element(FOLLOWS).equals(interchange.owner())
        || !peer.has(MOVE)
        || peer.name(MOVE).equals(problem.element().name(MOVE))) {
      return false;
    }
    return interchange.lines().stream()
        .anyMatch(line ->
            line.name().equals(peer.name(MOVE))
                && line.width() == peer.integer(new Name("width"))
                && matches(peer, line));
  }

  private static boolean matches(Element road, RoadPlan.Line line) {
    return road.positions(RoadTool.LINE).equals(line.corners())
        && (road.has(RoadTool.RADIUS)
            ? road.integers(RoadTool.RADIUS).equals(line.radii())
            : line.radii().stream().allMatch(radius -> radius == 0));
  }

  /// Omitted radii are equivalent to explicit zeros. A change writes both members together,
  /// including an empty radius list when a formerly curved road becomes straight.
  private static RoadFollower copy(
      Problem problem, RoadPlan.Line line, Name owner, @Nullable RoadPlan interchange) {
    var road = problem.element();
    var before = road.positions(RoadTool.LINE);
    var corners = line.corners();
    var radii = line.radii();
    if (matches(road, line)) {
      return new RoadFollower(problem, List.of(), null, interchange);
    }

    var edit =
        new DesignEdit.Members(
            List.of(
                new Edit(RoadTool.LINE, RoadLine.cornerText(corners)),
                new Edit(RoadTool.RADIUS, radii.toString())));
    var digest = problem.digestWith(edit.edits());
    var proposed = problem.proposed(edit).element();
    if (!digest.equals(proposed.digest())
        || !corners.equals(proposed.positions(RoadTool.LINE))
        || !radii.equals(proposed.integers(RoadTool.RADIUS))) {
      throw waitFor(
          problem, "The proposed road differs from the line in plan " + owner.text() + ".");
    }
    var target = edited(road, corners, radii, digest);
    var view =
        CapturedView.forward(
            Problem.class, problem, (method, args) -> method.equals("element") ? target : null);
    return new RoadFollower(view, List.of(edit), road, interchange);
  }

  /// Keep all named references, settings, files and queries on the captured worker. Only the
  /// proposed members and their digest change in the target view.
  private static Element edited(
      Element road, List<Position> corners, List<Long> radii, ByteBuffer digest) {
    return CapturedView.forward(
        Element.class,
        road,
        (method, args) ->
            switch (method) {
              case "digest" -> digest.asReadOnlyBuffer();
              case "positions" -> args != null && RoadTool.LINE.equals(args[0]) ? corners : null;
              case "integers" -> args != null && RoadTool.RADIUS.equals(args[0]) ? radii : null;
              case "has" -> args != null && RoadTool.RADIUS.equals(args[0]) ? Boolean.TRUE : null;
              default -> null;
            });
  }

  /// Compare walked stations at equal fractions of travel, rounding to the nearest station. This
  /// measures a detour or a changed curve even when both ends stay put.
  String notice(Element type, @Nullable RoadDeck deck) {
    if (original == null || deck == null) {
      return "";
    }
    String key = original.has(MOVE) ? original.name(MOVE).text() : "main";
    String source = " Plan " + original.element(FOLLOWS).text() + " supplied " + key + ". ";
    var before = original.positions(RoadTool.LINE);
    var corners = deck.corners();
    String change = "";
    if (before.equals(corners)) {
      change = "Changed the corner radii. ";
    } else if (before.size() != corners.size()) {
      change = "Changed from " + before.size() + " to " + corners.size() + " corners. ";
    }
    try {
      var oldWalk = RoadDeck.lay(original, type).stations();
      var newWalk = deck.stations();
      int steps = Math.max(oldWalk.size(), newWalk.size()) - 1;
      long farthest = 0;
      for (int i = 0; i <= steps; i++) {
        int a = (int) Math.round((double) i * (oldWalk.size() - 1) / steps);
        int b = (int) Math.round((double) i * (newWalk.size() - 1) / steps);
        farthest = Math.max(farthest, distance(oldWalk.get(a), newWalk.get(b)));
      }
      String unit = farthest == 1 ? " block" : " blocks";
      return source + change + "Moved the road by up to " + farthest + unit + ".";
    } catch (RoadDeck.Refusal | IllegalArgumentException invalid) {
      return source + change + "The previous line could not be walked to measure the move.";
    }
  }

  /// A block step can change all three coordinates in one move.
  private static long distance(Position a, Position b) {
    long x = Math.abs(a.x() - b.x());
    long y = Math.abs(a.y() - b.y());
    long z = Math.abs(a.z() - b.z());
    return Math.max(x, Math.max(y, z));
  }
}
