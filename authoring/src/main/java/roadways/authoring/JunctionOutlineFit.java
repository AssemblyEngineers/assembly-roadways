package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionOutlineMeeting.Approach;

/// Fit the smallest circular core. The radius decides station intervals, not a clipping mask on
/// their columns. A road's width still counts at each edge.
final class JunctionOutlineFit {
  private static final Comparator<Column> WINNER =
      Comparator.comparing((Column column) -> column.strip().use())
          .thenComparing(Column::road, JunctionOutline.RANK);

  private final JunctionStyle style;
  private final Name junction;
  private final JunctionOutlineMeeting meeting;
  private final Position center;
  private final Box site;
  private final JunctionLimit limit;
  private final Map<Position, List<Column>> decks;
  private final long corner;
  private final Map<Position, Column> winners;
  private final @Nullable Index index;
  private @Nullable JunctionRingLayout layout;

  JunctionOutlineFit(
      Name junction,
      JunctionOutlineMeeting meeting,
      long radius,
      Box site,
      JunctionLimit limit,
      JunctionStyle style) {
    this(junction, meeting, radius, site, limit, style, null);
  }

  JunctionOutlineFit(
      Name junction,
      JunctionOutlineMeeting meeting,
      long radius,
      Box site,
      JunctionLimit limit,
      JunctionStyle style,
      @Nullable Index index) {
    this.style = style;
    this.limit = limit;
    this.junction = junction;
    this.meeting = meeting;
    center = meeting.center();
    this.site = site;
    corner = radius;
    this.index = index;
    decks = index == null ? new LinkedHashMap<>() : index.decks;
    winners = index == null ? new HashMap<>() : index.winners;
    if (index == null) {
      collect(meeting, limit, decks, winners);
    }
  }

  /// Keep the common plan index and ordinary winners for trials at one deck height.
  static final class Index {
    private final long height;
    private final Map<Position, List<Column>> decks = new LinkedHashMap<>();
    private final Map<Position, Column> winners = new HashMap<>();
    private final Map<RoadDeck, Map<Integer, List<Integer>>> stations = new HashMap<>();
    private final List<Position> positions = new ArrayList<>();
    private final List<List<Column>> shared = new ArrayList<>();

    Index(JunctionOutlineMeeting meeting, JunctionLimit limit) {
      height = meeting.center().y();
      collect(meeting, limit, decks, winners);
      for (var entry : decks.entrySet()) {
        limit.poll();
        int order = positions.size();
        positions.add(entry.getKey());
        if (entry.getValue().size() > 1) {
          shared.add(entry.getValue());
        }
        for (var column : entry.getValue()) {
          stations
              .computeIfAbsent(column.road(), _ -> new HashMap<>())
              .computeIfAbsent(column.station(), _ -> new ArrayList<>())
              .add(order);
        }
      }
    }

    boolean atHeight(Position at) {
      return at.y() == height;
    }

    /// Keep the original election order, including positions first reached by another arm.
    private Iterable<Position> included(Map<RoadDeck, Interval> intervals, JunctionLimit limit) {
      var selected = new TreeMap<Integer, Position>();
      for (var interval : intervals.values()) {
        var bands = Objects.requireNonNull(stations.get(interval.road()));
        for (int station = interval.first(); station <= interval.last(); station++) {
          limit.poll();
          for (int order : bands.getOrDefault(station, List.of())) {
            selected.put(order, positions.get(order));
          }
        }
      }
      return selected.values();
    }
  }

  private static void collect(
      JunctionOutlineMeeting meeting,
      JunctionLimit limit,
      Map<Position, List<Column>> decks,
      Map<Position, Column> winners) {
    var center = meeting.center();
    for (var approach : meeting.approaches()) {
      RoadDeck road = approach.road().deck();
      for (var source : road.columns()) {
        limit.poll();
        var column = Column.from(road, source);
        Position at = new Position(source.at().x(), center.y(), source.at().z());
        decks.computeIfAbsent(at, _ -> new ArrayList<>()).add(column);
        if (source.at().y() == center.y()) {
          winners.merge(at, column, (a, b) -> WINNER.compare(a, b) <= 0 ? a : b);
        }
      }
    }
  }

