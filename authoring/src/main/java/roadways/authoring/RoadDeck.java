package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;
import urban_infrastructure.SteppedHeights;

/// One road before terrain and structures. Stations follow travel order. Columns are unique in plan
/// and follow the walked band's order, z then x, regardless of their height.
public final class RoadDeck implements RoadMeetings.Surface {
  /// The uses of a strip, in the order declared by road_type.
  public enum Use {
    DRIVE,
    EDGE,
    WALK
  }

  /// A strip with its resolved width, first offset and requested and built raises above the deck.
  public record Strip(
      Name name,
      Use use,
      long offset,
      long width,
      Rational requested,
      Rational actual,
      Name paint,
      boolean opensWalk,
      boolean adjustable,
      boolean fixtureRow) {
    public Strip(
        Name name,
        Use use,
        long offset,
        long width,
        Rational requested,
        Rational actual,
        Name paint,
        boolean opensWalk,
        boolean adjustable) {
      this(name, use, offset, width, requested, actual, paint, opensWalk, adjustable, false);
    }

    public Strip(
        Name name,
        Use use,
        long offset,
        long width,
        long up,
        Name paint,
        boolean opensWalk,
        boolean adjustable) {
      this(
          name,
          use,
          offset,
          width,
          new Rational(up, 1),
          new Rational(up, 1),
          paint,
          opensWalk,
          adjustable);
    }

    /// Number of occupied layers above the full base, counting a partial top as one layer.
    public long up() {
      return actual.ceil();
    }

    public Strip(Name name, Use use, long offset, long width, long up, Name paint) {
      this(name, use, offset, width, up, paint, true, false);
    }

    int priority() {
      return use == Use.EDGE && !opensWalk ? 3 : use.ordinal();
    }

    /// A tread on a rising grade uses the midpoint between the two surfaces. The top paint must
    /// supply this exact variant or the kit cannot make the step.
    Strip stepped(StopSubject subject, Position at) {
      var middle = SurfaceHeight.midpoint(actual, subject, at);
      return new Strip(
          name, use, offset, width, requested, middle, paint, opensWalk, adjustable, fixtureRow);
    }

    Strip resized(long start, long size) {
      return new Strip(
          name, use, start, size, requested, actual, paint, opensWalk, adjustable, fixtureRow);
    }
  }

  /// The block at deck height, its nearest station and its walked offset. A step is the extra block
  /// above the strip's paint at the low side of a rise or fall.
  public record Column(Position at, int station, long offset, Strip strip, Optional<Position> step)
      implements StandingColumn {
    /// Highest occupied layer, including the step when present.
    public long top() {
      return step.map(Position::y).orElse(at.y() + strip.up());
    }
  }

  /// A stop with the member and place that prevented the deck from being laid.
  public static final class Refusal extends RuntimeException {
    private static final long serialVersionUID = 1L;
    private final transient Stop stop;

    Refusal(StopSubject subject, Position place, String reason) {
      this(subject, new Box(place, place), reason);
    }

    Refusal(StopSubject subject, Box place, String reason) {
      super(reason);
      stop = new Stop(reason, place, subject);
    }

    /// Show the location in design order in a summary or stop reason.
    static String coordinates(Position at) {
      return "(" + at.x() + ", " + at.y() + ", " + at.z() + ")";
    }

    /// The stop for the solver's report.
    public Stop stop() {
      return stop;
    }
  }

