package roadways.studio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Keep the chart subscription across a refresh. Removing the last source removes Studio's profile
/// pane and its dock placement. Each walk owns its picks and overlay registrations.
final class RoadProfile implements ProfileSource, Registration {
  private static final AtomicLong WALK_IDS = new AtomicLong();

  /// Prepared with the Inspector's background read. A retired overlay cannot select a later walk.
  static final class Walk {
    private final String name;
    private final @Nullable RoadDetail detail;
    private final @Nullable RoadDrawing drawing;
    private final @Nullable RoadColumns columns;
    private final RoadMeetingDrawing meetings;
    private final List<Marker> markers;
    private final Map<String, RoadMeetings.Group> groups = new HashMap<>();
    private final boolean stale;
    private @Nullable RoadProfile owner;

    Walk(
        String name, RoadDetail detail, boolean stale, RoadCoverage coverage, RoadMeetings evidence)
        throws InterruptedException {
      this.name = name;
      this.detail = detail;
      this.stale = stale;
      drawing = RoadDrawing.prepare(detail, coverage, stale, this::select);
      columns = evidence.road();
      meetings = RoadMeetingDrawing.prepare(evidence, drawing, stale, this::select);
      // Studio may deliver a choice from a marker list opened before a refresh. Even a new
      // walk with the same corner index and distance must reject the old choice.
      String id = WALK_IDS.incrementAndGet() + "-";
      for (int i = 0; i < evidence.groups().size(); i++) {
        groups.put(id + "meeting-" + i, evidence.groups().get(i));
      }
      markers =
          meetings.markers().stream()
              .map(mark ->
                  new Marker(
                      id + mark.id(),
                      mark.distance(),
                      mark.low(),
                      mark.high(),
                      mark.label(),
                      mark.state(),
                      mark.cells()))
              .toList();
    }

    /// No accepted walk exists. The stop has a world location but no station.
    Walk(String name) {
      this.name = name;
      detail = null;
      stale = false;
      drawing = null;
      columns = null;
      meetings =
          new RoadMeetingDrawing(
              List.of(), new Viewport.Overlay(List.of()), "", List.of(), List.of());
      markers = List.of();
    }

    boolean active() {
      return owner != null;
    }

    private void select(int index) {
      if (owner != null) owner.select(index);
    }

    private void select(RoadMeetings.Group group, Workspace.Point target) {
      if (owner != null) owner.pickMeeting(group, target);
    }
  }

  private final StudioContext context;
  private final Registration profile;
  private final Consumer<RoadContacts.Meeting> addMeeting;
  private List<RoadContacts.Meeting> actions = List.of();
  private Registration center = () -> {};
  private Registration hanging = () -> {};
  private Registration water = () -> {};
  private Registration meetings = () -> {};
  private Runnable changed = () -> {};
  private OptionalDouble selected = OptionalDouble.empty();
  private @Nullable Walk walk;
  private @Nullable List<RoadConflict> conflicts;
  private List<Marker> markers = List.of();
  private List<Line> lines = List.of();

  RoadProfile(StudioContext context, Consumer<RoadContacts.Meeting> addMeeting) {
    this.addMeeting = addMeeting;
    this.context = context;
    profile = context.profile("road-section", this);
  }

  /// The supplier is read on invalidation. Replace the layers with the same IDs so Studio remembers
  /// the switches. Publish the new chart only once its walks and picks agree.
  void show(Walk next, List<RoadConflict> stops, List<RoadContacts.Meeting> actions) {
    this.actions = actions;
    walk = next;
    next.owner = this;
    if (next.drawing != null) {
      center = context.overlay("road-center", next.drawing::center);
      hanging = context.overlay("road-hanging", next.drawing::hanging);
      if (!next.meetings.clearance().primitives().isEmpty()) {
        water = context.overlay("road-water", next.meetings::clearance);
      }
    }
    update(stops);
  }

