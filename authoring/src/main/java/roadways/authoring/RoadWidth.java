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

  private RoadWidth(int[] changes, Strip auxiliary, int peak) {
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
    requireSupported(road, type, line, strips);
    int[] changes = new int[line.walk().size()];
    var intervals = new TreeMap<Integer, Stretch>();
    for (int i = 0; i < road.count(WIDEN); i++) {
      var stretch = Stretch.read(road, i, line, taper, (int) added);
      stretch.check(road.name(), line, intervals);
      intervals.put(stretch.from(), stretch);
      stretch.fill(changes, (int) added);
    }

    long remaining = RoadBand.MAX_HOST_LAYERS - width * changes.length;
    if (slanted(line)) {
      // Path.band walks every requested offset before we can clip to the selected stations.
      int left = 0;
      int right = 0;
      for (int change : changes) {
        left = Math.min(left, change);
        right = Math.max(right, change);
      }
      remaining -= (long) (right - left) * changes.length;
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
    return new RoadWidth(changes, auxiliary, (int) added);
  }

  /// A single written leg fixes which side of the through band receives the auxiliary strip.
  private static void requireSupported(
      Element road, Element type, RoadLine line, List<Strip> strips) {
    var start = line.corners().getFirst();
    var subject = new StopSubject(road.name(), WIDEN);
    if (road.has(new Name("follows")) || line.corners().size() != 2) {
      throw new Refusal(
          subject, start, "Use widen on a straight road with two written corners and no plan.");
    }
    if (type.has(new Name("lines")) && type.count(new Name("lines")) > 0) {
      throw new Refusal(subject, start, "Wider stretches need a type without painted lines.");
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

  static boolean slanted(RoadLine line) {
    var start = line.corners().getFirst();
    var end = line.corners().getLast();
    return start.x() != end.x() && start.z() != end.z();
  }

  int at(int station) {
    return changes[station];
  }

  Name auxiliaryName() {
    return auxiliary.name();
  }

  Name paint() {
    return auxiliary.paint();
  }

  int peak() {
    return peak;
  }

  RoadWidth reversed() {
    int[] reverse = new int[changes.length];
    for (int i = 0; i < changes.length; i++) {
      reverse[i] = -changes[changes.length - 1 - i];
    }
    return new RoadWidth(reverse, auxiliary, peak);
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
