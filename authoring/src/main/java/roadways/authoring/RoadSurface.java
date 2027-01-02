package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;

/// Resolves the road's kit against its type and paints the columns that survive meetings.
public final class RoadSurface {
  /// The road's optional kit, including the registered default when omitted.
  public static final Member KIT = Member.optional(Member.kitFile(new Name("kit")));

  private static final Name LINES = new Name("lines");
  private static final Name ON_STRIP = new Name("on_strip");
  private static final Name AT = new Name("at");
  private static final Name PAINT = new Name("paint");
  private static final Name ON = new Name("on");
  private static final Name OFF = new Name("off");
  private static final Name RAILING = new Name("railing");

  /// One block of a strip, marking or step, in the state the kit gives it.
  public record Cell(Position at, Name role, BlockState block) {}

  record Mark(Name strip, Name paint, Rational at, long on, long off, int index) {
    long offset(Strip strip) {
      return strip.offset() + across(at, strip.width());
    }

    /// Only add the two lengths when their sum fits inside the measured run.
    boolean covers(int distance) {
      if (distance < on) {
        return true;
      }
      return off <= distance - on && distance % (on + off) < on;
    }
  }

  private final RoadDeck deck;
  private final Kit kit;
  private final Position start;
  private final Name owner;
  private Map<Name, List<Mark>> marks = Map.of();
  private @Nullable WidenedMarks<Mark> widening;
  private final Map<Strip, Map<Long, List<Mark>>> byOffset = new LinkedHashMap<>();
  private final Map<Position, Column> tapered = new LinkedHashMap<>();
  private final Map<Position, Mark> repairs = new LinkedHashMap<>();
  private final Map<Mark, List<Position>> solids = new LinkedHashMap<>();

  private RoadSurface(Element owner, RoadDeck deck, Position start) {
    this.deck = deck;
    kit = owner.kitOrDefault(KIT);
    this.start = start;
    this.owner = owner.name();
  }

  /// Paint in deck order, bottom up within each column. Check the deck against the assembly before
  /// expanding its raised strips. The road adds railings after surveying support.
  ///
  /// @throws Refusal for an invalid marking or any missing role, even one this line does not draw
  public static List<Cell> paint(Element road, Element type, RoadDeck deck) {
    var surface = new RoadSurface(road, deck, deck.corners().getFirst());
    surface.resolve(type);
    surface.widening = widenedMarks(type, deck, surface.marks);
    return surface.cells();
  }

  /// A junction uses its own kit for all the roles on a named road, including the unused ones.
  static void requireRoles(Element junction, Element type, RoadDeck deck, Position center) {
    new RoadSurface(junction, deck, center).resolve(type);
  }

  /// Resolve every role before laying the first column, including hidden and unused markings.
  private void resolve(Element type) {
    for (Strip strip : deck.strips()) {
      require(strip.paint());
      if (strip.fixtureRow()) {
        checkFooting(strip.paint(), start);
      }
    }
    int auxiliary = RoadStrips.auxiliaryIndex(type);
    if (auxiliary >= 0) {
      require(type.record(new Name("strips"), auxiliary).name(PAINT));
    }
    require(deck.stepRole());
    require(type.has(RAILING) ? type.name(RAILING) : RAILING);

    marks = readMarks(type, deck);
    if (type.has(LINES)) {
      for (int i = 0; i < type.count(LINES); i++) {
        require(type.record(LINES, i).name(PAINT));
      }
    }
  }

  /// A fixture needs the full top at deck level, including where a line covers its paint.
  private void checkFooting(Name paint, Position at) {
    if (!supportsFixture(kit, paint)) {
      throw new Refusal(
          new StopSubject(owner, KIT.name()),
          at,
          "The fixture row needs a full top at road level. Use a full block for paint "
              + paint.text()
              + " in kit "
              + kit.name().text()
              + ".");
    }
  }