  private static final Name STEP = new Name("step");
  private static final Name TAPER = new Name("taper");
  private static final Name RANK = new Name("rank");
  private static final Name MERGE_ONLY = new Name("merge_only");
  private static final Name WIDTH = new Name("width");
  private static final Name LINE = new Name("line");
  private static final Name STRIPS = new Name("strips");
  private static final Name UP = new Name("up");
  private final Name name;
  private final Element type;
  private final Name typeName;
  private final long width;
  private final @Nullable RoadWidth widening;
  private final @Nullable SlantedWidth slant;
  private final long rank;
  private final boolean mergeOnly;
  private final long taper;
  private final RoadRailings.Rule railRule;
  private final RoadTapers.Profiles profiles;
  private final MergeLead.Ends merges;
  private final RoadLine line;
  private final Name stepRole;
  private final List<Strip> strips;
  private final List<Position> corners;
  private final List<Long> radii;
  private final List<Integer> cornerStations;
  private final List<Position> stations;
  private final List<Column> fullColumns;
  private final List<Column> columns;
  private final List<Column> graded;
  private final Map<Position, List<Position>> walkSteps;
  private final Set<WalkRules.End> ends;
  private final Map<Position, RoadMeetings.Decision> meetings;
  private final List<Column> owned;

  /// The section belongs to the captured type and road, independent of the draft's moving line.
  private record Section(
      Element type,
      Name typeName,
      long taper,
      long rank,
      Name step,
      boolean mergeOnly,
      RoadRailings.Rule railRule) {
    static Section read(Element type, Position start) {
      var railRule = RoadRailings.rule(type, start);
      long taper = type.has(TAPER) ? type.integer(TAPER) : 8;
      if (taper < 1) {
        throw new Refusal(
            new StopSubject(type.name(), TAPER), start, "The taper must be at least one block.");
      }
      long rank = type.has(RANK) ? type.integer(RANK) : 0;
      Name step = type.has(STEP) ? type.name(STEP) : STEP;
      boolean mergeOnly = type.has(MERGE_ONLY) && type.choice(MERGE_ONLY) == 1;
      return new Section(type, type.name(), taper, rank, step, mergeOnly, railRule);
    }
  }

  private RoadDeck(
      long width,
      Section section,
      RoadLine line,
      List<Strip> strips,
      Set<WalkRules.End> ends,
      @Nullable RoadWidth widening) {
    this.widening = widening;
    this.ends = ends;
    name = line.road();
    type = section.type();
    typeName = section.typeName();
    railRule = section.railRule();
    this.width = width;
    this.line = line;
    profiles = RoadTapers.Profiles.NONE;
    merges = MergeLead.Ends.NONE;
    taper = section.taper();
    rank = section.rank();
    mergeOnly = section.mergeOnly();
    stepRole = section.step();
    this.strips = strips;
    corners = line.corners();
    radii = line.radii();
    cornerStations = line.cornerStations();

    if (width > widthLimit(line)) {
      throw new Refusal(
          new StopSubject(name, WIDTH),
          corners.getFirst(),
          "The width and length exceed the 16 MiB host limit. Split the road.");
    }
    List<Path.BandCell> band = line.band(width);
    List<Position> plan = band.stream().map(Path.BandCell::at).toList();
    int[] nearest = SteppedHeights.stationsOf(line.walk(), plan);
    var deck = new SteppedHeights.Deck(plan, nearest, width);
    stations = line.place(deck, width);
    slant =
        widening != null && RoadWidth.walkOffsets(line)
            ? new SlantedWidth(
                line, widening, width, strips, band, nearest, RoadSurface.hasLines(type))
            : null;
    columns = columns(band, nearest);
    fullColumns = columns;
    graded = columns;
    walkSteps = Map.of();
    meetings = Map.of();
    owned = columns;
  }

  private RoadDeck(
      RoadDeck bare,
      List<Column> columns,
      List<Column> graded,
      Map<Position, List<Position>> walkSteps,
      RoadTapers.Profiles profiles,
      MergeLead.Ends merges,
      Map<Position, RoadMeetings.Decision> meetings) {
    this.profiles = profiles;
    this.merges = merges;
    ends = bare.ends;
    this.graded = graded;
    this.walkSteps = walkSteps;
    line = bare.line;
    taper = bare.taper;
    railRule = bare.railRule;
    name = bare.name;
    type = bare.type;
    typeName = bare.typeName;
    mergeOnly = bare.mergeOnly;
    width = bare.width;
    widening = bare.widening;
    slant = bare.slant;
    rank = bare.rank;
    stepRole = bare.stepRole;
    strips = bare.strips;
    corners = bare.corners;
    radii = bare.radii;
    cornerStations = bare.cornerStations;
    stations = bare.stations;
    fullColumns = bare.fullColumns;
    this.columns = columns;
    this.meetings = meetings;
    owned = meetings.isEmpty() ? columns : columns.stream().filter(this::owns).toList();
  }

