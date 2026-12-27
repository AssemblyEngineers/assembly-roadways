package roadways.authoring;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.CheckedStrips.Mark;

/// Check short joins separately from the walk by enumerating the cells within the endpoints.
final class CheckedConnect {
  record Site(int station, long offset, Name strip, List<Mark> marks) {}

  record Anchor(Mark mark, int phase) {}

  private final Map<Position, Site> sites;
  private final Map<Position, RoadLanes.Strip> kept;
  private final Map<Position, Anchor> anchors;

  private CheckedConnect(
      Map<Position, Site> sites,
      Map<Position, RoadLanes.Strip> kept,
      Map<Position, Anchor> anchors) {
    this.sites = sites;
    this.kept = kept;
    this.anchors = anchors;
  }

  /// Only the surviving solid markings have a continuity requirement.
  static void fill(
      Map<Position, Site> sites,
      Map<Position, Anchor> anchors,
      Map<Position, RoadLanes.Strip> kept) {
    var stripes = new LinkedHashMap<Mark, List<Position>>();
    // Resolve competing connectors in the band order, independent of offset traversal.
    for (var at : kept.keySet()) {
      var anchor = anchors.get(at);
      if (anchor != null && anchor.mark().off() == 0) {
        stripes.computeIfAbsent(anchor.mark(), _ -> new ArrayList<>()).add(at);
      }
    }
    var check = new CheckedConnect(sites, kept, anchors);
    var order =
        Comparator.comparingInt((Position at) -> sites.get(at).station())
            .thenComparingInt(at -> anchors.get(at).phase())
            .thenComparing(Comparator.naturalOrder());
    for (var entry : stripes.entrySet()) {
      var positions = entry.getValue();
      positions.sort(order);
      for (int i = 1; i < positions.size(); i++) {
        check.connect(positions.get(i - 1), positions.get(i), entry.getKey());
      }
    }
  }

  private static long length(Position a, Position b) {
    return Math.max(Math.abs(a.x() - b.x()), Math.abs(a.z() - b.z()));
  }

  /// Enumerate the first and last intermediate cells in the rectangle. Both must be on a shortest
  /// route and touch each other, or represent the same cell for a two-step join.
  private void connect(Position a, Position b, Mark mark) {
    long distance = length(a, b);
    long left = Math.min(sites.get(a).offset(), sites.get(b).offset());
    long right = Math.max(sites.get(a).offset(), sites.get(b).offset());
    if (distance < 2 || distance > 3 || right - left != 1) {
      return;
    }

    var middle = new ArrayList<Position>();
    for (long x = Math.min(a.x(), b.x()); x <= Math.max(a.x(), b.x()); x++) {
      for (long z = Math.min(a.z(), b.z()); z <= Math.max(a.z(), b.z()); z++) {
        var at = new Position(x, 0, z);
        if (available(at, left, right, mark)) {
          middle.add(at);
        }
      }
    }
    middle.sort(
        Comparator.comparing((Position at) -> sites.get(at).marks() == null)
            .thenComparingInt(at -> sites.get(at).station())
            .thenComparing(Comparator.naturalOrder()));
    for (var first : middle) {
      for (var last : middle) {
        if (length(a, first) == 1 && length(last, b) == 1 && length(first, last) == distance - 2) {
          kept.put(first, kept.get(first).marked(mark.paint()));
          kept.put(last, kept.get(last).marked(mark.paint()));
          return;
        }
      }
    }
  }

  private boolean available(Position at, long left, long right, Mark mark) {
    var site = sites.get(at);
    return site != null
        && site.offset() >= left
        && site.offset() <= right
        && site.strip().equals(mark.strip())
        && kept.containsKey(at)
        && !anchors.containsKey(at)
        && kept.get(at).marking() == null
        && (site.marks() == null || site.marks().contains(mark));
  }
}
