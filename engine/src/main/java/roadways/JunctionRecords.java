package roadways;

import java.util.ArrayList;
import java.util.Map;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.JunctionDetail.Column;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;
import urban_infrastructure.Solved;

/// Check the actual outline, every layer and the keeper's claims in the saved order.
final class JunctionRecords {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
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
  }

  /// Positions normally sort by layer. AERJ orders by column first, then by height.
  private void ordered(Position previous, Position at, String field) throws LoweringRefusal {
    if (previous != null && !before(previous, at)) {
      throw wire.invalid(field);
    }
  }

  private void columns() throws LoweringRefusal {
    int count = wire.count(28, Solved.MAX_BYTES / 28);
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
      int top = wire.height();
      int ground = wire.height();
      boolean water = wire.choice(1) == 1;
      if (at.y() != detail.center().y() || at.y() <= Solved.MIN_HEIGHT || top < at.y()) {
        throw wire.invalid("deck height or top");
      }
      if (water || at.y() - ground > detail.maxFill() || ground - at.y() > detail.maxCut()) {
        throw wire.invalid("standing survey");
      }
      detail.columns.add(new Column(at, detail.roads().get(road), strip, use, top, ground, water));
      center |= at.equals(detail.center());
      previous = at;
    }
    if (!detail.removed() && !center) {
      throw wire.invalid("missing meeting center");
    }
  }

  /// Placements consume the exact ordered layers of the outline. Clears and restorations can occur
  /// between columns or outside the current outline.
  private void cells() throws LoweringRefusal {
    int count = wire.count(27, Solved.MAX_BYTES / 27);
    Position previous = null;
    int index = 0;
    long y = detail.removed() ? 0 : detail.center().y();
    for (int i = 0; i < count; i++) {
      Position at = wire.position();
      ordered(previous, at, "cell order");
      int action = wire.choice(2);
      String role = action == 0 ? wire.name().text() : wire.role();
      var keys = new ArrayList<String>();
      var cell = new Cell(at, action, role, wire.state(), wire.state(keys));
      checkAction(cell);
      if (action == 0) {
        if (keys.size() > 0) {
          detail.properties.put(at, keys);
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
          y = detail.center().y();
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
    if (claim.holding() == 1 && !claim.original().equals(cell.target())) {
      throw wire.invalid("restored original");
    }
    if (claim.holding() == 3 && !cell.target().block().equals("minecraft:air")) {
      throw wire.invalid("owed restoration");
    }
  }
}