  /// Lays a road or a peer using only its members and the named type's members. The caller handles
  /// removal and checks the resulting deck against the assembly's bounds.
  ///
  /// @throws Refusal if the line, limits or strips cannot make this deck
  public static RoadDeck lay(Element road, Element type) {
    return lay(road, type, Long.MAX_VALUE);
  }

  /// Limit width advice to the available assembly span as well as the walked line's host budget.
  static RoadDeck lay(Element road, Element type, long span) {
    return lay(road, type, span, road);
  }

  /// A peer has no files. A junction supplies its own kit for the named arms, and an unrelated peer
  /// contributes its nominal height until its accepted blocks can be checked.
  static RoadDeck lay(Element road, Element type, long span, @Nullable Element heightOwner) {
    RoadLine line = RoadLine.read(road, type);
    long width = road.integer(WIDTH);
    List<Strip> strips =
        RoadStrips.read(
            road.name(),
            width,
            type,
            line.corners().getFirst(),
            Math.min(span, widthLimit(line)),
            heightOwner);
    var section = Section.read(type, line.corners().getFirst());
    var widening = RoadWidth.read(road, type, line, section.taper(), strips, heightOwner);
    return new RoadDeck(width, section, line, strips, WalkRules.ends(road), widening);
  }

  /// Each explicit host cell needs 20 bytes. Bound the offset walks before asking Path to allocate
  /// them, and use the same bound when suggesting a width.
  private static long widthLimit(RoadLine line) {
    return Solved.MAX_BYTES / 20 / line.walk().size();
  }

  /// Fit an ordinary road from proposed members before any design edit exists.
  static RoadDeck proposed(
      Name name, long width, Element type, List<Position> corners, List<Long> radii) {
    RoadLine line = RoadLine.proposed(name, type, corners, radii);
    List<Strip> strips =
        RoadStrips.read(name, width, type, line.corners().getFirst(), widthLimit(line));
    return new RoadDeck(
        width, Section.read(type, line.corners().getFirst()), line, strips, Set.of(), null);
  }

  /// Only the draft's own walk and band need to be laid again as the corners move.
  record Draft(
      Name name,
      long width,
      Section section,
      RoadLine.Limits limits,
      List<Strip> strips,
      Set<WalkRules.End> ends,
      boolean writtenRadii)
      implements RoadMeetings.Surface {
    static Draft capture(Name name, @Nullable Element road, Element type, long width) {
      var start = road == null ? new Position(0, 0, 0) : road.positions(LINE).getFirst();
      if (road != null && RoadWidth.requested(road)) {
        throw new Refusal(
            new StopSubject(name, new Name("widen")),
            start,
            "Edit the line and widen stations together in the design.");
      }
      var limits = RoadLine.limits(road, type, start);
      var strips = RoadStrips.read(name, width, type, start, 0, road);
      var ends = road == null ? Set.<WalkRules.End>of() : WalkRules.ends(road);
      RoadSurface.validateMarks(type, strips, start);
      return new Draft(
          name,
          width,
          Section.read(type, start),
          limits,
          strips,
          ends,
          road == null || road.has(RoadLine.RADIUS));
    }

    @Override
    public long rank() {
      return section.rank();
    }

    RoadDeck lay(List<Position> corners, List<Long> radii) {
      var line = limits.proposed(name, corners, radii, writtenRadii);
      return new RoadDeck(width, section, line, strips, ends, null);
    }
  }

  /// Re-lay the entire written deck for a direction check, including asymmetric strips and steps.
  RoadDeck reversed() {
    return new RoadDeck(
        width,
        Section.read(type, line.corners().getLast()),
        line.reversed(),
        strips,
        ends,
        widening == null ? null : widening.reversed(corners.size() - 1));
  }

