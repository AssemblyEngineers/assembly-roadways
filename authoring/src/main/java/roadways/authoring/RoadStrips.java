package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Allocates the road's odd width across the type's strips, without expanding wide strips into
/// individual offsets.
final class RoadStrips {
  private static final Name STRIPS = new Name("strips");
  private static final Name WIDTH = new Name("width");
  private static final Name NAME = new Name("name");
  private static final Name UP = new Name("up");
  private static final Name PAINT = new Name("paint");
  private static final Name USE = new Name("use");
  private static final Name FIXTURES = new Name("fixtures");
  private static final Name AUXILIARY = new Name("auxiliary");

  private RoadStrips() {}

  /// Check the saved declarations against all the type's strips, including those absent from the
  /// tapered band. A withdrawn road has no declarations.
  static void requireSlots(RoadDetail detail, Element type) throws LoweringRefusal {
    if (detail.removed()) {
      return;
    }
    var declared = new TreeSet<Name>(Comparator.comparing(Name::text));
    for (int i = 0; i < type.count(STRIPS); i++) {
      var row = type.record(STRIPS, i);
      if (row.choice(USE) != Use.DRIVE.ordinal() && !disabled(row)) {
        declared.add(row.name(NAME));
      }
    }
    var saved = detail.slots().stream().map(RoadDetail.Slot::name).toList();
    if (!saved.equals(List.copyOf(declared))) {
      throw new LoweringRefusal(
          "The saved slots differ from the road type. Restore the matching road files.");
    }
  }

  /// Before a route or turn has a walked line, no specific width can be recommended.
  static List<Strip> read(Name road, long width, Element type, Position start) {
    return read(road, width, type, start, 0);
  }

  /// Count all fixed widths before suggesting an edit. Their sum may exceed the largest integer a
  /// single strip can ask for. A zero limit means the walked line is still unknown.
  static List<Strip> read(Name road, long width, Element type, Position start, long limit) {
    return read(road, width, type, start, limit, null);
  }

  static List<Strip> read(
      Name road, long width, Element type, Position start, long limit, @Nullable Element owner) {
    var subject = new StopSubject(road, WIDTH);
    if (width < 1 || width % 2 == 0 || width / 2 > RoadLine.MAX_RADIUS) {
      throw new Refusal(
          subject,
          start,
          "The width must be odd, at least 1 and within the walked band's reach. Got "
              + width
              + ".");
    }

    int count = type.count(STRIPS);
    if (count == 0) {
      throw new Refusal(
          new StopSubject(type.name(), STRIPS),
          start,
          "The road type needs at least one strip in strips.");
    }

    var fixedWidth = BigInteger.ZERO;
    int flexible = -1;
    boolean hasAuxiliary = false;
    var names = new HashSet<Name>();
    for (int i = 0; i < count; i++) {
      RecordValue row = type.record(STRIPS, i);
      Name name = row.name(NAME);
      if (!names.add(name)) {
        throw invalid(type, start, i, NAME, "The strip name " + name.text() + " occurs twice.");
      }
      if (auxiliary(row)) {
        checkAuxiliary(type, start, i, row, hasAuxiliary);
        hasAuxiliary = true;
        continue;
      }
      checkFixtureRow(type, start, i, row);
      if (!row.has(WIDTH)) {
        if (flexible >= 0) {
          throw invalid(type, start, i, WIDTH, "Only one strip may omit its width.");
        }
        flexible = i;
        continue;
      }

      long fixed = row.integer(WIDTH);
      if (invalidWidth(row, fixed)) {
        throw invalid(
            type, start, i, WIDTH, "The width of strip " + name.text() + " must be positive.");
      }
      fixedWidth = fixedWidth.add(BigInteger.valueOf(fixed));
    }
    return resolve(road, width, type, start, limit, owner, fixedWidth, flexible >= 0);
  }

  /// Check the available through width before converting the remainder back to a long.
  private static List<Strip> resolve(
      Name road,
      long width,
      Element type,
      Position start,
      long limit,
      @Nullable Element owner,
      BigInteger fixedWidth,
      boolean hasRemainder) {
    var subject = new StopSubject(road, WIDTH);
    var available = BigInteger.valueOf(width).subtract(fixedWidth);
    if (available.signum() < 0 || hasRemainder && available.signum() == 0) {
      throw new Refusal(subject, start, tooNarrow(road, width, fixedWidth, hasRemainder, limit));
    }
    if (!hasRemainder && available.signum() != 0) {
      throw new Refusal(
          subject,
          start,
          "Road " + road.text() + " has width " + width + ". " + fixedWidthEdit(fixedWidth, limit));
    }
    return allocate(type, start, width, available.longValueExact(), owner);
  }

  static boolean auxiliary(RecordValue row) {
    return row.has(AUXILIARY) && row.choice(AUXILIARY) == 1;
  }

  /// The auxiliary strip never takes the remainder. Its width comes only from the road.
  private static void checkAuxiliary(
      Element type, Position start, int index, RecordValue row, boolean alreadyPresent) {
    String name = row.name(NAME).text();
    if (alreadyPresent
        || row.choice(USE) != Use.DRIVE.ordinal()
        || row.has(WIDTH)
        || fixtureRow(row)) {
      throw invalid(
          type,
          start,
          index,
          AUXILIARY,
          "Use just one auxiliary drive strip without a width or fixtures. Check " + name + ".");
    }
    if (SurfaceHeight.requested(row, 0).numerator() != 0) {
      throw invalid(type, start, index, UP, "Set up = 0 for auxiliary strip " + name + ".");
    }
  }