  /// The station edge and the gap directions must be recalculated whenever the core grows.
  JunctionOutline lay() {
    var ring = style.ring();
    if (ring == null) {
      return fit(0);
    }
    checkSplitter(ring);
    String failure = null;
    for (long trial = ring.radius(); ; trial++) {
      limit.poll();
      // Beyond outer lane radius five, a one-block annulus always has a gap between
      // adjacent rows. Stop the search there even if a smaller trial failed at a mouth.
      if (!ring.square() && ring.laneWidth() == 1 && trial > 3) {
        throw JunctionOutline.stop(
            junction,
            center,
            "A one-block round lane cannot connect by faces at this radius. Increase its width.");
      }
      try {
        var candidate = ring.withRadius(trial);
        layout = new JunctionRingLayout(candidate, meeting, style.driveOn(), site, limit);
        var outline = fit(candidate.outerRadius());
        if (trial == ring.radius()) {
          return outline;
        }
        checkRecommendation(outline);
      } catch (JunctionRingLayout.NoFit blocked) {
        if (failure == null) {
          failure = blocked.getMessage();
        }
        continue;
      }
      throw JunctionOutline.stop(
          junction, center, failure + " The least fitting ring radius is " + trial + " blocks.");
    }
  }

  /// The arm extensions must retain every original station band. In particular, a slant can place
  /// an exterior offset in the ring even when the station itself is outside the core.
  private void checkRecommendation(JunctionOutline outline) {
    for (var arm : outline.arms()) {
      if (arm.extent() == 0) {
        continue;
      }
      for (var column : arm.road().columns()) {
        limit.poll();
        int back = (column.station() - arm.edge()) * arm.direction();
        if (back > 0 && back <= arm.extent() && !outline.retains(arm.road(), column)) {
          throw new JunctionRingLayout.NoFit(
              "The ring cuts into the extension of road "
                  + arm.road().name().text()
                  + " at "
                  + RoadDeck.Refusal.coordinates(column.at())
                  + ".");
        }
      }
    }
    if (style.hasParts()) {
      JunctionFittings.checkTrial(outline, limit, site);
    }
  }

  /// Even allowing either arm direction, there must be a drive offset beyond the splitter. Use the
  /// actual walked bands so a tapered section cannot hide a wider approach.
  private void checkSplitter(JunctionRing ring) {
    if (ring.splitter() == 0) {
      return;
    }
    for (var approach : meeting.approaches()) {
      var road = approach.road().deck();
      long first = 0;
      long last = 0;
      for (var column : road.columns()) {
        limit.poll();
        if (column.strip().use() == RoadDeck.Use.DRIVE) {
          first = Math.min(first, column.offset());
          last = Math.max(last, column.offset());
        }
      }
      long shortSide = (ring.splitter() - 1) / 2;
      if (-first <= shortSide
          || last <= shortSide
          || Math.max(-first, last) <= ring.splitter() / 2) {
        throw fail(road, center, "has no room for lanes beside the splitter");
      }
    }
  }

  private JunctionOutline fit(long outerRadius) {
    var extensions = new JunctionExtensions(style, meeting, limit);
    long radius = Math.max(outerRadius, extensions.initialRadius());
    JunctionCorner rounding = null;
    int armCount = 0;
    while (true) {
      limit.poll();
      var intervals = new LinkedHashMap<RoadDeck, Interval>();
      var arms = new ArrayList<Arm>();
      for (var approach : meeting.approaches()) {
        var interval = interval(approach, radius);
        intervals.put(approach.road().deck(), interval);
        arms.addAll(extensions.arms(interval, approach.road().travel()));
      }
      arms.sort(this::compare);
      // Establish that the arms fit before constructing a potentially large corner.
      if (rounding == null || layout != null && arms.size() != armCount) {
        if (layout != null) {
          layout.open(arms);
          armCount = arms.size();
        }
        rounding = new JunctionCorner(meeting, corner, winners, limit, layout);
      }
      long trial = radius;
      var changes =
          joinsFit(intervals) ? rounding.changes(arms, at -> fits(at, trial, intervals)) : null;
      var shared = index == null ? decks.values() : index.shared;
      if (changes != null && coversRing(intervals) && extensions.extend(arms, intervals, shared)) {
        boolean recommending = style.ring() != null && outerRadius > style.ring().outerRadius();
        var surface = surface(intervals, changes, arms, recommending);
        if (surface == null) {
          radius++;
          continue;
        }
        var outline = new JunctionOutline(junction, center, radius, arms, surface, style);
        new JunctionOutlineConnection(junction, meeting, intervals, outline, limit).check();
        return outline;
      }
      radius++;
    }
  }