  /// The road's name.
  public Name name() {
    return name;
  }

  /// A turn can put an outer walk on the same cell as a smaller offset. Keep the two walks intact
  /// so a railing cannot silently lose the shared cell to the band assignment.
  List<Position> rim(long offset) {
    if (slant != null) {
      return slant.rim(offset);
    }
    if (widening != null) {
      return cardinalRim(offset);
    }
    var raw = line.line().path().cells(offset).stream().map(Path.Cell::at).toList();
    if (!merges.present()) {
      return raw;
    }
    var rim = new ArrayList<Position>();
    for (var at : raw) {
      var lead = merges.at(at);
      if (lead == null || !lead.clipped(at, offset)) {
        rim.add(at);
      }
    }
    for (var column : columns) {
      var at = GroundWire.column(column.at());
      var lead = merges.at(at);
      if (lead != null
          && offset * lead.side() > 0
          && lead.shoulder(at, column.offset())
          && column.offset() != offset) {
        rim.add(at);
      }
    }
    return rim;
  }

  /// The cardinal walk has one outer column per station, including on either taper.
  private List<Position> cardinalRim(long offset) {
    var rim = new ArrayList<Position>();
    for (var column : columns) {
      if (column.offset() == outside(column.station(), offset)) {
        rim.add(GroundWire.column(column.at()));
      }
    }
    var start = stations.getFirst();
    var finish = stations.getLast();
    return start.x() > finish.x() || start.z() > finish.z() ? rim.reversed() : rim;
  }

  /// The rim follows the displaced edge at each station.
  long outside(int station, long side) {
    int change = widening == null ? 0 : widening.at(station);
    return side < 0 ? -width / 2 + Math.min(0, change) : width / 2 + Math.max(0, change);
  }

  List<Path.BandCell> paintBand() {
    return Objects.requireNonNull(slant).paintBand();
  }

  /// The ordinary strip phase follows the entire road. Only added offsets start on the leg.
  Path paintPath(long offset) {
    return slant != null && Math.abs(offset) > width / 2 ? slant.offsetPath() : path();
  }

  boolean slantedWidth() {
    return slant != null;
  }

  boolean widened() {
    return widening != null;
  }

  /// Carriers use the written centered width. Reject even a single changed station in the span.
  void requireCarrierRoom(int first, int last) {
    if (widening == null) {
      return;
    }
    for (int station = first; station <= last; station++) {
      if (widerAt(station)) {
        throw new Refusal(
            new StopSubject(name, new Name("widen")),
            stations.get(station),
            "Road "
                + name.text()
                + " widens at station "
                + station
                + ". End the wider part before the carrier or start it after the carrier.");
      }
    }
  }

  boolean widerAt(int station) {
    return widening != null && widening.at(station) != 0;
  }

  long maximumWidth() {
    return width + (widening == null ? 0 : widening.peak());
  }

  /// A diagonal merge can leave a second face open beside a joined face.
  @Override
  public boolean slantedLead(Position at) {
    return merges.slantedLead(at);
  }

  List<Position> splitFaces(Position at, long offset) {
    return merges.splitFaces(at, offset);
  }

  boolean capped(Position at) {
    var lead = merges.at(at);
    return lead != null && lead.guards().containsKey(at);
  }

  MergeLead.Shape mergeShape() {
    boolean shoulders =
        strips.size() == 3
            && strips.getFirst().use() == Use.EDGE
            && strips.getLast().use() == Use.EDGE
            && strips.getFirst().width() == 1
            && strips.getLast().width() == 1
            && strips.get(1).use() == Use.DRIVE
            && strips.stream().allMatch(s -> s.up() == 0);
    return new MergeLead.Shape(
        corners, line.line(), width, rank, taper, shoulders, widened(), this::mergeBases);
  }

