package roadways;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;

/// Lower the junction's own guarded edits. The formation supplies the earthwork's pins.
public final class JunctionForms {
  private JunctionForms() {}

  /// Require both implicit members before interpreting either.
  static List<Form> lower(Element junction) throws LoweringRefusal {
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
    return forms(detail, null);
  }

  /// Use the kit for every placement and leave registry defaults to the Engine. A saved extra
  /// property cannot change the kit's choice. Clears and restorations keep their exact states.
  public static List<Form> forms(JunctionDetail detail, Kit kit) {
    var result = new ArrayList<Form>();
    int index = 0;
    for (var cell : detail.cells()) {
      int use = 0;
      if (cell.action() == 0) {
        var column = detail.columns().get(index);
        use = column.use();
        if (cell.at().y() == column.top()) {
          index++;
        }
      }
      var placement = cell;
      if (kit != null && cell.action() == 0) {
        var target = kit.role(new Name(cell.role()));
        placement =
            new RoadDetail.Cell(cell.at(), cell.action(), cell.role(), cell.predecessor(), target);
      }
      result.add(RoadForms.form(placement, use));
    }
    return result;
  }
}
