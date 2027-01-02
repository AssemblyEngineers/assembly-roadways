package roadways.authoring;

import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;

/// The written cross section and the strip boundaries it implies at a joint.
final class CheckedStrips {
  private static final Name STRIPS = new Name("strips");
  private static final Name WIDTH = new Name("width");
  private static final Name PAINT = new Name("paint");
  private static final Name LINES = new Name("lines");
  private static final Name STEP = new Name("step");
  private static final Name UP = new Name("up");
  private static final Name ON = new Name("on");
  private static final Name OFF = new Name("off");

  private record Span(Name name, RoadLanes.Strip strip, long width, List<Mark> marks) {
    int use() {
      return strip.use();
    }
  }

  record Mark(Name strip, Rational fraction, long on, long off, String paint, int index) {
    /// Compare the exact fraction even for a denominator close to the largest integer.
    long offset(long width) {
      var numerator =
          BigInteger.valueOf(fraction.numerator()).multiply(BigInteger.valueOf(width - 1));
      var denominator = BigInteger.valueOf(fraction.denominator());
      return numerator.add(denominator.shiftRight(1)).divide(denominator).longValueExact();
    }

    boolean active(int distance) {
      if (distance < on) {
        return true;
      }
      return off <= distance - on && distance % (on + off) < on;
    }
  }

  private final List<Span> spans;
  private final Map<Name, List<Mark>> markings;
  private final Map<RoadDeck.Strip, Map<Long, List<Mark>>> byOffset = new LinkedHashMap<>();
  private final long width;
  private final long[] full;

  boolean plainShoulders() {
    return spans.size() == 3
        && spans.getFirst().use() == 1
        && spans.getLast().use() == 1
        && spans.getFirst().width() == 1
        && spans.getLast().width() == 1
        && spans.get(1).use() == 0
        && spans.stream().allMatch(s -> s.strip().raise() == 0);
  }

  private CheckedStrips(List<Span> spans, long width, Map<Name, List<Mark>> markings) {
    this.spans = spans;
    this.markings = markings;
    this.width = width;
    full = new long[spans.size() + 1];
    full[0] = -(width / 2);
    for (int i = 0; i < spans.size(); i++) {
      full[i + 1] = full[i] + spans.get(i).width();
    }
  }

  /// Resolve the optional remainder before using any strip as a partner.
  static CheckedStrips read(Element type, long width) {
    return read(type, width, null, null);
  }

  static CheckedStrips read(
      Element type, long width, @Nullable Element road, @Nullable Element heightOwner) {
    var records = new ArrayList<RecordValue>();
    long remaining = width;
    int missing = 0;
    for (int i = 0; i < type.count(STRIPS); i++) {
      var record = type.record(STRIPS, i);
      records.add(record);
      if (RoadStrips.auxiliary(record)) {
        continue;
      }
      if (!record.has(WIDTH)) {
        missing++;
        continue;
      }
      long fixed = record.integer(WIDTH);
      if (RoadStrips.invalidWidth(record, fixed) || fixed > remaining) {
        throw new IllegalArgumentException("Invalid strip width");
      }
      remaining -= fixed;
    }
    if (missing != (remaining == 0 ? 0 : 1)) {
      throw new IllegalArgumentException("The strips do not fill the road");
    }

    return spans(type, width, records, remaining, road, heightOwner);
  }

  /// Validate names and raises before binding markings to their strips.
  private static CheckedStrips spans(
      Element type,
      long width,
      List<RecordValue> records,
      long remaining,
      @Nullable Element road,
      @Nullable Element heightOwner) {
    var markings = markings(type);
    var step = type.has(STEP) ? type.name(STEP).text() : STEP.text();
    var spans = new ArrayList<Span>();
    var names = new HashSet<Name>();
    int group = 0;
    int walkGroup = 0;
    var openings = WalkRules.openings(type);
    var start = road == null ? new Position(0, 0, 0) : road.positions(new Name("line")).getFirst();
    for (int index = 0; index < records.size(); index++) {
      var record = records.get(index);
      RoadStrips.checkFixtureRow(type, start, index, record);
      if (RoadStrips.auxiliary(record)) {
        names.add(record.name(new Name("name")));
        continue;
      }
      if (RoadStrips.disabled(record)) {
        continue;
      }
      int use = record.choice(new Name("use"));
      var requested = SurfaceHeight.requested(record, 0);
      if (!valid(use, requested) || !names.add(record.name(new Name("name")))) {
        throw new IllegalArgumentException("Invalid strip");
      }
      var raise =
          SurfaceHeight.actual(
              heightOwner,
              record.name(PAINT),
              requested,
              new StopSubject(type.name(), STRIPS, index, UP),
              start);
      var strip =
          new RoadLanes.Strip(
              use,
              use == 2 ? walkGroup : group,
              raise,
              record.name(PAINT).text(),
              step,
              null,
              openings[index],
              use == 2 && !record.has(UP),
              record.name(new Name("name")).text(),
              RoadStrips.fixtureRow(record));
      var marks = markings.getOrDefault(record.name(new Name("name")), List.of());
      spans.add(
          new Span(
              record.name(new Name("name")),
              strip,
              record.has(WIDTH) ? record.integer(WIDTH) : remaining,
              marks));
      if (!strip.drive()) {
        group++;
      }
      if (!strip.walk()) {
        walkGroup++;
      }
    }
    if (!names.containsAll(markings.keySet())) {
      throw new IllegalArgumentException("Marking names an unknown strip");
    }
    return new CheckedStrips(spans, width, markings);
  }