  /// A graded neighbor needs the actual stepped elevation at each column of a possible lead.
  private Map<Position, Long> mergeBases() {
    var bases = new LinkedHashMap<Position, Long>();
    for (var column : fullColumns) {
      bases.put(GroundWire.column(column.at()), column.at().y());
    }
    return bases;
  }

  /// Clip just the projecting side. The ordinary width, station count and surveyed heights stay as
  /// written, so a bridge can still carry the lead.
  RoadDeck merging(MergeLead.Ends leads) {
    if (!leads.present()) {
      return this;
    }
    var kept = new LinkedHashMap<Position, Column>();
    for (var column : columns) {
      var at = GroundWire.column(column.at());
      var lead = leads.at(at);
      if (lead != null && lead.clipped(at, column.offset())) {
        continue;
      }
      if (lead != null && lead.shoulder(at, column.offset())) {
        var edge = lead.side() < 0 ? strips.getFirst() : strips.getLast();
        column = new Column(column.at(), column.station(), column.offset(), edge, Optional.empty());
      }
      kept.put(at, column);
    }
    var pitched = steps(kept);
    return new RoadDeck(this, pitched, pitched, Map.of(), profiles, leads, Map.of());
  }

  RoadLine.Terminals terminals() {
    return RoadLine.terminals(line.line(), width);
  }

  /// The through width in blocks, including the edges.
  public long width() {
    return width;
  }

  Name typeName() {
    return typeName;
  }

  boolean mergeOnly() {
    return mergeOnly;
  }

  RoadRailings.Rule railRule() {
    return railRule;
  }

  long taper() {
    return taper;
  }

  /// Whether a continuation changes the strip layout at either end of the road.
  boolean tapered() {
    return profiles.startLength() > 0 || profiles.finishLength() > 0;
  }

  /// The end of the road to move if this station must hang. The full-width station immediately
  /// beyond each taper is free to take a carrier.
  Optional<Position> taperedEnd(int station) {
    if (station < profiles.startLength()) {
      return Optional.of(corners.getFirst());
    }
    if (stations.size() - 1 - station < profiles.finishLength()) {
      return Optional.of(corners.getLast());
    }
    return Optional.empty();
  }

  /// The type's meeting rank.
  public long rank() {
    return rank;
  }

  /// The kit role for every step.
  public Name stepRole() {
    return stepRole;
  }

  /// The strips from left to right.
  public List<Strip> strips() {
    return strips;
  }

  /// The complete cross section at a station, even when the walked band on a slant gives one of its
  /// strips no column there. Read the taper directly from its interpolation rule.
  List<Strip> stripsAt(int station) {
    java.util.Objects.checkIndex(station, stations.size());
    if (widening != null) {
      return widening.section(strips, station);
    }
    if (station < profiles.startLength()) {
      return Objects.requireNonNull(profiles.start()).at(station);
    }
    int fromEnd = stations.size() - 1 - station;
    if (fromEnd < profiles.finishLength()) {
      return Objects.requireNonNull(profiles.finish()).at(fromEnd);
    }
    return strips;
  }

  /// The written corners with their heights.
  public List<Position> corners() {
    return corners;
  }

  /// The radius of each corner, including zero at both ends.
  public List<Long> radii() {
    return radii;
  }

  /// The radii written in a road or plan, one per inner corner.
  List<Long> innerRadii() {
    return radii.subList(1, radii.size() - 1);
  }

  /// The station of each corner.
  public List<Integer> cornerStations() {
    return cornerStations;
  }

  /// The walk with its placed heights.
  public List<Position> stations() {
    return stations;
  }

  /// The deck in plan order, including the outer strips and their steps.
  public List<Column> columns() {
    return columns;
  }

  /// The tapered deck before any seam steps. Only these steps are evidence of a grade.
  List<Column> graded() {
    return graded;
  }

  @Override
  public Set<WalkRules.End> ends() {
    return ends;
  }

  Map<Position, List<Position>> walkSteps() {
    return walkSteps;
  }

