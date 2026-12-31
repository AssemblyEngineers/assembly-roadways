package roadways.studio;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.jspecify.annotations.Nullable;
import roadways.studio.RoadColumns.Column;
import roadways.studio.RoadNetwork.Face;

/// Shared ownership and independent crossings are separate observations. A lost column can name a
/// winner on its own, but cannot supply any of that winner's finished heights.
record RoadMeetings(@Nullable RoadColumns road, List<Group> groups, String note) {
  private static final int MAX_CONTACTS = 65_536;
  private static final int MAX_GROUPS = 256;

  enum Kind {
    SHARED,
    ABOVE,
    BELOW,
    UNKNOWN
  }

  record Contact(
      String peer,
      String owner,
      Kind kind,
      boolean shortfall,
      int asked,
      int saved,
      RoadCoverage.@Nullable Crossing crossing) {
    Contact(String peer, String owner, Kind kind, boolean shortfall) {
      this(peer, owner, kind, shortfall, 0, 0, null);
    }
  }

  private record Clearances(
      @Nullable Integer requested, Map<String, List<RoadCoverage.Crossing>> bands) {
    /// Bands are indexed by the upper road. Their station numbers always belong to that road, even
    /// when the selected profile is the road underneath.
    RoadCoverage.@Nullable Crossing crossing(Column upper, Column lower, int room) {
      RoadCoverage.Crossing tightest = null;
      for (var crossing : bands.getOrDefault(upper.winner(), List.of())) {
        var band = crossing.band();
        if (!crossing.below().equals(lower.winner())
            || upper.station() < band.first()
            || upper.station() > band.last()
            || band.found() > room) continue;
        if (tightest == null || band.found() < tightest.band().found()) tightest = crossing;
      }
      return tightest;
    }
  }

  /// The two physical road levels stay separate from the measured minimum beneath a carrier.
  record Cell(Column column, int deck, int peerBase, int low, int high, int room) {
    int clearTo() {
      return low + room + 1;
    }

    boolean fits(Contact contact) {
      var crossing = contact.crossing();
      return crossing == null || low == crossing.band().surface() && clearTo() <= high;
    }
  }

  record Group(Contact contact, List<Cell> cells, Cell mark) {}

  static RoadMeetings unknown(String note) {
    return new RoadMeetings(null, List.of(), note);
  }

  static RoadMeetings find(
      RoadColumns road, Map<Long, List<Face>> plans, boolean incomplete, boolean stale)
      throws InterruptedException {
    return find(road, plans, incomplete, stale, null, Map.of());
  }

  static RoadMeetings find(
      RoadColumns road,
      Map<Long, List<Face>> plans,
      boolean incomplete,
      boolean stale,
      @Nullable Integer requested,
      Map<String, List<RoadCoverage.Crossing>> bands)
      throws InterruptedException {
    var clearances = new Clearances(requested, bands);
    var found = new LinkedHashMap<Contact, Map<Long, Cell>>();
    int remaining = MAX_CONTACTS;
    for (var column : road.columns().values()) {
      if (Thread.interrupted()) throw new InterruptedException();
      var peers = plans.getOrDefault(column.key(), List.of());
      var surface = surface(road, column, peers);
      if (surface == null) {
        var lost = new Contact(column.winner(), column.winner(), Kind.UNKNOWN, false);
        put(found, lost, unresolved(column));
      }
      for (var peer : peers) {
        if (--remaining < 0) return new RoadMeetings(road, List.of(), "Meeting limit reached");
        compare(road, column, surface, peer, found, clearances);
      }
    }

    var groups = new ArrayList<Group>();
    String note = incomplete ? "Some peer details unknown" : "";
    for (var entry : found.entrySet()) {
      var cells = entry.getValue();
      while (!cells.isEmpty()) {
        if (groups.size() == MAX_GROUPS) return new RoadMeetings(road, groups, "Meetings limited");
        groups.add(group(entry.getKey(), cells));
      }
    }
    if (stale) note = note.isEmpty() ? "Stale road" : "Stale road · " + note;
    return new RoadMeetings(road, groups, note);
  }

  private static boolean joins(Column first, Column second) {
    return Math.abs(first.base() - second.base()) <= 1;
  }

  /// A losing strip supplies the station, but its named winner supplies the physical stack.
  /// Conflicting owners or a stale or incompatible winner leave the clearance unknown.
  private static @Nullable Column surface(RoadColumns road, Column own, List<Face> peers) {
    if (own.built()) return own;
    Column winner = null;
    for (var face : peers) {
      var candidate = face.column();
      if (!joins(own, candidate)) continue;
      if (!own.winner().equals(candidate.winner())) return null;
      if (!candidate.built()) continue;
      if (winner != null
          || face.stale()
          || face.clearance() != road.clearance()
          || !face.road().equals(own.winner())) return null;
      winner = candidate;
    }
    return winner;
  }

