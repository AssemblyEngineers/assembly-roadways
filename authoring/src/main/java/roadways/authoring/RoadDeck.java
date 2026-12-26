package roadways.authoring;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.Solved;
import urban_infrastructure.SteppedHeights;

/// One road before terrain and structures. Stations follow travel order. Columns are unique in plan
/// and follow the walked band's order, z then x, regardless of their height.
public final class RoadDeck {
  /// The uses of a strip, in the order declared by road_type.
  public enum Use {
    DRIVE,
    EDGE,
    WALK
  }

  /// A strip with its resolved width and its first offset from the centerline. The paint rises `up`
  /// blocks above the deck.
  public record Strip(Name name, Use use, long offset, long width, long up, Name paint) {}

  /// The block at deck height, its nearest station and its walked offset. A step is the extra block
  /// above the strip's paint at the low side of a rise or fall.
  public record Column(
      Position at, int station, long offset, Strip strip, Optional<Position> step) {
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

    /// The stop for the solver's report.
    public Stop stop() {
      return stop;
    }
  }

  private static final Name STEP = new Name("step");
  private static final Name RANK = new Name("rank");
  private static final Name WIDTH = new Name("width");
  private static final Name LINE = new Name("line");
  private static final Name STRIPS = new Name("strips");
  private static final Name UP = new Name("up");
  private final Name name;
  private final Name typeName;
  private final long width;
  private final long rank;
  private final Name stepRole;
  private final List<Strip> strips;
  private final List<Position> corners;
  private final List<Long> radii;
  private final List<Integer> cornerStations;
  private final List<Position> stations;
  private final List<Column> columns;
  private final Map<Position, RoadMeetings.Decision> meetings;
  private final List<Column> owned;