  /// An accepted base and step are evidence of what the peer can actually supply.
  RoadDeck validSteps(@Nullable Map<Position, BlockState> states) {
    if (states == null || walkSteps.isEmpty()) {
      return this;
    }
    var usable = new LinkedHashMap<Position, List<Position>>();
    walkSteps.forEach((base, toward) -> {
      if (WalkHeights.canStep(base, toward, states.get(base), states.get(above(base)))) {
        usable.put(base, toward);
      }
    });
    return usable.size() == walkSteps.size() ? this : withWalkSteps(usable);
  }

  private static Position above(Position at) {
    return new Position(at.x(), at.y() + 1, at.z());
  }

  /// Use the same occupied layer, kit role and ground guard as a step on a grade.
  RoadDeck withWalkSteps(Map<Position, List<Position>> bases) {
    if (bases.isEmpty() && walkSteps.isEmpty()) {
      return this;
    }
    var raised = new ArrayList<Column>(graded.size());
    for (var column : graded) {
      var at = column.at();
      if (bases.containsKey(at)) {
        var step = new Position(at.x(), column.top() + 1, at.z());
        raised.add(
            new Column(at, column.station(), column.offset(), column.strip(), Optional.of(step)));
      } else {
        raised.add(column);
      }
    }
    return new RoadDeck(this, List.copyOf(raised), graded, bases, profiles, merges, meetings);
  }

  /// Measure the stripe against the walk that supplied this band, before any taper or losses.
  Path path() {
    return line.line().path();
  }

  List<Column> fullColumns() {
    return fullColumns;
  }

  /// Resolve tapers with the other roads' bare decks, then settle shared columns. The returned deck
  /// includes all retained columns, including losses. The bare decks remain available.
  ///
  /// @throws Refusal if the heights conflict at a shared column
  public RoadDeck meet(List<RoadDeck> peers, int clearance) {
    return Objects.requireNonNull(RoadMeetings.join(this, peers, clearance).deck());
  }

  RoadDeck settled(Map<Position, RoadMeetings.Decision> decisions) {
    return new RoadDeck(this, columns, graded, walkSteps, profiles, merges, decisions);
  }

  /// Restore the resolved strip before grading a retained column against its new neighbors.
  Column ungraded(Column column) {
    var strip =
        slant == null
            ? stripAt(widening == null ? strips : stripsAt(column.station()), column.offset())
            : column.strip();
    if (strip == column.strip() && column.step().isEmpty()) {
      return column;
    }
    return new Column(column.at(), column.station(), column.offset(), strip, Optional.empty());
  }

  /// Keep the original station heights and place steps against the new neighbors.
  RoadDeck tapered(List<Column> retained, RoadTapers.Profiles profiles) {
    var byColumn = new LinkedHashMap<Position, Column>();
    for (Column column : retained) {
      Position at = column.at();
      byColumn.put(new Position(at.x(), 0, at.z()), column);
    }
    var tapered = steps(byColumn);
    return new RoadDeck(this, tapered, tapered, Map.of(), profiles, merges, Map.of());
  }

  /// The road or junction that builds this column at its joining height.
  public Name winner(Column column) {
    var decision = meetings.get(column.at());
    return decision == null ? name : decision.winner();
  }

  /// Whether this road supplies the deck, any raised layers and the pin.
  public boolean owns(Column column) {
    return winner(column).equals(name);
  }

  /// Whether a peer's drive strip meets this column and interrupts its marking.
  public boolean crossed(Column column) {
    var decision = meetings.get(column.at());
    return decision != null && decision.crossed();
  }

  /// The columns this road builds, in the same plan order as the full deck.
  public List<Column> ownedColumns() {
    return owned;
  }

