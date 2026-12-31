package roadways.studio;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Check where written, level, axis-aligned decks share or touch columns. Work in runs of columns
/// so a wide or long road never requires a per-block allocation. The worker still decides the
/// fitted center, including the effect of rounded corners and steps.
final class RoadContacts {
  private static final int MAX_PAIRS = 1_048_576;
  private static final int MAX_CONTACTS = 1024;

  private RoadContacts() {}

  /// A shortcut is tied to this exact pair and the point established by the written design.
  record Meeting(List<String> roads, Coordinate at, RoadMeetings.Kind kind, long upper) {
    boolean interchange() {
      return kind != RoadMeetings.Kind.SHARED;
    }

    String title() {
      return interchange() ? "Add interchange" : "Add junction";
    }

    String place() {
      return at.x() + ", " + at.y() + ", " + at.z();
    }

    String label() {
      return title() + " for " + String.join(" and ", roads) + " at " + place();
    }

    Viewport.Pickable pickable(Consumer<Meeting> pick) {
      var corner = new Workspace.Point(at.x(), at.y(), at.z());
      var end = new Workspace.Point(at.x() + 1, at.y() + 1, at.z() + 1);
      var cell =
          new Viewport.Outline(
              corner, end, "cad-snap", "stroke-selection", Viewport.LineStyle.SOLID);
      var center = new Workspace.Point(at.x() + 0.5, at.y() + 0.5, at.z() + 0.5);
      // Studio's native road outlines and handles receive pointer gestures first. Keep the
      // actionable chip beyond both arms of the crossing.
      var anchor = new Workspace.Point(center.x() + 5, center.y(), center.z() + 5);
      var leader = new Viewport.Line(center, anchor, "cad-snap", "stroke-selection");
      var label =
          new Viewport.Label(anchor, title() + " · " + roads.getLast(), "cad-snap", "ui-caption");
      return new Viewport.Pickable(List.of(cell, leader, label), label(), () -> pick.accept(this));
    }

    /// A saved measurement must agree with the written contact, including both deck levels.
    boolean matches(RoadMeetings.Group group) {
      var contact = group.contact();
      if (!roads.getLast().equals(contact.peer()) || kind != contact.kind()) return false;
      return group.cells().stream()
          .anyMatch(cell ->
              cell.column().x() == at.x()
                  && cell.column().z() == at.z()
                  && cell.high() == upper
                  && cell.column().base() == (kind == RoadMeetings.Kind.BELOW ? upper : at.y())
                  && cell.peerBase() == (kind == RoadMeetings.Kind.ABOVE ? upper : at.y()));
    }
  }

  record Report(String message, List<Meeting> meetings) {
    Report(String message) {
      this(message, List.of());
    }

    Report(String message, Meeting meeting) {
      this(message, List.of(meeting));
    }
  }

  /// A selected road can have several distinct meetings. Keep the same conservative checks at each
  /// one, including the possible footprint of a sloping or bent third road.
  static Report describe(RoadLine line, RoadTypes types) throws InterruptedException {
    var uncertain = new Report("Road contact uncertain. Check the design and solve.");
    if (!types.completeRoads()) return uncertain;
    var own = straight(line);
    if (own == null) return uncertain;
    var runs = new ArrayList<Deck>();
    var peers = new ArrayList<Deck>();
    if (!collect(own, types, runs, peers)) return uncertain;
    if (runs.isEmpty()) return new Report("No other active roads.");
    if (runs.stream().anyMatch(own::mayTaperInto)) return uncertain;
    var contacts = peers.stream().filter(own::near).toList();
    if (contacts.isEmpty()) return new Report("No road contact.");
    if ((long) contacts.size() * runs.size() > MAX_PAIRS) return uncertain;

    var meetings = new ArrayList<Meeting>();
    var only = uncertain;
    for (var other : contacts) {
      if (Thread.interrupted()) throw new InterruptedException();
      if (!separate(own, other, runs)) continue;
      only =
          own.x.gap(other.x) + own.z.gap(other.z) == 0
              ? overlap(own, other, types)
              : new Report("Next to " + other.name + ". Join uncertain.");
      meetings.addAll(only.meetings());
    }
    if (contacts.size() == 1) return only;
    if (meetings.isEmpty()) return uncertain;
    return new Report("Several road contacts. Choose a meeting below.", List.copyOf(meetings));
  }

