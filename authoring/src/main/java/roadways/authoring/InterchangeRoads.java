package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;
import roadways.authoring.RoadDeck.Column;

/// A crossing for each pair of carriageways. Each bidirectional road supplies both directions. A
/// separate reverse carriageway is already written in the direction its traffic travels.
final class InterchangeRoads {
  private final List<RoadDeck> roads;
  private final List<Map<Position, Column>> footprints;
  private final List<Crossing> crossings = new ArrayList<>();
  private final int drive;

  private record Crossing(int first, int second, Column a, Column b) {}

  InterchangeRoads(List<RoadDeck> roads, TurnMove first, int drive, int clearance) {
    this.roads = List.copyOf(roads);
    this.drive = drive;
    if (roads.size() < 2 || roads.size() > 4) {
      throw first.stop("needs two to four main roads, got " + roads.size() + ".");
    }

    var names = new HashSet<Name>();
    for (var road : roads) {
      if (!names.add(road.name())) {
        throw first.stop("names road " + road.name().text() + " twice.");
      }
    }
    footprints = roads.stream().map(InterchangeRoads::footprint).toList();
    for (int i = 0; i < roads.size(); i += 2) {
      for (int j = 1; j < roads.size(); j += 2) {
        crossings.add(crossing(i, j, first, clearance));
      }
    }
    checkAt(first);
    for (int i = 2; i < roads.size(); i++) {
      checkReverse(i, first);
      checkCarriageways(i, first, clearance);
    }
  }

  List<RoadDeck> roads() {
    return roads;
  }

  int drive() {
    return drive;
  }

  Map<Position, Column> footprint(int index) {
    return footprints.get(index);
  }

  static Position plan(Position at) {
    return new Position(at.x(), 0, at.z());
  }

  static Map<Position, Column> footprint(RoadDeck deck) {
    var result = new HashMap<Position, Column>();
    for (var column : deck.columns()) {
      result.put(plan(column.at()), column);
    }
    return result;
  }

  /// Select the shared column nearest at. Use the station of each road at that column, including on
  /// bends. A divided crossing can have its reference point in the median.
  private Crossing crossing(int i, int j, TurnMove move, int clearance) {
    var a = roads.get(i);
    var b = roads.get(j);
    var other = footprints.get(j);
    Crossing nearest = null;
    double distance = Double.POSITIVE_INFINITY;
    for (Column one : a.columns()) {
      var two = other.get(plan(one.at()));
      if (two == null) {
        continue;
      }
      double d = TurnPoint.of(one.at()).minus(TurnPoint.of(move.at())).length();
      if (d < distance) {
        nearest = new Crossing(i, j, one, two);
        distance = d;
      }
      checkContact(move, one, two, clearance, a, b);
    }
    if (nearest == null) {
      throw move.stop(
          "needs a crossing of "
              + a.name().text()
              + " and "
              + b.name().text()
              + " at the chosen approaches.");
    }
    var first = TurnApproach.tangent(a, nearest.a.station());
    var second = TurnApproach.tangent(b, nearest.b.station());
    if (Math.abs(first.cross(second)) < 1e-6) {
      throw move.stop(
          "has an ambiguous crossing of "
              + a.name().text()
              + " and "
              + b.name().text()
              + ". Choose an at where the roads cross.");
    }
    return nearest;
  }

  /// A single pair must meet at the specified column. A point in a divided crossing belongs between
  /// the carriageways. Use the nearest of the actual intersections for its height.
  private void checkAt(TurnMove move) {
    var at = TurnPoint.of(move.at());
    Crossing nearest = crossings.getFirst();
    double distance = Double.POSITIVE_INFINITY;
    for (var pair : crossings) {
      double d = TurnPoint.of(pair.a.at()).minus(at).length();
      if (d < distance) {
        nearest = pair;
        distance = d;
      }
    }
    if (roads.size() > 2) {
      checkMedian(move);
    }
    if (roads.size() == 2 && distance > 0) {
      throw move.stop("needs at on both decks, " + Math.ceil(distance) + " blocks closer.");
    }
    long height = Math.min(nearest.a.at().y(), nearest.b.at().y());
    if (height != move.at().y()) {
      long missing = Math.abs(height - move.at().y());
      throw move.stop("needs at on the lower deck at " + height + ", " + missing + " blocks away.");
    }
  }