  /// On a slant a station just outside the core can still own a column inside the ring.
  private boolean coversRing(Map<RoadDeck, Interval> intervals) {
    if (layout != null) {
      for (var at : layout.bands().keySet()) {
        limit.poll();
        if (!included(at, intervals)) {
          return false;
        }
        if (layout.hasSplitter() && layout.mouth(at) != null) {
          for (var side : JunctionOutline.sides(at)) {
            if (!included(side, intervals)) {
              return false;
            }
          }
        }
      }
    }
    return true;
  }

  /// An interval may have one continuation at a road end. A second visit to the core would give the
  /// same road another, ambiguous interval.
  private Interval interval(Approach approach, long radius) {
    RoadDeck road = approach.road().deck();
    List<Position> stations = road.stations();
    int first = approach.anchor();
    int last = first;
    while (first > 0 && inside(stations.get(first - 1), radius)) {
      limit.poll();
      first--;
    }
    while (last + 1 < stations.size() && inside(stations.get(last + 1), radius)) {
      limit.poll();
      last++;
    }
    if (first > approach.first() || last < approach.last()) {
      throw fail(road, center, "leaves the core between its meeting stations");
    }
    if (first == 0 && last == stations.size() - 1
        || meeting.approaches().size() == 1 && (first == 0 || last == stations.size() - 1)) {
      throw fail(road, center, "ends before there is room for the junction's arms");
    }

    var interval = new Interval(road, first, last);
    checkStations(interval, radius);
    return interval;
  }

  /// A second visit cannot be merged with the selected interval. Every station in the selected
  /// interval supplies the same deck height, even when its outer strips rise.
  private void checkStations(Interval interval, long radius) {
    var road = interval.road();
    var stations = road.stations();
    for (int i = 0; i < stations.size(); i++) {
      limit.poll();
      Position at = stations.get(i);
      if (!interval.contains(i)) {
        if (inside(at, radius)) {
          throw fail(road, at, "returns into the core on a separate interval");
        }
      } else if (at.y() != center.y()) {
        throw fail(road, at, "must be level with at throughout the outline");
      }
    }
  }

  private RoadDeck.Refusal fail(RoadDeck road, Position at, String reason) {
    return JunctionOutline.stop(
        junction,
        at,
        "Road "
            + road.name().text()
            + " "
            + reason
            + " at "
            + RoadDeck.Refusal.coordinates(at)
            + " for junction "
            + junction.text()
            + ".");
  }

  private boolean inside(Position at, long radius) {
    var ring = style.ring();
    long distance = ring == null ? JunctionOutline.distance(center, at) : ring.distance(center, at);
    return distance <= radius * radius;
  }

  record Interval(RoadDeck road, int first, int last) {
    boolean contains(int station) {
      return station >= first && station <= last;
    }

    List<Arm> arms() {
      var result = new ArrayList<Arm>();
      if (first > 0) {
        result.add(new Arm(road, first, -1));
      }
      if (last + 1 < road.stations().size()) {
        result.add(new Arm(road, last, 1));
      }
      return result;
    }

    boolean edge(int station) {
      return station == first && first > 0 || station == last && last + 1 < road.stations().size();
    }
  }

  private int compare(Arm a, Arm b) {
    int order = direction(center, a.outside(), b.outside());
    if (order == 0) {
      order = JunctionOutline.ROADS.compare(a.road(), b.road());
    }
    return order != 0 ? order : Integer.compare(a.station(1), b.station(1));
  }

  /// Clockwise from north. The north ray starts the first half-plane and south the second.
  static int direction(Position center, Position a, Position b) {
    long ax = a.x() - center.x();
    long az = a.z() - center.z();
    long bx = b.x() - center.x();
    long bz = b.z() - center.z();
    int first = ax > 0 || ax == 0 && az < 0 ? 0 : 1;
    int second = bx > 0 || bx == 0 && bz < 0 ? 0 : 1;
    if (first != second) {
      return Integer.compare(first, second);
    }
    return Long.compare(az * bx, ax * bz);
  }