  /// Stop age can change while Studio retains the same selection. Replace only the meeting layer
  /// and its marks. An old click cannot frame a new refusal or a superseded walk.
  void update(List<RoadConflict> stops) {
    if (stops.equals(conflicts)) return;
    conflicts = stops;
    meetings.close();
    var walk = Objects.requireNonNull(this.walk);
    var parts = new ArrayList<>(walk.meetings.meetings());
    var marks = new ArrayList<>(walk.markers);
    var runs = new ArrayList<>(walk.meetings.lines());
    String prefix = WALK_IDS.incrementAndGet() + "-conflict-";
    for (var conflict : stops) {
      String id = prefix + marks.size();
      conflict.draw(walk.columns, id, marks, runs, parts, () -> pickMark(id));
    }
    markers = List.copyOf(marks);
    lines = List.copyOf(runs);
    boolean incomplete =
        walk.columns != null
            && !walk.meetings.note().isEmpty()
            && !walk.meetings.note().equals("Stale road");
    if (!parts.isEmpty() || incomplete) {
      var key = new ArrayList<Viewport.LegendEntry>();
      if (!walk.meetings.meetings().isEmpty() || incomplete) {
        key.add(new Viewport.LegendEntry("Shared columns", RoadMeetingDrawing.SHARED));
      }
      if (!stops.isEmpty())
        key.add(new Viewport.LegendEntry("Meeting conflict", RoadMeetingDrawing.SHORT));
      var overlay = new Viewport.Overlay(parts, key, walk.meetings.note());
      meetings = context.overlay("road-meetings", () -> overlay);
    }
    changed.run();
  }

  /// Clear any obsolete geometry and picks while a replacement is being read.
  void clear() {
    if (walk == null) return;
    walk.owner = null;
    walk = null;
    actions = List.of();
    conflicts = null;
    markers = List.of();
    lines = List.of();
    meetings.close();
    meetings = () -> {};
    selected = OptionalDouble.empty();
    water.close();
    water = () -> {};
    hanging.close();
    center.close();
    changed.run();
  }

  @Override
  public Optional<String> element() {
    return walk == null ? Optional.empty() : Optional.of(walk.name);
  }

  @Override
  public List<Line> lines() {
    return lines;
  }

  @Override
  public List<Band> bands() {
    return walk == null || walk.drawing == null ? List.of() : walk.drawing.bands();
  }

  @Override
  public List<Marker> markers() {
    return markers;
  }

  @Override
  public OptionalDouble selectedAt() {
    return selected;
  }

  @Override
  public Registration listen(Runnable listener) {
    changed = listener;
    return () -> changed = () -> {};
  }

  @Override
  public void picked(Pick pick) {
    if (walk == null || !Double.isFinite(pick.distance())) return;
    if (pick.marker().isPresent()) {
      var marker =
          markers.stream()
              .filter(mark ->
                  mark.id().equals(pick.marker().get()) && mark.distance() == pick.distance())
              .findFirst();
      marker.ifPresent(this::pickMark);
      return;
    }
    if (walk.detail == null) return;
    int station = Math.clamp(Math.round(pick.distance()), 0, walk.detail.stations().size() - 1);
    select(station);
  }

  private void pickMark(String id) {
    markers.stream().filter(mark -> mark.id().equals(id)).findFirst().ifPresent(this::pickMark);
  }

  private void pickMark(Marker marker) {
    var group = Objects.requireNonNull(walk).groups.get(marker.id());
    if (group != null) {
      pickMeeting(group, RoadMeetingDrawing.center(group.mark()));
      return;
    }
    int station = (int) Math.round(marker.distance());
    if (marker.cells().isEmpty()) {
      select(station);
      return;
    }
    var box = marker.cells().get();
    var cell = box.min();
    var target = new Workspace.Point(cell.x() + 0.5, cell.y() + 0.5, cell.z() + 0.5);
    if (marker.id().contains("-conflict-"))
      station = RoadConflict.station(Objects.requireNonNull(walk).columns, cell);
    frame(station, target);
  }

  /// A saved group is only a pick target. Offer an edit when its partner, kind and location match
  /// the current written design. A stale or uncertain group can still frame its cells.
  private void pickMeeting(RoadMeetings.Group group, Workspace.Point target) {
    frame(group.mark().column().station(), target);
    var current = walk;
    var contact = group.contact();
    if (current == null
        || current.stale
        || contact.shortfall()
        || contact.kind() == RoadMeetings.Kind.UNKNOWN
        || !group.mark().fits(contact)) return;
    for (var meeting : actions) {
      if (meeting.matches(group)) {
        addMeeting.accept(meeting);
        return;
      }
    }
  }

  /// The chart and the saved corner labels both use the exact accepted cell, including at a rounded
  /// corner. Use the same eight-block framing as a single-cell stop in the Inspector.
  private void select(int station) {
    var current = walk;
    if (current == null || current.detail == null) return;
    var target = current.detail.stations().get(station).center();
    frame(station, target);
  }

  private void frame(int station, Workspace.Point target) {
    var eye = new Workspace.Point(target.x() + 8, target.y() + 8, target.z() + 8);
    selected = station < 0 ? OptionalDouble.empty() : OptionalDouble.of(station);
    changed.run();
    context.camera().requestMove(new Workspace.CameraPlace(eye, target));
  }

  boolean active() {
    return walk != null;
  }

  @Override
  public void close() {
    clear();
    profile.close();
  }
}
