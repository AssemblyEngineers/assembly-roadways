package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import urban_infrastructure.Solved;

/// A route can directly name a road but cannot look up that road's type transitively. The saved
/// deck gives the actual columns and heights, including its taper and the layers that it won.
final class RouteEndpoints {
  record Deck(
      Name name,
      Map<Position, RoadDetail.Column> columns,
      Map<Position, RoadDetail.Cell> tops,
      Set<Position> rails,
      boolean hanging,
      boolean drives,
      boolean walks) {
    long top(Position key) {
      var cell = tops.get(key);
      return cell == null
          ? Objects.requireNonNull(columns.get(key)).at().y()
          : cell.at().y() + (rails.contains(key) ? 1 : 0);
    }
  }

  private final RouteRequest request;
  private final List<PlanWriter.Input> inputs = new ArrayList<>();
  private final TreeMap<String, Deck> roads = new TreeMap<>();
  private final Map<Position, List<RoadMeetings.Face>> faces = new TreeMap<>();
  private final RoadTapers tapers = new RoadTapers();

  RouteEndpoints(RouteRequest request, Problem problem) throws LoweringRefusal {
    this.request = request;
    read(problem, new Name("start_road"), 0);
    read(problem, new Name("end_road"), request.points.size() - 1);
    inputs.sort(java.util.Comparator.comparing(input -> input.name().text()));
  }

  /// A road named at both ends contributes one input digest and must meet both points.
  private void read(Problem problem, Name member, int index) throws LoweringRefusal {
    if (!request.route.has(member)) {
      return;
    }
    var name = request.route.element(member);
    var point = request.points.get(index);
    var road = problem.named(name);
    try {
      if (!roads.containsKey(name.text())) {
        roads.put(name.text(), deck(road));
        inputs.add(new PlanWriter.Input(name, request.route.digestOf(member)));
      }
    } catch (IllegalArgumentException | IllegalStateException | LoweringRefusal invalid) {
      throw request.fail(
          index,
          point,
          "solve the active road " + name.text() + " first and verify its saved deck");
    }
    var deck = roads.get(name.text());
    if (!deck.columns.containsKey(GroundWire.column(point))) {
      throw request.fail(index, point, "the point does not meet road " + name.text());
    }
  }

  private Deck deck(Element road) throws LoweringRefusal {
    var follows = new Name("follows");
    if (road.has(follows) && road.element(follows).equals(request.route.name())) {
      throw new IllegalArgumentException("A follower cannot be an input to its own route.");
    }
    var detail = RoadDetail.read(road.dataFile(RoadDetail.DETAIL));
    detail.requireCurrent(road);
    var host =
        RoadFiles.verifyHost(
            detail, road.dataFile(RoadDetail.SOLVED), road.dataFile(RoadDetail.FORMATION));
    if (detail.removed() || detail.clearance() != request.settings.clearance()) {
      throw new IllegalArgumentException("The named road needs a current deck.");
    }
    var columns = new TreeMap<Position, RoadDetail.Column>();
    var tops = new TreeMap<Position, RoadDetail.Cell>();
    var bodies = railBodies(host);
    for (var column : detail.columns()) {
      columns.put(GroundWire.column(column.at()), column);
    }
    for (var cell : detail.cells()) {
      if (cell.action() == 0 && !bodies.contains(cell.at())) {
        tops.merge(GroundWire.column(cell.at()), cell, (a, b) -> a.at().y() >= b.at().y() ? a : b);
      }
    }
    var continuation = new RouteContinuation(request, road, detail, columns);
    if (continuation.narrowerEnd()) {
      tapers.index(continuation.band());
    }
    boolean drives = detail.columns().stream().anyMatch(column -> column.use() == 0);
    boolean walks =
        detail.columns().stream().anyMatch(column -> column.use() == RoadDeck.Use.WALK.ordinal());
    boolean hanging = detail.stations().stream().anyMatch(station -> station.support() != 0);
    var rails = new HashSet<Position>();
    for (var body : bodies) {
      rails.add(GroundWire.column(body));
    }
    for (var entry : tops.entrySet()) {
      var key = entry.getKey();
      var face =
          new RoadMeetings.Face(
              Objects.requireNonNull(columns.get(key)).at().y(), entry.getValue().at().y());
      faces.computeIfAbsent(key, _ -> new ArrayList<>()).add(face);
    }
    return new Deck(road.name(), columns, tops, rails, hanging, drives, walks);
  }

