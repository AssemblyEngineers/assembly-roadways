package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Extra blocks at each walked station. Negative values extend the left side, positive the right.
final class RoadWidth {
  private static final Name WIDEN = new Name("widen");
  private static final Name ADDED = new Name("widen_by");
  private static final Name SIDE = new Name("side");
  private static final Name FROM = new Name("from");
  private static final Name TO = new Name("to");

  private final int[] changes;
  private final Strip auxiliary;
  private final int peak;

  private final int leg;
  private final int from;
  private final int to;

  private RoadWidth(int[] changes, Strip auxiliary, int peak, int leg, int from, int to) {
    this.leg = leg;
    this.from = from;
    this.to = to;
    this.changes = changes;
    this.auxiliary = auxiliary;
    this.peak = peak;
  }

  static boolean requested(Element road) {
    return road.has(WIDEN) || road.has(ADDED);
  }

  /// Keep the ordinary road's width, stations and grade. Validate the complete profile before
  /// allocating any additional columns.
  static @Nullable RoadWidth read(
      Element road,
      Element type,
      RoadLine line,
      long taper,
      List<Strip> strips,
      @Nullable Element owner) {
    if (!requested(road)) {
      return null;
    }

    var start = line.corners().getFirst();
    var subject = new StopSubject(road.name(), WIDEN);
    if (!road.has(WIDEN) || road.count(WIDEN) == 0 || !road.has(ADDED)) {
      throw new Refusal(
          subject,
          start,
          "Set both widen_by and a nonempty widen list on road " + road.name().text() + ".");
    }
    long added = road.integer(ADDED);
    long width = road.integer(new Name("width"));
    if (added < 1 || added > RoadLine.MAX_RADIUS - width / 2) {
      throw new Refusal(
          new StopSubject(road.name(), ADDED),
          start,
          "Set widen_by to a positive number within the walked band's reach. Got " + added + ".");
    }
    var auxiliary = RoadStrips.auxiliary(type, start, owner, road.name());
    requireSupported(road, line, strips);
    RoadSurface.validateMarks(type, strips, start);
    int[] changes = new int[line.walk().size()];
    var intervals = new TreeMap<Integer, Stretch>();
    for (int i = 0; i < road.count(WIDEN); i++) {
      var stretch = Stretch.read(road, i, line, taper, (int) added);
      stretch.check(road.name(), line, intervals);
      intervals.put(stretch.from(), stretch);
      stretch.fill(changes, (int) added);
    }

    var first = intervals.firstEntry().getValue();
    var last = intervals.lastEntry().getValue();
    int leg = selectedLeg(line, first, last);
    if (width == 1 && line.corners().size() > 2) {
      throw new Refusal(
          subject, start, "Use at least three through blocks to widen a leg between turns.");
    }
    long remaining = RoadBand.MAX_HOST_LAYERS - width * changes.length;
    if (walkOffsets(line)) {
      // Path.band walks every requested offset before we can clip to the selected stations.
      int left = 0;
      int right = 0;
      for (int change : changes) {
        left = Math.min(left, change);
        right = Math.max(right, change);
      }
      if (line.corners().size() == 2) {
        remaining -= (long) (right - left) * changes.length;
      } else {
        var a = line.corners().get(leg);
        var b = line.corners().get(leg + 1);
        long length = Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z()) + 1;
        // The isolated leg needs its own ordinary band as well as the expanded walk.
        remaining -= (2 * width + right - left) * length;
      }
    } else {
      for (int change : changes) {
        remaining -= Math.abs(change);
      }
    }
    if (remaining < 0) {
      throw new Refusal(
          subject,
          start,
          "The widened deck exceeds the 16 MiB host limit. Shorten the wider stretches or split the road.");
    }
    return new RoadWidth(changes, auxiliary, (int) added, leg, first.from(), last.to());
  }

  /// Inclusive rows must fit one written leg. The walked geometry is checked again against the
  /// isolated leg before adding any columns.
  private static int selectedLeg(RoadLine line, Stretch first, Stretch last) {
    var stations = line.cornerStations();
    for (int i = 1; i < stations.size(); i++) {
      if (first.from() >= stations.get(i - 1) && last.to() <= stations.get(i)) {
        return i - 1;
      }
    }
    throw new Refusal(
        new StopSubject(line.road(), WIDEN, last.index()),
        line.walk().get(last.from()),
        "Keep all widen rows on one written leg, clear of the corners.");
  }

  /// Only level drive strips and their outer edges can move with the auxiliary strip.
  private static void requireSupported(Element road, RoadLine line, List<Strip> strips) {
    var start = line.corners().getFirst();
    var subject = new StopSubject(road.name(), WIDEN);
    if (road.has(new Name("follows"))) {
      throw new Refusal(subject, start, "Use widen on a road with no plan.");
    }
    boolean drive = false;
    for (int i = 0; i < strips.size(); i++) {
      var strip = strips.get(i);
      drive |= strip.use() == Use.DRIVE;
      if (strip.requested().numerator() != 0
          || strip.fixtureRow()
          || strip.use() == Use.WALK
          || strip.use() == Use.EDGE && i != 0 && i != strips.size() - 1) {
        throw new Refusal(
            subject,
            start,
            "Use level drive strips with an optional outer edge on each side for widen. Check strip "
                + strip.name().text()
                + ".");
      }
    }
    if (!drive) {
      throw new Refusal(subject, start, "Wider stretches need a through drive strip.");
    }
  }

  /// Keep the written row index for a precise stop even when the intervals arrive out of order.
  private record Stretch(int index, int from, int to, int side, int run) {
    static Stretch read(Element road, int index, RoadLine line, long taper, int added) {
      RecordValue row = road.record(WIDEN, index);
      long from = row.integer(FROM);
      long to = row.integer(TO);
      int last = line.walk().size() - 1;
      var start = line.corners().getFirst();
      var subject = new StopSubject(road.name(), WIDEN, index);
      String label =
          "Road "
              + road.name().text()
              + " widen row "
              + (index + 1)
              + " at stations "
              + from
              + " to "
              + to;
      if (from < 0 || from >= to || to > last) {
        throw new Refusal(subject, start, label + " needs 0 <= from < to <= " + last + ".");
      }
      int run = (int) Math.min(taper, (to - from) / 2);
      if (run < added) {
        throw new Refusal(
            subject,
            line.walk().get((int) from),
            label
                + " gives each taper "
                + run
                + " steps. Allow at least "
                + added
                + " steps per taper.");
      }
      return new Stretch(index, (int) from, (int) to, row.choice(SIDE) == 0 ? -1 : 1, run);
    }

    /// Inclusive intervals need a gap even when both endpoints would contribute zero blocks.
    void check(Name road, RoadLine line, TreeMap<Integer, Stretch> intervals) {
      var before = intervals.floorEntry(from);
      if (before != null && before.getValue().to >= from) {
        conflict(road, line, before.getValue());
      }
      var after = intervals.higherEntry(from);
      if (after != null && after.getKey() <= to) {
        conflict(road, line, after.getValue());
      }
    }

    private void conflict(Name road, RoadLine line, Stretch other) {
      int first = Math.max(from, other.from);
      int last = Math.min(to, other.to);
      throw new Refusal(
          new StopSubject(road, WIDEN, index),
          line.walk().get(first),
          "Road "
              + road.text()
              + " widen rows "
              + (other.index + 1)
              + " ("
              + other.from
              + " to "
              + other.to
              + ") and "
              + (index + 1)
              + " ("
              + from
              + " to "
              + to
              + ") touch or overlap at stations "
              + first
              + " to "
              + last
              + ". Leave a gap between them.");
    }

    /// Measure from the nearer end. Round half blocks up before applying the side.
    void fill(int[] changes, int added) {
      for (int i = from + 1; i < to; i++) {
        int distance = Math.min(run, Math.min(i - from, to - i));
        changes[i] = side * (int) (((long) added * distance + run / 2) / run);
      }
    }
  }

  static boolean walkOffsets(RoadLine line) {
    if (line.corners().size() > 2) {
      return true;
    }
    var start = line.corners().getFirst();
    var end = line.corners().getLast();
    return start.x() != end.x() && start.z() != end.z();
  }

  int leg() {
    return leg;
  }

  int from() {
    return from;
  }

  int to() {
    return to;
  }

  int at(int station) {
    return changes[station];
  }

  Name auxiliaryName() {
    return auxiliary.name();
  }

  int peak() {
    return peak;
  }

  RoadWidth reversed(int legs) {
    int[] reverse = new int[changes.length];
    for (int i = 0; i < changes.length; i++) {
      reverse[i] = -changes[changes.length - 1 - i];
    }
    int last = changes.length - 1;
    return new RoadWidth(reverse, auxiliary, peak, legs - 1 - leg, last - to, last - from);
  }

  /// Insert outside the drive and translate the edge by exactly the added width.
  List<Strip> section(List<Strip> through, int station) {
    int change = at(station);
    if (change == 0) {
      return through;
    }
    var result = new ArrayList<>(through);
    boolean left = change < 0;
    int border = left ? 0 : through.size() - 1;
    var outer = through.get(border);
    long boundary = left ? outer.offset() : outer.offset() + outer.width();
    if (outer.use() == Use.EDGE) {
      result.set(border, outer.resized(outer.offset() + change, outer.width()));
      boundary = left ? outer.offset() + outer.width() : outer.offset();
    }
    int insertion = left ? 0 : through.size();
    if (outer.use() == Use.EDGE) {
      insertion += left ? 1 : -1;
    }
    result.add(insertion, auxiliary.resized(boundary + Math.min(change, 0), Math.abs(change)));
    return List.copyOf(result);
  }
}
