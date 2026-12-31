package roadways.studio;

import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicLong;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Keep the chart subscription across a refresh. Removing the last source removes Studio's profile
/// pane and its dock placement. Each walk owns its picks and overlay registrations.
final class RoadProfile implements ProfileSource, Registration {
  private static final AtomicLong WALK_IDS = new AtomicLong();

  /// Prepared with the Inspector's background read. A retired overlay cannot select a later walk.
  static final class Walk {
    private final String name;
    private final RoadDetail detail;
    private final RoadDrawing drawing;
    private final List<Marker> markers;
    private @Nullable RoadProfile owner;

    Walk(String name, RoadDetail detail, boolean stale, RoadCoverage coverage)
        throws InterruptedException {
      this.name = name;
      this.detail = detail;
      drawing = RoadDrawing.prepare(detail, coverage, stale, this::select);
      // Studio may deliver a choice from a marker list opened before a refresh. Even a new
      // walk with the same corner index and distance must reject the old choice.
      String id = WALK_IDS.incrementAndGet() + "-";
      markers =
          drawing.markers().stream()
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

    boolean active() {
      return owner != null;
    }

    private void select(int index) {
      if (owner != null) owner.select(index);
    }
  }

  private final StudioContext context;
  private final Registration profile;
  private Registration center = () -> {};
  private Registration hanging = () -> {};
  private Registration water = () -> {};
  private Runnable changed = () -> {};
  private OptionalDouble selected = OptionalDouble.empty();
  private @Nullable Walk walk;

  RoadProfile(StudioContext context) {
    this.context = context;
    profile = context.profile("road-section", this);
  }

  /// The supplier is read on invalidation. Replace the layers with the same IDs so Studio remembers
  /// the switches. Publish the new chart only once its walks and picks agree.
  void show(Walk next) {
    walk = next;
    next.owner = this;
    center = context.overlay("road-center", next.drawing::center);
    hanging = context.overlay("road-hanging", next.drawing::hanging);
    if (!next.drawing.water().primitives().isEmpty()) {
      water = context.overlay("road-water", next.drawing::water);
    }
    changed.run();
  }

  /// Clear any obsolete geometry and picks while a replacement is being read.
  void clear() {
    if (walk == null) return;
    walk.owner = null;
    walk = null;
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
    return walk == null ? List.of() : walk.drawing.lines();
  }

  @Override
  public List<Band> bands() {
    return walk == null ? List.of() : walk.drawing.bands();
  }

  @Override
  public List<Marker> markers() {
    return walk == null ? List.of() : walk.markers;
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
    if (pick.marker().isPresent()
        && markers().stream()
            .noneMatch(mark ->
                mark.id().equals(pick.marker().get()) && mark.distance() == pick.distance()))
      return;
    int station = Math.clamp(Math.round(pick.distance()), 0, walk.detail.stations().size() - 1);
    select(station);
  }

  /// The chart and the saved corner labels both use the exact accepted cell, including at a rounded
  /// corner. Use the same eight-block framing as a single-cell stop in the Inspector.
  private void select(int station) {
    if (walk == null) return;
    var target = walk.detail.stations().get(station).center();
    var eye = new Workspace.Point(target.x() + 8, target.y() + 8, target.z() + 8);
    selected = OptionalDouble.of(station);
    changed.run();
    context.camera().requestMove(new Workspace.CameraPlace(eye, target));
  }

  @Override
  public void close() {
    clear();
    profile.close();
  }
}