  /// On a divided road the reference may be off the decks. Bound it by the region between the
  /// paired intersections, including the full widths at their edges.
  private void checkMedian(TurnMove move) {
    var x = crossings.stream().mapToLong(pair -> pair.a.at().x()).summaryStatistics();
    var z = crossings.stream().mapToLong(pair -> pair.a.at().z()).summaryStatistics();
    long reach = roads.stream().mapToLong(RoadDeck::width).max().orElseThrow() / 2;
    long dx = Math.max(x.getMin() - move.at().x(), move.at().x() - x.getMax());
    long dz = Math.max(z.getMin() - move.at().z(), move.at().z() - z.getMax());
    long missing = Math.max(dx, dz) - reach;
    if (missing > 0) {
      throw move.stop("needs at within the divided crossing, " + missing + " blocks closer.");
    }
  }

  /// Each reverse road must run back alongside the matching forward road on its traffic side.
  private void checkReverse(int index, TurnMove move) {
    var forward = roads.get(index - 2);
    var reverse = roads.get(index);
    var one = crossings.getFirst();
    var two =
        crossings.stream()
            .filter(c -> c.first == index || c.second == index)
            .findFirst()
            .orElseThrow();
    int start = index == 2 ? one.a.station() : one.b.station();
    int end = index == 2 ? two.a.station() : two.b.station();
    var first = TurnApproach.tangent(forward, start);
    var second = TurnApproach.tangent(reverse, end);
    var span =
        TurnPoint.of(forward.stations().get(start))
            .minus(TurnPoint.of(reverse.stations().get(end)));
    if (first.dot(second) >= 0 || first.cross(span) * drive <= 0) {
      throw move.stop(
          "needs "
              + reverse.name().text()
              + " to run in reverse on the other side of "
              + forward.name().text()
              + ".");
    }
  }

  /// The opposing carriageways can meet away from the crossing or the ramp mouths. Check every
  /// contact once, even when neither direction of the reverse road has a move.
  private void checkCarriageways(int index, TurnMove move, int clearance) {
    var forward = roads.get(index - 2);
    var reverse = roads.get(index);
    for (var column : forward.columns()) {
      var peer = footprints.get(index).get(plan(column.at()));
      if (peer != null) {
        checkContact(move, column, peer, clearance, forward, reverse);
      }
    }
  }

  /// As for ordinary roads, a one-block step joins the decks. A passage needs the full space above
  /// the lower surface, including its step or raised strip.
  private void checkContact(
      TurnMove move, Column one, Column two, int clearance, RoadDeck a, RoadDeck b) {
    long low = Math.min(one.at().y(), two.at().y());
    long high = Math.max(one.at().y(), two.at().y());
    if (high - low <= 1) {
      return;
    }
    if (high - low == 2 && roads.size() > 2) {
      checkChain(move, one.at(), low, a, b);
    }
    TurnFit.clear(move, one, two, clearance, a.name(), b.name());
  }

  /// A two-block gap can pass at low clearance unless a third road joins both ends. Check only the
  /// column already shared by the outer pair, using the indexed decks.
  private void checkChain(TurnMove move, Position at, long low, RoadDeck a, RoadDeck b) {
    var key = plan(at);
    for (int i = 0; i < roads.size(); i++) {
      var middle = footprints.get(i).get(key);
      if (middle != null && middle.at().y() == low + 1) {
        throw move.stop(
            middle.at(),
            "would join "
                + a.name().text()
                + ", "
                + roads.get(i).name().text()
                + " and "
                + b.name().text()
                + " across two blocks of height. The joined decks must fit in one block. "
                + "Close the gap by 1 block or separate the roads.");
      }
    }
  }

  /// Use the same local chord as the approach walk. Resolve the traffic side before checking
  /// duplicates, since a directed row can select the same connection as a near row.
  List<TurnMove> resolve(List<TurnMove> moves, SavedTurns saved) {
    var result = new ArrayList<TurnMove>();
    for (var row : moves) {
      var arm = saved.arm(row);
      var move = row.near() ? near(row, saved, arm) : row;
      if (arm != null && !row.near()) {
        checkDirected(row, arm);
      }
      for (var prior : result) {
        if (prior.direction() == move.direction()) {
          throw move.stop(
              "duplicates the directed turn "
                  + prior.name().text()
                  + ". Choose a different departure or arrival.");
        }
      }
      result.add(move);
    }
    return result;
  }

