package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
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

  private record Mark(Name paint, Rational at, long on, long off) {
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
  private Map<Name, List<Mark>> marks;

  private RoadSurface(Element owner, RoadDeck deck, Position start) {
    this.deck = deck;
    kit = owner.kitOrDefault(KIT);
    this.start = start;
    this.owner = owner.name();
  }

  /// Paint in deck order, bottom up within each column. Check the deck against the site before
  /// expanding its raised strips. A carrier can place railings once it knows the hanging spans.
  ///
  /// @throws Refusal for an invalid marking or any missing role, even one this line does not draw
  public static List<Cell> paint(Element road, Element type, RoadDeck deck) {
    var surface = new RoadSurface(road, deck, deck.corners().getFirst());
    surface.resolve(type);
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

  /// A peer's marking geometry can be checked without reading its kit or any other file.
  static void validateMarks(Element type, RoadDeck deck) {
    readMarks(type, deck);
  }

  private static Map<Name, List<Mark>> readMarks(Element type, RoadDeck deck) {
    var marks = new HashMap<Name, List<Mark>>();
    if (!type.has(LINES)) {
      return marks;
    }
    var strips = new HashMap<Name, Strip>();
    for (Strip strip : deck.strips()) {
      strips.put(strip.name(), strip);
    }
    for (int i = 0; i < type.count(LINES); i++) {
      RecordValue row = type.record(LINES, i);
      mark(type, i, row, strips.get(row.name(ON_STRIP)), deck.corners().getFirst(), marks);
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
      Strip strip,
      Position start,
      Map<Name, List<Mark>> marks) {
    if (strip == null) {
      throw invalid(
          type, start, index, ON_STRIP, "Unknown strip " + row.name(ON_STRIP).text() + ".");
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
    marks.computeIfAbsent(strip.name(), _ -> new ArrayList<>()).add(new Mark(paint, at, on, off));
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
    for (Column column : deck.ownedColumns()) {
      Position at = column.at();
      Strip strip = column.strip();
      for (long up = 0; up < strip.up(); up++) {
        var place = new Position(at.x(), at.y() + up, at.z());
        cells.add(cell(place, strip.paint()));
      }
      var top = new Position(at.x(), at.y() + strip.up(), at.z());
      cells.add(cell(top, visible(column, samples.get(column.at()))));
      column.step().ifPresent(step -> cells.add(cell(step, deck.stepRole())));
    }
    return List.copyOf(cells);
  }

  /// Only walk offsets used by a marking, even if many lines overlap in a narrow section.
  private Map<Position, RoadPaint.Sample> samples() {
    if (marks.isEmpty()) {
      return Map.of();
    }
    var offsets = new LinkedHashSet<Long>();
    var seen = new LinkedHashSet<Strip>();
    for (Column column : deck.columns()) {
      Strip strip = column.strip();
      if (seen.add(strip)) {
        for (Mark mark : marks.getOrDefault(strip.name(), List.of())) {
          offsets.add(mark.offset(strip));
        }
      }
    }
    return RoadPaint.measure(deck, offsets);
  }

  /// The last active marking wins. Suppress crossings only after measuring the complete stripe.
  private Name visible(Column column, RoadPaint.Sample sample) {
    Name role = column.strip().paint();
    if (sample == null || sample.offset() != column.offset() || deck.crossed(column)) {
      return role;
    }
    for (Mark mark : marks.getOrDefault(column.strip().name(), List.of())) {
      if (column.offset() == mark.offset(column.strip()) && mark.covers(sample.distance())) {
        role = mark.paint();
      }
    }
    return role;
  }

  private Cell cell(Position at, Name role) {
    return new Cell(at, role, kit.role(role));
  }
}
