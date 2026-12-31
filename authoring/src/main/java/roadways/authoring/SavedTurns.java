package roadways.authoring;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;
import roadways.authoring.InterchangeGeometry.Turn;
import roadways.authoring.RoadDeck.Use;

/// Preserve the declared and physical directions separately. An old plan contains only geometry, so
/// migration requires the complete fitted line to match before recording an identity.
final class SavedTurns {
  private final Map<String, RoadPlan.Arm> arms = new TreeMap<>();
  private final List<RoadPlan.Line> lines;
  private final List<RoadPlan.Proposal> proposals;

  private final boolean originalFrame;

  SavedTurns() {
    this(null, List.of(), 0);
  }

  SavedTurns(@Nullable RoadPlan prior, List<PlanWriter.Input> inputs, int side) {
    originalFrame = prior != null && prior.side() == side && sameInputs(prior, inputs);
    lines = prior == null ? List.of() : prior.lines();
    proposals = prior == null ? List.of() : prior.proposals();
    if (prior != null) {
      for (var arm : prior.arms()) {
        arms.put(arm.name().text(), arm);
      }
    }
  }

  /// A coincident mouth on a moved road gives no evidence about the original traffic lane.
  private static boolean sameInputs(RoadPlan prior, List<PlanWriter.Input> inputs) {
    var names = prior.inputs();
    if (names.size() != inputs.size()) {
      return false;
    }
    for (int i = 0; i < inputs.size(); i++) {
      var current = inputs.get(i);
      if (!names.get(i).equals(current.name())
          || !ByteBuffer.wrap(prior.inputDigest(i)).equals(current.digest())) {
        return false;
      }
    }
    return true;
  }

  List<RoadPlan.Arm> arms() {
    return List.copyOf(arms.values());
  }

  /// An advisory fit must not record identities in the plan being reviewed.
  SavedTurns copy() {
    return new SavedTurns(this);
  }

  private SavedTurns(SavedTurns history) {
    originalFrame = history.originalFrame;
    lines = history.lines;
    proposals = history.proposals;
    arms.putAll(history.arms);
  }

  /// A retained name must refer to the same declaration, including after an omission.
  RoadPlan.@Nullable Arm arm(TurnMove row) {
    var arm = arms.get(row.name().text());
    if (arm != null && row.near() && (arm.from() != row.from() || arm.depart() != row.depart())) {
      throw row.stop(
          "changes the saved near-side declaration. Restore the previous row or choose a new turn name.");
    }
    return arm;
  }

  /// A proposal alone gives no evidence of a missing line's direction.
  RoadPlan.@Nullable Line legacy(TurnMove row) {
    for (var line : lines) {
      if (line.name().equals(row.name())) {
        if (!originalFrame) {
          throw row.stop(
              "cannot confirm the saved connection on changed main roads or traffic side. Restore the original inputs and migrate first or use a new turn name.");
        }
        return line;
      }
    }
    for (var proposal : proposals) {
      if (proposal.line().equals(row.name())) {
        throw row.stop(
            "cannot identify the omitted saved connection. Restore its earlier plan or choose a new turn name.");
      }
    }
    return null;
  }

  void remember(TurnMove row, int source, int target) {
    arms.put(
        row.name().text(), new RoadPlan.Arm(row.name(), row.from(), row.depart(), source, target));
  }

  /// A new lane can occupy an old mouth after a move. Only the full original geometry establishes
  /// the connection during migration. Once stored, physical arms survive later moves.
  void check(List<TurnMove> rows, List<Turn> turns, InterchangeRoads roads, List<TurnMove> moves) {
    for (var row : rows) {
      if (!row.near() || arms.containsKey(row.name().text())) {
        continue;
      }
      var old = legacy(row);
      var turn = turns.get(row.index());
      if (old == null) {
        continue;
      }
      var ends = roads.approaches(moves.get(row.index()));
      if (!old.corners().equals(turn.corners())
          || !old.radii().equals(turn.radii())
          || !lane(roads, ends.getFirst(), old.corners().getFirst())
          || !lane(roads, ends.getLast(), old.corners().getLast())) {
        throw row.stop(
            "cannot confirm the saved connection for arrive = near. Restore the original crossing and migrate first, keep the directed row or use a new turn name.");
      }
    }
  }

  /// A center lane can serve either direction at a perpendicular junction lead.
  private static boolean lane(InterchangeRoads roads, TurnApproach approach, Position mouth) {
    var column = roads.footprint(approach.index()).get(InterchangeRoads.plan(mouth));
    return column != null
        && column.strip().use() == Use.DRIVE
        && column.offset() * approach.trafficSide() > 0;
  }
}
