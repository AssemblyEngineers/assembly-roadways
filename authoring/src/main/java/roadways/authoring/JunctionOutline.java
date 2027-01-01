package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;

/// The common member-only answer for a junction and its roads. Columns are in plan order, smaller z
/// then smaller x. The roads still have their original stations and offsets.
final class JunctionOutline {
  static final Comparator<Position> PLAN =
      Comparator.comparingLong(Position::z).thenComparingLong(Position::x);
  static final Comparator<RoadDeck> ROADS = Comparator.comparing(road -> road.name().text());
  static final Comparator<RoadDeck> RANK =
      Comparator.comparingLong(RoadDeck::rank).reversed().thenComparing(ROADS);
  private static final Name AT = new Name("at");
  private static final Name MEMBERS = new Name("roads");

  /// Edge is the last station inside the core. Positive direction follows the written line.
  record Arm(RoadDeck road, int edge, int direction, int extent) {
    Arm(RoadDeck road, int edge, int direction) {
      this(road, edge, direction, 0);
    }

    int last() {
      return station(extent);
    }

    Position exit() {
      return road.stations().get(station(extent + 1));
    }

    int station(int back) {
      return Math.addExact(edge, Math.multiplyExact(direction, back));
    }

    Position outside() {
      return road.stations().get(station(1));
    }
  }

  /// The strip and station that supply the surface. On a rounded column the offset is the facing
  /// edge of the source strip. Only an unchanged road column carries its original.
  record Column(
      Position at,
      RoadDeck road,
      int station,
      long offset,
      Strip strip,
      Optional<RoadDeck.Column> original,
      Optional<Position> step,
      Rational height,
      Optional<Name> paint,
      boolean opened)
      implements StandingColumn {
    Column(
        Position at,
        RoadDeck road,
        int station,
        long offset,
        Strip strip,
        Optional<RoadDeck.Column> original,
        Optional<Position> step) {
      this(
          at,
          road,
          station,
          offset,
          strip,
          original,
          step,
          strip.actual(),
          Optional.empty(),
          false);
    }

    long rise() {
      return height.ceil();
    }

    Column marked(long height, Optional<Name> role) {
      return marked(new Rational(height, 1), role);
    }

    Column marked(Rational height, Optional<Name> role) {
      return new Column(
          at,
          road,
          station,
          offset,
          strip,
          original,
          Optional.empty(),
          height,
          role,
          strip.use() != RoadDeck.Use.DRIVE);
    }

    /// Keep the source as evidence. Its old step may depend on a strip that a mark will open.
    static Column from(RoadDeck road, RoadDeck.Column column) {
      return new Column(
          column.at(),
          road,
          column.station(),
          column.offset(),
          column.strip(),
          Optional.of(column),
          Optional.empty());
    }

    Column withStep(Position position) {
      return new Column(
          at, road, station, offset, strip, original, Optional.of(position), height, paint, opened);
    }

    @Override
    public long top() {
      return step.map(Position::y).orElseGet(() -> Math.addExact(at.y(), rise()));
    }
  }

  private final JunctionStyle style;
  private final Name name;
  private final Position center;
  private final long radius;
  private final List<Arm> arms;
  private final List<Column> columns;
  private final Map<Position, Column> byPosition;

  JunctionOutline(
      Name name, Position center, long radius, List<Arm> arms, Map<Position, Column> surface) {
    this(name, center, radius, arms, surface, JunctionStyle.EMPTY);
  }

  JunctionOutline(
      Name name,
      Position center,
      long radius,
      List<Arm> arms,
      Map<Position, Column> surface,
      JunctionStyle style) {
    this.style = style;
    this.name = name;
    this.center = center;
    this.radius = radius;
    this.arms = List.copyOf(arms);
    columns = surface.values().stream().sorted(Comparator.comparing(Column::at, PLAN)).toList();
    byPosition = new HashMap<>(surface);
  }

  /// Use all active decks after tapering, before electing ordinary road winners. A missing
  /// reference, including a removed or wrong-kind road, is absent from the active decks.
  static JunctionOutline lay(
      Name junction,
      Position at,
      List<Name> roads,
      long corner,
      List<RoadDeck> active,
      Box site,
      int clearance) {
    return lay(junction, at, roads, corner, active, site, clearance, () -> false);
  }

