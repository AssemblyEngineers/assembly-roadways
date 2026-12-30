package roadways;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.FinishedRuleDeclaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.rule.PositionedRule;
import org.assemblyengine.extension.api.rule.WorldView;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Check actual headroom after all cuts, carriers, restorations and other writes have composed.
final class TravelClearance implements PositionedRule {
  private static final int REACH = 64;
  private static final Name RULE = new Name("travel_clearance");
  private static final String FIT_ADVICE =
      "Extend the area and add this element to fits, or adjust the line.";
  private static final String TUNNEL_ADVICE =
      "Check the tunnel over this stretch or adjust the line.";
  private static final String SPAN_ADVICE = "Check the carrier or adjust the line.";
  private final boolean junction;

  private TravelClearance(boolean junction) {
    this.junction = junction;
  }

  /// The declaration permits the largest setting. Each column reads only its saved headroom.
  static void register(Registry registry) {
    registry.finishedRule(
        new FinishedRuleDeclaration(new Name("road"), RULE, REACH, new TravelClearance(false)));
    registry.finishedRule(
        new FinishedRuleDeclaration(new Name("junction"), RULE, REACH, new TravelClearance(true)));
  }

  @Override
  public List<Problem> problems(Element element, WorldView view) {
    var problems = new ArrayList<Problem>();
    try {
      if (junction) {
        junction(JunctionDetail.read(element.dataFile(JunctionDetail.SOLVED)), view, problems);
      } else {
        road(RoadDetail.read(element.dataFile(RoadDetail.DETAIL)), view, problems);
      }
    } catch (LoweringRefusal damaged) {
      // Only a successfully lowered element can reach this rule.
      return List.of(
          new Problem("The saved surface cannot be read. Solve this element again.", List.of()));
    }
    return problems;
  }

  /// The reader verifies a contiguous stack of placements at every winning base. Follow the ordered
  /// edits to its highest layer, ignoring clears and restorations.
  private static void road(RoadDetail detail, WorldView view, List<Problem> problems) {
    if (detail.removed()) {
      return;
    }
    int travel = travelUse(detail);
    int index = 0;
    var cells = detail.cells();
    for (var column : detail.columns()) {
      if (!column.winner().equals(detail.name())
          || column.use() != travel && !column.connectedWalk()) {
        continue;
      }
      var top = column.at();
      while (index < cells.size()) {
        var cell = cells.get(index);
        var at = cell.at();
        if (at.x() > top.x() || at.x() == top.x() && at.z() > top.z()) {
          break;
        }
        if (cell.action() == 0 && at.x() == top.x() && at.z() == top.z()) {
          top = at;
        }
        index++;
      }
      int height =
          column.connectedWalk() ? StrictMath.max(1, detail.clearance()) : detail.clearance();
      int support = detail.stations().get(column.station()).support();
      check("Road " + detail.label, top, height, null, advice(support), view, problems);
    }
  }

  /// Only a standing column has a pin for an earthwork. A high-ground span needs a tunnel.
  private static String advice(int support) {
    if (support == 0) {
      return FIT_ADVICE;
    }
    return support == 3 ? TUNNEL_ADVICE : SPAN_ADVICE;
  }

  /// Use all columns, including those taken over by a junction, to distinguish a sidewalk from a
  /// path.
  private static int travelUse(RoadDetail detail) {
    for (var column : detail.columns()) {
      if (column.use() == 0) {
        return 0;
      }
    }
    return 2;
  }

  /// Ordinary borders reserve only the gaps below and between fitting cells. A crossing opens its
  /// curb and walk to traffic, with at least one block of headroom.
  private static void junction(JunctionDetail detail, WorldView view, List<Problem> problems) {
    for (var column : detail.columns()) {
      int height = column.headroom() == 0 ? 0 : detail.clearance();
      if (column.headroom() == 2) {
        height = StrictMath.max(1, height);
      }
      var base = column.at();
      var top = new Position(base.x(), column.top(), base.z());
      long end = StrictMath.max(top.y() + height, column.formationTop());
      check("Junction " + detail.label, top, end - top.y(), detail, FIT_ADVICE, view, problems);
    }
  }

  /// Each fitting is itself a starting cell. Check the entire gap to the next fitting, and block at
  /// the first uninspectable cell rather than making an out-of-bounds query.
  private static void check(
      String owner,
      Position top,
      long height,
      @Nullable JunctionDetail detail,
      String advice,
      WorldView view,
      List<Problem> problems) {
    int x = (int) top.x();
    int z = (int) top.z();
    int anchor = (int) top.y();
    for (int step = 1; step <= height; step++) {
      int y = (int) top.y() + step;
      var at = new Position(x, y, z);
      if (detail != null && detail.part(at) != null) {
        anchor = y;
        continue;
      }
      if (y - anchor > REACH) {
        problems.add(
            new Problem(
                owner
                    + " has an unchecked gap at "
                    + location(at)
                    + ". Shorten the gap to 64 blocks or less.",
                List.of(at)));
        return;
      }
      if (!air(view.block(x, y, z))) {
        problems.add(
            new Problem(owner + " is blocked at " + location(at) + ". " + advice, List.of(at)));
        return;
      }
    }
  }

  private static String location(Position at) {
    return "(" + at.x() + ", " + at.y() + ", " + at.z() + ")";
  }

  private static boolean air(String block) {
    return block.equals("minecraft:air")
        || block.equals("minecraft:cave_air")
        || block.equals("minecraft:void_air");
  }
}
