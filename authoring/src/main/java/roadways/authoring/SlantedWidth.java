package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;
import urban_infrastructure.SteppedHeights;

/// On a slant or a selected leg, keep the original band and check each added column against the
/// nearest station of the written road.
final class SlantedWidth {
  record Cell(Position at, int station, long offset) {}

  private static final Comparator<Position> PLAN =
      Comparator.comparingLong(Position::z).thenComparingLong(Position::x);
  private static final Comparator<Cell> OUTERMOST =
      Comparator.comparingLong((Cell cell) -> -Math.abs(cell.offset()))
          .thenComparing(Cell::at, PLAN);

  private final RoadWidth profile;
  private final long radius;
  private final Path path;
  private final @Nullable WidthLeg leg;
  private final long dx;
  private final long dz;
  private final Map<Position, Cell> cells = new TreeMap<>(PLAN);
  private final Map<Position, Path.Cell> left;
  private final Map<Position, Path.Cell> right;
  private final Set<Position> added = new HashSet<>();
  private final List<Path.BandCell> paintBand;
  private final List<Position> leftWalk;
  private final List<Position> rightWalk;

  SlantedWidth(
      RoadLine line,
      RoadWidth profile,
      long width,
      List<Strip> through,
      List<Path.BandCell> base,
      int[] nearest,
      boolean painted) {
    this.profile = profile;
    radius = width / 2;
    path = line.line().path();

    var first = line.corners().get(profile.leg());
    var last = line.corners().get(profile.leg() + 1);
    dx = last.x() - first.x();
    dz = last.z() - first.z();

    for (int i = 0; i < base.size(); i++) {
      var cell = base.get(i);
      cells.put(cell.at(), new Cell(cell.at(), nearest[i], cell.across()));
    }
    leg = line.corners().size() == 2 ? null : new WidthLeg(line, profile, radius, cells);
    if (leg != null) {
      leg.checkRim(-radius, cells);
      leg.checkRim(radius, cells);
      left = Map.of();
      right = Map.of();
    } else {
      left = ordinaryRim(path, -radius);
      right = ordinaryRim(path, radius);
    }
    var extra = extend(line);
    if (painted) {
      // Preserve offset ownership before clipping, including the original through band.
      extra.addAll(base);
      paintBand = extra;
    } else {
      paintBand = List.of();
    }
    trimNotches();
    requireConnected(line);
    requireReach(line, through);
    leftWalk = leg == null ? List.of() : splicedRim(-radius);
    rightWalk = leg == null ? List.of() : splicedRim(radius);
  }

  private static Map<Position, Path.Cell> ordinaryRim(Path path, long offset) {
    var result = new HashMap<Position, Path.Cell>();
    for (var cell : path.cells(offset)) {
      result.put(cell.at(), cell);
    }
    return result;
  }

  /// Each offset is walked over the whole written leg. Clipping the leg itself would restart
  /// rounding at the cut and could change the through path and the cells on either side.
  private List<Path.BandCell> extend(RoadLine line) {
    long left = -radius;
    long right = radius;
    for (int i = 0; i < line.walk().size(); i++) {
      left = Math.min(left, -radius + profile.at(i));
      right = Math.max(right, radius + profile.at(i));
    }
    List<Path.BandCell> expanded;
    try {
      expanded = offsetPath().band(left, right);
    } catch (IllegalArgumentException unfit) {
      throw new Refusal(
          new StopSubject(line.road(), new Name("widen")),
          line.corners().getFirst(),
          "The slant cannot carry the wider band. " + unfit.getMessage() + ".");
    }

    var extra = new ArrayList<Path.BandCell>();
    for (var cell : expanded) {
      if (Math.abs(cell.across()) > radius && (leg != null || !cells.containsKey(cell.at()))) {
        extra.add(cell);
      }
    }
    int[] nearest =
        leg == null
            ? SteppedHeights.stationsOf(line.walk(), extra.stream().map(Path.BandCell::at).toList())
            : leg.stations(extra);
    var accepted = new ArrayList<Cell>();
    for (int i = 0; i < extra.size(); i++) {
      var cell = extra.get(i);
      int station = nearest[i];
      long offset = cell.across();
      if (station < profile.from()
          || station > profile.to()
          || Math.abs(offset) > radius + Long.signum(offset) * profile.at(station)) {
        continue;
      }
      var candidate = new Cell(cell.at(), station, offset);
      accepted.add(candidate);
    }
    if (leg != null) {
      leg.checkExtra(accepted, cells);
    }
    for (var cell : accepted) {
      cells.put(cell.at(), cell);
      added.add(cell.at());
    }

    return extra;
  }

