package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Strip;

/// Resolve both ends of every bare deck before comparing ownership. The index is keyed by written
/// endpoints, including height. No deck depends on another deck's tapered result.
final class RoadTapers {
  private static final Name LINE = new Name("line");
  private static final Name TAPER = new Name("taper");
  private final Map<Position, List<End>> ends = new HashMap<>();
  private final @Nullable RoadTapers captured;
  private final List<MergeLead.Shape> leads = new ArrayList<>();

  /// Only the written ends, strip widths and bare footprint of a continuation affect the taper.
  /// Resolve the strips only for a selected continuation, never for a crossing.
  record Band(
      Name name,
      long width,
      boolean widened,
      List<Position> corners,
      Supplier<List<TaperProfile.Span>> strips,
      Iterable<Position> footprint) {
    static Band of(RoadDeck deck) {
      return new Band(
          deck.name(),
          deck.width(),
          deck.widened(),
          deck.corners(),
          () -> TaperProfile.spans(deck.strips()),
          () -> deck.columns().stream().map(Column::at).iterator());
    }
  }

  private record End(Band deck, boolean first) {
    Position point() {
      return first ? deck.corners().getFirst() : deck.corners().getLast();
    }

    /// A terminal vector points from the end back into the road. Opposite collinear legs continue
    /// each other even when the two roads are written in opposite directions.
    boolean continues(End other) {
      Position at = point();
      Position a = first ? deck.corners().get(1) : deck.corners().get(deck.corners().size() - 2);
      Position b =
          other.first
              ? other.deck.corners().get(1)
              : other.deck.corners().get(other.deck.corners().size() - 2);
      long ax = a.x() - at.x();
      long az = a.z() - at.z();
      long bx = b.x() - at.x();
      long bz = b.z() - at.z();
      return ax * bz == az * bx && ax * bx + az * bz < 0;
    }
  }

  RoadTapers() {
    captured = null;
  }

  RoadTapers(@Nullable RoadDeck target, List<RoadDeck> peers) {
    this();
    if (target != null) {
      index(Band.of(target));
      leads.add(target.mergeShape());
    }
    for (RoadDeck peer : peers) {
      if (target == null || !peer.name().equals(target.name())) {
        index(Band.of(peer));
        leads.add(peer.mergeShape());
      }
    }
  }

  /// Add just the two draft ends over the fixed index. A later gesture starts from the original.
  RoadTapers withDraft(RoadDeck draft) {
    return new RoadTapers(this, draft);
  }

  private RoadTapers(RoadTapers captured, RoadDeck draft) {
    this.captured = captured;
    leads.add(draft.mergeShape());
    leads.addAll(captured.leads);
    index(Band.of(draft));
  }

  void index(Band deck) {
    for (boolean first : List.of(true, false)) {
      End end = new End(deck, first);
      ends.computeIfAbsent(end.point(), point -> new ArrayList<>(at(point))).add(end);
    }
  }

  private List<End> at(Position point) {
    var local = ends.get(point);
    if (local != null) {
      return local;
    }
    return captured == null ? List.of() : captured.at(point);
  }

  /// A fork with several continuations needs room for the widest narrower road. Break equal widths
  /// by name so the selected cross section is independent of peer ordering.
  private @Nullable End continuation(End end) {
    End best = null;
    for (End other : at(end.point())) {
      if (other.deck.name().equals(end.deck.name()) || !end.continues(other)) {
        continue;
      }
      if (other.deck.width() != end.deck.width() && (other.deck.widened() || end.deck.widened())) {
        throw new Refusal(
            new StopSubject(
                end.deck.name(), end.deck.widened() ? new Name("widen") : new Name("width")),
            end.point(),
            "Road "
                + end.deck.name().text()
                + " needs a matching width at its continuation with "
                + other.deck.name().text()
                + " when using widen.");
      }
      if (other.deck.width() >= end.deck.width()) {
        continue;
      }
      if (best == null
          || other.deck.width() > best.deck.width()
          || (other.deck.width() == best.deck.width()
              && other.deck.name().text().compareTo(best.deck.name().text()) < 0)) {
        best = other;
      }
    }
    return best;
  }