  private TurnMove near(TurnMove row, SavedTurns saved, RoadPlan.@Nullable Arm arm) {
    var pair = crossings.getFirst();
    var first = TurnApproach.tangent(roads.getFirst(), pair.a.station());
    var second = TurnApproach.tangent(roads.getLast(), pair.b.station());
    var source = row.from() == 0 ? first : second;
    var target = row.from() == 0 ? second : first;
    int sourceOrder = order(source);
    int targetOrder = order(target);
    int departure = row.depart() ^ sourceOrder;
    if (arm != null) {
      departure = arm.source() ^ sourceOrder;
    } else {
      var line = saved.legacy(row);
      if (line != null) {
        departure = savedDeparture(row, line, source);
      }
    }

    int arrival = source.cross(target) * drive > 0 ? departure : 1 - departure;
    if (arm != null && (arrival ^ targetOrder) != arm.target()) {
      throw row.stop(
          "would change the saved arrival arm. Restore the crossing or use a new turn name.");
    }
    return row.directed(departure, arrival);
  }

  /// A directed row can reuse a near-side identity if its actual two travel directions agree.
  private void checkDirected(TurnMove row, RoadPlan.Arm arm) {
    if (roads.size() != 2
        || row.form() != TurnMove.Form.DIRECT
        || arm.from() != row.from()
        || physical(row, true) != arm.source()
        || physical(row, false) != arm.target()) {
      throw row.stop(
          "would change the saved near-side connection. Restore the previous row or choose a new turn name.");
    }
  }

  private int physical(TurnMove move, boolean start) {
    var ends = approaches(move);
    var end = start ? ends.getFirst() : ends.getLast();
    int direction = start ? move.depart() : move.arrive();
    return direction ^ order(TurnApproach.tangent(end.road(), end.crossing()));
  }

  /// Compare each fitted direction with the physical chord after checking legacy geometry.
  void remember(List<TurnMove> rows, List<TurnMove> moves, SavedTurns saved) {
    for (var row : rows) {
      if (row.near()) {
        var move = moves.get(row.index());
        int source = physical(move, true);
        int target = physical(move, false);
        saved.remember(row, source, target);
      }
    }
  }

  private static int order(TurnPoint chord) {
    return chord.x() < 0 || chord.x() == 0 && chord.z() < 0 ? 1 : 0;
  }

  /// A junction lead goes across the second road. Its first leg points at the destination, so a
  /// near-side departure follows the perpendicular before that turn.
  private int savedDeparture(TurnMove row, RoadPlan.Line line, TurnPoint source) {
    var corners = line.corners();
    var lead = TurnPoint.of(corners.get(1)).minus(TurnPoint.of(corners.getFirst())).unit();
    if (row.junction() && row.from() == 1) {
      lead = lead.right(-drive);
    }
    double direction = lead.dot(source);
    if (Math.abs(direction) <= Math.abs(lead.cross(source))) {
      throw row.stop(
          "cannot identify the saved departure. Give explicit directions or a new turn name.");
    }
    return direction > 0 ? 0 : 1;
  }

  /// Choose the two physical roads before walking either approach.
  List<TurnApproach> approaches(TurnMove move) {
    int source = index(move.from(), move.depart());
    int target = index(1 - move.from(), move.arrive());
    int first = move.from() == 0 ? source : target;
    int second = move.from() == 0 ? target : source;
    var pair =
        crossings.stream()
            .filter(c -> c.first == first && c.second == second)
            .findFirst()
            .orElseThrow();
    int from = move.from() == 0 ? pair.a.station() : pair.b.station();
    int to = move.from() == 0 ? pair.b.station() : pair.a.station();
    return List.of(
        approach(source, from, move.depart(), -1, move),
        approach(target, to, move.arrive(), 1, move));
  }

  private int index(int slot, int direction) {
    return direction == 1 && slot + 2 < roads.size() ? slot + 2 : slot;
  }

  private TurnApproach approach(int index, int station, int direction, int end, TurnMove move) {
    int travel = index < 2 && direction == 1 ? -1 : 1;
    return new TurnApproach(move, roads.get(index), index, station, travel, end, drive);
  }
}
