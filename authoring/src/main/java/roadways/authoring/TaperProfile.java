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

  /// A narrower road supplies only the ordered uses and widths, never its paint or raises.
  record Span(Use use, long width) {}

  static List<Span> spans(List<Strip> strips) {
    return strips.stream().map(strip -> new Span(strip.use(), strip.width())).toList();
  }

  TaperProfile(RoadDeck wide, List<Span> narrow, long width, boolean reverse, int length) {
    full = wide.strips();
    this.length = length;
    List<Span> other = reverse ? narrow.reversed() : narrow;
    joint = boundaries(spans(full), other, width);
    roundLeft = tieDirections();
  }

  /// A mirrored pair moves inward on a tie, except when it follows the outward motion of the edges.
  /// Find pairs by offset because the two sides can have different numbers of strips.
  private boolean[] tieDirections() {
    boolean[] leftward = new boolean[full.size()];
    leftward[0] = true;
    long expansion = joint[0] - full.getFirst().offset();
    int right = full.size() - 1;
    for (int left = 1; left < right; left++) {
      long opposite = 1 - full.get(left).offset();
      while (right > left && full.get(right).offset() > opposite) {
        right--;
      }
      if (left < right && full.get(right).offset() == opposite && joint[left] + joint[right] == 1) {
        int roundDown = opposite - joint[right] == expansion ? left : right;
        leftward[roundDown] = true;
      }
    }

    // Carry the same decision across each strip whose two boundaries move together.
    for (int i = 1; i < full.size(); i++) {
      if (constantWidth(i - 1)) {
        leftward[i] |= leftward[i - 1];
      }
    }
    for (int i = full.size() - 1; i > 0; i--) {
      if (constantWidth(i - 1)) {
        leftward[i - 1] |= leftward[i];
      }
    }
    return leftward;
  }

  private boolean constantWidth(int strip) {
    return joint[strip + 1] - joint[strip] == full.get(strip).width();
  }

  /// The travel envelope includes any interior median. A path can have only walks, and a type with
  /// no walk or drive can still use its edges as a surface.
  private record Envelope(Use travel, int first, int last) {
    static Envelope of(List<Span> strips) {
      Use travel = Use.EDGE;
      for (Span strip : strips) {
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
  private static long[] boundaries(List<Span> wide, List<Span> narrow, long width) {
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
      List<Span> wide,
      List<Span> narrow,
      long[] sizes,
      int from,
      int to,
      int start,
      int end,
      boolean reverse) {
    var widths = new EnumMap<Use, ArrayDeque<Long>>(Use.class);
    for (int i = start; i < end; i++) {
      Span strip = narrow.get(reverse ? end - 1 - (i - start) : i);
      widths.computeIfAbsent(strip.use(), _ -> new ArrayDeque<>()).add(strip.width());
    }
    for (int i = from; i < to; i++) {
      int index = reverse ? to - 1 - (i - from) : i;
      Span strip = wide.get(index);
      var available = widths.get(strip.use());
      if (available != null && !available.isEmpty()) {
        sizes[index] = Math.min(strip.width(), available.removeFirst());
      }
    }
  }

  /// Move the outer edges symmetrically and keep translated strips at their original width.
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

  /// A leftward tie decreases the bias by one only when the length is even.
  private long boundary(int index, int distance) {
    long first = joint[index];
    long last = full.get(index).offset();
    int bias = roundLeft[index] ? (length - 1) / 2 : length / 2;
    return first + Math.floorDiv((last - first) * distance + bias, length);
  }
}