  /// An unrelated slope cannot change this road's meetings. A slope approaching the selected band
  /// has no exact footprint here, so its contacts remain uncertain.
  private static boolean collect(Deck own, RoadTypes types, List<Deck> runs, List<Deck> peers)
      throws InterruptedException {
    for (String name : types.roadNames()) {
      if (name.equals(own.name)) continue;
      var peer = types.line(name);
      if (peer == null || peer.width() == 0 || peer.rounded()) return false;
      var bands = decks(List.of(peer));
      runs.addAll(bands);
      if (bands.size() == 1 && bands.getFirst().exact) peers.add(bands.getFirst());
      else if (bands.stream().anyMatch(own::near)) return false;
    }
    return true;
  }

  /// A third road at this patch can change its owner or turn two contacts into one junction.
  private static boolean separate(Deck own, Deck other, List<Deck> runs) {
    if (runs.stream().anyMatch(other::mayTaperInto) || other.mayTaperInto(own)) return false;
    if (own.x.gap(other.x) + own.z.gap(other.z) != 0) return true;
    var patch = new Area(own.x.contact(other.x), own.z.contact(other.z));
    return runs.stream().noneMatch(run -> run != other && patch.touches(new Area(run.x, run.z)));
  }

  /// Only exact level runs give the full rectangle, including its terminal columns.
  private static @Nullable Deck straight(@Nullable RoadLine line) throws InterruptedException {
    if (line == null || line.width() == 0 || line.rounded()) return null;
    var runs = decks(List.of(line));
    return runs.size() == 1 && runs.getFirst().exact ? runs.getFirst() : null;
  }

  /// The base gap decides a join or a clearance clash. For a pass, also check the highest written
  /// strip on the lower deck. The solve still checks the finished structures.
  private static Report overlap(Deck own, Deck other, RoadTypes types) throws InterruptedException {
    long gap = own.height.gap(other.height);
    String separation =
        other.name
            + " at Y "
            + other.height.low
            + ". Gap "
            + gap
            + (gap == 1 ? " block. " : " blocks. ");
    long ownRise = rise(own.name, types);
    long otherRise = rise(other.name, types);
    if (ownRise < 0 || otherRise < 0) {
      return new Report(separation + "Deck contact uncertain.");
    }
    if (gap <= 1) return join(own, other, types, separation);
    int clearance = types.clearance();
    if (clearance < 0) return new Report(separation + "Clearance uncertain.");
    if (gap <= clearance)
      return new Report(separation + "Decks clash. Need " + clearance + " clear blocks.");
    boolean below = own.height.low < other.height.low;
    long lowerRise = below ? ownRise : otherRise;
    if (lowerRise >= gap - clearance) return new Report(separation + "Strip clearance uncertain.");
    return pass(own, other, types, separation, below);
  }

  /// A transverse deck can reach the other road even when its centerline stops short.
  private static Report pass(
      Deck own, Deck other, RoadTypes types, String separation, boolean below) {
    String message =
        separation
            + (below
                ? other.name + " passes over this road."
                : "This road passes over " + other.name + ".");
    if (own.horizontal == other.horizontal
        || !types.choices().containsKey(own.name)
        || !types.choices().containsKey(other.name)) return new Report(message);

    // Project onto the proven shared columns, taking Y from the lower deck.
    var lower = below ? own : other;
    var upper = below ? other : own;
    var at = lower.contact(upper).project();
    return new Report(
        message,
        new Meeting(
            List.of(own.name, other.name),
            at,
            below ? RoadMeetings.Kind.ABOVE : RoadMeetings.Kind.BELOW,
            upper.height.low));
  }