  /// Only offsets beyond the ordinary deck use the isolated leg for their phase.
  Path offsetPath() {
    return leg == null ? path : leg.path();
  }

  List<Path.BandCell> paintBand() {
    return paintBand;
  }

  /// A walked offset can run backward in station order. A missing column with three covered faces
  /// would leave a notch. Give back the outermost projecting column, never a through column or a
  /// cell at a station outside the requested interval. Recheck any gap that the cut exposes.
  private void trimNotches() {
    var gaps = new ArrayDeque<Position>();
    for (var at : cells.keySet()) {
      if (added.contains(at)) {
        for (var side : RoadLanes.neighbors(at)) {
          if (!cells.containsKey(side)) {
            gaps.add(side);
          }
        }
      }
    }
    while (!gaps.isEmpty()) {
      var gap = gaps.remove();
      var sides = RoadLanes.neighbors(gap);
      if (sides.stream().filter(cells::containsKey).count() < 3) {
        continue;
      }
      var trim = sides.stream().filter(added::contains).map(cells::get).min(OUTERMOST);
      if (trim.isPresent()) {
        var at = trim.orElseThrow().at();
        added.remove(at);
        cells.remove(at);
        gaps.add(at);
      }
    }
  }

  /// A projecting cell must join the ordinary deck by faces, even on a short taper.
  private void requireConnected(RoadLine line) {
    var pending = new ArrayDeque<Position>();
    var reached = new HashSet<Position>();
    for (var at : line.walk()) {
      if (reached.add(at)) {
        pending.add(at);
      }
    }
    while (!pending.isEmpty()) {
      for (var side : RoadLanes.neighbors(pending.remove())) {
        if (cells.containsKey(side) && reached.add(side)) {
          pending.add(side);
        }
      }
    }
    for (var cell : cells.values()) {
      if (!reached.contains(cell.at())) {
        throw new Refusal(
            new StopSubject(line.road(), new Name("widen")),
            cell.at(),
            "The wider band loses face contact at station "
                + cell.station()
                + ". Lengthen the taper or reduce widen_by.");
      }
    }
  }

  /// A short stretch can have no cell at its peak after rounding and clipping. Each interval needs
  /// its own full reach, even if the next interval widens on the same side.
  private void requireReach(RoadLine line, List<Strip> through) {
    var peak = new HashSet<Integer>();
    var drive = new HashSet<Integer>();
    for (var cell : cells.values()) {
      if (profile.at(cell.station()) != 0
          && strip(cell, profile.section(through, cell.station()))
              .name()
              .equals(profile.auxiliaryName())) {
        drive.add(cell.station());
      }
      if (Math.abs(cell.offset()) == radius + profile.peak()) {
        peak.add(cell.station());
      }
    }
    boolean reached = false;
    boolean usable = false;
    for (int station = 1; station < line.walk().size(); station++) {
      if (profile.at(station) != 0) {
        reached |= peak.contains(station);
        usable |= drive.contains(station);
      } else {
        if (profile.at(station - 1) != 0 && !reached) {
          throw new Refusal(
              new StopSubject(line.road(), new Name("widen")),
              line.walk().get(station),
              "The wider stretch ending at station "
                  + station
                  + " cannot reach its full width. Lengthen the stretch or reduce widen_by.");
        }
        if (profile.at(station - 1) != 0 && !usable) {
          throw new Refusal(
              new StopSubject(line.road(), new Name("widen")),
              line.walk().get(station),
              "The wider stretch ending at station "
                  + station
                  + " leaves no auxiliary drive after placing the edge. Lengthen the stretch.");
        }
        reached = false;
        usable = false;
      }
    }
  }

  List<Cell> cells() {
    return List.copyOf(cells.values());
  }

  /// The signed normal of the written leg picks the outside faces, including a return between
  /// successive widths. The end caps are open, since their offsets terminate on the base band.
  List<Position> outside(Cell cell) {
    var at = cell.at();
    long side = Long.signum(cell.offset());
    var exposed = new ArrayList<Position>();
    for (var next : RoadLanes.neighbors(at)) {
      if (!cells.containsKey(next) && (side == 0 || side == direction(at, next))) {
        exposed.add(next);
      }
    }
    return exposed;
  }

