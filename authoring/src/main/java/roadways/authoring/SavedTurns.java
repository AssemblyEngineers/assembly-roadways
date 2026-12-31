package roadways.authoring;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;
import roadways.authoring.InterchangeGeometry.Turn;

/// Preserve the declared and physical directions separately. An old plan contains only geometry, so
/// migration requires the complete fitted line to match before recording an identity.
final class SavedTurns {
  private final Map<String, RoadPlan.Arm> arms = new TreeMap<>();
  private final List<RoadPlan.Line> lines;
  private final List<RoadPlan.Proposal> proposals;

  SavedTurns(@Nullable RoadPlan prior) {
    lines = prior == null ? List.of() : prior.lines();
    proposals = prior == null ? List.of() : prior.proposals();
    if (prior != null) {
      for (var arm : prior.arms()) {
        arms.put(arm.name().text(), arm);
      }
    }
  }

  List<RoadPlan.Arm> arms() {
    return List.copyOf(arms.values());
  }

  /// A retained name must refer to the same declaration, including after an omission.
  RoadPlan.@Nullable Arm arm(TurnMove row) {
    var arm = arms.get(row.name().text());
    if (arm != null && (!row.near() || arm.from() != row.from() || arm.depart() != row.depart())) {
      throw row.stop(
          "changes the saved near-side declaration. Restore the previous row or choose a new turn name.");
    }
    return arm;
  }

  /// A proposal alone gives no evidence of a missing line's direction.
  RoadPlan.@Nullable Line legacy(TurnMove row) {
    for (var line : lines) {
      if (line.name().equals(row.name())) {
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
  void check(List<TurnMove> rows, List<Turn> turns) {
    for (var row : rows) {
      if (!row.near() || arms.containsKey(row.name().text())) {
        continue;
      }
      var old = legacy(row);
      var turn = turns.get(row.index());
      if (old != null
          && (!old.corners().equals(turn.corners()) || !old.radii().equals(turn.radii()))) {
        throw row.stop(
            "cannot confirm the saved connection for arrive = near. Restore the original crossing and migrate first, keep the directed row or use a new turn name.");
      }
    }
  }
}