  /// A plain road can step by a block. A junction needs both roads at the same height.
  private static Report join(Deck own, Deck other, RoadTypes types, String separation)
      throws InterruptedException {
    String message = separation + "Decks join.";
    if (!own.height.equals(other.height)) {
      return new Report(message + " Level the roads here before adding a junction.");
    }
    var at = RoadLine.crossing(List.of(types.line(own.name), types.line(other.name)));
    if (at.isEmpty() || types.served(at.orElseThrow())) return new Report(message);
    return new Report(
        message,
        new Meeting(
            List.of(own.name, other.name),
            at.orElseThrow(),
            RoadMeetings.Kind.SHARED,
            own.height.low));
  }

  /// Missing, ambiguous or unfit strips cannot establish a surface. A path that follows a plan may
  /// also depend on that plan's limits.
  private static long rise(String name, RoadTypes types) {
    try {
      var road = types.writtenRoad(name);
      var line = types.line(name);
      if (road == null || line == null) return -1;
      var fields = road.block().fields();
      if (fields.containsKey("follows")) return -1;
      String reference = Design.scalar(fields, "type", "");
      var type = types.source(reference);
      if (type == null || types.ambiguous(reference)) return -1;
      return CrossSection.of(type.block(), line.width())
          .map(section ->
              section.strips().stream().mapToLong(CrossSection.Strip::rise).max().orElse(-1))
          .orElse(-1L);
    } catch (IllegalArgumentException invalid) {
      return -1;
    }
  }

  static Optional<Coordinate> suggest(List<RoadLine> roads, Optional<Coordinate> center)
      throws InterruptedException {
    var decks = decks(roads);
    if ((long) decks.size() * (decks.size() - 1) / 2 > MAX_PAIRS) return Optional.empty();

    var contacts = new ArrayList<Contact>();
    boolean uncertainContact = false;
    for (int i = 0; i < decks.size(); i++) {
      var first = decks.get(i);
      for (int j = i + 1; j < decks.size(); j++) {
        if (Thread.interrupted()) throw new InterruptedException();
        var second = decks.get(j);
        if (!first.couldTouch(second)) continue;
        if (!first.exact || !second.exact) {
          uncertainContact = true;
          // A slant or changing grade has only a conservative envelope. It cannot establish
          // a new meeting, but it can rule out a suggestion if it might touch elsewhere.
          if (center.isEmpty() || !first.covers(center.get()) || !second.covers(center.get())) {
            return Optional.empty();
          }
          continue;
        }
        if (contacts.size() == MAX_CONTACTS) return Optional.empty();
        contacts.add(first.contact(second));
      }
    }
    if (uncertainContact) {
      return center.filter(point -> contacts.stream().allMatch(contact -> contact.contains(point)));
    }
    return unique(roads.size(), contacts, center);
  }

  private static List<Deck> decks(List<RoadLine> roads) throws InterruptedException {
    var decks = new ArrayList<Deck>();
    for (var road : roads) {
      var points = road.points();
      int start = 0;
      for (int i = 1; i < points.size(); i++) {
        if (Thread.interrupted()) throw new InterruptedException();
        if (i + 1 < points.size()
            && straightRun(points.get(start), points.get(i), points.get(i + 1))) {
          continue;
        }
        decks.add(Deck.of(road, points.get(start), points.get(i)));
        start = i;
      }
    }
    return decks;
  }

  /// Project onto the full level run, even when a written point splits its contact with a stem.
  private static boolean straightRun(Coordinate a, Coordinate b, Coordinate c) {
    if (a.y() != b.y() || b.y() != c.y()) return false;
    if (a.z() == b.z() && b.z() == c.z()) return (b.x() - a.x()) * (c.x() - b.x()) > 0;
    return a.x() == b.x() && b.x() == c.x() && (b.z() - a.z()) * (c.z() - b.z()) > 0;
  }

  /// Only a connected group touching all the chosen roads can be their meeting.
  private static Optional<Coordinate> unique(
      int required, List<Contact> contacts, Optional<Coordinate> center)
      throws InterruptedException {
    var visited = new boolean[contacts.size()];
    Optional<Coordinate> chosen = Optional.empty();
    for (int i = 0; i < contacts.size(); i++) {
      if (visited[i]) continue;
      var group = group(contacts, visited, i);
      var names = new HashSet<String>();
      for (var contact : group) {
        names.add(contact.first.name);
        names.add(contact.second.name);
      }
      if (names.size() != required) continue;
      if (chosen.isPresent()) return Optional.empty();
      chosen = suggestion(group, center);
      if (chosen.isEmpty()) return Optional.empty();
    }
    return chosen;
  }