  /// A kit can paint a wall on the deck. Only the host identifies separate railing bodies.
  private static Set<Position> railBodies(Solved host) {
    var bodies = new HashSet<Position>();
    for (var cell : host.cells()) {
      if (cell.part() != null && cell.part().role().spatialClass() == SpatialClass.BODY) {
        bodies.add(cell.at());
      }
    }
    return bodies;
  }

  Map<Position, List<RoadMeetings.Face>> faces() {
    return faces;
  }

  /// Use only the named continuations. Check the resulting deck against the saved meetings below.
  RoadDeck taper(RoadDeck deck) {
    return tapers.apply(deck);
  }

  void connections(RoadDeck deck, List<Integer> support, Set<Position> rails) {
    if (!roads.isEmpty()) {
      new RouteConnections(request, deck, roads, tapers.approaches(deck)).check(support, rails);
    }
  }

  List<PlanWriter.Input> inputs() {
    return inputs;
  }

  /// Check every shared column, including the outer edges of a slanted approach.
  @Nullable String conflict(RoadDeck.Column column, long proposedTop) {
    var at = column.at();
    var key = GroundWire.column(at);
    if (roads.size() == 2) {
      var reason = joinConflict(at, key);
      if (reason != null) {
        return reason;
      }
    }
    for (var deck : roads.values()) {
      var saved = deck.columns.get(key);
      if (saved == null) {
        continue;
      }
      var other = saved.at();
      long gap = Math.abs(at.y() - other.y());
      if (gap <= 1) {
        continue;
      }
      // Every base needs separation. Only the winning deck needs room for the finished layers.
      long top = at.y() < other.y() ? proposedTop : deck.top(key);
      long high = Math.max(at.y(), other.y());
      if (gap <= request.settings.clearance()
          || high - top <= request.settings.clearance()
              && !surrenderedToNamedRoad(deck, saved, key)) {
        long needed = top + request.settings.clearance() + 1;
        return "the deck lacks clearance at road "
            + deck.name.text()
            + ". The upper road needs a height of at least "
            + needed;
      }
    }
    return null;
  }

  /// A third road or junction is outside the route's inputs. Only omit a surface when the other
  /// named deck confirms that it won this column at joining height.
  private boolean surrenderedToNamedRoad(Deck deck, RoadDetail.Column saved, Position key) {
    var owner = roads.get(saved.winner().text());
    if (owner == null || owner == deck) {
      return false;
    }
    var winner = owner.columns.get(key);
    return winner != null
        && winner.winner().equals(owner.name)
        && Math.abs(winner.at().y() - saved.at().y()) <= 1;
  }

  /// With at most two named roads, only three distinct consecutive heights can form a join wider
  /// than one block. Include surrendered columns, as the follower groups all decks.
  private @Nullable String joinConflict(Position at, Position key) {
    var first = roads.firstEntry().getValue();
    var second = roads.lastEntry().getValue();
    var a = first.columns.get(key);
    var b = second.columns.get(key);
    if (a == null || b == null) {
      return null;
    }
    long firstY = a.at().y();
    long secondY = b.at().y();
    if (firstY == secondY || firstY == at.y() || secondY == at.y()) {
      return null;
    }
    long low = Math.min(at.y(), Math.min(firstY, secondY));
    long high = Math.max(at.y(), Math.max(firstY, secondY));
    if (high - low != 2) {
      return null;
    }
    return "the decks of route "
        + request.route.name().text()
        + " and roads "
        + first.name.text()
        + " and "
        + second.name.text()
        + " join across two blocks of height. Close the gap by 1 block or separate the roads";
  }
}
