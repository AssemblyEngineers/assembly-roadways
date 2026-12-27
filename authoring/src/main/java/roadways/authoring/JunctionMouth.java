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
  private final Map<Position, Column> surface;
  private final JunctionLimit limit;
  private final Set<Position> arriving = new HashSet<>();
  private final Set<Position> leaving = new HashSet<>();
  private final Set<Position> middle = new HashSet<>();
  private final Set<Position> splitter = new HashSet<>();
  private final Set<Long> offsets = new HashSet<>();
  private final Set<Position> exits = new HashSet<>();

  JunctionMouth(
      JunctionRingLayout layout, Arm arm, Map<Position, Column> surface, JunctionLimit limit) {
    this.layout = layout;
    this.arm = arm;
    this.surface = surface;
    this.limit = limit;
  }

  void check() {
    for (var column : arm.road().columns()) {
      limit.poll();
      if (!layout.belongs(arm, column.station()) || layout.insideLanes(column.at())) {
        continue;
      }
      var at = column.at();
      if ((column.station() - arm.last()) * arm.direction() > 0) {
        if (column.strip().use() == Use.DRIVE) {
          var plan = layout.plan(at);
          if (!surface.containsKey(plan)) {
            exits.add(plan);
          }
        }
      } else {
        select(column);
      }
    }
    if (!joinMiddle() || !reaches(arriving) || !reaches(leaving)) {
      throw new NoFit(
          "Both travel sides on road "
              + arm.road().name().text()
              + " must connect to the ring"
              + (layout.hasSplitter() ? " past its splitter." : "."));
    }
    if (layout.hasSplitter() && (offsets.size() != layout.splitterWidth() || !reaches(splitter))) {
      throw new NoFit(
          "The splitter on road "
              + arm.road().name().text()
              + " must connect by faces across every offset and reach both edges of the mouth.");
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
      offsets.add(column.offset());
    } else if (column.strip().use() == Use.DRIVE) {
      var actual = surface.get(at);
      if (actual == null || actual.strip().use() != Use.DRIVE) {
        throw new NoFit("The ring blocks a drive column on road " + arm.road().name().text() + ".");
      }
      sides(column);
    }
  }

  /// Count drive offsets only. A road with a median or unequal exterior strips need not have its
  /// travel midpoint at zero. A single middle lane can serve both directions.
  private void sides(RoadDeck.Column column) {
    long offset = layout.signed(arm, column.offset());
    if (layout.hasSplitter()) {
      // The splitter stops at the outer boundary. Its offsets can be drive again beyond it.
      if (layout.split(arm, column.offset())) {
        middle.add(column.at());
      } else {
        (offset > 0 ? arriving : leaving).add(column.at());
      }
      return;
    }
    long before = 0;
    long width = 0;
    for (var strip : arm.road().stripsAt(column.station())) {
      if (strip.use() == Use.DRIVE) {
        width += strip.width();
        before += Math.clamp(column.offset() - strip.offset(), 0, strip.width());
      }
    }
    long index = layout.signed(arm, 1) < 0 ? before : width - 1 - before;
    if (index < (width + 1) / 2) {
      arriving.add(column.at());
    }
    if (index >= width / 2) {
      leaving.add(column.at());
    }
  }

  /// A median can put the middle of the road entirely on one carriageway. Follow the drive faces to
  /// identify it. Where both sides meet again, keep their through routes independent.
  private boolean joinMiddle() {
    while (!middle.isEmpty()) {
      var component = new HashSet<Position>();
      var pending = new ArrayDeque<Position>();
      pending.add(middle.iterator().next());
      boolean near = false;
      boolean far = false;
      while (!pending.isEmpty()) {
        limit.poll();
        var at = pending.remove();
        if (middle.remove(at)) {
          component.add(at);
          for (var neighbor : JunctionOutline.sides(at)) {
            near |= arriving.contains(neighbor);
            far |= leaving.contains(neighbor);
            if (middle.contains(neighbor)) {
              pending.add(neighbor);
            }
          }
        }
      }
      if (!near && !far) {
        return false;
      }
      if (near != far) {
        (near ? arriving : leaving).addAll(component);
      }
    }
    return true;
  }

  /// An uneven median can divide one traffic half into several carriageways. Each needs its own
  /// connection to both ends. A divider must itself be one piece.
  private boolean reaches(Set<Position> side) {
    if (side.isEmpty()) {
      return false;
    }
    while (!side.isEmpty()) {
      if (!component(side) || side == splitter && !side.isEmpty()) {
        return false;
      }
    }
    return true;
  }

  /// Follow one connected portion to the circulation and the road beyond the cut. A splitter stops
  /// at the outside edge of the outer bands.
  private boolean component(Set<Position> side) {
    var pending = new ArrayDeque<Position>();
    pending.add(side.iterator().next());
    boolean inner = false;
    boolean outer = false;
    while (!pending.isEmpty()) {
      limit.poll();
      var at = pending.remove();
      if (side.remove(at)) {
        for (var neighbor : JunctionOutline.sides(at)) {
          inner |= layout.lane(neighbor);
          outer |= side == splitter ? layout.beyondRing(neighbor) : exits.contains(neighbor);
          if (side.contains(neighbor)) {
            pending.add(neighbor);
          }
        }
      }
    }
    return inner && outer;
  }
}