  /// Check the written corners, the complete deck, raised paint and steps against the assembly's
  /// inclusive bounds. Both the road and its peers can use the same geometry without an assembly.
  ///
  /// @throws Refusal at the first block outside the assembly
  public void requireWithin(Box site) {
    for (int i = 0; i < corners.size(); i++) {
      Position corner = corners.get(i);
      if (!inside(site, corner)) {
        throw new Refusal(
            new StopSubject(name, LINE, i),
            corner,
            "Corner "
                + (i + 1)
                + " of line is outside the assembly at "
                + Refusal.coordinates(corner)
                + ".");
      }
    }
    // A short diagonal can fit its cells inside an assembly narrower than its declared width.
    long span = Math.max(site.max().x() - site.min().x(), site.max().z() - site.min().z()) + 1;
    if (maximumWidth() > span) {
      throw new Refusal(
          new StopSubject(name, WIDTH),
          site,
          "The road's width of "
              + maximumWidth()
              + " exceeds the assembly's horizontal span of "
              + span
              + ".");
    }

    for (Column column : columns) {
      Position at = column.at();
      if (!inside(site, at)) {
        throw new Refusal(
            new StopSubject(name, WIDTH),
            at,
            "The deck at width "
                + stripsAt(column.station()).stream().mapToLong(Strip::width).sum()
                + " leaves the assembly at "
                + Refusal.coordinates(at)
                + ".");
      }
      Position paint = new Position(at.x(), at.y() + column.strip().up(), at.z());
      if (!inside(site, paint)) {
        throw new Refusal(
            raiseSubject(column.strip()),
            paint,
            "The strip "
                + column.strip().name().text()
                + " rises outside the assembly at "
                + Refusal.coordinates(paint)
                + ".");
      }
      if (column.step().isPresent() && !inside(site, column.step().get())) {
        Position step = column.step().get();
        throw new Refusal(
            new StopSubject(typeName, STEP),
            step,
            "The step role leaves the assembly at " + Refusal.coordinates(step) + ".");
      }
    }
  }

  private static boolean inside(Box site, Position at) {
    return at.x() >= site.min().x()
        && at.x() <= site.max().x()
        && at.y() >= site.min().y()
        && at.y() <= site.max().y()
        && at.z() >= site.min().z()
        && at.z() <= site.max().z();
  }

  private StopSubject raiseSubject(Strip strip) {
    for (int i = 0; i < strips.size(); i++) {
      if (strips.get(i).name().equals(strip.name())) {
        return new StopSubject(typeName, STRIPS, i, UP);
      }
    }
    throw new IllegalStateException("Unknown strip " + strip.name().text());
  }

  /// Use the final heights on both sides of each face. A slant or turn may have its next higher
  /// column across the road, and one low column may serve several higher neighbors.
  private List<Column> columns(List<Path.BandCell> band, int[] nearest) {
    if (slant != null) {
      var byColumn = new LinkedHashMap<Position, Column>();
      for (var cell : slant.cells()) {
        var plan = cell.at();
        var at = new Position(plan.x(), stations.get(cell.station()).y(), plan.z());
        var strip = slant.strip(cell, stripsAt(cell.station()));
        byColumn.put(plan, new Column(at, cell.station(), cell.offset(), strip, Optional.empty()));
      }
      return steps(byColumn);
    }
    if (widening != null) {
      return widenedColumns();
    }
    var byColumn = new LinkedHashMap<Position, Column>();
    for (int i = 0; i < band.size(); i++) {
      Path.BandCell cell = band.get(i);
      Position plan = cell.at();
      Position at = new Position(plan.x(), stations.get(nearest[i]).y(), plan.z());
      Strip strip = stripAt(strips, cell.across());
      byColumn.put(plan, new Column(at, nearest[i], cell.across(), strip, Optional.empty()));
    }

    return steps(byColumn);
  }

  /// The through band already placed every station. On this cardinal line each offset has exactly
  /// one block at that station. Lay just its actual cross section, in band order.
  private List<Column> widenedColumns() {
    var first = stations.getFirst();
    var last = stations.getLast();
    long dx = Long.signum(first.z() - last.z());
    long dz = Long.signum(last.x() - first.x());
    var byColumn =
        new TreeMap<Position, Column>(
            Comparator.comparingLong(Position::z).thenComparingLong(Position::x));
    for (int station = 0; station < stations.size(); station++) {
      var center = stations.get(station);
      for (var strip : stripsAt(station)) {
        for (long offset = strip.offset(); offset < strip.offset() + strip.width(); offset++) {
          var at = new Position(center.x() + dx * offset, center.y(), center.z() + dz * offset);
          byColumn.put(
              GroundWire.column(at), new Column(at, station, offset, strip, Optional.empty()));
        }
      }
    }
    return steps(byColumn);
  }