  /// A suggested fixture row must pass the same footing check as a row the builder wrote.
  static boolean supportsFixture(Kit kit, Name paint) {
    if (!kit.hasRole(paint)) {
      return false;
    }
    var block = kit.role(paint);
    return RoadMaterials.bearsLane(block)
        && RoadMaterials.walkingHeight(block) == 16
        && (!block.block().endsWith("_stairs") || block.property("half", "bottom").equals("top"));
  }

  static boolean hasLines(Element type) {
    return type.has(LINES) && type.count(LINES) > 0;
  }

  /// A peer's marking geometry can be checked without reading its kit or any other file.
  static void validateMarks(Element type, RoadDeck deck) {
    widenedMarks(type, deck, readMarks(type, deck));
  }

  /// Check every column before a peer can vote. Painting reuses this index after resolving all
  /// written roles, including those hidden by a later line.
  private static @Nullable WidenedMarks<Mark> widenedMarks(
      Element type, RoadDeck deck, Map<Name, List<Mark>> marks) {
    if (!deck.widened() || marks.isEmpty()) {
      return null;
    }
    var lines =
        new WidenedMarks<>(
            type.name(),
            deck.corners().getFirst(),
            marks,
            mark -> new WidenedMarks.Pattern(mark.at(), mark.on(), mark.off()),
            Mark::offset);
    for (var column : deck.columns()) {
      lines.offer(column.strip(), column.offset());
    }
    return lines;
  }

  private static Map<Name, List<Mark>> readMarks(Element type, RoadDeck deck) {
    return readMarks(type, deck.strips(), deck.corners().getFirst());
  }

  /// The strip widths and marking rules are fixed when a drawing opens.
  static void validateMarks(Element type, List<Strip> strips, Position start) {
    readMarks(type, strips, start);
  }

  private static Map<Name, List<Mark>> readMarks(
      Element type, List<Strip> section, Position start) {
    var marks = new HashMap<Name, List<Mark>>();
    if (!hasLines(type)) {
      return marks;
    }
    var strips = new LinkedHashSet<Name>();
    for (Strip strip : section) {
      strips.add(strip.name());
    }
    int auxiliary = RoadStrips.auxiliaryIndex(type);
    if (auxiliary >= 0) {
      strips.add(type.record(new Name("strips"), auxiliary).name(new Name("name")));
    }
    for (int i = 0; i < type.count(LINES); i++) {
      RecordValue row = type.record(LINES, i);
      mark(type, i, row, strips, start, marks);
    }
    return marks;
  }

  private void require(Name role) {
    if (!kit.hasRole(role)) {
      throw new Refusal(
          new StopSubject(owner, KIT.name()),
          start,
          "The kit " + kit.name().text() + " lacks the role " + role.text() + ".");
    }
  }

  /// Keep the fraction so a marking follows its strip as the strip moves or narrows.
  private static void mark(
      Element type,
      int index,
      RecordValue row,
      Set<Name> strips,
      Position start,
      Map<Name, List<Mark>> marks) {
    Name strip = row.name(ON_STRIP);
    if (!strips.contains(strip)) {
      throw invalid(type, start, index, ON_STRIP, "Unknown strip " + strip.text() + ".");
    }
    Rational at = row.number(AT);
    if (at.numerator() < 0 || at.numerator() > at.denominator()) {
      throw invalid(type, start, index, AT, "The fraction at must be between 0 and 1.");
    }
    long on = row.has(ON) ? row.integer(ON) : 1;
    long off = row.has(OFF) ? row.integer(OFF) : 0;
    if (on < 1) {
      throw invalid(type, start, index, ON, "The painted length on must be at least 1.");
    }
    if (off < 0) {
      throw invalid(type, start, index, OFF, "The gap length off must be at least 0.");
    }

    Name paint = row.name(PAINT);
    marks
        .computeIfAbsent(strip, _ -> new ArrayList<>())
        .add(new Mark(strip, paint, at, on, off, index));
  }

  private static Refusal invalid(Element type, Position start, int row, Name field, String reason) {
    return new Refusal(
        new StopSubject(type.name(), LINES, row, field),
        start,
        "Marking " + (row + 1) + " in lines. " + reason);
  }