  static JunctionOutline lay(
      Name junction,
      Position at,
      List<Name> roads,
      long corner,
      List<RoadDeck> active,
      Box site,
      int clearance,
      BooleanSupplier cancelled) {
    return lay(
        junction, at, roads, corner, active, site, clearance, JunctionStyle.EMPTY, cancelled);
  }

  /// Fit the core and its extensions using the same member values on every participant.
  static JunctionOutline lay(
      Name junction,
      Position at,
      List<Name> roads,
      long corner,
      List<RoadDeck> active,
      Box site,
      int clearance,
      JunctionStyle style,
      BooleanSupplier cancelled) {
    return lay(junction, at, roads, corner, active, Map.of(), site, clearance, style, cancelled);
  }

  /// Keep rejected decks out of the election. Only a junction naming one needs its original stop.
  static JunctionOutline lay(
      Name junction,
      Position at,
      List<Name> roads,
      long corner,
      List<RoadDeck> active,
      Map<Name, Refusal> failures,
      Box site,
      int clearance,
      JunctionStyle style,
      BooleanSupplier cancelled) {
    var spec = new JunctionSpec(junction, at, roads, corner, style);
    var outline =
        design(
            spec,
            active,
            failures,
            site,
            cancelled,
            trial ->
                trial.checkNeighbors(
                    active,
                    roads,
                    clearance,
                    new JunctionLimit(junction, trial.center(), cancelled),
                    null));
    outline.checkNeighbors(
        active, roads, clearance, new JunctionLimit(junction, at, cancelled), null);
    return outline;
  }

  /// The outline depends on named arms alone. A fetched outline can supply a winning face without
  /// bringing every conflict along its other edges into the current solve.
  static JunctionOutline design(
      JunctionSpec spec,
      List<RoadDeck> active,
      Map<Name, Refusal> failures,
      Box site,
      BooleanSupplier cancelled) {
    return design(
        spec,
        active,
        failures,
        site,
        cancelled,
        trial ->
            trial.checkNeighbors(
                active,
                spec.roads(),
                0,
                new JunctionLimit(spec.name(), trial.center(), cancelled),
                null));
  }

  static JunctionOutline design(
      JunctionSpec spec,
      List<RoadDeck> active,
      Map<Name, Refusal> failures,
      Box site,
      BooleanSupplier cancelled,
      Consumer<JunctionOutline> check) {
    try {
      return fit(spec, active, failures, site, cancelled);
    } catch (JunctionMarks.Unreadable blocked) {
      throw JunctionMarkPlaces.refusal(spec, blocked, active, site, cancelled, check);
    }
  }

  static JunctionOutline fit(
      JunctionSpec spec, List<RoadDeck> active, Box site, BooleanSupplier cancelled) {
    return fit(spec, active, Map.of(), site, cancelled);
  }

  private static JunctionOutline fit(
      JunctionSpec spec,
      List<RoadDeck> active,
      Map<Name, Refusal> failures,
      Box site,
      BooleanSupplier cancelled) {
    var junction = spec.name();
    var at = spec.at();
    var corner = spec.corner();
    var roads = spec.roads();
    var style = spec.style();
    var limit = new JunctionLimit(junction, at, cancelled);
    limit.poll();
    if (!inside(site, at) || !inRange(at.x()) || !inRange(at.z())) {
      throw stop(
          junction, at, "The meeting point at is outside the assembly or the coordinate range.");
    }
    if (corner < 0 || corner > RoadLine.MAX_RADIUS) {
      throw stop(junction, at, "Set corner from 0 to " + RoadLine.MAX_RADIUS + " blocks.");
    }
    var named = members(junction, at, roads, active, failures);
    var ring = style.ring();
    if (ring != null
        && (named.size() < 2
            || named.stream().anyMatch(road -> road.travel() != RoadDeck.Use.DRIVE))) {
      throw new Refusal(
          new StopSubject(junction, MEMBERS),
          at,
          "A ring needs more than one road and drive strips on every arm.");
    }
    var meeting = JunctionOutlineMeeting.find(junction, at, named, corner, limit, ring);
    return new JunctionOutlineFit(junction, meeting, corner, site, limit, style).lay();
  }

  private static boolean inRange(long value) {
    return value >= -RoadLine.MAX_RADIUS && value <= RoadLine.MAX_RADIUS;
  }