  RoadDeck apply(RoadDeck deck) {
    var band = Band.of(deck);
    End start = continuation(new End(band, true));
    End finish = continuation(new End(band, false));
    if (start == null && finish == null) {
      var shape = deck.mergeShape();
      var conflict = MergeLead.wideningConflict(shape, leads);
      if (conflict != null) {
        throw new Refusal(
            new StopSubject(deck.name(), deck.widened() ? new Name("widen") : LINE),
            conflict,
            "Road "
                + deck.name().text()
                + " meets a parallel merge involving a wider stretch. "
                + "Use constant widths at the merge.");
      }
      return deck.merging(MergeLead.find(shape, leads));
    }

    int span = deck.stations().size() - 1;
    Lengths lengths = lengths(deck, start, finish, span);
    TaperProfile left = profile(deck, start, true, lengths.start);
    TaperProfile right = profile(deck, finish, false, lengths.finish);
    var sections = new HashMap<Integer, List<Strip>>();
    var kept = new HashMap<Position, Column>();
    var clipped = new HashMap<Position, Column>();
    for (Column column : deck.columns()) {
      int station = column.station();
      if (station < lengths.start) {
        place(
            column,
            sections.computeIfAbsent(station, i -> Objects.requireNonNull(left).at(i)),
            kept,
            clipped);
      } else if (span - station < lengths.finish) {
        place(
            column,
            sections.computeIfAbsent(station, i -> Objects.requireNonNull(right).at(span - i)),
            kept,
            clipped);
      } else {
        kept.put(plan(column), deck.ungraded(column));
      }
    }
    fillNotches(kept, clipped, start, finish);
    trimNotches(deck, kept, start, finish, lengths);
    var columns = new ArrayList<Column>(kept.size());
    for (Column column : deck.columns()) {
      Column retained = kept.get(plan(column));
      if (retained != null) {
        columns.add(retained);
      }
    }
    return deck.tapered(columns, new Profiles(lengths.start, lengths.finish, left, right));
  }

  /// The connection check needs the selected partner and the first full-width station at each end.
  record Approach(Name partner, int length, boolean first) {
    boolean includes(int station, int last) {
      return (first ? station : last - station) <= length;
    }
  }

  List<Approach> approaches(RoadDeck deck) {
    if (!deck.tapered()) {
      return List.of();
    }
    var band = Band.of(deck);
    var start = continuation(new End(band, true));
    var finish = continuation(new End(band, false));
    var lengths = lengths(deck, start, finish, deck.stations().size() - 1);
    var result = new ArrayList<Approach>();
    if (start != null) {
      result.add(new Approach(start.deck.name(), lengths.start, true));
    }
    if (finish != null) {
      result.add(new Approach(finish.deck.name(), lengths.finish, false));
    }
    return result;
  }

  /// Keep only the two interpolation rules for later station reads. The section cache used to lay
  /// individual columns is temporary, even on a long taper.
  record Profiles(
      int startLength,
      int finishLength,
      @Nullable TaperProfile start,
      @Nullable TaperProfile finish) {
    static final Profiles NONE = new Profiles(0, 0, null, null);
  }

  private static @Nullable TaperProfile profile(
      RoadDeck deck, @Nullable End other, boolean first, int length) {
    if (other == null) {
      return null;
    }
    var strips = other.deck.strips().get();
    if (strips.isEmpty()) {
      throw new Refusal(
          new StopSubject(deck.name(), LINE),
          other.point(),
          "Cannot verify the full strip layout of road "
              + other.deck.name().text()
              + " for this taper. Choose a continuation with a complete saved band.");
    }
    return new TaperProfile(deck, strips, other.deck.width(), other.first == first, length);
  }

  private record Lengths(int start, int finish) {}

  /// A short road uses the available stations. If two tapers would overlap, divide the span as
  /// evenly as possible, reserving enough steps on each side to reach full width.
  private static Lengths lengths(
      RoadDeck deck, @Nullable End start, @Nullable End finish, int span) {
    int a = needed(deck, start);
    int b = needed(deck, finish);
    if (a + b > span) {
      throw new Refusal(
          new StopSubject(deck.name(), LINE),
          deck.corners().getFirst(),
          "Road "
              + deck.name().text()
              + " needs at least "
              + (a + b)
              + " blocks of line for its taper"
              + (a > 0 && b > 0 ? "s" : "")
              + " to keep the edges connected. Lengthen the road or reduce the width change.");
    }

    int limit = (int) Math.min(deck.taper(), span);
    if (a == 0 || b == 0 || 2 * limit <= span) {
      return new Lengths(a == 0 ? 0 : limit, b == 0 ? 0 : limit);
    }
    int first = Math.clamp((span + 1) / 2, a, span - b);
    return new Lengths(first, span - first);
  }

  private static int needed(RoadDeck deck, @Nullable End other) {
    if (other == null) {
      return 0;
    }
    int change = Math.toIntExact((deck.width() - other.deck.width()) / 2);
    if (change > deck.taper()) {
      throw new Refusal(
          new StopSubject(deck.typeName(), TAPER),
          other.point(),
          "Road "
              + deck.name().text()
              + " needs a taper of at least "
              + change
              + " blocks at "
              + Refusal.coordinates(other.point())
              + " to keep its edges connected to "
              + other.deck.name().text()
              + ". Increase taper or reduce the width change.");
    }
    return change;
  }

  private static Position plan(Column column) {
    return new Position(column.at().x(), 0, column.at().z());
  }

