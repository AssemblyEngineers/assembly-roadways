package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.ToolView;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadMeetings.Contact;
import roadways.authoring.RoadMeetings.Meeting;

/// Member-only contacts from the opening binding. The solve still checks the assembly, plans and
/// finished surfaces. The walked deck sets a point's height, including on a raised strip.
final class RoadDrawingContacts {
  private static final int MAX_CONTACTS = 1024;
  private static final Name ROAD = new Name("road");
  private static final Name ROAD_TYPE = new Name("road_type");
  private static final Name TYPE = new Name("type");
  private static final Name WIDTH = new Name("width");
  private static final Name REMOVE = new Name("remove");
  private static final Name FOLLOWS = new Name("follows");
  private static final Name GROUP = new Name("urban_infrastructure");
  private static final Name CLEAR = new Name("clear_over_road");

  private final RoadDeck.Draft draft;
  private final int clearance;
  private final RoadTapers tapers;
  private final Map<Position, List<Peer>> index = new HashMap<>();

  /// An incomplete binding cannot establish a pass. A followed target remains read-only.
  static Optional<RoadDrawingContacts> open(ToolView view, Name name, @Nullable Element target) {
    if (view.peers().isEmpty() || target != null && (target.has(FOLLOWS) || removed(target))) {
      return Optional.empty();
    }
    try {
      var setting = view.setting(GROUP, CLEAR);
      if (setting.isEmpty()) {
        return Optional.empty();
      }
      long clearance = setting.orElseThrow().integerOrDefault();
      if (clearance < 0 || clearance > 64) {
        return Optional.empty();
      }

      var peers = view.peers().orElseThrow();
      var types = new HashMap<Name, Element>();
      peers.peers(ROAD_TYPE).forEach(type -> types.put(type.name(), type));
      var draft = draft(name, target, types);
      var bare = decks(name, peers.peers(ROAD), types);
      return Optional.of(new RoadDrawingContacts(draft, (int) clearance, bare));
    } catch (Refusal | IllegalArgumentException | IllegalStateException | ArithmeticException bad) {
      return Optional.empty();
    }
  }

  private static RoadDeck.Draft draft(
      Name name, @Nullable Element target, Map<Name, Element> types) {
    var preset = RoadPreset.VALUE;
    if (target == null) {
      return RoadDeck.Draft.capture(name, null, type(types, preset.type()), preset.width());
    }
    if (target.positions(RoadTool.LINE).isEmpty()) {
      throw new IllegalArgumentException("The road has no line.");
    }
    return RoadDeck.Draft.capture(
        name, target, type(types, target.element(TYPE)), target.integer(WIDTH));
  }

  /// An unreadable peer could hide a second height or a continuation at the current contact.
  private static List<RoadDeck> decks(Name name, List<Element> roads, Map<Name, Element> types) {
    var bare = new ArrayList<RoadDeck>();
    for (var road : roads) {
      if (name.equals(road.name()) || removed(road)) {
        continue;
      }
      var surface = type(types, road.element(TYPE));
      var deck = RoadDeck.lay(road, surface, Long.MAX_VALUE, null);
      RoadSurface.validateMarks(surface, deck);
      RoadSolver.requireHost(deck, null);
      bare.add(deck);
    }
    return bare;
  }

  private static Element type(Map<Name, Element> types, Name name) {
    var result = types.get(name);
    if (result == null) {
      throw new IllegalArgumentException("The road type is unavailable.");
    }
    return result;
  }

  private static boolean removed(Element road) {
    return road.has(REMOVE) && road.choice(REMOVE) == 1;
  }

  /// Index the bare footprint so a different continuation can restore a previously clipped edge.
  private RoadDrawingContacts(RoadDeck.Draft draft, int clearance, List<RoadDeck> bare) {
    this.draft = draft;
    this.clearance = clearance;
    tapers = new RoadTapers(null, bare);
    for (var deck : bare) {
      var peer = new Peer(deck, capturedBand(deck));
      for (var column : deck.columns()) {
        index.computeIfAbsent(GroundWire.column(column.at()), _ -> new ArrayList<>()).add(peer);
      }
    }
  }

  /// Removing the edited road from the opening index can leave an otherwise valid fork too narrow.
  /// Retain the bare footprint until the draft supplies its continuation again.
  private Optional<Map<Position, Column>> capturedBand(RoadDeck deck) {
    try {
      return Optional.of(columns(tapers.apply(deck)));
    } catch (Refusal bad) {
      return Optional.empty();
    }
  }

  private static Map<Position, Column> columns(RoadDeck deck) {
    var result = new HashMap<Position, Column>();
    for (var column : deck.columns()) {
      result.put(GroundWire.column(column.at()), column);
    }
    return result;
  }

  /// Only a narrower draft at a written end can change a peer's taper.
  private record Peer(RoadDeck bare, Optional<Map<Position, Column>> captured) {
    boolean mayChange(RoadDeck draft) {
      if (draft.width() >= bare.width()) {
        return false;
      }
      var ends = draft.corners();
      var first = bare.corners().getFirst();
      var last = bare.corners().getLast();
      return first.equals(ends.getFirst())
          || first.equals(ends.getLast())
          || last.equals(ends.getFirst())
          || last.equals(ends.getLast());
    }
  }

  /// A stacked column has no unique height. Equal bases are one choice even on a shared seam.
  record Choice(Position at, boolean explicit, boolean ambiguous, boolean taken) {
    String description() {
      String source = explicit ? "Typed height " : taken ? "Took road height " : "Height ";
      return source + at.y() + (ambiguous ? ". Several road heights here" : "");
    }
  }

