package roadways;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// Lower the junction's own guarded edits. The formation supplies the earthwork's pins.
public final class JunctionForms {
  private JunctionForms() {}

  /// Require both implicit members before interpreting either.
  static List<Form> lower(@Nullable Element junction) throws LoweringRefusal {
    if (junction == null
        || !junction.has(JunctionDetail.SOLVED) && !junction.has(JunctionDetail.FORMATION)) {
      throw new LoweringRefusal("missing_solution");
    }
    if (!junction.has(JunctionDetail.SOLVED) || !junction.has(JunctionDetail.FORMATION)) {
      throw new LoweringRefusal("stale_solution");
    }
    var detail = JunctionDetail.read(junction.dataFile(JunctionDetail.SOLVED));
    detail.requireCurrent(junction);
    return forms(detail, detail.removed() ? null : junction.kitOrDefault(Junction.KIT));
  }

  /// Inspect the saved guarded layers directly, including their complete registry states.
  public static List<Form> forms(JunctionDetail detail) {
    return placements(detail, null, null);
  }

  /// Use the kit for every placement and leave registry defaults to the Engine. A saved extra
  /// property cannot change the kit's choice. Clears and restorations keep their exact states.
  public static List<Form> forms(JunctionDetail detail, @Nullable Kit kit) throws LoweringRefusal {
    return kit == null ? forms(detail) : placements(detail, kit, detail.requireKit(kit));
  }

  private static List<Form> placements(
      JunctionDetail detail, @Nullable Kit kit, @Nullable TreeMap<Position, BlockState> verified) {
    var result = new ArrayList<Form>();
    int index = 0;
    for (var cell : detail.cells()) {
      int use = 0;
      if (detail.part(cell.at()) != null) {
        use = 1;
      } else if (cell.action() == 0) {
        var column = detail.columns().get(index);
        use = column.use();
        if (cell.at().y() == column.top()) {
          index++;
        }
      }
      var placement = cell;
      if (kit != null && cell.action() == 0) {
        if (verified == null) {
          throw new IllegalStateException("Missing verified junction placements.");
        }
        var target = verified.get(cell.at());
        if (target == null && detail.part(cell.at()) == null) {
          target = kit.role(new Name(cell.role()));
        }
        if (target == null) {
          throw new IllegalStateException("Missing verified junction placement.");
        }
        placement =
            new RoadDetail.Cell(cell.at(), cell.action(), cell.role(), cell.predecessor(), target);
      }
      result.add(RoadForms.form(placement, use));
    }
    return result;
  }
}