  static boolean inside(Box site, Position at) {
    return at.x() >= site.min().x()
        && at.x() <= site.max().x()
        && at.y() >= site.min().y()
        && at.y() <= site.max().y()
        && at.z() >= site.min().z()
        && at.z() <= site.max().z();
  }

  static List<JunctionOutlineRoad> members(
      Name junction, Position at, List<Name> roads, List<RoadDeck> active) {
    return members(junction, at, roads, active, Map.of());
  }

  private static List<JunctionOutlineRoad> members(
      Name junction,
      Position at,
      List<Name> roads,
      List<RoadDeck> active,
      Map<Name, Refusal> failures) {
    if (roads.isEmpty()) {
      throw new Refusal(new StopSubject(junction, MEMBERS), at, "Name at least one active road.");
    }
    var byName = new HashMap<Name, RoadDeck>();
    for (var deck : active) {
      byName.put(deck.name(), deck);
    }

    var named = new LinkedHashMap<Name, JunctionOutlineRoad>();
    for (Name name : roads.stream().sorted(Comparator.comparing(Name::text)).toList()) {
      RoadDeck deck = byName.get(name);
      if (deck == null && failures.containsKey(name)) {
        throw failures.get(name);
      }
      if (deck == null || named.containsKey(name)) {
        String reason = deck == null ? " is missing, removed or not a road." : " appears twice.";
        throw new Refusal(new StopSubject(junction, MEMBERS), at, "Road " + name.text() + reason);
      }
      named.put(name, new JunctionOutlineRoad(junction, at, deck));
    }
    return List.copyOf(named.values());
  }

  static Refusal stop(Name junction, Position at, String reason) {
    return new Refusal(new StopSubject(junction, AT), at, reason);
  }

  static long distance(Position a, Position b) {
    // An active deck and a checked meeting are within the walked coordinate range.
    long x = a.x() - b.x();
    long z = a.z() - b.z();
    return x * x + z * z;
  }

  static long radius(long squared) {
    long floor = BigInteger.valueOf(squared).sqrt().longValueExact();
    return floor * floor == squared ? floor : floor + 1;
  }

  static Position move(Position at, long x, long z) {
    return new Position(at.x() + x, at.y(), at.z() + z);
  }

  static List<Position> sides(Position at) {
    return List.of(move(at, 0, -1), move(at, -1, 0), move(at, 1, 0), move(at, 0, 1));
  }

  JunctionStyle style() {
    return style;
  }

  Name name() {
    return name;
  }

  Position center() {
    return center;
  }

  long radius() {
    return radius;
  }

  List<Arm> arms() {
    return arms;
  }

  List<Column> columns() {
    return columns;
  }

  /// A passing road at a different deck height keeps its own column.
  boolean owns(Position at) {
    return byPosition.containsKey(at);
  }

  /// A marked or stepped column still carries its original walked band.
  boolean retains(RoadDeck road, RoadDeck.Column source) {
    var column = byPosition.get(source.at());
    return column != null && column.road() == road && column.original().orElse(null) == source;
  }

  /// Validate the target and the actual faces used by its election. Both independent layouts use
  /// the same scope. The full pair check remains available for an unscoped comparison.
  static void validate(
      Name target,
      @Nullable RoadDeck deck,
      List<RoadDeck> peers,
      Map<Name, JunctionOutline> outlines,
      @Nullable Set<Position> faces,
      int clearance,
      BooleanSupplier cancelled) {
    var active = new java.util.ArrayList<>(peers);
    if (deck != null) {
      active.add(deck);
    }
    var ordered =
        outlines.values().stream().sorted(Comparator.comparing(o -> o.name.text())).toList();
    for (var outline : ordered) {
      var names = outline.arms.stream().map(arm -> arm.road().name()).toList();
      var scope = target.equals(outline.name) ? null : faces;
      outline.checkNeighbors(
          active,
          names,
          clearance,
          new JunctionLimit(outline.name, outline.center, cancelled),
          scope);
    }
    checkSeparation(ordered, target, faces);
  }

  /// Check every active outline together. Diagonal contact also needs a gap between junctions.
  static void requireSeparate(List<JunctionOutline> outlines) {
    var ordered = outlines.stream().sorted(Comparator.comparing(o -> o.name.text())).toList();
    checkSeparation(ordered, null, null);
  }