  private static boolean valid(int use, Rational requested) {
    return requested.numerator() >= 0 && use >= 0 && use <= 2;
  }

  /// A widened row has the same drive group as its neighboring through strip. Keep the
  /// independently resolved paint and use of each original strip, including the moved edges.
  Map<Position, RoadLanes.Strip> widened(RoadDeck deck) {
    var assigned = new LinkedHashMap<Position, RoadDeck.Strip>();
    for (var column : deck.columns()) {
      assigned.put(GroundWire.column(column.at()), column.strip());
    }
    var result = widened(assigned);
    if (!markings.isEmpty()) {
      for (var column : deck.columns()) {
        var at = GroundWire.column(column.at());
        var lane = Objects.requireNonNull(result.get(at));
        for (var mark : candidates(column.strip(), column.offset())) {
          if (mark.active(column.station())) {
            lane = lane.marked(mark.paint());
          }
        }
        result.put(at, lane);
      }
    }
    return result;
  }

  Map<Position, RoadLanes.Strip> widened(Map<Position, RoadDeck.Strip> assigned) {
    var byName = new LinkedHashMap<Name, RoadLanes.Strip>();
    for (var span : spans) {
      byName.put(span.name(), span.strip());
    }
    var through = spans.stream().filter(s -> s.strip().drive()).findFirst().orElseThrow().strip();
    var result = new LinkedHashMap<Position, RoadLanes.Strip>();
    for (var entry : assigned.entrySet()) {
      var strip = entry.getValue();
      var lane =
          byName.computeIfAbsent(
              strip.name(),
              name ->
                  new RoadLanes.Strip(
                      through.use(),
                      through.group(),
                      strip.actual(),
                      strip.paint().text(),
                      through.step(),
                      null,
                      strip.opensWalk(),
                      false,
                      name.text(),
                      false));
      result.put(entry.getKey(), lane);
    }
    return result;
  }

  /// Test against the actual strip, including the width and start at this station.
  List<Mark> candidates(RoadDeck.Strip strip, long offset) {
    return byOffset.computeIfAbsent(strip, this::index).getOrDefault(offset, List.of());
  }

  /// Resolve each distinct section once, even for a wide auxiliary strip with many lines.
  private Map<Long, List<Mark>> index(RoadDeck.Strip strip) {
    var result = new LinkedHashMap<Long, List<Mark>>();
    for (var mark : markings.getOrDefault(strip.name(), List.of())) {
      long offset = strip.offset() + mark.offset(strip.width());
      result.computeIfAbsent(offset, _ -> new ArrayList<>()).add(mark);
    }
    return result;
  }

  /// Group markings by strip in written order so the last applicable marking wins.
  private static Map<Name, List<Mark>> markings(Element type) {
    var result = new LinkedHashMap<Name, List<Mark>>();
    if (type.has(LINES)) {
      for (int i = 0; i < type.count(LINES); i++) {
        var record = type.record(LINES, i);
        var fraction = record.number(new Name("at"));
        long on = record.has(ON) ? record.integer(ON) : 1;
        long off = record.has(OFF) ? record.integer(OFF) : 0;
        if (on < 1
            || off < 0
            || fraction.numerator() < 0
            || fraction.numerator() > fraction.denominator()) {
          throw new IllegalArgumentException("Invalid marking");
        }
        var strip = record.name(new Name("on_strip"));
        var mark = new Mark(strip, fraction, on, off, record.name(PAINT).text(), i);
        result.computeIfAbsent(strip, _ -> new ArrayList<>()).add(mark);
      }
    }
    return result;
  }

  /// The two exteriors and the travel envelope have independent lists of partners.
  private record Regions(List<Span> left, List<Span> middle, List<Span> right, int travel) {
    static Regions of(List<Span> spans) {
      int travel =
          spans.stream().anyMatch(span -> span.use() == 0)
              ? 0
              : spans.stream().anyMatch(span -> span.use() == 2) ? 2 : 1;
      int first = 0;
      int last = spans.size() - 1;
      while (spans.get(first).use() != travel) {
        first++;
      }
      while (spans.get(last).use() != travel) {
        last--;
      }
      return new Regions(
          spans.subList(0, first),
          spans.subList(first, last + 1),
          spans.subList(last + 1, spans.size()).reversed(),
          travel);
    }
  }

