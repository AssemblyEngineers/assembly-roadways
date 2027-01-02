package roadways.authoring;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToLongBiFunction;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Strip;

/// Count each distinct line placement and each candidate at a column before expanding the samples
/// and sorted joins. A single line per column fits even if every placement is unique.
final class WidenedMarks<M> {
  static final long LIMIT = 2 * RoadBand.MAX_HOST_LAYERS;
  private final StopSubject subject;
  private final Position start;
  private final Map<Name, List<M>> lines = new LinkedHashMap<>();
  private final ToLongBiFunction<M, Strip> offset;
  private final Map<Strip, Map<Long, Set<M>>> placements = new LinkedHashMap<>();
  private long remaining = LIMIT;

  /// A solid covers the entire walk regardless of its written on length.
  record Pattern(Rational fraction, long on, long off) {
    Pattern {
      if (off == 0) {
        on = 1;
      }
    }
  }

  WidenedMarks(
      Name type,
      Position start,
      Map<Name, List<M>> written,
      Function<M, Pattern> pattern,
      ToLongBiFunction<M, Strip> offset) {
    subject = new StopSubject(type, new Name("lines"));
    this.start = start;
    this.offset = offset;
    written.forEach((strip, marks) -> {
      // Equivalent lines have identical samples, reservations and joins. The last wins all
      // three, even with another line between them. Every written row has already been checked.
      var distinct = new LinkedHashMap<Pattern, M>();
      for (var mark : marks) {
        var key = pattern.apply(mark);
        distinct.remove(key);
        distinct.put(key, mark);
      }
      lines.put(strip, List.copyOf(distinct.values()));
    });
  }

  /// Charge once per original column, before suppressing paint at a crossing or losing ownership.
  Set<M> offer(Strip strip, long across) {
    var marks = candidates(strip, across);
    charge(marks.size());
    return marks;
  }

  Set<M> candidates(Strip strip, long across) {
    return index(strip).getOrDefault(across, Set.of());
  }

  /// Keep membership checks at elbows and joins independent of the number of coincident lines.
  Map<Long, Set<M>> index(Strip strip) {
    if (!lines.containsKey(strip.name())) {
      return Map.of();
    }
    return placements.computeIfAbsent(
        strip,
        key -> {
          var marks = lines.getOrDefault(key.name(), List.of());
          charge(marks.size());
          var result = new LinkedHashMap<Long, Set<M>>();
          for (var mark : marks) {
            result
                .computeIfAbsent(offset.applyAsLong(mark, key), _ -> new LinkedHashSet<>())
                .add(mark);
          }
          return result;
        });
  }

  private void charge(int count) {
    remaining -= count;
    if (remaining < 0) {
      throw new RoadDeck.Refusal(
          subject,
          start,
          "The widened road needs more than "
              + LIMIT
              + " marking placements and samples. Reduce overlapping lines or split the road.");
    }
  }
}