  private static List<Contact> group(List<Contact> contacts, boolean[] visited, int start)
      throws InterruptedException {
    var queue = new ArrayDeque<Contact>();
    var group = new ArrayList<Contact>();
    queue.add(contacts.get(start));
    visited[start] = true;
    while (!queue.isEmpty()) {
      if (Thread.interrupted()) throw new InterruptedException();
      var next = queue.removeFirst();
      group.add(next);
      for (int i = 0; i < contacts.size(); i++) {
        if (!visited[i] && next.touches(contacts.get(i))) {
          queue.add(contacts.get(i));
          visited[i] = true;
        }
      }
    }
    return group;
  }

  /// Prefer a verified centerline crossing. For a T that ends at the edge of a deck, use the
  /// closest contact column to the projected centerline crossing. A split through road can also
  /// have an end-to-end seam. Its transverse approach fixes the place along that seam.
  private static Optional<Coordinate> suggestion(List<Contact> group, Optional<Coordinate> center) {
    if (center.isPresent()) {
      return center.filter(point -> group.stream().anyMatch(contact -> contact.contains(point)));
    }
    var transverse = new ArrayList<Contact>();
    Contact seam = null;
    for (var contact : group) {
      if (contact.first.horizontal == contact.second.horizontal) {
        var point = contact.seam();
        if (point == null || seam != null && !point.equals(seam.seam())) return Optional.empty();
        seam = contact;
      } else {
        transverse.add(contact);
      }
    }
    if (transverse.isEmpty()) return Optional.ofNullable(seam).map(Contact::seam);
    Coordinate meeting = transverse.getFirst().project();
    for (var contact : transverse) {
      var point = contact.project();
      if (meeting.equals(point)) continue;
      if (seam == null || group.size() != 3) return Optional.empty();
      return seam.splitMeeting(transverse.getFirst(), contact);
    }
    for (var contact : group) {
      if (!contact.contains(meeting)) return Optional.empty();
    }
    return Optional.of(meeting);
  }

  /// Inclusive column range on a single axis.
  private record Run(long low, long high) {
    static Run between(long a, long b, long padding) {
      return new Run(Math.min(a, b) - padding, Math.max(a, b) + padding);
    }

    long gap(Run other) {
      return Math.max(0, Math.max(low, other.low) - Math.min(high, other.high));
    }

    Run contact(Run other) {
      long first = Math.max(low, other.low);
      long last = Math.min(high, other.high);
      return first <= last ? new Run(first, last) : new Run(last, first);
    }

    /// Include each neighboring column still on either deck. At an end-to-end contact the two edge
    /// columns already form the whole run.
    Run sides(Run other) {
      if (gap(other) != 0) return contact(other);
      long first = Math.max(Math.min(low, other.low), Math.max(low, other.low) - 1);
      long last = Math.min(Math.max(high, other.high), Math.min(high, other.high) + 1);
      return new Run(first, last);
    }

    long nearest(long value) {
      return Math.clamp(value, low, high);
    }

    long middle() {
      return (low + high) / 2;
    }
  }

  private record Deck(String name, Run height, boolean exact, boolean horizontal, Run x, Run z) {
    /// A narrower continuation can clip the approach even when it lies outside the drawing. Compare
    /// the terminal center columns and the direction of each straight run.
    boolean mayTaperInto(Deck other) {
      if (horizontal != other.horizontal || !height.equals(other.height)) return false;
      var across = horizontal ? z : x;
      var neighbor = horizontal ? other.z : other.x;
      if (across.middle() != neighbor.middle()
          || across.high - across.low <= neighbor.high - neighbor.low) {
        return false;
      }
      var along = horizontal ? x : z;
      var next = horizontal ? other.x : other.z;
      return along.high == next.low || along.low == next.high;
    }

