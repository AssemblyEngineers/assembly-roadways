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
import org.assemblyengine.extension.api.TakeOutDeclaration;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.assemblyengine.extension.api.space.Side;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Column;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedInputs;
import urban_infrastructure.SolvedLine;
import urban_infrastructure.StructureRoles;

/// The lowerer's guarded writes, in the same order as the AERD cells.
public final class RoadForms {
  private static final Role SURFACE = role("surface", SpatialClass.SURFACE);
  private static final Role EDGE = role("edge", SpatialClass.EDGE);
  private static final Role BODY = role("body", SpatialClass.BODY);
  private static final Role GROUND = role("ground", SpatialClass.EARTH);
  private static final Name TYPE = new Name("type");
  private static final Name KIT = new Name("kit");
  private static final Name FOLLOWS = new Name("follows");

  private RoadForms() {}

  /// The road role corresponding to a projected surface or edge.
  public static Role role(int use) {
    if (use == 3) {
      return BODY;
    }
    return use == 0 ? SURFACE : EDGE;
  }

  private static Role role(String name, SpatialClass spatial) {
    return new Role(new RoleName("roadways:" + name), spatial, Scope.UNSCOPED);
  }

  static void register(Registry registry) {
    registry.role(new RoleDeclaration(new Name("surface"), SURFACE.spatialClass(), Scope.UNSCOPED));
    registry.role(new RoleDeclaration(new Name("edge"), EDGE.spatialClass(), Scope.UNSCOPED));
    registry.role(new RoleDeclaration(new Name("body"), BODY.spatialClass(), Scope.UNSCOPED));
    registry.role(new RoleDeclaration(new Name("ground"), GROUND.spatialClass(), Scope.UNSCOPED));
    registry.takeOut(takeOut());
  }