  /// Match borders by use, working inward from the outer edge on the right.
  private static void pair(List<Span> own, List<Span> other, int travel, Map<Span, Long> widths) {
    var partners = new LinkedHashMap<Integer, ArrayDeque<Long>>();
    for (var span : other) {
      partners.computeIfAbsent(span.use(), _ -> new ArrayDeque<>()).add(span.width());
    }
    for (var span : own) {
      if (span.use() == travel) {
        continue;
      }
      var choices = partners.get(span.use());
      long partner = choices == null || choices.isEmpty() ? 0 : choices.removeFirst();
      widths.put(span, Math.min(span.width(), partner));
    }
  }

  /// Share the remaining width by rounding the cumulative travel, including across a median.
  long[] joint(CheckedStrips other, boolean reverse) {
    var own = Regions.of(spans);
    var peer = Regions.of(reverse ? other.spans.reversed() : other.spans);
    var widths = new LinkedHashMap<Span, Long>();
    pair(own.left(), peer.left(), own.travel(), widths);
    pair(own.middle(), peer.middle(), own.travel(), widths);
    pair(own.right(), peer.right(), own.travel(), widths);

    long borders = widths.values().stream().mapToLong(Long::longValue).sum();
    long travel =
        spans.stream().filter(span -> span.use() == own.travel()).mapToLong(Span::width).sum();
    long available = other.width - borders;
    long[] boundaries = new long[full.length];
    boundaries[0] = -(other.width / 2);
    long cumulative = 0;
    long fixed = 0;
    for (int i = 0; i < spans.size(); i++) {
      var span = spans.get(i);
      if (span.use() == own.travel()) {
        cumulative += span.width();
      } else {
        fixed += Objects.requireNonNull(widths.get(span));
      }
      boundaries[i + 1] = boundaries[0] + fixed + rounded(available * cumulative, travel);
    }
    return boundaries;
  }

  boolean hasMarkings() {
    return !markings.isEmpty();
  }

  /// Keep the ordered candidates until the offset walk gives the actual distance at this column.
  record Section(
      long half,
      TreeMap<Long, RoadLanes.Strip> starts,
      Map<Long, Name> names,
      Map<Long, List<Mark>> marks) {
    RoadLanes.Strip at(long across) {
      long offset = Math.clamp(across, -half, half);
      return starts.floorEntry(offset).getValue();
    }
  }

  /// Check the motion of each group of boundaries before assigning the visible strips.
  Section section(long @Nullable [] joint, int distance, int length) {
    long[] boundaries = full;
    if (joint != null) {
      boundaries = interpolate(joint, distance, length);
    }

    var starts = new TreeMap<Long, RoadLanes.Strip>();
    var names = new LinkedHashMap<Long, Name>();
    var marks = new LinkedHashMap<Long, List<Mark>>();
    for (int i = 0; i < spans.size(); i++) {
      long start = boundaries[i];
      long size = boundaries[i + 1] - start;
      if (size == 0) {
        continue;
      }
      var span = spans.get(i);
      starts.put(start, span.strip());
      names.put(start, span.name());
      for (var mark : span.marks()) {
        long offset = start + mark.offset(size);
        marks.computeIfAbsent(offset, _ -> new ArrayList<>()).add(mark);
      }
    }
    return new Section(-boundaries[0], starts, names, marks);
  }

  /// Interpolate the first boundary of each run of constant widths, then add the written widths.
  private long[] interpolate(long[] joint, int distance, int length) {
    long[] boundaries = new long[full.length];
    int first = 0;
    while (first < full.length) {
      int last = first;
      long shift = full[first] - joint[first];
      while (last + 1 < full.length && full[last + 1] - joint[last + 1] == shift) {
        last++;
      }
      long weighted = joint[first] * (length - distance) + full[first] * distance;
      boolean left = first == 0 || roundsLeft(joint, first, last, shift);
      boundaries[first] = left ? -rounded(-weighted, length) : rounded(weighted, length);
      for (int i = first + 1; i <= last; i++) {
        boundaries[i] = boundaries[first] + full[i] - full[first];
      }
      first = last + 1;
    }
    return boundaries;
  }

  /// A full-width boundary has at most one opposite. Only a pair following the outer edges takes
  /// the outward tie. Every other mirrored pair takes the inward tie.
  private boolean roundsLeft(long[] joint, int first, int last, long shift) {
    long expansion = joint[0] - full[0];
    for (int i = first; i <= last; i++) {
      int opposite = Arrays.binarySearch(full, 1 - full[i]);
      if (opposite >= 0 && joint[i] + joint[opposite] == 1) {
        return shift == -expansion || full[i] > 0 && shift != expansion;
      }
    }
    return false;
  }

  private static long rounded(long numerator, long denominator) {
    return Math.floorDiv(numerator + denominator / 2, denominator);
  }
}