    static Deck of(RoadLine road, Coordinate a, Coordinate b) {
      boolean horizontal = a.z() == b.z();
      boolean exact = a.y() == b.y() && (horizontal || a.x() == b.x());
      long half = road.width() / 2;
      return new Deck(
          road.name(),
          Run.between(a.y(), b.y(), 0),
          exact,
          horizontal,
          Run.between(a.x(), b.x(), exact && horizontal ? 0 : half),
          Run.between(a.z(), b.z(), exact && !horizontal ? 0 : half));
    }

    boolean near(Deck other) {
      return x.gap(other.x) + z.gap(other.z) <= 1;
    }

    boolean couldTouch(Deck other) {
      return !name.equals(other.name)
          && height.gap(other.height) == 0
          && x.gap(other.x) + z.gap(other.z) <= 1;
    }

    boolean covers(Coordinate point) {
      return height.nearest(point.y()) == point.y()
          && x.nearest(point.x()) == point.x()
          && z.nearest(point.z()) == point.z();
    }

    Contact contact(Deck other) {
      var core = new Area(x.contact(other.x), z.contact(other.z));
      if (x.gap(other.x) != 0 || z.gap(other.z) != 0) {
        return new Contact(this, other, core, core);
      }
      // A shared rectangle contributes its four side strips, but no diagonal corners.
      return new Contact(
          this, other, new Area(x.sides(other.x), core.z), new Area(core.x, z.sides(other.z)));
    }
  }

  private record Area(Run x, Run z) {
    boolean touches(Area other) {
      return x.gap(other.x) + z.gap(other.z) <= 1;
    }

    boolean contains(Coordinate point) {
      return x.nearest(point.x()) == point.x() && z.nearest(point.z()) == point.z();
    }
  }

  private record Contact(Deck first, Deck second, Area across, Area along) {
    boolean touches(Contact other) {
      return first.height.equals(other.first.height)
          && (across.touches(other.across)
              || across.touches(other.along)
              || along.touches(other.across)
              || along.touches(other.along));
    }

    boolean contains(Coordinate point) {
      return first.height.low == point.y() && (across.contains(point) || along.contains(point));
    }

    /// Only collinear ends sharing a single station or adjacent stations give one seam. Choose the
    /// smaller station in plan, independently of road order and the direction of travel.
    @Nullable Coordinate seam() {
      boolean horizontal = first.horizontal;
      var a = horizontal ? first.x : first.z;
      var b = horizontal ? second.x : second.z;
      long lateral = (horizontal ? first.z : first.x).middle();
      if (lateral != (horizontal ? second.z : second.x).middle()) return null;
      long end = Math.min(a.high, b.high);
      long start = Math.max(a.low, b.low);
      if (start < end || start - end > 1) return null;
      return horizontal
          ? new Coordinate(end, first.height.low, lateral)
          : new Coordinate(lateral, first.height.low, end);
    }

    /// At adjacent ends the same stem can touch the two neighboring edge columns. Only the stem's
    /// own center line selects a column, and both must belong to this one seam.
    Optional<Coordinate> splitMeeting(Contact a, Contact b) {
      var left = a.project();
      var right = b.project();
      if (!contains(left) || !contains(right)) return Optional.empty();
      boolean horizontal = first.horizontal;
      var stem = a.stem(horizontal);
      if (!stem.equals(b.stem(horizontal))) return Optional.empty();
      long alongA = horizontal ? left.x() : left.z();
      long alongB = horizontal ? right.x() : right.z();
      long acrossA = horizontal ? left.z() : left.x();
      long acrossB = horizontal ? right.z() : right.x();
      if (acrossA != acrossB || Math.abs(alongA - alongB) != 1) return Optional.empty();
      long axis = (horizontal ? stem.x : stem.z).middle();
      if (axis == alongA) return Optional.of(left);
      return axis == alongB ? Optional.of(right) : Optional.empty();
    }

    private Deck stem(boolean horizontal) {
      return first.horizontal == horizontal ? second : first;
    }

    Coordinate project() {
      var east = first.horizontal ? first : second;
      var north = first.horizontal ? second : first;
      return new Coordinate(
          along.x.nearest(north.x.middle()), first.height.low, across.z.nearest(east.z.middle()));
    }
  }
}