  /// Roads and junctions share these placements. Ground stays behind when either leaves.
  static TakeOutDeclaration takeOut() {
    return new TakeOutDeclaration(new Name("remove"), "yes", List.of(SURFACE, EDGE, BODY));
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
  static List<Form> lower(@Nullable Element road) throws LoweringRefusal {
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
    requireHost(detail, host);
    return forms(detail, host);
  }

  /// Check the slots and explicit cells before using the host's railing classes. The authoring
  /// worker checks the lane runs against the finished drive layers.
  public static void requireHost(RoadDetail detail, Solved host) throws LoweringRefusal {
    var line = host.line();
    if (host.revision() != 1 || host.carried().size() != 0 || detail.removed() != (line == null)) {
      throw RoadWire.broken("host line");
    }
    if (line == null) {
      if (host.cells().size() != 0) {
        throw RoadWire.broken("withdrawn host cells");
      }
      return;
    }

    requireLine(detail, line);
    var columns = new TreeMap<Position, Column>();
    for (Column column : detail.columns()) {
      columns.put(plan(column.at()), column);
    }
    int index = 0;
    for (Cell cell : detail.cells()) {
      if (cell.action() == 2) {
        continue;
      }
      if (index >= host.cells().size()) {
        throw RoadWire.broken("missing host cell");
      }
      var saved = host.cells().get(index++);
      if (!cell.at().equals(saved.at())) {
        throw RoadWire.broken("host cell position");
      }
      if (cell.action() == 1) {
        if (saved.part() != null || !cell.predecessor().equals(saved.expected())) {
          throw RoadWire.broken("host clear");
        }
      } else {
        requirePart(cell, columns.get(plan(cell.at())), saved.part());
      }
    }
    if (index != host.cells().size()) {
      throw RoadWire.broken("extra host cell");
    }
  }

  /// The line lays no sections. The host lists the slot places separately.
  private static void requireLine(RoadDetail detail, SolvedLine line) throws LoweringRefusal {
    var sweep = line.sweep();
    if (line.stations() != detail.stations().size()
        || line.first() != 0
        || line.last() != line.stations() - 1
        || line.supports().size() != 0
        || sweep.braces().size() != 0
        || sweep.slots().size() != 0
        || sweep.keys().size() != 1
        || !sweep.keys().get(0).at().equals(new Place.Station(0))
        || sweep.keys().get(0).sections().size() != 0
        || line.slots().size() != detail.slots().size()) {
      throw RoadWire.broken("host line");
    }
    requireSlots(detail, line);
  }

  /// Match the saved names and every station, position and facing in order.
  private static void requireSlots(RoadDetail detail, SolvedLine line) throws LoweringRefusal {
    for (int i = 0; i < detail.slots().size(); i++) {
      var slot = detail.slots().get(i);
      if (!line.slots().get(i).equals(new Slot(slot.name(), 0, 1, 1))
          || slot.points().size() != line.points(i).size()) {
        throw RoadWire.broken("host slot");
      }
      for (int j = 0; j < slot.points().size(); j++) {
        var point = slot.points().get(j);
        var saved = line.points(i).get(j);
        if (point.station() != saved.station()
            || !point.at().equals(saved.at())
            || facing(point.facing()) != saved.facing()) {
          throw RoadWire.broken("host slot point");
        }
      }
    }
  }

  /// A railing is a body above a non-driving strip. A placement's tag and block always come from
  /// the corresponding guarded cell.
  private static void requirePart(Cell cell, @Nullable Column column, @Nullable Part part)
      throws LoweringRefusal {
    if (column == null
        || part == null
        || !part.content().equals(cell.target())
        || !part.tag().equals(cell.role())) {
      throw RoadWire.broken("host block");
    }
    var spatial = part.role().spatialClass();
    if (spatial == SpatialClass.BODY && column.use() != 0 && cell.at().y() > column.at().y()) {
      return;
    }
    if (spatial != role(column.use()).spatialClass()) {
      throw RoadWire.broken("host block class");
    }
  }

  /// Project a fixture from its detail alone. Each placement takes its column's class, so a railing
  /// appears as an edge. Pass the bound host to reproduce the lowerer's body parts.
  public static List<Form> forms(RoadDetail detail) {
    return forms(detail, null);
  }

  /// The bound host supplies the spatial class for a railing, including custom kit names. The
  /// guarded position, tag, predecessor and target always come from AERD.
  public static List<Form> forms(RoadDetail detail, @Nullable Solved host) {
    var columns = new TreeMap<Position, Column>();
    for (Column column : detail.columns()) {
      columns.put(plan(column.at()), column);
    }

    var bodies = new TreeMap<Position, Part>();
    if (host != null) {
      for (var cell : host.cells()) {
        if (cell.part() != null && cell.part().role().spatialClass() == SpatialClass.BODY) {
          bodies.put(cell.at(), cell.part());
        }
      }
    }
    var forms = new ArrayList<Form>();
    for (Cell cell : detail.cells()) {
      int use = 0;
      if (cell.action() == 0) {
        var column = columns.get(plan(cell.at()));
        if (column == null) {
          throw new IllegalStateException("Missing column for a saved road placement.");
        }
        use = column.use();
      }
      if (cell.action() == 0 && bodies.containsKey(cell.at())) {
        use = 3;
      }
      forms.add(form(cell, use));
    }
    addSpans(detail, forms);
    if (detail.revision >= 9) {
      for (var slot : detail.slots()) {
        addSlot(slot, forms);
      }
    }
    return forms;
  }

  /// Convert a checked road point facing into the API side.
  public static Side facing(int code) {
    if (code == 0) {
      return Side.NORTH;
    }
    if (code == 1) {
      return Side.EAST;
    }
    return code == 2 ? Side.SOUTH : Side.WEST;
  }

  /// An empty sweep can publish a complete straight row without writing any part of the deck. A
  /// gap, change of height or turn would introduce spurious points or the wrong facing.
  private static void addSlot(RoadDetail.Slot slot, List<Form> forms) {
    var points = slot.points();
    if (points.size() < 2) {
      return;
    }

    var first = points.get(0);
    int facing = first.facing();
    int dx = facing == 1 ? 1 : facing == 3 ? -1 : 0;
    int dz = facing == 2 ? 1 : facing == 0 ? -1 : 0;
    var start = first.at();
    for (int i = 1; i < points.size(); i++) {
      var point = points.get(i);
      var at = point.at();
      if (point.station() != first.station() + i
          || point.facing() != facing
          || at.x() != start.x() + i * dx
          || at.z() != start.z() + i * dz
          || at.y() != start.y()) {
        return;
      }
    }

    forms.add(
        new Form.Sweep(
            List.of(new Anchor.At(start), new Anchor.At(points.get(points.size() - 1).at())),
            List.of(0L, 0L),
            Path.Laying.WALKED,
            List.of(),
            List.of(new Slot(slot.name(), 0, 0, 1))));
  }

  /// Each box covers just the winning base. The label follows the entire run, including any
  /// intervening stations whose columns all belong to another road.
  private static void addSpans(RoadDetail detail, List<Form> forms) {
    var stations = detail.stations();
    var labels = new String[stations.size()];
    int first = 0;
    while (first < stations.size()) {
      var station = stations.get(first);
      int end = first + 1;
      while (end < stations.size() && sameRun(station, stations.get(end))) {
        end++;
      }
      if (station.support() != 0) {
        String label =
            end == first + 1 ? "station " + first : "stations " + first + " to " + (end - 1);
        for (int i = first; i < end; i++) {
          labels[i] = label;
        }
      }
      first = end;
    }
    for (Column column : detail.columns()) {
      String label = labels[column.station()];
      if (label != null && column.winner().equals(detail.name())) {
        forms.add(new Form.Span(new Box(column.at(), column.at()), label));
      }
    }
  }

  private static boolean sameRun(RoadDetail.Station first, RoadDetail.Station next) {
    if (first.support() != next.support()) {
      return false;
    }
    if (first.carrier() == null) {
      return next.carrier() == null;
    }
    return first.carrier().equals(next.carrier());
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
