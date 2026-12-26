package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.JunctionOutline.Arm;
import roadways.authoring.JunctionOutline.Column;
import roadways.authoring.JunctionOutlineMeeting.Approach;
import roadways.authoring.RoadDeck.Strip;

/// The travel envelope determines only the rounding boundary. Ordinary winners inside it retain
/// their own strips, including medians. A gap's facing strip supplies the new surface.
final class JunctionCorner {
  private final JunctionOutlineMeeting meeting;
  private final Map<Position, Column> original;
  private final Set<Position> envelope = new LinkedHashSet<>();
  private final Set<Position> added = new LinkedHashSet<>();
  private final JunctionCornerField rounded = new JunctionCornerField();
  private final Map<Direction, JunctionCornerField> fields = new HashMap<>();

  JunctionCorner(JunctionOutlineMeeting meeting, long corner, Map<Position, Column> original) {
    this.meeting = meeting;
    this.original = original;
    if (corner > 0 && meeting.approaches().size() > 1) {
      for (var approach : meeting.approaches()) {
        var road = approach.road();
        for (var column : road.deck().columns()) {
          if (road.envelope(column)) {
            var at = column.at();
            envelope.add(new Position(at.x(), meeting.center().y(), at.z()));
          }
        }
      }
      round(new JunctionCornerDisk(envelope, corner));
    }
  }

  /// Grow the side-connected rounding from the chosen contact, leaving any other meeting on the
  /// same roads alone. The initial corners of a one-wide crossing touch its center only diagonally,
  /// so start on both sides of the contact's boundary vertices.
  private void round(JunctionCornerDisk disks) {
    var pending = new ArrayDeque<Position>();
    var seen = new HashSet<Position>();
    for (var at : meeting.contact()) {
      for (int x = -1; x <= 1; x++) {
        for (int z = -1; z <= 1; z++) {
          pending.add(JunctionOutline.move(at, x, z));
        }
      }
    }
    while (!pending.isEmpty()) {
      var at = pending.removeFirst();
      if (seen.add(at) && !envelope.contains(at) && disks.adds(at)) {
        added.add(at);
        rounded.add(at, 0);
        pending.addAll(JunctionOutline.sides(at));
      }
    }
  }

  /// Apply the current arm order after the core determines the mouths. Keep the entire connected
  /// exterior change, including columns outside the original road footprints.
  Map<Position, Column> changes(List<Arm> arms) {
    if (added.isEmpty()) {
      return Map.of();
    }
    var sides = sides(arms);
    var changed = new LinkedHashMap<Position, Column>();
    var pending = new ArrayDeque<>(added);
    var seen = new HashSet<Position>();
    while (!pending.isEmpty()) {
      Position at = pending.removeFirst();
      if (!seen.add(at) || envelope.contains(at)) {
        continue;
      }
      var source = facing(sides, at);
      Strip strip = strip(source, at);
      if (strip != null) {
        var old = original.get(at);
        if (old == null
            || !old.road().equals(source.side.arm.road())
            || !old.strip().equals(strip)) {
          changed.put(at, source.column(at, strip));
        }
        pending.addAll(JunctionOutline.sides(at));
      }
    }
    return changed;
  }

  /// Measure from the rounded roadway's closed squares. The original envelope chooses the road.
  /// Only the newly added roadway can move its exterior bands.
  private Strip strip(Source source, Position at) {
    List<Strip> strips = source.strips();
    if (added.contains(at)) {
      return strips.getFirst();
    }
    long distance = rounded.nearest(at).distance();
    if (distance > source.distance) {
      return null;
    }
    long width = 0;
    for (int i = 1; i < strips.size(); i++) {
      Strip strip = strips.get(i);
      width += strip.width();
      if (distance <= 4 * width * width) {
        return strip;
      }
    }
    return null;
  }

  /// On a through road, give each arm its own half of the envelope. A road ending inside the core
  /// gives its sole arm the whole envelope, including the terminal section.
  private List<Side> sides(List<Arm> arms) {
    var result = new ArrayList<Side>();
    for (var arm : arms) {
      Approach approach =
          meeting.approaches().stream()
              .filter(a -> a.road().deck().equals(arm.road()))
              .findFirst()
              .orElseThrow();
      boolean through =
          arms.stream().anyMatch(other -> other != arm && other.road().equals(arm.road()));
      var direction = new Direction(approach, through ? arm.direction() : 0);
      var travel = fields.computeIfAbsent(direction, Direction::field);
      result.add(new Side(arm, approach.road(), travel));
    }
    return result;
  }

  /// The last vector at or before the direction starts the clockwise gap. Equal vectors are already
  /// in road and station order, including at north.
  private Source facing(List<Side> sides, Position at) {
    int before = sides.size() - 1;
    for (int i = 0; i < sides.size(); i++) {
      if (JunctionOutlineFit.direction(meeting.center(), sides.get(i).arm.outside(), at) > 0) {
        break;
      }
      before = i;
    }
    var first = sides.get(before).nearest(at, true);
    var second = sides.get((before + 1) % sides.size()).nearest(at, false);
    if (first.distance != second.distance) {
      return first.distance < second.distance ? first : second;
    }
    int rank = JunctionOutline.RANK.compare(first.side.arm.road(), second.side.arm.road());
    if (rank != 0) {
      return rank < 0 ? first : second;
    }
    return before == sides.size() - 1 ? second : first;
  }

  /// Cache the envelope by side of the anchor, independently of the moving core edge.
  private record Direction(Approach approach, int sign) {
    JunctionCornerField field() {
      var field = new JunctionCornerField();
      for (var column : approach.road().deck().columns()) {
        if (approach.road().envelope(column)
            && (column.station() - approach.anchor()) * sign >= 0) {
          field.add(column.at(), column.station());
        }
      }
      return field;
    }
  }

  private record Side(Arm arm, JunctionOutlineRoad road, JunctionCornerField travel) {
    Source nearest(Position at, boolean clockwise) {
      var nearest = travel.nearest(at);
      return new Source(
          this, nearest.station(), clockwise == (arm.direction() > 0), nearest.distance());
    }
  }

  private record Source(Side side, int station, boolean right, long distance) {
    List<Strip> strips() {
      return side.road.section(station).facing(right);
    }

    Column column(Position at, Strip strip) {
      long offset = right ? strip.offset() + strip.width() - 1 : strip.offset();
      return new Column(
          at, side.arm.road(), station, offset, strip, Optional.empty(), Optional.empty());
    }
  }
}