  private RoadDeck(Element road, Element type, RoadLine line, List<Strip> strips) {
    name = road.name();
    typeName = type.name();
    width = road.integer(WIDTH);
    rank = type.has(RANK) ? type.integer(RANK) : 0;
    stepRole = type.has(STEP) ? type.name(STEP) : STEP;
    this.strips = strips;
    corners = line.corners();
    radii = line.radii();
    cornerStations = line.cornerStations();

    // Each explicit host cell needs 20 bytes. Bound the offset walks before asking Path
    // to allocate them, including when a design has the largest possible width.
    if (width > Solved.MAX_BYTES / 20 / line.walk().size()) {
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
    columns = columns(line, band, nearest);
    meetings = Map.of();
    owned = columns;
  }

  private RoadDeck(RoadDeck bare, Map<Position, RoadMeetings.Decision> meetings) {
    name = bare.name;
    typeName = bare.typeName;
    width = bare.width;
    rank = bare.rank;
    stepRole = bare.stepRole;
    strips = bare.strips;
    corners = bare.corners;
    radii = bare.radii;
    cornerStations = bare.cornerStations;
    stations = bare.stations;
    columns = bare.columns;
    this.meetings = meetings;
    owned = meetings.isEmpty() ? columns : columns.stream().filter(this::owns).toList();
  }

  /// Lays a road or a peer using only its members and the named type's members. The caller handles
  /// removal and checks the resulting deck against the site's bounds.
  ///
  /// @throws Refusal if the line, limits or strips cannot make this deck
  public static RoadDeck lay(Element road, Element type) {
    RoadLine line = RoadLine.read(road, type);
    List<Strip> strips = RoadStrips.read(road, type, line.corners().getFirst());
    return new RoadDeck(road, type, line, strips);
  }

  /// The road's name.
  public Name name() {
    return name;
  }

  /// The full width in blocks.
  public long width() {
    return width;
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

  /// The written corners with their heights.
  public List<Position> corners() {
    return corners;
  }

  /// The radius of each corner, including zero at both ends.
  public List<Long> radii() {
    return radii;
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

  /// Settle this road against the other roads' bare decks. All original columns remain available,
  /// including losses. Only the returned deck carries the decisions.
  ///
  /// @throws Refusal if the heights conflict at a shared column
  public RoadDeck meet(List<RoadDeck> peers, int clearance) {
    var decisions = RoadMeetings.settle(this, peers, clearance);
    return new RoadDeck(this, decisions);
  }

  /// The road that builds this column at its joining height.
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

  /// Check the written corners, the complete deck, raised paint and steps against the site's
  /// inclusive bounds. Both the road and its peers can use the same geometry without a site.
  ///
  /// @throws Refusal at the first block outside the site
  public void requireWithin(Box site) {
    for (int i = 0; i < corners.size(); i++) {
      Position corner = corners.get(i);
      if (!inside(site, corner)) {
        throw new Refusal(
            new StopSubject(name, LINE, i),
            corner,
            "Corner " + (i + 1) + " of line is outside the site at " + corner + ".");
      }
    }
    // A short diagonal can fit its cells inside a site narrower than its declared width.
    long span = Math.max(site.max().x() - site.min().x(), site.max().z() - site.min().z()) + 1;
    if (width > span) {
      throw new Refusal(
          new StopSubject(name, WIDTH),
          site,
          "The road's width of " + width + " exceeds the site's horizontal span of " + span + ".");
    }

    for (Column column : columns) {
      Position at = column.at();
      if (!inside(site, at)) {
        throw new Refusal(
            new StopSubject(name, WIDTH),
            at,
            "The deck at width " + width + " leaves the site at " + at + ".");
      }
      Position paint = new Position(at.x(), at.y() + column.strip().up(), at.z());
      if (!inside(site, paint)) {
        throw new Refusal(
            raiseSubject(column.strip()),
            paint,
            "The strip "
                + column.strip().name().text()
                + " rises outside the site at "
                + paint
                + ".");
      }
      if (column.step().isPresent() && !inside(site, column.step().get())) {
        Position step = column.step().get();
        throw new Refusal(
            new StopSubject(typeName, STEP),
            step,
            "The step role leaves the site at " + step + ".");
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
    return new StopSubject(typeName, STRIPS, strips.indexOf(strip), UP);
  }

  /// Use the final heights on both sides of each face. A slant or turn may have its next higher
  /// column across the road, and one low column may serve several higher neighbors.
  private List<Column> columns(RoadLine line, List<Path.BandCell> band, int[] nearest) {
    var byColumn = new LinkedHashMap<Position, Column>();
    for (int i = 0; i < band.size(); i++) {
      Path.BandCell cell = band.get(i);
      Position plan = cell.at();
      Position at = new Position(plan.x(), stations.get(nearest[i]).y(), plan.z());
      Strip strip = stripAt(cell.across());
      byColumn.put(plan, new Column(at, nearest[i], cell.across(), strip, Optional.empty()));
    }

    var result = new ArrayList<Column>(band.size());
    for (Column column : byColumn.values()) {
      boolean low = lowSide(line, column, byColumn);
      Optional<Position> step = stepAt(column.at(), column.strip(), low);
      if (step.isPresent()) {
        result.add(
            new Column(column.at(), column.station(), column.offset(), column.strip(), step));
      } else {
        result.add(column);
      }
    }
    return List.copyOf(result);
  }

  /// Offsets belong to the walked band, independently of the station that sets the height.
  private Strip stripAt(long offset) {
    for (Strip strip : strips) {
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
  private boolean lowSide(RoadLine line, Column column, Map<Position, Column> byColumn) {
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
      if (strip.use() == Use.DRIVE && other.use() == Use.DRIVE && strip.up() != other.up()) {
        rise = laneRise(at, strip, beside.at(), other);
      }
      low |= rise == 1;
    }
    return low;
  }

  /// Between lanes, a change in the strips' raises can add to or cancel the deck's step. A curb or
  /// planter, by contrast, is a border and can stand above a neighboring lane.
  private long laneRise(Position at, Strip strip, Position beside, Strip other) {
    long raise = other.up() - strip.up();
    long rise = beside.y() - at.y();
    if (raise > 2 || raise + rise > 1) {
      throw new Refusal(
          raiseSubject(other),
          beside,
          "The raise up of strip "
              + other.name().text()
              + " makes a lane step of more than one block "
              + "between "
              + at
              + " and "
              + beside
              + ".");
    }
    return raise + rise;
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
              + at
              + ".");
    }
  }
}
