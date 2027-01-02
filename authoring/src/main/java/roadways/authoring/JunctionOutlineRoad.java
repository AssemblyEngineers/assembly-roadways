package roadways.authoring;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;
import roadways.authoring.RoadDeck.Use;

/// The resolved cross sections of a road. A median between travel strips lies inside the envelope,
/// even when it stands above the lanes. Tapered sections can lose whole strips.
final class JunctionOutlineRoad {
  /// The strips between first and last include both endpoints. Exterior lists run from the facing
  /// travel strip to the verge, regardless of written line direction.
  record Section(List<Strip> strips, int first, int last) {
    static Section of(List<Strip> strips, Use travel) {
      int first = 0;
      int last = strips.size() - 1;
      while (first < strips.size() && strips.get(first).use() != travel) {
        first++;
      }
      if (first == strips.size()) {
        return new Section(strips, 0, -1);
      }
      while (strips.get(last).use() != travel) {
        last--;
      }
      return new Section(strips, first, last);
    }

    Envelope envelope() {
      if (last < first) {
        return new Envelope(0, 0);
      }
      Strip left = strips.get(first);
      Strip right = strips.get(last);
      return new Envelope(left.offset(), right.offset() + right.width());
    }

    List<Strip> facing(boolean right) {
      return right ? strips.subList(last, strips.size()) : strips.subList(0, first + 1).reversed();
    }

    long exterior() {
      Strip left = strips.get(first);
      Strip right = strips.get(last);
      Strip edge = strips.getLast();
      return Math.max(
          left.offset() - strips.getFirst().offset(),
          edge.offset() + edge.width() - right.offset() - right.width());
    }
  }

  private record Envelope(long first, long end) {
    boolean contains(long offset) {
      return first <= offset && offset < end;
    }
  }

  private final RoadDeck deck;
  private final Use travel;
  private final Section full;
  private final Envelope envelope;
  private final Map<Integer, Envelope> tapers = new HashMap<>();
  private final Map<Position, RoadDeck.Column> columns = new LinkedHashMap<>();

  JunctionOutlineRoad(Name junction, Position at, RoadDeck deck) {
    this.deck = deck;
    if (deck.widened()) {
      throw new Refusal(
          new StopSubject(junction, new Name("roads")),
          at,
          "Road " + deck.name().text() + " uses widen. Use a constant width for a junction arm.");
    }
    travel =
        deck.strips().stream()
            .map(Strip::use)
            .filter(use -> use != Use.EDGE)
            .min(Use::compareTo)
            .orElse(Use.EDGE);
    if (travel == Use.EDGE) {
      throw new Refusal(
          new StopSubject(junction, new Name("roads")),
          at,
          "Road " + deck.name().text() + " has neither drive nor walk strips for an arm.");
    }
    full = Section.of(deck.strips(), travel);
    envelope = full.envelope();
    for (var column : deck.columns()) {
      columns.put(column.at(), column);
    }
  }

  RoadDeck deck() {
    return deck;
  }

  Use travel() {
    return travel;
  }

  Map<Position, RoadDeck.Column> columns() {
    return columns;
  }

  Section section(int station) {
    return deck.taperedEnd(station).isEmpty() ? full : Section.of(deck.stripsAt(station), travel);
  }

  /// Cache just the two envelope boundaries per tapered station, not its complete strip list.
  boolean envelope(RoadDeck.Column column) {
    int station = column.station();
    if (deck.taperedEnd(station).isEmpty()) {
      return envelope.contains(column.offset());
    }
    return tapers.computeIfAbsent(station, i -> section(i).envelope()).contains(column.offset());
  }

  long exterior() {
    return full.exterior();
  }

  /// Earlier stations win an exact tie, including where the walk visits one place twice.
  int nearest(Position center) {
    int best = 0;
    var stations = deck.stations();
    long distance = JunctionOutline.distance(center, stations.getFirst());
    for (int i = 1; i < stations.size(); i++) {
      long next = JunctionOutline.distance(center, stations.get(i));
      if (next < distance) {
        best = i;
        distance = next;
      }
    }
    return best;
  }
}
