package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// Match strips in the wider road's direction. Only the shape of the narrower road enters the
/// profile. Every surviving strip still uses the wider road's own name, paint and raise.
final class TaperProfile {
  private final List<Strip> full;
  private final long[] joint;
  private final boolean[] roundLeft;
  private final int length;

  TaperProfile(RoadDeck wide, RoadDeck narrow, boolean reverse, int length) {
    full = wide.strips();
    this.length = length;
    List<Strip> other = reverse ? narrow.strips().reversed() : narrow.strips();
    joint = boundaries(full, other, narrow.width());
    roundLeft = mirroredBoundaries();
  }

  /// Half-open boundaries reflected about offset zero sum to one. Find pairs in the full section
  /// from the outside in, then check the same pair at the joint. The two sides may have different
  /// numbers of strips, so matching by index alone would miss some pairs.
  private boolean[] mirroredBoundaries() {
    boolean[] paired = new boolean[full.size()];
    int right = full.size() - 1;
    for (int left = 1; left < right; left++) {
      long opposite = 1 - full.get(left).offset();
      while (right > left && full.get(right).offset() > opposite) {
        right--;
      }
      if (left < right && full.get(right).offset() == opposite) {
        paired[right] = joint[left] + joint[right] == 1;
      }
    }
    return paired;
  }

  /// The travel envelope includes any interior median. A path can have only walks, and a type with
  /// no walk or drive can still use its edges as a surface.
  private record Envelope(Use travel, int first, int last) {
    static Envelope of(List<Strip> strips) {
      Use travel = Use.EDGE;
      for (Strip strip : strips) {
        if (strip.use() == Use.DRIVE) {
          travel = Use.DRIVE;
          break;
        }
        if (strip.use() == Use.WALK) {
          travel = Use.WALK;
        }
      }
      int first = 0;
      int last = strips.size() - 1;
      while (strips.get(first).use() != travel) {
        first++;
      }
      while (strips.get(last).use() != travel) {
        last--;
      }
      return new Envelope(travel, first, last);
    }
  }

  /// Retain at most the matching width in each part of the profile. Allocate the rest to the travel
  /// strips in proportion to their full widths, rounding cumulative boundaries once.
  private static long[] boundaries(List<Strip> wide, List<Strip> narrow, long width) {
    var a = Envelope.of(wide);
    var b = Envelope.of(narrow);
    long[] sizes = new long[wide.size()];
    match(wide, narrow, sizes, 0, a.first, 0, b.first, false);
    match(wide, narrow, sizes, a.first, a.last + 1, b.first, b.last + 1, false);
    match(wide, narrow, sizes, a.last + 1, wide.size(), b.last + 1, narrow.size(), true);

    long travel = 0;
    long remaining = width;
    for (int i = 0; i < wide.size(); i++) {
      if (wide.get(i).use() == a.travel) {
        travel += wide.get(i).width();
        sizes[i] = 0;
      } else {
        remaining -= sizes[i];
      }
    }

    long[] result = new long[wide.size() + 1];
    long fixed = -(width / 2);
    result[0] = fixed;
    long used = 0;
    for (int i = 0; i < wide.size(); i++) {
      fixed += sizes[i];
      if (wide.get(i).use() == a.travel) {
        used += wide.get(i).width();
      }
      result[i + 1] = fixed + (used * remaining + travel / 2) / travel;
    }
    return result;
  }

  /// Pair occurrences of each use from the same side. The right exterior starts at the right verge.
  /// Unmatched strips have zero width at the joint.
  private static void match(
      List<Strip> wide,
      List<Strip> narrow,
      long[] sizes,
      int from,
      int to,
      int start,
      int end,
      boolean reverse) {
    var widths = new EnumMap<Use, ArrayDeque<Long>>(Use.class);
    for (int i = start; i < end; i++) {
      Strip strip = narrow.get(reverse ? end - 1 - (i - start) : i);
      widths.computeIfAbsent(strip.use(), _ -> new ArrayDeque<>()).add(strip.width());
    }
    for (int i = from; i < to; i++) {
      int index = reverse ? to - 1 - (i - from) : i;
      Strip strip = wide.get(index);
      var available = widths.get(strip.use());
      if (available != null && !available.isEmpty()) {
        sizes[index] = Math.min(strip.width(), available.removeFirst());
      }
    }
  }

  /// Move the outer edges symmetrically. Round mirrored inner boundaries inward on a tie.
  /// Zero-width strips disappear, including their paint and slots.
  List<Strip> at(int distance) {
    long radius =
        -joint[0] + ((-full.getFirst().offset() + joint[0]) * distance + length / 2) / length;
    long start = -radius;
    var result = new ArrayList<Strip>();
    for (int i = 0; i < full.size(); i++) {
      Strip strip = full.get(i);
      long end = i + 1 == full.size() ? radius + 1 : boundary(i + 1, distance);
      if (end > start) {
        result.add(
            new Strip(strip.name(), strip.use(), start, end - start, strip.up(), strip.paint()));
      }
      start = end;
    }
    return result;
  }

  /// The left boundary of a pair and all unpaired boundaries still take the rightward tie.
  private long boundary(int index, int distance) {
    long first = joint[index];
    long last = full.get(index).offset();
    int bias = roundLeft[index] ? (length - 1) / 2 : length / 2;
    return first + Math.floorDiv((last - first) * distance + bias, length);
  }
}