  /// A clipped column keeps its original station and height. If it fills a notch, it takes the
  /// outside strip and offset on that side of the current section.
  private static void place(
      Column column,
      List<Strip> strips,
      Map<Position, Column> kept,
      Map<Position, Column> clipped) {
    long offset = column.offset();
    Strip outer = strips.getLast();
    long right = outer.offset() + outer.width() - 1;
    long left = strips.getFirst().offset();
    if (offset < left || offset > right) {
      Strip strip = offset < left ? strips.getFirst() : outer;
      clipped.put(
          plan(column),
          new Column(
              column.at(),
              column.station(),
              Math.clamp(offset, left, right),
              strip,
              Optional.empty()));
      return;
    }
    for (Strip strip : strips) {
      if (offset < strip.offset() + strip.width()) {
        kept.put(
            plan(column),
            new Column(column.at(), column.station(), offset, strip, Optional.empty()));
        return;
      }
    }
  }

  /// On a slant, nearest stations can run backward along an outer offset. Close a one-cell notch
  /// whenever three faces touch the retained band or its narrower continuation. The rule is
  /// monotone, so queue order cannot affect the result. Never grow past the full band.
  private static void fillNotches(
      Map<Position, Column> kept,
      Map<Position, Column> clipped,
      @Nullable End start,
      @Nullable End finish) {
    var covered = new HashSet<>(kept.keySet());
    include(covered, start);
    include(covered, finish);
    var pending = new ArrayDeque<>(clipped.keySet());
    while (!pending.isEmpty()) {
      Position at = pending.removeFirst();
      if (!clipped.containsKey(at)) {
        continue;
      }
      List<Position> sides = sides(at);
      if (sides.stream().filter(covered::contains).count() >= 3) {
        covered.add(at);
        kept.put(at, clipped.remove(at));
        for (Position beside : sides) {
          if (clipped.containsKey(beside)) {
            pending.addLast(beside);
          }
        }
      }
    }
  }

  /// A notch beyond the original bands cannot be filled. Trim the outermost taper column on its
  /// rim, and check any new gap before moving on.
  private static void trimNotches(
      RoadDeck deck,
      Map<Position, Column> kept,
      @Nullable End start,
      @Nullable End finish,
      Lengths lengths) {
    var covered = new HashSet<>(kept.keySet());
    var fixed = new HashSet<Position>();
    include(fixed, start);
    include(fixed, finish);
    covered.addAll(fixed);
    int span = deck.stations().size() - 1;
    var candidates = new HashMap<Position, Column>();
    var pending = new ArrayDeque<Position>();
    for (Column column : deck.columns()) {
      Position at = plan(column);
      if (kept.containsKey(at)
          && !fixed.contains(at)
          && (column.station() < lengths.start || span - column.station() < lengths.finish)) {
        candidates.put(at, column);
        for (Position side : sides(at)) {
          if (!covered.contains(side)) {
            pending.addLast(side);
          }
        }
      }
    }

    var order =
        Comparator.comparingLong((Column c) -> -Math.abs(c.offset()))
            .thenComparingLong(c -> c.at().z())
            .thenComparingLong(c -> c.at().x());
    while (!pending.isEmpty()) {
      Position gap = pending.removeFirst();
      var sides = sides(gap);
      if (sides.stream().filter(covered::contains).count() < 3) {
        continue;
      }
      var trim = sides.stream().map(candidates::get).filter(c -> c != null).min(order);
      if (trim.isPresent()) {
        Position at = plan(trim.orElseThrow());
        covered.remove(at);
        kept.remove(at);
        candidates.remove(at);
        pending.addLast(at);
      }
    }
    requireConnected(deck, kept, covered);
  }

  /// The stepped center walk is always retained. Any remaining component is an island.
  private static void requireConnected(
      RoadDeck deck, Map<Position, Column> kept, Set<Position> uncovered) {
    Position first = deck.corners().getFirst();
    var pending = new ArrayDeque<Position>();
    pending.add(new Position(first.x(), 0, first.z()));
    while (!pending.isEmpty()) {
      Position at = pending.removeFirst();
      if (uncovered.remove(at)) {
        pending.addAll(sides(at));
      }
    }
    for (Column column : deck.columns()) {
      Position at = plan(column);
      if (uncovered.contains(at) && kept.containsKey(at)) {
        throw new Refusal(
            new StopSubject(deck.name(), LINE),
            column.at(),
            "The taper on "
                + deck.name().text()
                + " leaves a disconnected edge at ("
                + column.at().x()
                + ", "
                + column.at().y()
                + ", "
                + column.at().z()
                + ")"
                + ". Lengthen the taper or the road, or reduce the width change.");
      }
    }
  }

  private static void include(Set<Position> covered, @Nullable End other) {
    if (other != null) {
      for (Position at : other.deck.footprint()) {
        covered.add(new Position(at.x(), 0, at.z()));
      }
    }
  }

  private static List<Position> sides(Position at) {
    return List.of(
        new Position(at.x() - 1, 0, at.z()),
        new Position(at.x() + 1, 0, at.z()),
        new Position(at.x(), 0, at.z() - 1),
        new Position(at.x(), 0, at.z() + 1));
  }
}
