package roadways;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.RoleName;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Column;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedInputs;
import urban_infrastructure.StructureRoles;

/// The lowerer's guarded writes, in the same order as the AERD cells.
public final class RoadForms {
  private static final Role SURFACE = role("surface", SpatialClass.SURFACE);
  private static final Role EDGE = role("edge", SpatialClass.EDGE);
  private static final Role GROUND = role("ground", SpatialClass.EARTH);
  private static final Name TYPE = new Name("type");
  private static final Name KIT = new Name("kit");
  private static final Name FOLLOWS = new Name("follows");

  private RoadForms() {}

  /// The road role corresponding to a projected surface or edge.
  public static Role role(int use) {
    return use == 0 ? SURFACE : EDGE;
  }

  private static Role role(String name, SpatialClass spatial) {
    return new Role(new RoleName("roadways:" + name), spatial, Scope.UNSCOPED);
  }

  static void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("surface"), SURFACE.spatialClass(), Scope.UNSCOPED));
    registry.role(new RoleDeclaration(new Name("edge"), EDGE.spatialClass(), Scope.UNSCOPED));
    registry.role(new RoleDeclaration(new Name("ground"), GROUND.spatialClass(), Scope.UNSCOPED));
  }

  /// Both consumers use the same AEUI inputs. The host projection never supplies extra writes.
  public static SolvedInputs inputs(Element road) {
    var inputs =
        new SolvedInputs(new Name("road"), road.digest())
            .with(TYPE, road.digestOf(TYPE))
            .with(KIT, road.dataFileDigest(KIT));
    if (road.has(FOLLOWS)) {
      inputs.with(FOLLOWS, road.digestOf(FOLLOWS));
    }
    return inputs;
  }

  /// Require the whole accepted set and verify its input and companion bindings.
  static List<Form> lower(Element road) throws LoweringRefusal {
    if (road == null
        || !road.has(RoadDetail.DETAIL)
            && !road.has(RoadDetail.SOLVED)
            && !road.has(RoadDetail.FORMATION)) {
      throw new LoweringRefusal("missing_solution");
    }
    if (!road.has(RoadDetail.DETAIL)
        || !road.has(RoadDetail.SOLVED)
        || !road.has(RoadDetail.FORMATION)) {
      throw new LoweringRefusal("stale_solution");
    }
    var detail = RoadDetail.read(road.dataFile(RoadDetail.DETAIL));
    detail.requireCurrent(road);
    Solved host =
        Solved.read(
            road.dataFile(RoadDetail.SOLVED),
            StructureRoles.ALL,
            inputs(road),
            road.dataFile(RoadDetail.FORMATION));
    if (host.revision() != 1
        || detail.removed() != (host.line() == null)
        || detail.removed() && host.cells().size() != 0
        || host.line() != null && host.line().stations() != detail.stations().size()) {
      throw RoadWire.broken("host line");
    }
    return forms(detail);
  }

  /// Reuse the actual lowerer's ordered output when checking a proposal in the worker.
  public static List<Form> forms(RoadDetail detail) {
    var columns = new TreeMap<Position, Column>();
    for (Column column : detail.columns()) {
      columns.put(plan(column.at()), column);
    }

    var forms = new ArrayList<Form>();
    for (Cell cell : detail.cells()) {
      int use = cell.action() == 0 ? columns.get(plan(cell.at())).use() : 0;
      forms.add(form(cell, use));
    }
    return forms;
  }

  /// Guard every write with the witnessed predecessor. Only placements need a column use.
  static Form form(Cell cell, int use) {
    var box = new Box(cell.at(), cell.at());
    var over = List.of(cell.predecessor().block());
    if (cell.target().block().equals("minecraft:air")) {
      return new Form.Removal(box, over);
    }
    Part part =
        cell.action() == 2
            ? Part.earth(GROUND, cell.role(), cell.target(), Firmness.YIELDING)
            : Part.of(role(use), cell.role(), cell.target());
    return new Form.GuardedSolid(box, part, over);
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }
}
