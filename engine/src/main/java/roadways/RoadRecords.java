package roadways;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;
import roadways.RoadDetail.Column;
import roadways.RoadDetail.Point;
import roadways.RoadDetail.Slot;
import roadways.RoadDetail.Station;
import roadways.RoadDetail.Step;
import urban_infrastructure.Solved;

/// The ordered AERD records. Check references as they are read, before returning any forms.
final class RoadRecords {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private final RoadWire wire;
  private final RoadDetail road;
  private final TreeMap<Position, Column> columns = new TreeMap<Position, Column>();
  private final TreeMap<Position, Cell> cells = new TreeMap<Position, Cell>();
  private final TreeMap<String, Name> strips = new TreeMap<String, Name>();
  private final TreeMap<String, Name> drives = new TreeMap<String, Name>();
  private boolean hasLanes;

  RoadRecords(RoadWire wire, RoadDetail road) {
    this.wire = wire;
    this.road = road;
  }

  void read() throws LoweringRefusal {
    stations();
    if (road.version >= 2) {
      cornerStations();
    }
    steps();
    columns();
    cells();
    claims();
    CoveredGround.verifyClaims(road.claims, cells, wire);
    slots();
    if (road.version >= 3) {
      connectedWalks();
    }
  }

  /// Only a winning walk on a mixed road can add a sidewalk to the travel check.
  private void connectedWalks() throws LoweringRefusal {
    int count = wire.count(4, road.columns.size());
    int previous = -1;
    for (int i = 0; i < count; i++) {
      int index = wire.word();
      if (index <= previous || index >= road.columns.size()) {
        throw RoadWire.broken("connected walk index");
      }
      var column = road.columns.get(index);
      if (drives.size() == 0 || column.use() != 2 || !column.winner().equals(road.name())) {
        throw RoadWire.broken("connected walk");
      }
      column.connectedWalk = true;
      previous = index;
    }
  }

