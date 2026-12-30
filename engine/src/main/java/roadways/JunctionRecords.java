package roadways;

import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.JunctionDetail.Column;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;
import urban_infrastructure.Solved;

/// Check the actual outline, every layer and the keeper's claims in the saved order.
final class JunctionRecords {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private final TreeMap<Position, Column> columns = new TreeMap<Position, Column>();
  private final TreeMap<Position, Cell> cells = new TreeMap<Position, Cell>();
  private final TreeMap<Position, Cell> extras = new TreeMap<Position, Cell>();
  private final RoadWire wire;
  private final JunctionDetail detail;

  JunctionRecords(RoadWire wire, JunctionDetail detail) {
    this.wire = wire;
    this.detail = detail;
  }

  void read() throws LoweringRefusal {
    columns();
    cells();
    claims();
    CoveredGround.verifyClaims(detail.claims, cells, wire);
    if (detail.version >= 2) {
      fittings();
    }
  }

  /// Positions normally sort by layer. AERJ orders by column first, then by height.
  private void ordered(@Nullable Position previous, Position at, String field)
      throws LoweringRefusal {
    if (previous != null && !before(previous, at)) {
      throw wire.invalid(field);
    }
  }

  private void columns() throws LoweringRefusal {
    int count = wire.count(detail.version >= 3 ? 29 : 28, Solved.MAX_BYTES / 28);
    if (detail.removed() != (count == 0)) {
      throw wire.invalid("column count");
    }

    Position previous = null;
    boolean center = false;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      ordered(previous, at, "column order");
      int road = wire.word();
      if (road < 0 || road >= detail.roads().size()) {
        throw wire.invalid("source road index");
      }
      var strip = wire.name();
      int use = wire.choice(2);
      int headroom = headroom(use);
      int top = wire.height();
      int ground = wire.height();
      boolean water = wire.choice(1) == 1;
      if (at.y() != detail.deckHeight() || at.y() <= Solved.MIN_HEIGHT || top < at.y()) {
        throw wire.invalid("deck height or top");
      }
      if (water || at.y() - ground > detail.maxFill() || ground - at.y() > detail.maxCut()) {
        throw wire.invalid("standing survey");
      }
      var column =
          new Column(at, detail.roads().get(road), strip, use, headroom, top, ground, water);
      detail.columns.add(column);
      columns.put(at, column);
      center |= at.equals(detail.center());
      previous = at;
    }
    if (!detail.removed() && !center) {
      throw wire.invalid("missing meeting center");
    }
  }

  /// The first two versions recorded strip use alone. Only the new answer distinguishes an opened
  /// walk or curb from a border that can carry a post.
  private int headroom(int use) throws LoweringRefusal {
    if (detail.version < 3) {
      return -1;
    }
    int value = wire.choice(2);
    if (use == 0 && value != 1 || use == 1 && value == 1) {
      throw wire.invalid("column headroom");
    }
    return value;
  }

  /// Placements consume the exact ordered layers of the outline. Clears and restorations can occur
  /// between columns or outside the current outline.
  private void cells() throws LoweringRefusal {
    int count = wire.count(27, Solved.MAX_BYTES / 27);
    Position previous = null;
    int index = 0;
    long y = detail.deckHeight();
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      ordered(previous, at, "cell order");
      int action = wire.choice(2);
      String role = action == 0 ? wire.name().text() : wire.role();
      var keys = new ArrayList<String>();
      var cell = new Cell(at, action, role, wire.state(), wire.state(keys));
      checkAction(cell);
      cells.put(at, cell);
      if (action == 0) {
        if (keys.size() > 0) {
          detail.properties.put(at, keys);
        }
        var base = columns.get(base(at));
        if (base != null && at.y() > base.top() && detail.version >= 2) {
          extras.put(at, cell);
          detail.cells.add(cell);
          previous = at;
          continue;
        }
        if (index >= detail.columns.size()) {
          throw wire.invalid("extra placement");
        }
        Column column = detail.columns.get(index);
        if (at.x() != column.at().x() || at.z() != column.at().z() || at.y() != y) {
          throw wire.invalid("placement layers");
        }
        if (y == column.top()) {
          index++;
          y = detail.deckHeight();
        } else {
          y++;
        }
      }
      detail.cells.add(cell);
      previous = at;
    }
    if (index != detail.columns.size()) {
      throw wire.invalid("missing placement");
    }
  }

  private Position base(Position at) {
    return new Position(at.x(), detail.deckHeight(), at.z());
  }

  /// A sparse part may overhang the deck. Its instance has one occupied origin on a non-lane
  /// column. Never interpret a gap as a placement or as a claim.
  private void fittings() throws LoweringRefusal {
    int count = wire.count(39, extras.size());
    if (count != extras.size()) {
      throw wire.invalid("fitting count");
    }
    Position previous = null;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      ordered(previous, at, "fitting order");
      Cell cell = extras.get(at);
      if (cell == null) {
        throw wire.invalid("fitting placement");
      }
      var fitting =
          new JunctionDetail.Fitting(
              wire.name(), wire.position(), wire.choice(3), wire.position(), new Name(cell.role()));
      if (!JunctionTurn.position(fitting).equals(at)) {
        throw wire.invalid("fitting offset");
      }
      var column = columns.get(base(at));
      if (column == null) {
        throw wire.invalid("fitting placement");
      }
      if ((column.use() == 0 || column.headroom() > 0)
          && at.y() <= column.top() + StrictMath.max(1, detail.clearance())) {
        throw wire.invalid("fitting in lane clearance");
      }
      column.formationTop = (int) at.y();
      detail.fittings.put(at, fitting);
      previous = at;
    }
    for (var fitting : detail.fittings.values()) {
      checkOrigin(fitting);
    }
  }

  private void checkOrigin(JunctionDetail.Fitting fitting) throws LoweringRefusal {
    var origin = fitting.origin();
    var root = detail.part(origin);
    var column = columns.get(base(origin));
    if (root == null
        || column == null
        || column.use() == 0
        || origin.y() != column.top() + 1
        || !root.origin().equals(origin)
        || !root.name().equals(fitting.name())
        || root.turn() != fitting.turn()) {
      throw wire.invalid("fitting origin");
    }
  }

  private void checkAction(Cell cell) throws LoweringRefusal {
    boolean air = cell.target().block().equals("minecraft:air");
    if (air && !AIR.equals(cell.target())) {
      throw wire.invalid("air state");
    }
    if (cell.action() == 0 && air) {
      throw wire.invalid("placement");
    }
    if (cell.action() == 1 && (!air || !cell.role().equals("clear"))) {
      throw wire.invalid("clear");
    }
    if (cell.action() == 2 && !cell.role().equals("restore")) {
      throw wire.invalid("restoration");
    }
  }

  /// Keepers may defer a return. A replacement can build over another keeper's original, but every
  /// restoration needs its own claim at the same elevation.
  private void claims() throws LoweringRefusal {
    int count = wire.count(19, Solved.MAX_BYTES / 19);
    Position previous = null;
    int index = 0;
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      ordered(previous, at, "claim order");
      int holding = wire.choice(3);
      if (holding == 2 || detail.removed() && holding == 0) {
        throw wire.invalid("claim holding");
      }
      var claim = new Claim(at, holding, wire.state());
      while (index < detail.cells.size() && before(detail.cells.get(index).at(), at)) {
        checkUnclaimed(detail.cells.get(index++));
      }
      if (index < detail.cells.size() && detail.cells.get(index).at().equals(at)) {
        checkClaim(claim, detail.cells.get(index++));
      }
      detail.claims.add(claim);
      previous = at;
    }
    while (index < detail.cells.size()) {
      checkUnclaimed(detail.cells.get(index++));
    }
  }

  private void checkUnclaimed(Cell cell) throws LoweringRefusal {
    if (cell.action() == 2) {
      throw wire.invalid("restoration without a keeper claim");
    }
  }

  private static boolean before(Position a, Position b) {
    if (a.x() != b.x()) {
      return a.x() < b.x();
    }
    if (a.z() != b.z()) {
      return a.z() < b.z();
    }
    return a.y() < b.y();
  }

  private void checkClaim(Claim claim, Cell cell) throws LoweringRefusal {
    if ((cell.action() == 2) == (claim.holding() == 0)) {
      throw wire.invalid("claim holding");
    }
    if (claim.holding() == 3 && !cell.target().block().equals("minecraft:air")) {
      throw wire.invalid("owed restoration");
    }
  }
}
