package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.function.IntSupplier;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// The member-only markings and fittings. Their dimensions are measured in the walked band.
record JunctionStyle(
    List<Mark> marks, List<Fitting> parts, int driveOn, @Nullable JunctionRing ring) {
  static final JunctionStyle EMPTY = new JunctionStyle(List.of(), List.of(), 0);
  private static final Name MARKS = new Name("marks");
  private static final Name PARTS = new Name("parts");

  /// A transverse pattern over the selected travel strips.
  record Mark(
      Name name,
      int back,
      int deep,
      boolean entering,
      long on,
      long off,
      Name paint,
      Rational requested,
      Rational actual) {
    Mark(Name name, int back, int deep, boolean entering, long on, long off, Name paint, int up) {
      this(name, back, deep, entering, on, off, paint, new Rational(up, 1), new Rational(up, 1));
    }

    int up() {
      return Math.toIntExact(actual.ceil());
    }

    boolean needsStep() {
      return SurfaceHeight.needsStep(new Rational(0, 1), actual);
    }

    int extent() {
      // Peers can reserve only the written height. Rounding the paint must keep the same arms.
      return back + deep - 1 + Math.toIntExact(requested.ceil());
    }

    boolean paints(long index) {
      return index % (on + off) < on;
    }
  }

  /// A kit part on the near side, far side or both sides of an approach.
  record Fitting(Name part, int back, int side) {}

  JunctionStyle(List<Mark> marks, List<Fitting> parts, int driveOn) {
    this(marks, parts, driveOn, null);
  }

  boolean hasParts() {
    return !parts.isEmpty() || ring != null && ring.centerPart().isPresent();
  }

  /// Validate all fields and sums before narrowing station counts or allocating a band.
  static JunctionStyle read(Element type, Position at, Box site, IntSupplier driveOn) {
    return read(type, at, site, driveOn, null);
  }

  static JunctionStyle read(
      Element type, Position at, Box site, IntSupplier driveOn, @Nullable Element owner) {
    long span = Math.max(site.max().x() - site.min().x(), site.max().z() - site.min().z()) + 1;
    var marks = new ArrayList<Mark>();
    var names = new HashSet<Name>();
    if (type.has(MARKS)) {
      for (int i = 0; i < type.count(MARKS); i++) {
        var mark = mark(type, at, span, type.record(MARKS, i), owner);
        if (!names.add(mark.name())) {
          throw invalid(type, at, MARKS, "Repeated mark " + mark.name().text() + ".");
        }
        marks.add(mark);
      }
    }
    var parts = new ArrayList<Fitting>();
    if (type.has(PARTS)) {
      for (int i = 0; i < type.count(PARTS); i++) {
        var row = type.record(PARTS, i);
        long back = row.integer(new Name("back"));
        var name = row.name(new Name("part"));
        if (!stationDistance(back, span)) {
          throw invalid(
              type,
              at,
              PARTS,
              "Part " + name.text() + " needs a positive back within the assembly.");
        }
        parts.add(new Fitting(name, (int) back, choice(row, "side")));
      }
    }
    var ring = JunctionRing.read(type, at, owner);
    return new JunctionStyle(List.copyOf(marks), List.copyOf(parts), driveOn.getAsInt(), ring);
  }

  private static Mark mark(
      Element type, Position at, long span, RecordValue row, @Nullable Element owner) {
    Name name = row.name(new Name("name"));
    long back = row.integer(new Name("back"));
    long deep = row.integer(new Name("deep"));
    long on = field(row, "on", 1);
    long off = field(row, "off", 0);
    var up = SurfaceHeight.requested(row, 0);
    boolean entering = choice(row, "lanes") == 1;
    String label = "Mark " + name.text();
    if (!stationDistance(back, span) || !stationDistance(deep, span)) {
      throw invalid(type, at, MARKS, label + " needs positive back and deep within the assembly.");
    }
    if (on < 1 || off < 0 || on > span || off > span || off > Long.MAX_VALUE - on) {
      throw invalid(
          type, at, MARKS, label + " needs positive on and nonnegative off within the assembly.");
    }
    if (up.numerator() < 0 || up.ceil() > 1 || entering && up.numerator() != 0) {
      throw invalid(type, at, MARKS, label + " needs up from 0 to 1, with lanes = all for a rise.");
    }
    var paint = row.name(new Name("paint"));
    var actual = SurfaceHeight.actual(owner, paint, up, new StopSubject(type.name(), MARKS), at);
    if (back + deep - 1 + up.ceil() >= Solved.MAX_STATIONS) {
      throw invalid(type, at, MARKS, label + " extends beyond the longest road.");
    }
    return new Mark(name, (int) back, (int) deep, entering, on, off, paint, up, actual);
  }

  private static boolean stationDistance(long value, long span) {
    return value > 0 && value <= span && value < Solved.MAX_STATIONS;
  }

  private static long field(RecordValue row, String label, long fallback) {
    var name = new Name(label);
    return row.has(name) ? row.integer(name) : fallback;
  }

  private static int choice(RecordValue row, String label) {
    var name = new Name(label);
    return row.has(name) ? row.choice(name) : 0;
  }

  private static RoadDeck.Refusal invalid(Element type, Position at, Name member, String reason) {
    return new RoadDeck.Refusal(new StopSubject(type.name(), member), at, reason);
  }
}