  private long direction(Position at, Position next) {
    return Long.signum(dx * (next.z() - at.z()) - dz * (next.x() - at.x()));
  }

  List<Position> rim(long offset) {
    if (leg != null) {
      return offset < 0 ? leftWalk : rightWalk;
    }
    var rim = new ArrayList<Position>();
    for (var cell : cells.values()) {
      if (rim(cell, Long.signum(offset))) {
        rim.add(cell.at());
      }
    }
    return dz < 0 ? rim.reversed() : rim;
  }

  /// Replace only the moved part of the original walk. A bend may share rim cells with a different
  /// offset or pass, and its order and open ends belong to the entire written line.
  private List<Position> splicedRim(long offset) {
    long side = Long.signum(offset);
    var runs = new int[profile.to() + 1];
    var moved = replacements(side, runs);
    var result = new ArrayList<Position>();
    for (var ordinary : path.cells(offset)) {
      var cell = cells.get(ordinary.at());
      if (cell == null || !moves(cell, side)) {
        result.add(ordinary.at());
        continue;
      }
      var replacement = moved.remove(runs[cell.station()]);
      if (replacement != null) {
        if (replacement.isEmpty()) {
          throw Objects.requireNonNull(leg).conflict(ordinary.at());
        }
        result.addAll(dz < 0 || dz == 0 && dx < 0 ? replacement.reversed() : replacement);
      }
    }
    if (!moved.isEmpty()) {
      throw Objects.requireNonNull(leg).conflict(path.corners().getFirst());
    }
    return result;
  }

  /// Index each active station by the start of its run, so opposite sides and separated intervals
  /// keep their own original seams.
  private Map<Integer, List<Position>> replacements(long side, int[] runs) {
    var moved = new HashMap<Integer, List<Position>>();
    int start = 0;
    for (int station = profile.from() + 1; station < profile.to(); station++) {
      if (profile.at(station) * side > 0) {
        if (profile.at(station - 1) == 0) {
          start = station;
          moved.put(start, new ArrayList<>());
        }
        runs[station] = start;
      }
    }
    for (var cell : cells.values()) {
      if (moves(cell, side) && rim(cell, side)) {
        Objects.requireNonNull(moved.get(runs[cell.station()])).add(cell.at());
      }
    }
    return moved;
  }

  boolean moves(Cell cell, long side) {
    return profile.at(cell.station()) * side > 0;
  }

  /// The ordinary offset defines the terminal rim. A face on the open end of a slanted deck can
  /// point laterally even on a through drive, so the signed normal alone is insufficient.
  Path.@Nullable Cell ordinaryRim(Cell cell, long side) {
    return profile.at(cell.station()) * side <= 0 ? (side < 0 ? left : right).get(cell.at()) : null;
  }

  /// Include the inward corner between two exposed faces of a stepped rim. A buried offset behind a
  /// wider station has neither an exposed face nor a turn through its neighbors.
  boolean rim(Cell cell, long side) {
    if (profile.at(cell.station()) * side <= 0) {
      return ordinaryRim(cell, side) != null;
    }
    if (cell.offset() * side < radius) {
      return false;
    }
    for (var next : outside(cell)) {
      if (side == 0 || direction(cell.at(), next) == side) {
        return true;
      }
    }
    int turns = 0;
    for (var at : RoadLanes.neighbors(cell.at())) {
      var next = cells.get(at);
      if (next != null && next.offset() * side > 0 && !outside(next).isEmpty()) {
        turns++;
      }
    }
    return turns >= 2;
  }

  /// The nominal offset can be buried or a returned edge can lie one offset farther in. Preserve
  /// the through drives and take the actual outside edge wherever the taper returns.
  Strip strip(Cell cell, List<Strip> section) {
    var strip = RoadDeck.stripAt(section, cell.offset());
    if (profile.at(cell.station()) * cell.offset() <= 0 || outside(cell).isEmpty()) {
      return strip;
    }
    var edge = cell.offset() < 0 ? section.getFirst() : section.getLast();
    if (edge.use() == Use.EDGE && strip.name().equals(profile.auxiliaryName())) {
      return edge;
    }
    return strip;
  }
}