  /// Index earlier outlines by plan column. Within each outline, report the earliest neighbor by
  /// name, then its first contact in plan order, as in the ordered pair check.
  private static void checkSeparation(
      List<JunctionOutline> ordered, @Nullable Name target, @Nullable Set<Position> faces) {
    var earlier = new HashMap<Position, List<JunctionOutline>>();
    for (var outline : ordered) {
      var scope = outline.name.equals(target) ? null : faces;
      outline.checkContacts(earlier, target, scope);
      for (var column : outline.columns) {
        earlier
            .computeIfAbsent(GroundWire.column(column.at()), _ -> new ArrayList<>())
            .add(outline);
      }
    }
  }

  private void checkContacts(
      Map<Position, List<JunctionOutline>> earlier,
      @Nullable Name target,
      @Nullable Set<Position> faces) {
    JunctionOutline first = null;
    Position contact = center;
    for (var column : columns) {
      var at = GroundWire.column(column.at());
      for (int x = -1; x <= 1; x++) {
        for (int z = -1; z <= 1; z++) {
          var beside = move(at, x, z);
          boolean outside = faces != null && !faces.contains(at) && !faces.contains(beside);
          for (var other : earlier.getOrDefault(beside, List.of())) {
            if ((!outside || other.name.equals(target))
                && joins(center.y(), other.center.y())
                && (first == null || other.name.text().compareTo(first.name.text()) < 0)) {
              first = other;
              contact = column.at();
            }
          }
        }
      }
    }
    if (first != null) {
      throw stop(
          name,
          contact,
          "Junctions "
              + first.name.text()
              + " and "
              + name.text()
              + " touch at "
              + Refusal.coordinates(contact)
              + ". Move them apart or design one meeting.");
    }
  }

  private static boolean joins(long a, long b) {
    return a == b || Math.min(a, b) + 1 == Math.max(a, b);
  }

  /// A side contact can join a road to the meeting. At a shared column a passing road also needs
  /// space above the winning lower surface, including its raised strip or step.
  void checkNeighbors(
      List<RoadDeck> active,
      List<Name> roads,
      int clearance,
      JunctionLimit limit,
      @Nullable Set<Position> faces) {
    if (clearance < 0 || clearance > 64) {
      throw new IllegalArgumentException("Set clear_over_road from 0 to 64 blocks.");
    }
    for (RoadDeck road : active.stream().sorted(ROADS).toList()) {
      boolean named = roads.contains(road.name());
      for (var source : road.columns()) {
        limit.poll();
        Position at = source.at();
        if (faces != null && !faces.contains(GroundWire.column(at))) {
          continue;
        }
        var plan = new Position(at.x(), center.y(), at.z());
        Column own = byPosition.get(plan);
        if (named) {
          if (own != null && at.y() != center.y()) {
            checkPassage(road, source, own, clearance);
          }
          continue;
        }
        if (joins(center.y(), at.y())) {
          if (own != null || sides(plan).stream().anyMatch(this::owns)) {
            throw new Refusal(
                new StopSubject(name, MEMBERS),
                at,
                "Road "
                    + road.name().text()
                    + " meets junction "
                    + name.text()
                    + " at "
                    + Refusal.coordinates(at)
                    + ". Add it to roads or move it away.");
          }
        } else if (own != null) {
          checkPassage(road, source, own, clearance);
        }
      }
    }
  }

  private void checkPassage(RoadDeck road, RoadDeck.Column source, Column own, int clearance) {
    boolean above = source.at().y() > center.y();
    long top = above ? own.top() : source.top();
    long bottom = above ? source.at().y() : center.y();
    var required =
        BigInteger.valueOf(top)
            .add(BigInteger.valueOf(clearance + 1L))
            .subtract(BigInteger.valueOf(bottom));
    if (required.signum() > 0) {
      String high = above ? "road " + road.name().text() : "junction " + name.text();
      throw stop(
          name,
          own.at(),
          "Road "
              + road.name().text()
              + " and junction "
              + name.text()
              + " need clearance at "
              + Refusal.coordinates(own.at())
              + ". Raise "
              + high
              + " by "
              + required
              + " blocks.");
    }
  }
}