  /// A station is one block away from its predecessor in plan. Earlier revisions save only standing
  /// roads.
  private void stations() throws LoweringRefusal {
    int count = wire.count(18, Solved.MAX_STATIONS);
    if (road.removed() ? count != 0 : count < 2) {
      throw RoadWire.broken("station count");
    }

    Position previous = null;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      int ground = wire.word();
      int support = wire.choice(3);
      Name carrier = wire.choice(1) == 1 ? wire.name() : null;
      checkSupport(at, ground, support, carrier);
      if (previous != null
          && (StrictMath.abs(at.x() - previous.x()) + StrictMath.abs(at.z() - previous.z()) != 1
              || StrictMath.abs(at.y() - previous.y()) > 1)) {
        throw RoadWire.broken("station walk");
      }
      road.stations.add(new Station(at, ground, support, carrier));
      previous = at;
    }
  }

  /// Water overrides both limits. The original water flag is also checked against the catalog by
  /// the authoring worker. Older details can only describe standing stations.
  private void checkSupport(Position at, int ground, int support, @Nullable Name carrier)
      throws LoweringRefusal {
    boolean missing = ground == -2147483648;
    if (!missing && (ground < Solved.MIN_HEIGHT || ground > Solved.MAX_HEIGHT)) {
      throw RoadWire.broken("bearing height");
    }
    if (road.revision < 8 && support != 0 || support == 0 && carrier != null) {
      throw RoadWire.broken("station support");
    }
    int dry = 0;
    if (missing || at.y() - ground > road.maxFill()) {
      dry = 1;
    } else if (ground - at.y() > road.maxCut()) {
      dry = 3;
    }
    if (support != 2 && support != dry) {
      throw RoadWire.broken("station support");
    }
  }

  /// A version 2 road names each corner's station once, including the two ends.
  private void cornerStations() throws LoweringRefusal {
    int last = road.stations.size() - 1;
    int count = wire.count(4, 1024);
    if (road.removed() ? count != 0 : count < 2 || count > last + 1) {
      throw RoadWire.broken("corner count");
    }

    road.cornerStations = new int[count];
    int previous = -1;
    for (int i = 0; i < count; i++) {
      int station = wire.word();
      if (station <= previous || station > last || (i == 0 && station != 0)) {
        throw RoadWire.broken("corner station");
      }
      road.cornerStations[i] = station;
      previous = station;
    }
    if (previous != last) {
      throw RoadWire.broken("last corner station");
    }
  }

  /// The earlier end determines order, including on a descent.
  private void steps() throws LoweringRefusal {
    int count = wire.count(10, road.stations.size());
    for (int i = 1; i < road.stations.size(); i++) {
      long before = road.stations.get(i - 1).at().y();
      long after = road.stations.get(i).at().y();
      if (before == after) {
        continue;
      }
      if (road.steps.size() == count) {
        throw RoadWire.broken("missing step");
      }
      int lower = wire.word();
      int higher = wire.word();
      if (lower != (before < after ? i - 1 : i) || higher != (before < after ? i : i - 1)) {
        throw RoadWire.broken("step stations");
      }
      road.steps.add(new Step(lower, higher, wire.role()));
    }
    if (road.steps.size() != count) {
      throw RoadWire.broken("extra step");
    }
  }

  private static boolean before(Position first, Position second) {
    if (first.x() != second.x()) {
      return first.x() < second.x();
    }
    if (first.z() != second.z()) {
      return first.z() < second.z();
    }
    return first.y() < second.y();
  }

  private void columns() throws LoweringRefusal {
    int count = wire.count(21, 0x7fffffff);
    Position previous = null;
    for (int i = 0; i < count; i++) {
      Position plan = wire.column();
      int station = wire.word();
      int height = wire.height();
      int use = wire.choice(2);
      Name strip = wire.name();
      Name winner = wire.name();
      if (previous != null && !before(previous, plan)) {
        throw RoadWire.broken("column order");
      }
      if (station < 0
          || station >= road.stations.size()
          || height != road.stations.get(station).at().y()) {
        throw RoadWire.broken("column station");
      }

      var column =
          new Column(new Position(plan.x(), height, plan.z()), station, use, strip, winner);
      road.columns.add(column);
      columns.put(plan, column);
      if (use == 0) {
        drives.put(strip.text(), strip);
        if (winner.equals(road.name())) {
          hasLanes = true;
        }
      } else {
        strips.put(strip.text(), strip);
      }
      previous = plan;
    }

    for (Station station : road.stations) {
      if (!columns.containsKey(plan(station.at()))) {
        throw RoadWire.broken("station without a column");
      }
    }
  }

  private static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  private void cells() throws LoweringRefusal {
    int count = wire.count(27, 0x7fffffff);
    Position previous = null;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      if (previous != null && !before(previous, at)) {
        throw RoadWire.broken("cell order");
      }
      int action = wire.choice(2);
      String role = wire.role();
      BlockState predecessor = wire.state();
      BlockState target = wire.state();
      var cell = new Cell(at, action, role, predecessor, target);
      checkCell(cell);
      cells.put(at, cell);
      road.cells.add(cell);
      previous = at;
    }

    for (Column column : road.columns) {
      Cell base = cells.get(column.at());
      if (column.winner().equals(road.name()) && (base == null || base.action() != 0)) {
        throw RoadWire.broken("missing deck block");
      }
    }
  }

  private void checkCell(Cell cell) throws LoweringRefusal {
    Position at = cell.at();
    if (cell.action() == 2) {
      if (!cell.role().equals("restore")) {
        throw RoadWire.broken("restoration");
      }
      return;
    }
    boolean air = cell.target().block().equals("minecraft:air");
    if (cell.action() == 1) {
      if (!air || !cell.role().equals("clear")) {
        throw RoadWire.broken("clear");
      }
      return;
    }

    Column column = columns.get(plan(at));
    if (air || column == null || !column.winner().equals(road.name()) || at.y() < column.at().y()) {
      throw RoadWire.broken("placement");
    }
    if (at.y() > column.at().y()) {
      Cell below = cells.get(new Position(at.x(), at.y() - 1, at.z()));
      if (below == null || below.action() != 0) {
        throw RoadWire.broken("gap in deck");
      }
    }
  }

  /// Match the two ordered lists by full position. A keeper can defer a return or let another road
  /// place a block, but each restoration needs its own claim.
  private void claims() throws LoweringRefusal {
    int count = wire.count(19, 0x7fffffff);
    Position previous = null;
    int index = 0;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      int holding = wire.choice(3);
      BlockState original = wire.state();
      if (holding == 2 || previous != null && !before(previous, at)) {
        throw RoadWire.broken("claims");
      }
      if (road.removed() && holding == 0) {
        throw RoadWire.broken("removed road holding a cell");
      }

      var claim = new Claim(at, holding, original);
      while (index < road.cells.size() && before(road.cells.get(index).at(), at)) {
        checkUnclaimed(road.cells.get(index++));
      }
      if (index < road.cells.size() && road.cells.get(index).at().equals(at)) {
        checkClaim(claim, road.cells.get(index++));
      }
      road.claims.add(claim);
      previous = at;
    }
    while (index < road.cells.size()) {
      checkUnclaimed(road.cells.get(index++));
    }
  }

  private void checkUnclaimed(Cell cell) throws LoweringRefusal {
    if (cell.action() == 2) {
      throw RoadWire.broken("restoration without a keeper claim");
    }
  }

  private void checkClaim(Claim claim, Cell cell) throws LoweringRefusal {
    if ((cell.action() == 2) == (claim.holding() == 0)) {
      throw RoadWire.broken("claim holding");
    }
    if (claim.holding() == 3 && !AIR.equals(cell.target())) {
      throw RoadWire.broken("owed restoration");
    }
  }

  /// A taper can remove every column of a declared strip. Its name may survive without places. The
  /// worker checks the full declaration against the named type.
  private void slots() throws LoweringRefusal {
    int count = wire.count(6, Solved.MAX_ENTRIES);
    if (count < strips.size() || road.removed() && count != 0) {
      throw RoadWire.broken("slot count");
    }
    int previous = -1;
    int missing = strips.size();
    for (int i = 0; i < count; i++) {
      previous = wire.ordered(previous);
      Name name = wire.name();
      if (drives.containsKey(name.text())) {
        throw RoadWire.broken("slot strip");
      }
      if (strips.containsKey(name.text())) {
        missing--;
      }
      road.slots.add(new Slot(name, points(name)));
    }
    if (missing != 0) {
      throw RoadWire.broken("missing slot strip");
    }
  }

  private ArrayList<Point> points(Name name) throws LoweringRefusal {
    int count = wire.count(17, road.stations.size());
    if (count != 0 && !strips.containsKey(name.text())) {
      throw RoadWire.broken("slot point");
    }
    var points = new ArrayList<Point>();
    int previous = -1;
    for (int i = 0; i < count; i++) {
      int station = wire.word();
      Position at = wire.position();
      int facing = wire.choice(3);
      Column column = columns.get(plan(at));
      if (station <= previous
          || station >= road.stations.size()
          || column == null
          || !column.strip().equals(name)
          || !column.winner().equals(road.name())
          || at.y() <= column.at().y()
          || road.revision >= 9 && !finished(column, station, at)) {
        throw RoadWire.broken("slot point");
      }
      points.add(new Point(station, at, facing));
      previous = station;
    }
    return points;
  }

  /// A current place is directly above the last placement of the same winning column.
  private boolean finished(Column column, int station, Position at) {
    var below = cells.get(new Position(at.x(), at.y() - 1, at.z()));
    return (column.use() == 1 || column.use() == 2 && hasLanes)
        && column.station() == station
        && below != null
        && below.action() == 0
        && cells.get(at) == null;
  }
}
