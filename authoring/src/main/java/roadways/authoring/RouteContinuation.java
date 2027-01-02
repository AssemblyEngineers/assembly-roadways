package roadways.authoring;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.TaperProfile.Span;

/// A named continuation supplies its written direction and bare strip layout. The route may read
/// its own type directly. For a different type only the road and its saved band are available.
final class RouteContinuation {
  private final RouteRequest request;
  private final Element road;
  private final RoadDetail detail;
  private final Map<Position, RoadDetail.Column> columns;
  private final List<Position> corners;
  private final long width;
  private @Nullable List<Span> strips;

  RouteContinuation(
      RouteRequest request,
      Element road,
      RoadDetail detail,
      Map<Position, RoadDetail.Column> columns) {
    this.request = request;
    this.road = road;
    this.detail = detail;
    this.columns = columns;
    corners = road.positions(new Name("line"));
    width = road.integer(RouteRequest.WIDTH);
    if (!RoadBand.validCenterline(corners)
        || width < 1
        || width % 2 == 0
        || !RoadBand.fitsWalk(width, detail.stations().size())) {
      throw new IllegalArgumentException("The named road's written band is invalid.");
    }
  }

  boolean narrowerEnd() {
    return width < request.width
        && (meets(request.points.getFirst()) || meets(request.points.getLast()));
  }

  private boolean meets(Position point) {
    return corners.getFirst().equals(point) || corners.getLast().equals(point);
  }

  /// Reuse the actual bare band when the type is already a direct input. A saved band may itself
  /// have been narrowed at the other end.
  RoadTapers.Band band() {
    if (road.element(RouteRequest.TYPE).equals(request.type.name())) {
      return RoadTapers.Band.of(RoadSolver.deck(road, request.type, request.bounds, null));
    }
    return new RoadTapers.Band(
        road.name(),
        width,
        RoadWidth.requested(road),
        corners,
        this::savedStrips,
        columns.keySet());
  }

  /// Cache the evidence across fits. An empty result blocks only a fit that actually continues the
  /// named road, since a crossing needs only the saved columns and their heights.
  private List<Span> savedStrips() {
    if (strips == null) {
      strips = recover();
    }
    return strips;
  }

  /// Require the whole bare footprint and a consistent strip at every offset. A clipped band or a
  /// shifted strip cannot establish the original widths from the saved file alone.
  private List<Span> recover() {
    var line = RoadLanes.line(road, corners);
    if (line.stations().size() != detail.stations().size()) {
      return List.of();
    }
    var band = line.cells(width);
    if (band.size() != columns.size()) {
      return List.of();
    }
    int half = Math.toIntExact(width / 2);
    var offsets = new RoadDetail.Column[Math.toIntExact(width)];
    int index = 0;
    for (var cell : band) {
      if ((index++ & 255) == 0) {
        request.poll();
      }
      var saved = columns.get(cell.at());
      if (saved == null) {
        return List.of();
      }
      int offset = Math.toIntExact(cell.across()) + half;
      var prior = offsets[offset];
      if (prior != null && (!prior.strip().equals(saved.strip()) || prior.use() != saved.use())) {
        return List.of();
      }
      offsets[offset] = saved;
    }
    return spans(offsets);
  }

  /// A strip name occupies one interval. Preserve distinct adjacent strips of the same use, because
  /// the taper matches each occurrence independently.
  private List<Span> spans(RoadDetail.Column[] offsets) {
    var names = new HashSet<Name>();
    var result = new ArrayList<Span>();
    for (int start = 0; start < offsets.length; ) {
      var first = offsets[start];
      if (first == null || !names.add(first.strip())) {
        return List.of();
      }
      int end = start + 1;
      while (end < offsets.length
          && offsets[end] != null
          && offsets[end].strip().equals(first.strip())) {
        if (offsets[end].use() != first.use()) {
          return List.of();
        }
        end++;
      }
      result.add(new Span(Use.values()[first.use()], end - start));
      start = end;
    }
    for (var slot : detail.slots()) {
      if (!names.contains(slot.name())) {
        return List.of();
      }
    }
    return List.copyOf(result);
  }
}