  /// The selected contact already contains all shared decks and their side contacts. A rounded
  /// change must fit with every deck it touches and leave the mouths free.
  private boolean joinsFit(Map<RoadDeck, Interval> intervals) {
    for (var at : meeting.contact()) {
      limit.poll();
      if (layout != null && layout.bands().containsKey(at)) {
        continue;
      }
      if (decks.getOrDefault(at, List.of()).size() > 1 && !free(at, intervals)) {
        return false;
      }
    }
    return true;
  }

  /// A trial can have a different set of bordering arms from the final fit. Stop gathering its
  /// changes as soon as one misses the core. Do not charge an oversized trial to the final answer.
  private boolean fits(Position at, long radius, Map<RoadDeck, Interval> intervals) {
    if (!JunctionOutline.inside(site, at)) {
      throw JunctionOutline.stop(
          junction,
          at,
          "A rounded corner leaves the assembly at " + RoadDeck.Refusal.coordinates(at) + ".");
    }
    if (!inside(at, radius) || !free(at, intervals)) {
      return false;
    }
    for (var side : JunctionOutline.sides(at)) {
      if (!included(side, intervals)) {
        return false;
      }
    }
    return true;
  }

  private boolean free(Position at, Map<RoadDeck, Interval> intervals) {
    for (var column : decks.getOrDefault(at, List.of())) {
      var interval = Objects.requireNonNull(intervals.get(column.road()));
      if (!interval.contains(column.station()) || interval.edge(column.station())) {
        return false;
      }
    }
    return true;
  }

  private boolean included(Position at, Map<RoadDeck, Interval> intervals) {
    for (var column : decks.getOrDefault(at, List.of())) {
      if (!Objects.requireNonNull(intervals.get(column.road())).contains(column.station())) {
        return false;
      }
    }
    return true;
  }

  /// Elect the ordinary winner at each included column, then overlay only the rounded changes. A
  /// full station band may reach beyond the circle.
  private @Nullable Map<Position, Column> surface(
      Map<RoadDeck, Interval> intervals,
      Map<Position, Column> changes,
      List<Arm> arms,
      boolean recommending) {
    var surface = new LinkedHashMap<Position, Column>();
    if (layout != null) {
      surface.putAll(layout.bands());
    }
    surface.putAll(changes);
    limit.columns(surface.size());
    var positions = index == null ? decks.keySet() : index.included(intervals, limit);
    for (var at : positions) {
      limit.poll();
      var candidates = Objects.requireNonNull(decks.get(at));
      if (candidates.stream()
          .noneMatch(c -> Objects.requireNonNull(intervals.get(c.road())).contains(c.station()))) {
        continue;
      }
      for (var column : candidates) {
        if (column.at().y() != center.y()) {
          throw fail(column.road(), column.at(), "must be level with at throughout the outline");
        }
        if (!Objects.requireNonNull(intervals.get(column.road())).contains(column.station())) {
          throw fail(column.road(), column.at(), "crosses the outline again beyond an arm");
        }
      }
      if (!surface.containsKey(at)) {
        limit.columns(surface.size() + 1);
        surface.put(at, candidates.stream().min(WINNER).orElseThrow());
      }
    }
    if (!new JunctionMarks(style, meeting, limit, recommending).paint(arms, surface)) {
      return null;
    }
    gradeCrossings(surface);
    checkSurface(surface);
    if (layout != null) {
      layout.check(arms, surface);
    }
    limit.layers(surface.values());
    return surface;
  }

  /// A crossing that ends at a climb can swallow the low tread of the road. Work inward from the
  /// first higher walk, with no more than half a block between consecutive cells.
  private void gradeCrossings(Map<Position, Column> surface) {
    for (var column : surface.values()) {
      if (!column.opened()
          || column.height().numerator() != 0
          || column.strip().use() != RoadDeck.Use.WALK) {
        continue;
      }
      limit.poll();
      for (var side : JunctionOutline.sides(column.at())) {
        if (surface.containsKey(side)) {
          continue;
        }
        for (var outside : decks.getOrDefault(side, List.of())) {
          if (column.road() != outside.road()) {
            continue;
          }
          int treads = SurfaceHeight.crossingTreads(column, outside.at(), outside.strip());
          var at = column.at();
          var previous = side;
          for (int height = treads; height > 0; height--) {
            var cell = surface.get(at);
            if (cell == null
                || cell.height().numerator() != 0
                || !SurfaceHeight.sameCrossing(column, cell)) {
              throw fail(
                  column.road(),
                  column.at(),
                  "needs "
                      + treads
                      + " open walk cells for half-block treads before the climb. Move the grade beyond the crossing");
            }
            surface.put(at, cell.marked(SurfaceHeight.halfSteps(height), cell.paint()));
            var next = SurfaceHeight.inward(at, previous);
            previous = at;
            at = next;
          }
        }
      }
    }
  }