  /// Multiply before rounding, with halves going right. A fraction can use all 64 bits.
  private static long across(Rational at, long width) {
    var denominator = BigInteger.valueOf(at.denominator());
    return BigInteger.valueOf(at.numerator())
        .multiply(BigInteger.valueOf(width - 1))
        .add(denominator.shiftRight(1))
        .divide(denominator)
        .longValueExact();
  }

  private List<Cell> cells() {
    var cells = new ArrayList<Cell>();
    var samples = samples();
    var connected = movingOffsets() ? connect(samples) : Map.<Position, Mark>of();
    for (Column column : deck.ownedColumns()) {
      Position at = column.at();
      Strip strip = column.strip();
      for (long up = 0; up < strip.up(); up++) {
        var place = new Position(at.x(), at.y() + up, at.z());
        cells.add(cell(place, strip.paint()));
      }
      var top = new Position(at.x(), at.y() + strip.up(), at.z());
      var mark = movingOffsets() ? connected.get(plan(column)) : marking(column, samples);
      Name paint = mark == null || deck.crossed(column) ? strip.paint() : mark.paint();
      if (mark != null && strip.fixtureRow()) {
        checkFooting(paint, top);
      }
      var block =
          SurfaceHeight.top(kit, paint, strip.actual(), new StopSubject(owner, KIT.name()), top);
      cells.add(new Cell(top, paint, block));
      column.step().ifPresent(step -> cells.add(cell(step, deck.stepRole())));
    }
    return List.copyOf(cells);
  }

  private boolean movingOffsets() {
    return deck.tapered() || deck.slantedWidth();
  }

  /// Collect the offsets to walk before suppressing paint at a crossing.
  private Set<Long> markedOffsets() {
    var offsets = new LinkedHashSet<Long>();
    var seen = new LinkedHashSet<Strip>();
    for (Column column : deck.columns()) {
      Strip strip = column.strip();
      if (movingOffsets() && marks.containsKey(strip.name())) {
        tapered.put(plan(column), column);
      }
      if (seen.add(strip)) {
        offsets.addAll(widening == null ? index(strip).keySet() : widening.index(strip).keySet());
      }
    }
    return offsets;
  }

  private Map<Position, RoadPaint.Sample> samples() {
    // A cardinal widening uses the station directly and needs no offset walks.
    if (marks.isEmpty() || deck.widened() && !deck.slantedWidth()) {
      return Map.of();
    }
    var offsets = markedOffsets();
    if (offsets.isEmpty()) {
      return Map.of();
    }
    if (deck.slantedWidth()) {
      // A returning edge can take a nominal auxiliary cell. It belongs to neither stripe.
      tapered
          .values()
          .removeIf(column ->
              column.offset() < column.strip().offset()
                  || column.offset() >= column.strip().offset() + column.strip().width());
    }
    if (deck.tapered()) {
      // A repaired notch can join a solid but must never supply a new distance sample.
      for (Column original : deck.fullColumns()) {
        var at = plan(original);
        var column = tapered.get(at);
        if (column != null && column.offset() != original.offset()) {
          tapered.remove(at);
          reserveRepair(at, column, original.offset());
        }
      }
    }
    return RoadPaint.measure(deck, offsets);
  }

  /// Group lines once per distinct strip placement, preserving their written precedence.
  private Map<Long, List<Mark>> index(Strip strip) {
    return byOffset.computeIfAbsent(
        strip,
        key -> {
          var result = new LinkedHashMap<Long, List<Mark>>();
          for (var mark : marks.getOrDefault(key.name(), List.of())) {
            result.computeIfAbsent(mark.offset(key), _ -> new ArrayList<>()).add(mark);
          }
          return result;
        });
  }

  private Collection<Mark> candidates(Column column) {
    if (widening != null) {
      return widening.candidates(column.strip(), column.offset());
    }
    return index(column.strip()).getOrDefault(column.offset(), List.of());
  }