  /// A crossing requires two winning stacks. Even a full deck at the wrong height cannot verify the
  /// owner named by a losing road. A shared column takes the height of its actual owner.
  private static void compare(
      RoadColumns road,
      Column own,
      @Nullable Column surface,
      Face peer,
      Map<Contact, Map<Long, Cell>> groups,
      Clearances clearances) {
    var other = peer.column();
    if (peer.stale() || surface == null) {
      put(groups, new Contact(peer.road(), own.winner(), Kind.UNKNOWN, false), unresolved(own));
      return;
    }
    if (joins(own, other)) {
      shared(own, surface.base(), peer, groups);
      return;
    }

    if (!other.built()) return;
    if (joins(surface, other) || road.clearance() != peer.clearance()) {
      put(groups, new Contact(peer.road(), own.winner(), Kind.UNKNOWN, false), unresolved(own));
      return;
    }
    boolean above = other.base() > surface.base();
    int low = above ? surface.top() : other.top();
    int high = above ? other.base() : surface.base();
    if (high <= low) {
      put(groups, new Contact(peer.road(), own.winner(), Kind.UNKNOWN, false), unresolved(own));
      return;
    }
    int room = high - low - 1;
    var crossing = clearances.crossing(above ? other : surface, above ? surface : other, room);
    int saved = road.clearance();
    if (crossing != null) {
      var band = crossing.band();
      saved = band.asked();
      room = band.found();
    }
    int asked = clearances.requested() == null ? saved : clearances.requested();
    var contact =
        new Contact(
            peer.road(),
            own.winner(),
            above ? Kind.ABOVE : Kind.BELOW,
            room < asked,
            asked,
            saved,
            crossing);
    put(groups, contact, new Cell(own, surface.base(), other.base(), low, high, room));
  }

  /// Two losses to the same winner describe a single shared surface. Only the winner's own record
  /// supplies a mark for that surface.
  private static void shared(
      Column own, int height, Face peer, Map<Contact, Map<Long, Cell>> groups) {
    var other = peer.column();
    if (!own.winner().equals(other.winner()) || own.built() && other.built()) {
      put(groups, new Contact(peer.road(), own.winner(), Kind.UNKNOWN, false), unresolved(own));
      return;
    }
    if (!own.built() && !other.built()) return;
    var meeting = new Contact(peer.road(), own.winner(), Kind.SHARED, false);
    put(groups, meeting, new Cell(own, height, other.base(), height, height, 0));
  }

  private static Cell unresolved(Column column) {
    return new Cell(column, column.base(), column.base(), column.base(), column.base(), 0);
  }

  private static void put(Map<Contact, Map<Long, Cell>> groups, Contact contact, Cell cell) {
    groups.computeIfAbsent(contact, _ -> new LinkedHashMap<>()).put(cell.column().key(), cell);
  }

  /// Only edge-connected cells with adjacent saved stations can share a mark. Never use a bounding
  /// rectangle or a station range to fill a hole in the contact.
  private static Group group(Contact contact, Map<Long, Cell> pending) throws InterruptedException {
    var cells = new ArrayList<Cell>();
    var queue = new ArrayDeque<Cell>();
    var mark = Objects.requireNonNull(pending.remove(pending.keySet().iterator().next()));
    queue.add(mark);
    while (!queue.isEmpty()) {
      if (Thread.interrupted()) throw new InterruptedException();
      var cell = queue.removeFirst();
      cells.add(cell);
      // A band records a minimum and a surface, not the column that supplied them.
      if (cell.fits(contact) && (!mark.fits(contact) || cell.room() < mark.room())) mark = cell;
      var at = cell.column();
      join(queue, pending, at, at.x() - 1, at.z());
      join(queue, pending, at, at.x() + 1, at.z());
      join(queue, pending, at, at.x(), at.z() - 1);
      join(queue, pending, at, at.x(), at.z() + 1);
    }
    return new Group(contact, List.copyOf(cells), mark);
  }

  private static void join(
      ArrayDeque<Cell> queue, Map<Long, Cell> pending, Column at, int x, int z) {
    long key = RoadColumns.plan(x, z);
    var next = pending.get(key);
    if (next != null && Math.abs(next.column().station() - at.station()) <= 1) {
      queue.add(Objects.requireNonNull(pending.remove(key)));
    }
  }
}
