package roadways.authoring;

import earthworks.authoring.Line;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.SlantedWidth.Cell;
import urban_infrastructure.SteppedHeights;

/// Match an entire straight leg to its place in the written walk. Only a portion of the two walks
/// needs to agree, but the offset walks must start at the actual written corner.
final class WidthLeg {
  private final RoadLine line;
  private final RoadWidth profile;
  private final Path path;
  private final List<Position> walk;
  private final int shift;
  private final Map<Position, Cell> ordinary = new HashMap<>();

  WidthLeg(RoadLine line, RoadWidth profile, long radius, Map<Position, Cell> base) {
    this.line = line;
    this.profile = profile;
    int leg = profile.leg();
    path = Line.sharp(line.corners().subList(leg, leg + 2)).path();
    var local = path.cells(0);
    walk = local.stream().map(Path.Cell::at).toList();
    int first = Math.max(0, profile.from() - 2);
    int last = Math.min(line.walk().size() - 1, profile.to() + 2);
    int start = walk.indexOf(line.walk().get(first));
    shift = first - start;
    var global = line.line().stations();
    if (start < 0
        || last - shift >= local.size()
        || !global.subList(first, last + 1).equals(local.subList(start, last - shift + 1))) {
      throw conflict(line.walk().get(profile.from()));
    }

    long reach = radius + profile.peak();
    clearTurn(leg, line.walk().get(first), 1, reach);
    clearTurn(leg + 1, line.walk().get(last), -1, reach);
    clearReturns(first, last, reach);
    checkBand(base, radius, first, last);
  }

  /// A rounded cut can have a straight-looking first step. Leave the full tangent and enough room
  /// for the widest offset and its adjoining faces, including at a sharp corner.
  private void clearTurn(int corner, Position at, int direction, long reach) {
    var corners = line.corners();
    if (corner == 0 || corner == corners.size() - 1) {
      return;
    }
    var pivot = corners.get(corner);
    var next = corners.get(corner + direction);
    long dx = next.x() - pivot.x();
    long dz = next.z() - pivot.z();
    double length = Math.hypot(dx, dz);
    double along = ((at.x() - pivot.x()) * dx + (at.z() - pivot.z()) * dz) / length;
    double tangent = 0;
    if (RoadLine.turn(corners, corner)) {
      var previous = corners.get(corner - direction);
      long x = pivot.x() - previous.x();
      long z = pivot.z() - previous.z();
      double dot = x * dx + z * dz;
      tangent =
          line.radii().get(corner) * Math.abs(x * dz - z * dx) / (Math.hypot(x, z) * length + dot);
    }
    if (along <= tangent + reach + 2) {
      throw conflict(at);
    }
  }

  /// A second pass can share a nearest station even when it loses the tie. Keep the rest of the
  /// walk outside the reach of the selected stretch and its adjoining ordinary band.
  private void clearReturns(int first, int last, long reach) {
    var start = line.walk().get(first);
    var end = line.walk().get(last);
    long dx = end.x() - start.x();
    long dz = end.z() - start.z();
    double length = dx * dx + dz * dz;
    int before = line.cornerStations().get(profile.leg());
    int after = line.cornerStations().get(profile.leg() + 1);
    for (int i = 0; i < line.walk().size(); i++) {
      if (i >= before && i <= after) {
        continue;
      }
      var at = line.walk().get(i);
      long x = at.x() - start.x();
      long z = at.z() - start.z();
      double fraction = Math.clamp((x * dx + z * dz) / length, 0, 1);
      if (Math.hypot(x - fraction * dx, z - fraction * dz) <= 2 * reach + 4) {
        throw conflict(at);
      }
    }
  }

  /// Check both directions. An ordinary column missing from either band could leave a gap or change
  /// the strip that receives a returning edge.
  private void checkBand(Map<Position, Cell> base, long radius, int first, int last) {
    var band = path.band(-radius, radius);
    int[] nearest = stations(band);
    for (int i = 0; i < band.size(); i++) {
      var column = band.get(i);
      var cell = new Cell(column.at(), nearest[i], column.across());
      ordinary.put(cell.at(), cell);
      if (cell.station() >= first && cell.station() <= last && !cell.equals(base.get(cell.at()))) {
        throw conflict(cell.at());
      }
    }
    for (var cell : base.values()) {
      if (cell.station() >= first
          && cell.station() <= last
          && !cell.equals(ordinary.get(cell.at()))) {
        throw conflict(cell.at());
      }
    }
  }

  Path path() {
    return path;
  }

  /// Translate nearest stations on the whole leg to written road stations.
  int[] stations(List<Path.BandCell> band) {
    int[] nearest = SteppedHeights.stationsOf(walk, band.stream().map(Path.BandCell::at).toList());
    for (int i = 0; i < nearest.length; i++) {
      nearest[i] += shift;
    }
    return nearest;
  }

  /// An added column can touch only this leg. Never take a column from another pass or let a remote
  /// neighbor change the taper's exposure, height or connectivity.
  void checkExtra(List<Cell> accepted, Map<Position, Cell> base) {
    int[] global = SteppedHeights.stationsOf(line.walk(), accepted.stream().map(Cell::at).toList());
    for (int i = 0; i < accepted.size(); i++) {
      var cell = accepted.get(i);
      if (global[i] != cell.station() || base.containsKey(cell.at())) {
        throw conflict(cell.at());
      }
      for (var at : RoadLanes.neighbors(cell.at())) {
        if (!Objects.equals(ordinary.get(at), base.get(at))) {
          throw conflict(at);
        }
      }
    }
    ordinary.clear();
  }

  /// The through rim must continue through the entire interval in the original order and facing.
  void checkRim(long offset, Map<Position, Cell> base) {
    var local = slice(path.cells(offset), ordinary);
    var global = slice(line.line().path().cells(offset), base);
    if (!local.equals(global)) {
      throw conflict(line.walk().get(profile.from()));
    }
  }

  private List<Path.Cell> slice(List<Path.Cell> rim, Map<Position, Cell> band) {
    var result = new ArrayList<Path.Cell>();
    for (var cell : rim) {
      var column = band.get(cell.at());
      if (column != null
          && column.station() >= profile.from() - 2
          && column.station() <= profile.to() + 2) {
        result.add(cell);
      }
    }
    return result;
  }

  Refusal conflict(Position at) {
    return new Refusal(
        new StopSubject(line.road(), new Name("widen")),
        at,
        "Keep the wider stretch on one straight leg, clear of turns and other passes of the road.");
  }
}
