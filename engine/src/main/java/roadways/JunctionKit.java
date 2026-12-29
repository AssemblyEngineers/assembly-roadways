package roadways;

import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.kit.KitPainter;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail.Cell;

/// Bind each fitting to the complete original kit model before turning its explicit properties.
/// Stamp equality compares the unturned offsets and paints as one value, including empty spaces.
final class JunctionKit implements KitPainter {
  private final JunctionDetail detail;
  private final Kit kit;
  private final TreeMap<Position, TreeMap<Position, Cell>> instances =
      new TreeMap<Position, TreeMap<Position, Cell>>();
  private final TreeMap<String, Form.Stamp> models = new TreeMap<String, Form.Stamp>();
  private final TreeMap<Position, BlockState> placements = new TreeMap<Position, BlockState>();

  JunctionKit(JunctionDetail detail, Kit kit) {
    this.detail = detail;
    this.kit = kit;
  }

  @Override
  public Optional<Part> paint(Name paint, BlockState block) {
    return Optional.of(Part.of(RoadForms.role(1), paint.text(), block));
  }

  /// Group by origin and compare every instance against the same original model.
  TreeMap<Position, BlockState> verify() throws LoweringRefusal {
    if (detail.fittings.size() == 0) {
      return placements;
    }
    for (Cell cell : detail.cells) {
      var fitting = detail.part(cell.at());
      if (fitting != null) {
        var instance = instances.get(fitting.origin());
        if (instance == null) {
          instance = new TreeMap<Position, Cell>();
          instances.put(fitting.origin(), instance);
        }
        instance.put(fitting.offset(), cell);
      }
    }
    for (var entry : instances.entrySet()) {
      var root = detail.part(entry.getKey());
      if (root == null) {
        throw new LoweringRefusal("The saved fitting lacks its origin.");
      }
      check(root, entry.getValue());
    }
    return placements;
  }

  private void check(JunctionDetail.Fitting root, TreeMap<Position, Cell> cells)
      throws LoweringRefusal {
    var name = root.name();
    if (!kit.hasPart(name)) {
      throw new LoweringRefusal("The junction kit lacks part " + name.text() + ".");
    }
    var model = models.get(name.text());
    if (model == null) {
      model = stamp(kit.part(name, this));
      models.put(name.text(), model);
    }
    var actual = new TreeMap<Position, Part>();
    for (var entry : cells.entrySet()) {
      var cell = entry.getValue();
      var paint = new Name(cell.role());
      if (!kit.hasRole(paint)) {
        throw new LoweringRefusal("The saved fitting does not match the kit paint.");
      }
      var block = kit.role(paint);
      actual.put(entry.getKey(), Part.of(RoadForms.role(1), paint.text(), block));
      var turned = JunctionTurn.state(block, detail.properties.get(cell.at()), root.turn());
      if (!detail.matches(cell, turned)) {
        throw new LoweringRefusal("The saved fitting does not match the turned kit block.");
      }
      placements.put(cell.at(), turned);
    }
    if (!model.equals(stamp(actual))) {
      throw new LoweringRefusal("The saved fitting does not match its kit part.");
    }
  }

  private static Form.Stamp stamp(Map<Position, Part> parts) {
    return new Form.Stamp(new Anchor.At(new Position(0, 0, 0)), 0, parts);
  }
}