  /// A rounded strip can borrow a raise from a different road. Check the resulting surface and
  /// place the low side of a drive step against its actual neighbors.
  private void checkSurface(Map<Position, Column> surface) {
    for (var column : surface.values()) {
      limit.poll();
      Position at = column.at();
      if (column.rise() > site.max().y() - at.y()) {
        throw fail(column.road(), at, "raises a strip outside the assembly");
      }
      checkStep(column, surface);
      if (layout != null
          && layout.lane(at)
          && Objects.requireNonNull(surface.get(at)).top() != center.y()) {
        throw JunctionOutline.stop(
            junction,
            at,
            "The circulating lane must stay flush at " + RoadDeck.Refusal.coordinates(at) + ".");
      }
      if (Objects.requireNonNull(surface.get(at)).top() > site.max().y()) {
        throw fail(column.road(), at, "raises a step outside the assembly");
      }
    }
  }

  private void checkStep(Column column, Map<Position, Column> surface) {
    Position at = column.at();
    long up = column.rise();
    for (var side : JunctionOutline.sides(at)) {
      var other = surface.get(side);
      if (other == null && column.original().isPresent()) {
        approachStep(column, side, surface);
      } else if (other != null && needsWalkStep(column, other)) {
        surface.put(at, column.withStep(new Position(at.x(), at.y() + up + 1, at.z())));
      } else if (other != null
          && column.strip().use() == RoadDeck.Use.DRIVE
          && other.strip().use() == RoadDeck.Use.DRIVE) {
        int rise = SurfaceHeight.steps(column.height(), other.height(), 0);
        if (rise > 1) {
          throw fail(column.road(), at, "makes a lane step of more than one block");
        }
        // A one-block rise on the approach is within the travel limit. The circulation stays
        // level, including where it meets a raised approach.
        if (rise == 1 && (layout == null || !layout.lane(at))) {
          surface.put(at, column.withStep(new Position(at.x(), at.y() + up + 1, at.z())));
        }
      }
    }
  }

  /// A mark may open a full-height walk onto a flat crossing. Leave an already passable lip alone.
  private static boolean needsWalkStep(Column column, Column other) {
    return column.strip().use() == RoadDeck.Use.WALK
        && other.strip().use() == RoadDeck.Use.WALK
        && column.height().denominator() == 1
        && (column.opened() || other.opened())
        && SurfaceHeight.needsStep(column.height(), other.height());
  }

  /// A slant can put the first outside face several stations past the arm edge. Use the actual
  /// neighbor on this road, including the walk beyond an opened crossing.
  private void approachStep(Column column, Position side, Map<Position, Column> surface) {
    for (var outside : decks.getOrDefault(side, List.of())) {
      limit.poll();
      if (outside.road() != column.road()) {
        continue;
      }
      long delta = outside.at().y() - column.at().y();
      if (column.opened()
          && column.strip().use() == RoadDeck.Use.WALK
          && SurfaceHeight.checkWalkApproach(outside.strip(), delta)) {
        int rise = SurfaceHeight.steps(column.height(), outside.height(), delta);
        if (rise > 1) {
          throw fail(
              column.road(),
              column.at(),
              "makes a walk step of more than one block at the approach");
        }
        delta = column.height().denominator() == 1 ? rise : 0;
      } else if (column.strip().use() == RoadDeck.Use.DRIVE
          && outside.strip().use() == RoadDeck.Use.DRIVE) {
        delta += outside.rise() - column.rise();
      }
      if (Math.abs(delta) > 1) {
        throw fail(
            column.road(), column.at(), "makes a step of more than one block at the approach");
      }
      if (SurfaceHeight.needsApproachStep(outside.strip(), -delta)
          && outside.original().orElseThrow().step().isEmpty()) {
        throw fail(column.road(), outside.at(), "needs a low step outside the junction");
      }
      if (SurfaceHeight.needsApproachStep(column.strip(), delta)) {
        var at = column.at();
        surface.put(at, column.withStep(new Position(at.x(), at.y() + column.rise() + 1, at.z())));
      }
    }
  }
}
