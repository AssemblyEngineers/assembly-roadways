package roadways.authoring;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionRingLayout.NoFit;
import roadways.authoring.RoadDeck.Use;

/// A mouth has two routes across the outside bands. Follow each through its actual drive columns,
/// counting only face contacts. A splitter must reach from the lane band to the outside edge.
final class JunctionMouth {
  private final JunctionRingLayout layout;
  private final Arm arm;
  private final JunctionOutlineMeeting.Approach approach;
  private final Map<Position, Column> surface;
  private final JunctionLimit limit;
  private final Set<Position> arriving = new HashSet<>();
  private final Set<Position> leaving = new HashSet<>();
  private final Set<Position> splitter = new HashSet<>();
  private final Set<Position> outside = new HashSet<>();
  private final Set<Position> exits = new HashSet<>();

  JunctionMouth(
      JunctionRingLayout layout,
      Arm arm,
      JunctionOutlineMeeting.Approach approach,
      Map<Position, Column> surface,
      JunctionLimit limit) {
    this.layout = layout;
    this.arm = arm;
    this.approach = approach;
    this.surface = surface;
    this.limit = limit;
  }

  void check() {
    for (var column : arm.road().columns()) {
      limit.poll();
      if ((column.station() - approach.anchor()) * arm.direction() < 0
          || layout.insideLanes(column.at())) {
        continue;
      }
      var at = column.at();
      if (!layout.bands().containsKey(at)) {
        outside.add(at);
      }
      if (column.strip().use() == Use.DRIVE
          && (column.station() - arm.last()) * arm.direction() > 0) {
        exits.add(at);
      }
      select(column);
    }
    if (!reaches(arriving) || !reaches(leaving)) {
      throw new NoFit(
          "Both travel sides on road "
              + arm.road().name().text()
              + " must connect to the ring"
              + (layout.hasSplitter() ? " past its splitter." : "."));
    }
    if (layout.hasSplitter() && (!reaches(splitter) || !splitter.isEmpty())) {
      throw new NoFit(
          "The splitter on road "
              + arm.road().name().text()
              + " must reach both edges of the mouth.");
    }
  }

  private void select(RoadDeck.Column column) {
    var at = column.at();
    var mouth = layout.mouth(at);
    if (layout.split(arm, column.offset())
        && mouth != null
        && mouth.road() == arm.road()
        && mouth.direction() == arm.direction()) {
      splitter.add(at);
    } else if (column.strip().use() == Use.DRIVE
        && surface.containsKey(at)
        && surface.get(at).strip().use() == Use.DRIVE) {
      long offset = layout.signed(arm, column.offset());
      if (offset >= 0) {
        arriving.add(at);
      }
      if (offset <= 0) {
        leaving.add(at);
      }
    }
  }

  /// Start at the ring and follow the selected side outward to an actual outside drive column. A
  /// splitter stops at the outside edge of the outer bands.
  private boolean reaches(Set<Position> side) {
    var pending = new ArrayDeque<Position>();
    for (var at : side) {
      limit.poll();
      if (JunctionOutline.sides(at).stream().anyMatch(layout::lane)) {
        pending.add(at);
      }
    }
    boolean open = false;
    while (!pending.isEmpty()) {
      limit.poll();
      var at = pending.remove();
      if (side.remove(at)) {
        for (var neighbor : JunctionOutline.sides(at)) {
          open |= side == splitter ? outside.contains(neighbor) : exits.contains(neighbor);
          if (side.contains(neighbor)) {
            pending.add(neighbor);
          }
        }
      }
    }
    return open;
  }
}