  /// Only the written outer fraction on the clipped side can claim a repaired column. A different
  /// fraction rounded onto this edge reserves the cell even during a dash gap.
  private void reserveRepair(Position at, Column column, long original) {
    boolean left = original < column.offset();
    Mark edge = null;
    for (var mark : index(column.strip()).getOrDefault(column.offset(), List.of())) {
      var fraction = mark.at();
      long edgeFraction = left ? 0 : fraction.denominator();
      if (fraction.numerator() != edgeFraction) {
        return;
      }
      if (mark.off() == 0) {
        edge = mark;
      }
    }
    if (edge != null) {
      repairs.put(at, edge);
    }
  }

  /// Gather the complete stripe before suppressing crossing paint and losing columns.
  private Map<Position, Mark> connect(Map<Position, RoadPaint.Sample> samples) {
    var painted = new LinkedHashMap<Position, Mark>();
    var reserved = new LinkedHashSet<Position>();
    for (var entry : tapered.entrySet()) {
      var column = entry.getValue();
      if (!candidates(column).isEmpty()) {
        reserved.add(entry.getKey());
      }
      var mark = marking(column, samples);
      if (mark != null) {
        painted.put(entry.getKey(), mark);
      }
    }
    RoadConnect.join(tapered, samples, solids, painted, reserved, repairs);
    return painted;
  }

  /// Keep every solid sample for continuity, even when a later marking wins its paint.
  private @Nullable Mark marking(Column column, Map<Position, RoadPaint.Sample> samples) {
    Mark winner = null;
    boolean cardinal = deck.widened() && !deck.slantedWidth();
    var sample = samples.get(plan(column));
    if (!cardinal && (sample == null || sample.offset() != column.offset())) {
      return null;
    }
    int distance = cardinal ? column.station() : Objects.requireNonNull(sample).distance();
    for (Mark mark : candidates(column)) {
      if (mark.covers(distance)
          && (sample == null || !sample.elbow() || bridges(column, mark, sample, samples))) {
        if (movingOffsets() && mark.off() == 0) {
          solids.computeIfAbsent(mark, _ -> new ArrayList<>()).add(plan(column));
        }
        winner = mark;
      }
    }
    return winner;
  }

  private static Position plan(Column column) {
    var at = column.at();
    return new Position(at.x(), 0, at.z());
  }

  /// A moving marking can need the elbow when it leaves one of the diagonal endpoints behind.
  private boolean bridges(
      Column column, Mark mark, RoadPaint.Sample elbow, Map<Position, RoadPaint.Sample> samples) {
    Name strip = column.strip().name();
    boolean before = selected(Objects.requireNonNull(elbow.before()), strip, mark, samples);
    boolean after = selected(Objects.requireNonNull(elbow.after()), strip, mark, samples);
    if (before == after) {
      return false;
    }
    Position end = Objects.requireNonNull(before ? elbow.before() : elbow.after());
    for (int dx = -1; dx <= 1; dx++) {
      for (int dz = -1; dz <= 1; dz++) {
        var other = new Position(column.at().x() + dx, 0, column.at().z() + dz);
        if (!selected(other, strip, mark, samples)
            || Objects.requireNonNull(samples.get(other)).offset() == elbow.offset()) {
          continue;
        }
        if (Math.abs(other.x() - end.x()) > 1 || Math.abs(other.z() - end.z()) > 1) {
          return true;
        }
      }
    }
    return false;
  }

  /// Check the actual section at the adjacent sample, including any loss of the strip itself.
  private boolean selected(
      Position at, Name strip, Mark mark, Map<Position, RoadPaint.Sample> samples) {
    var sample = samples.get(at);
    var column = tapered.get(at);
    return sample != null
        && !sample.elbow()
        && column != null
        && column.strip().name().equals(strip)
        && sample.offset() == column.offset()
        && mark.offset(column.strip()) == column.offset();
  }

  private Cell cell(Position at, Name role) {
    return new Cell(at, role, kit.role(role));
  }
}