  private List<Column> steps(Map<Position, Column> byColumn) {
    var result = new ArrayList<Column>(byColumn.size());
    for (Column column : byColumn.values()) {
      boolean low = lowSide(column, byColumn);
      if (low && column.strip().actual().denominator() != 1) {
        var tread = column.strip().stepped(raiseSubject(column.strip()), column.at());
        result.add(
            new Column(column.at(), column.station(), column.offset(), tread, Optional.empty()));
        continue;
      }
      Optional<Position> step = stepAt(column.at(), column.strip(), low);
      if (!step.equals(column.step())) {
        result.add(
            new Column(column.at(), column.station(), column.offset(), column.strip(), step));
      } else {
        result.add(column);
      }
    }
    return List.copyOf(result);
  }

  /// Offsets belong to the walked band, independently of the station that sets the height.
  static Strip stripAt(List<Strip> section, long offset) {
    for (Strip strip : section) {
      if (offset < strip.offset() + strip.width()) {
        return strip;
      }
    }
    throw new IllegalStateException("Offset outside the deck: " + offset);
  }

  private static final List<Position> SIDES =
      List.of(
          new Position(1, 0, 0),
          new Position(-1, 0, 0),
          new Position(0, 0, 1),
          new Position(0, 0, -1));

  /// Check all faces, including pairs that the step placer leaves free on a returning line.
  private boolean lowSide(Column column, Map<Position, Column> byColumn) {
    Position at = column.at();
    Strip strip = column.strip();
    boolean low = false;
    for (Position side : SIDES) {
      var plan = new Position(at.x() + side.x(), 0, at.z() + side.z());
      Column beside = byColumn.get(plan);
      if (beside == null) {
        continue;
      }
      long rise = beside.at().y() - at.y();
      if (rise > 1) {
        throw line.tooHigh(at, beside.at());
      }
      Strip other = beside.strip();
      if (strip.use() == Use.DRIVE
          && other.use() == Use.DRIVE
          && !strip.actual().equals(other.actual())) {
        rise = laneRise(at, strip, beside.at(), other);
      }
      low |= rise == 1;
    }
    // A fixture needs the full block at road level even on the low side of a climb.
    return low && !strip.fixtureRow();
  }

  /// Between lanes, a change in the strips' raises can add to or cancel the deck's step. A curb or
  /// planter, by contrast, is a border and can stand above a neighboring lane.
  private long laneRise(Position at, Strip strip, Position beside, Strip other) {
    int steps = SurfaceHeight.steps(strip.actual(), other.actual(), beside.y() - at.y());
    if (steps > 1) {
      throw new Refusal(
          raiseSubject(other),
          beside,
          "The raise up of strip "
              + other.name().text()
              + " makes a lane step of more than one block "
              + "between "
              + Refusal.coordinates(at)
              + " and "
              + Refusal.coordinates(beside)
              + ".");
    }
    return steps;
  }

  /// Leave room for the strip's own blocks before laying a step on its top.
  private Optional<Position> stepAt(Position at, Strip strip, boolean low) {
    try {
      long top = Math.addExact(at.y(), strip.up());
      if (low) {
        return Optional.of(new Position(at.x(), Math.addExact(top, 1), at.z()));
      }
      return Optional.empty();
    } catch (ArithmeticException overflow) {
      throw new Refusal(
          raiseSubject(strip),
          at,
          "The strip "
              + strip.name().text()
              + " and its step exceed the height range at "
              + Refusal.coordinates(at)
              + ".");
    }
  }
}