  /// A dormant auxiliary still declares a strip name and a kit role.
  static int auxiliaryIndex(Element type) {
    for (int i = 0; i < type.count(STRIPS); i++) {
      if (auxiliary(type.record(STRIPS, i))) {
        return i;
      }
    }
    return -1;
  }

  /// Resolve the auxiliary paint with the same kit as the through section.
  static Strip auxiliary(Element type, Position start, @Nullable Element owner, Name road) {
    int index = auxiliaryIndex(type);
    if (index >= 0) {
      var row = type.record(STRIPS, index);
      var paint = row.name(PAINT);
      var up = SurfaceHeight.requested(row, 0);
      var actual =
          SurfaceHeight.actual(
              owner, paint, up, new StopSubject(type.name(), STRIPS, index, UP), start);
      return new Strip(row.name(NAME), Use.DRIVE, 0, 0, up, actual, paint, false, false);
    }
    throw new Refusal(
        new StopSubject(road, new Name("widen")),
        start,
        "Road "
            + road.text()
            + " needs a named auxiliary drive strip in "
            + type.name().text()
            + ".");
  }

  static boolean fixtureRow(RecordValue row) {
    return row.has(FIXTURES) && row.choice(FIXTURES) == 1;
  }

  static boolean disabled(RecordValue row) {
    return fixtureRow(row) && row.has(WIDTH) && row.integer(WIDTH) == 0;
  }

  static boolean invalidWidth(RecordValue row, long fixed) {
    return fixed < 1 && !disabled(row);
  }

  /// A fixture row reserves a fixed part of the edge, with its top at the deck surface.
  static void checkFixtureRow(Element type, Position start, int index, RecordValue row) {
    if (!fixtureRow(row)) {
      return;
    }
    if (row.choice(USE) != Use.EDGE.ordinal()) {
      throw invalid(type, start, index, USE, "Set use = edge for a fixture row.");
    }
    if (!row.has(WIDTH) || row.integer(WIDTH) < 0) {
      throw invalid(
          type, start, index, WIDTH, "Set the fixture row width in blocks. Use 0 to turn it off.");
    }
    if (SurfaceHeight.requested(row, 0).numerator() != 0) {
      throw invalid(
          type, start, index, UP, "Set up = 0 on the fixture row so posts stand at road level.");
    }
  }

  /// Only a flexible strip can absorb the extra block needed to make an even minimum odd.
  private static String tooNarrow(
      Name road, long width, BigInteger fixed, boolean flexible, long limit) {
    String reason = "Road " + road.text() + " has width " + width + ". ";
    if (!flexible) {
      return reason + fixedWidthEdit(fixed, limit);
    }
    var minimum = fixed.add(BigInteger.ONE).setBit(0);
    String needed =
        "The fixed strips take " + fixed + " blocks and the remaining strip needs at least 1. ";
    if (minimum.compareTo(BigInteger.valueOf(limit)) > 0) {
      return reason
          + needed
          + "Choose a different type or reduce the fixed widths to leave room for the remaining strip.";
    }
    return reason
        + needed
        + "Set width to an odd number of at least "
        + minimum
        + " or choose a different type.";
  }

  private static String fixedWidthEdit(BigInteger fixed, long limit) {
    String reason = "The fixed strips need exactly " + fixed + " blocks. ";
    if (limit > 0 && fixed.compareTo(BigInteger.valueOf(limit)) > 0) {
      return reason
          + "Choose a different type or reduce the fixed widths to fit an odd road width.";
    }
    if (limit == 0 || !fixed.testBit(0)) {
      return reason
          + "Choose a different type or adjust the fixed widths to fit an odd road width.";
    }
    return reason + "Set width to " + fixed + " or choose a different type.";
  }

  /// The left edge starts at the most negative offset. Advance by each strip's full width.
  private static List<Strip> allocate(
      Element type, Position start, long width, long remainder, @Nullable Element owner) {
    var strips = new ArrayList<Strip>();
    long offset = -(width / 2);
    var openings = WalkRules.openings(type);
    for (int i = 0; i < type.count(STRIPS); i++) {
      RecordValue row = type.record(STRIPS, i);
      if (disabled(row) || auxiliary(row)) {
        continue;
      }
      long size = row.has(WIDTH) ? row.integer(WIDTH) : remainder;
      Rational up = SurfaceHeight.requested(row, 0);
      if (up.numerator() < 0) {
        throw invalid(
            type,
            start,
            i,
            UP,
            "The raise up of strip " + row.name(NAME).text() + " must be at least 0.");
      }
      Use use = Use.values()[row.choice(USE)];
      strips.add(
          new Strip(
              row.name(NAME),
              use,
              offset,
              size,
              up,
              SurfaceHeight.actual(
                  owner, row.name(PAINT), up, new StopSubject(type.name(), STRIPS, i, UP), start),
              row.name(PAINT),
              openings[i],
              use == Use.WALK && !row.has(UP),
              fixtureRow(row)));
      offset += size;
    }
    return List.copyOf(strips);
  }

  private static Refusal invalid(Element type, Position at, int row, Name field, String message) {
    return new Refusal(
        new StopSubject(type.name(), STRIPS, row, field),
        at,
        "Strip " + (row + 1) + " in strips. " + message);
  }
}
