package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.JunctionMarks.Unreadable;
import roadways.authoring.JunctionOutlineFit.Index;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadDeck.Use;

/// Find a replacement meeting, keeping the original roads, type, setbacks and parts together.
final class JunctionMarkPlaces {
  private record Place(Position at, int station, long distance) {}

  private record Contact(Position center, Set<Position> group) {}

  /// Index the eligible components once. A station outside the widest road's reach of every
  /// component cannot elect a meeting. Several stations can elect the same center.
  private static final class Contacts {
    private final List<JunctionOutlineRoad> roads;
    private final Map<Long, TreeMap<Long, List<Contact>>> rows = new HashMap<>();
    private final long width;
    private @Nullable Index index;

    Contacts(JunctionSpec spec, List<RoadDeck> active, JunctionLimit limit) {
      roads = JunctionOutline.members(spec.name(), spec.at(), spec.roads(), active);
      width = roads.stream().mapToLong(road -> road.deck().width()).max().orElseThrow();
      for (var group : JunctionOutlineMeeting.contacts(roads, null, limit)) {
        for (var at : group) {
          limit.poll();
          rows.computeIfAbsent(at.y(), _ -> new TreeMap<>())
              .computeIfAbsent(at.x(), _ -> new ArrayList<>())
              .add(new Contact(at, group));
        }
      }
    }

    @Nullable Contact nearest(Position at, JunctionLimit limit) {
      var level = rows.get(at.y());
      if (level == null) {
        return null;
      }
      long reach = width / 2;
      Contact best = null;
      for (var row : level.subMap(at.x() - reach, true, at.x() + reach, true).values()) {
        for (var contact : row) {
          limit.poll();
          if (4 * JunctionOutline.distance(at, contact.center()) <= width * width
              && (best == null
                  || JunctionOutlineMeeting.closer(at, contact.center(), best.center()))) {
            best = contact;
          }
        }
      }
      return best;
    }
  }

  private JunctionMarkPlaces() {}

  /// The order of equal distances is the written station order. Skip repeated visits to one
  /// position because the normal meeting election always resolves them to the same station.
  static Refusal refusal(
      JunctionSpec spec,
      Unreadable blocked,
      List<RoadDeck> active,
      Box site,
      BooleanSupplier cancelled,
      Consumer<JunctionOutline> check) {
    var limit = new JunctionLimit(spec.name(), spec.at(), cancelled);
    var road = blocked.road;
    var places = new ArrayList<Place>();
    var seen = new HashSet<Position>();
    seen.add(spec.at());
    for (int station = 0; station < road.stations().size(); station++) {
      limit.poll();
      var at = road.stations().get(station);
      if (seen.add(at)) {
        long dy = at.y() - spec.at().y();
        places.add(new Place(at, station, JunctionOutline.distance(spec.at(), at) + dy * dy));
      }
    }
    places.sort(Comparator.comparingLong(Place::distance));
    var contacts = spec.roads().size() > 1 ? new Contacts(spec, active, limit) : null;
    var visited = new HashSet<Position>();
    var bands = new HashMap<Integer, List<RoadDeck.Column>>();
    if (spec.roads().size() == 1 && !blocked.mark.entering()) {
      for (var column : road.columns()) {
        limit.poll();
        bands.computeIfAbsent(column.station(), _ -> new ArrayList<>()).add(column);
      }
    }
    String reason = blocked.reason() + " ";
    for (var place : places) {
      limit.poll();
      if (!bands.isEmpty() && !sharedFits(blocked, place, bands, limit)) {
        continue;
      }
      var candidate =
          new JunctionSpec(spec.name(), place.at(), spec.roads(), spec.corner(), spec.style());
      var contact = contacts == null ? null : contacts.nearest(place.at(), limit);
      if (contacts != null && (contact == null || !visited.add(contact.center()))) {
        continue;
      }
      if (fits(candidate, active, site, cancelled, check, contacts, contact)) {
        return JunctionOutline.stop(
            spec.name(),
            blocked.at,
            reason
                + "The nearest usable place on this road is "
                + Refusal.coordinates(place.at())
                + ". Set at there.");
      }
    }
    return JunctionOutline.stop(
        spec.name(), blocked.at, reason + "No usable place on this road fits the junction.");
  }

  /// Reject broken shared bands directly from the indexed walked cells. A single-road shared mark
  /// has no competing arm. Rebuild the complete junction only for a readable candidate.
  private static boolean sharedFits(
      Unreadable blocked,
      Place place,
      Map<Integer, List<RoadDeck.Column>> bands,
      JunctionLimit limit) {
    var road = blocked.road;
    var mark = blocked.mark;
    int first = JunctionExtensions.start(place.station(), mark);
    if (first - mark.back() <= 0
        || (long) first + mark.deep() + mark.back() >= road.stations().size()) {
      return false;
    }
    var travel = JunctionMarks.drive(road) ? Use.DRIVE : Use.WALK;
    var shape = new JunctionMarkShape(mark, limit);
    for (int station = first; station < first + mark.deep(); station++) {
      limit.poll();
      var section = new JunctionMarks.Section(road.stripsAt(station), travel, false);
      shape.include(section);
      for (var column : bands.getOrDefault(station, List.of())) {
        limit.poll();
        long index = section.selected(column.strip(), column.offset(), mark);
        if (index >= 0 && mark.paints(index)) {
          shape.add(column.at(), index);
        }
      }
    }
    return shape.readable();
  }

  /// Run the same election, outline and access checks as a fresh design. A successful trial must
  /// still have room for the other marks and fittings and stay clear of the other decks.
  private static boolean fits(
      JunctionSpec spec,
      List<RoadDeck> active,
      Box site,
      BooleanSupplier cancelled,
      Consumer<JunctionOutline> check,
      @Nullable Contacts contacts,
      @Nullable Contact contact) {
    var limit = new JunctionLimit(spec.name(), spec.at(), cancelled);
    try {
      var trial =
          contacts == null
              ? JunctionOutline.fit(spec, active, site, cancelled)
              : fitContact(spec, contacts, Objects.requireNonNull(contact), site, limit);
      JunctionFittings.checkTrial(trial, limit, site);
      check.accept(trial);
      return true;
    } catch (Refusal | Unreadable | JunctionRingLayout.NoFit ignored) {
      limit.poll();
      return false;
    }
  }

  private static JunctionOutline fitContact(
      JunctionSpec spec, Contacts contacts, Contact contact, Box site, JunctionLimit limit) {
    var meeting =
        JunctionOutlineMeeting.resolve(
            spec.name(),
            spec.at(),
            contacts.roads,
            spec.corner(),
            limit,
            spec.style().ring(),
            contact.group());
    if (contacts.index == null || !contacts.index.atHeight(meeting.center())) {
      contacts.index = new Index(meeting, limit);
    }
    return new JunctionOutlineFit(
            spec.name(), meeting, spec.corner(), site, limit, spec.style(), contacts.index)
        .lay();
  }
}