  Choice choose(Position at, boolean explicit) {
    var plan = GroundWire.column(at);
    Column selected = null;
    for (var peer : index.getOrDefault(plan, List.of())) {
      if (peer.captured().isEmpty()) {
        return new Choice(at, explicit, true, false);
      }
      var column = peer.captured().orElseThrow().get(plan);
      if (column == null) {
        continue;
      }
      if (selected != null && selected.at().y() != column.at().y()) {
        return new Choice(at, explicit, true, false);
      }
      selected = column;
    }
    if (selected == null || explicit) {
      return new Choice(at, explicit, false, false);
    }
    return new Choice(selected.at(), false, false, true);
  }

  /// A tentative point has a center strip but no direction, radius or continuation yet.
  private Contact point(Position at) {
    for (var strip : draft.strips()) {
      if (strip.offset() <= 0 && strip.offset() + strip.width() > 0) {
        var column = new Column(at, 0, 0, strip, Optional.empty());
        RoadSolver.requireHost(draft.name(), column, null);
        return new Contact(draft, column);
      }
    }
    throw new IllegalStateException("The road has no center strip.");
  }

  /// Keep the closest clash visible, or the closest meeting when every column clears.
  private static final class Marks {
    private final Position active;
    private final List<OverlayMark> columns = new ArrayList<>();
    private @Nullable Meeting limiting;
    private long distance = Long.MAX_VALUE;

    Marks(Position active) {
      this.active = active;
    }

    void add(Meeting meeting) {
      var mark = meeting.mark();
      long distance = Math.abs(mark.x() - active.x()) + Math.abs(mark.z() - active.z());
      boolean warning = mark.style() == OverlayStyle.WARNING;
      boolean warned = limiting != null && limiting.mark().style() == OverlayStyle.WARNING;
      if (warning && !warned || warning == warned && distance < this.distance) {
        limiting = meeting;
        this.distance = distance;
      }
      if (columns.size() < MAX_CONTACTS) {
        columns.add(mark);
      }
    }

    void appendTo(List<OverlayMark> marks) {
      if (limiting != null && !columns.contains(limiting.mark())) {
        columns.set(MAX_CONTACTS - 1, limiting.mark());
      }
      marks.addAll(columns);
    }
  }

  /// The current walk selects its own candidates. Never look up members or scan the peer list here.
  String mark(List<Position> corners, List<Long> radii, List<OverlayMark> marks) {
    if (index.isEmpty() && corners.size() > 1) {
      return "";
    }
    var contacts = new Marks(corners.getLast());
    try {
      if (corners.size() == 1) {
        var point = point(corners.getFirst());
        var local = new LocalBands(point);
        local.mark(point, contacts);
      } else {
        var bare = draft.lay(corners, radii);
        RoadSolver.requireHost(bare, null);
        var ends = tapers.withDraft(bare);
        var deck = ends.apply(bare);
        var local = new LocalBands(deck, ends);
        for (var column : deck.columns()) {
          local.mark(new Contact(deck, column), contacts);
        }
      }
    } catch (Refusal | IllegalArgumentException | IllegalStateException | ArithmeticException bad) {
      // An invalid intermediate line or taper can still be edited.
      return "Check the line before comparing roads.";
    }
    contacts.appendTo(marks);
    return contacts.limiting == null ? "" : describe(contacts.limiting);
  }

  private static String describe(Meeting meeting) {
    var mark = meeting.mark();
    String name = meeting.peer().text();
    if (name.length() > 32) {
      name = name.substring(0, 29) + "...";
    }
    long distance = Math.abs(meeting.separation());
    String unit = distance == 1 ? " block" : " blocks";
    String spacing = meeting.separation() < 0 ? "overlap " : "gap ";
    return name
        + " at ("
        + mark.x()
        + ", "
        + mark.z()
        + "), heights "
        + meeting.height()
        + " and "
        + meeting.base()
        + ", "
        + spacing
        + distance
        + unit
        + ". Roads "
        + meeting.outcome()
        + ".";
  }

  /// Only a touched band can need a new taper. Adjacent walk faces use the same local result.
  private final class LocalBands {
    private final @Nullable RoadDeck deck;
    private final @Nullable RoadTapers ends;
    private final Map<Name, Map<Position, Column>> changed = new HashMap<>();
    private final Map<Position, Column> own;

    LocalBands(RoadDeck deck, RoadTapers ends) {
      this.deck = deck;
      this.ends = ends;
      own = columns(deck);
    }

    LocalBands(Contact point) {
      deck = null;
      ends = null;
      own = Map.of(GroundWire.column(point.column().at()), point.column());
    }

    void mark(Contact contact, Marks marks) {
      var plan = GroundWire.column(contact.column().at());
      if (index.containsKey(plan)) {
        RoadMeetings.contact(contact.deck(), contact.column(), peers(plan), clearance, this::at)
            .ifPresent(marks::add);
      }
    }

    List<Contact> at(Position plan) {
      var hits = peers(plan);
      var column = own.get(plan);
      if (column != null) {
        hits.add(new Contact(deck == null ? draft : deck, column));
      }
      return hits;
    }

    List<Contact> peers(Position plan) {
      var hits = new ArrayList<Contact>();
      for (var peer : index.getOrDefault(plan, List.of())) {
        var band =
            deck != null && peer.mayChange(deck)
                ? changed.computeIfAbsent(
                    peer.bare().name(),
                    _ -> columns(Objects.requireNonNull(ends).apply(peer.bare())))
                : peer.captured().orElseThrow(IllegalStateException::new);
        var hit = band.get(plan);
        if (hit != null) {
          hits.add(new Contact(peer.bare(), hit));
        }
      }
      return hits;
    }
  }
}
