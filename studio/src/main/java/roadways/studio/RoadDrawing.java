package roadways.studio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.IntConsumer;
import org.assemblyengine.studio.api.ProfileSource.Band;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Marker;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import roadways.studio.RoadDetail.Station;
import roadways.studio.RoadSelection.Stretch;

/// The chart and both layers use the same stations. Coalesce collinear steps and flat runs exactly.
/// For unusually intricate walks, draw a labeled overview of connected sections with gaps between
/// samples. All saved corners and distance picks still use the full walk.
record RoadDrawing(
    List<Line> lines,
    List<Band> bands,
    List<Marker> markers,
    Viewport.Overlay center,
    Viewport.Overlay hanging,
    Viewport.Overlay water) {
  private static final String CLEAR = "cad-dimension";
  private static final String SHORT = "cad-conflict";
  private static final String DECK = "cad-role-2";
  private static final String GROUND = "cad-role-3";
  private static final String CORNER = "cad-snap";
  private static final String BRIDGE = "cad-role-5";
  private static final String TUNNEL = "cad-role-6";
  private static final int MAX_CHANGES = 4096;
  private static final int SAMPLES = 256;
  private static final int LABELS = 24;

  private enum Height {
    DECK,
    GROUND,
    PIN
  }

  static RoadDrawing prepare(
      RoadDetail detail, List<Stretch> stretches, boolean stale, IntConsumer pick)
      throws InterruptedException {
    return prepare(detail, RoadCoverage.unchecked(stretches), stale, pick);
  }

  static RoadDrawing prepare(
      RoadDetail detail, RoadCoverage coverage, boolean stale, IntConsumer pick)
      throws InterruptedException {
    var walk = detail.stations();
    boolean overview = needsOverview(walk);
    var builder = new Builder(walk, detail.cornerStations(), stale, overview);
    if (overview) {
      builder.sample();
    } else {
      builder.section(0, walk.size() - 1);
    }
    builder.supports(coverage.runs(), coverage.water());
    builder.water(coverage.water(), pick);
    builder.unknownGround();
    builder.stations(detail.cornerStations());
    builder.corners(detail.cornerStations(), pick);
    return builder.build(coverage.note());
  }

  /// A long straight road can still be drawn in full. Limit the number of changes, not the
  /// distance. A change can cost a new line, band, overlay segment and marker in the host.
  private static boolean needsOverview(List<Station> walk) throws InterruptedException {
    int changes = 0;
    for (int i = 1; i < walk.size(); i++) {
      if (Thread.interrupted()) throw new InterruptedException();
      var before = walk.get(i - 1);
      var next = walk.get(i);
      if (before.y() != next.y()
          || before.ground() != next.ground()
          || before.support() != next.support()
          || !before.carrier().equals(next.carrier())
          || i > 1 && !straight(walk.get(i - 2), before, next)) {
        changes++;
        if (changes > MAX_CHANGES) return true;
      }
    }
    return false;
  }

  private static boolean straight(Station first, Station middle, Station last) {
    return first.x() + last.x() == 2 * middle.x()
        && first.y() + last.y() == 2 * middle.y()
        && first.z() + last.z() == 2 * middle.z();
  }

  private static final class Builder {
    private final List<Station> walk;
    private final List<Integer> corners;
    private final String prefix;
    private final String deck;
    private final String caption;
    private final List<Line> lines = new ArrayList<>();
    private final List<Band> bands = new ArrayList<>();
    private final List<Marker> markers = new ArrayList<>();
    private final List<Viewport.Primitive> center = new ArrayList<>();
    private final List<Viewport.Primitive> hanging = new ArrayList<>();
    private final List<Viewport.Primitive> water = new ArrayList<>();
    private int supportLabels;
    private boolean surrendered;

    Builder(List<Station> walk, List<Integer> corners, boolean stale, boolean overview) {
      this.walk = walk;
      this.corners = corners;
      prefix = stale ? "Stale " : "";
      deck = overview ? prefix + "sampled deck" : stale ? "Stale deck" : "Deck";
      caption = (stale ? "Stale road" : "Saved road") + (overview ? " · sampled stations" : "");
    }

    /// Never draw a chord across an omitted bend or join two bearings across unknown ground.
    private void sample() {
      for (int i = 0; i < SAMPLES; i++) {
        int index = (int) ((long) i * (walk.size() - 2) / (SAMPLES - 1));
        section(index, index + 1);
      }
    }

    private void section(int first, int last) {
      trace(center, first, last, DECK, Viewport.LineStyle.SOLID);
      lines.add(new Line(deck, heights(first, last, Height.DECK), DECK));

      int start = first;
      while (start <= last) {
        int end = start;
        boolean known = walk.get(start).ground() != Integer.MIN_VALUE;
        while (end < last && (walk.get(end + 1).ground() != Integer.MIN_VALUE) == known) end++;
        if (known) {
          lines.add(new Line("Original ground", heights(start, end, Height.GROUND), GROUND));
          earthwork(start, end);
        }
        start = end + 1;
      }
    }

    /// Ground and deck are block heights. Each occupies its station's half-cell on either side,
    /// clipped at the two ends of the road. Repeated distances give a vertical step.
    private List<Point> heights(int first, int last, Height surface) {
      var points = new ArrayList<Point>();
      int start = first;
      while (start <= last) {
        int height = height(start, surface);
        int end = start;
        while (end < last && height(end + 1, surface) == height) end++;
        points.add(new Point(Math.max(0, start - 0.5), height));
        points.add(new Point(Math.min(walk.size() - 1, end + 0.5), height));
        start = end + 1;
      }
      return points;
    }

    private int height(int station, Height surface) {
      var at = walk.get(station);
      return switch (surface) {
        case GROUND -> at.ground();
        case DECK -> at.y();
        case PIN -> at.y() - 1;
      };
    }

    /// Only standing cells take fill or cut. The gap under a bridge or the cover over a tunnel is
    /// not earthwork. Split each band before the sign changes.
    private void earthwork(int first, int last) {
      int start = first;
      while (start <= last) {
        int kind = work(start);
        int end = start;
        while (end < last && work(end + 1) == kind) end++;
        if (kind != 0) {
          boolean fill = kind > 0;
          bands.add(
              new Band(
                  fill ? "Fill" : "Cut",
                  heights(start, end, fill ? Height.PIN : Height.GROUND),
                  heights(start, end, fill ? Height.GROUND : Height.PIN),
                  fill ? "cad-role-1" : "cad-role-4"));
        }
        start = end + 1;
      }
    }

    private int work(int index) {
      var at = walk.get(index);
      return at.support() == 0 ? Integer.compare(at.y() - 1, at.ground()) : 0;
    }

    private void unknownGround() {
      int gaps = 0;
      boolean missing = false;
      for (var station : walk) {
        boolean next = station.ground() == Integer.MIN_VALUE;
        if (next && !missing) gaps++;
        missing = next;
      }
      int start = 0;
      int lastGroup = -1;
      while (start < walk.size()) {
        if (walk.get(start).ground() != Integer.MIN_VALUE) {
          start++;
          continue;
        }
        int end = start;
        while (end + 1 < walk.size() && walk.get(end + 1).ground() == Integer.MIN_VALUE) end++;
        int group = group(start);
        if (gaps <= SAMPLES || group != lastGroup) unknown(start, end);
        lastGroup = group;
        start = end + 1;
      }
    }

    private void unknown(int first, int last) {
      int middle = (first + last) / 2;
      int height = walk.get(middle).y();
      markers.add(
          new Marker(
              "ground-" + first,
              markerDistance(middle, true),
              height,
              height,
              "Unknown ground · " + range(first, last),
              MarkerState.SKIPPED));
    }

    /// Keep short spans even between deck samples. Only group spans when the support layer itself
    /// is crowded. Its geometry budget counts changes of direction, not distance.
    private void supports(List<RoadCoverage.Run> stretches, List<RoadCoverage.Measurement> water) {
      int count = stretches.size();
      int changes = 0;
      for (var stretch : stretches) {
        changes += segments(stretch.first(), stretch.last());
      }
      if (count == 0) return;
      int budget =
          changes <= MAX_CHANGES ? MAX_CHANGES : MAX_CHANGES / Math.min(count, 2 * SAMPLES);
      int bridgeGroup = -1;
      int tunnelGroup = -1;
      for (var stretch : stretches) {
        int kind = walk.get(stretch.first()).support();
        int group = group(stretch.first());
        if (count > SAMPLES && group == (kind == 3 ? tunnelGroup : bridgeGroup)) continue;
        boolean wet =
            supportLabels < LABELS
                && water.stream()
                    .anyMatch(measurement ->
                        measurement.band().first() <= stretch.last()
                            && measurement.band().last() >= stretch.first());
        support(stretch, budget, wet);
        if (kind == 3) tunnelGroup = group;
        else bridgeGroup = group;
      }
    }

    /// Each group reports one minimum, measured from the top of its surface block. The saved road
    /// supplies the horizontal position alone. Keep gaps between water groups visible.
    private void water(List<RoadCoverage.Measurement> measurements, IntConsumer pick) {
      int budget = MAX_CHANGES / Math.max(1, measurements.size());
      int number = 0;
      for (var measurement : measurements) {
        var band = measurement.band();
        int first = band.first();
        int last = band.last();
        int middle = (first + last) / 2;
        int surface = band.surface() + 1;
        int asked = measurement.asked();
        boolean shortfall = band.found() < asked;
        String color = shortfall ? SHORT : CLEAR;
        String label =
            prefix
                + "Saved "
                + measurement.name()
                + " · Water Y"
                + band.surface()
                + " · "
                + band.found()
                + " clear, "
                + asked
                + " asked"
                + (shortfall ? " · Short " + (asked - band.found()) : "")
                + (asked == band.asked() ? "" : " · Saved request " + band.asked());
        double left = Math.max(0, first - 0.5);
        double right = Math.min(walk.size() - 1, last + 0.5);
        bands.add(
            new Band(
                shortfall ? "Short over water" : "Water",
                List.of(new Point(left, surface), new Point(right, surface)),
                List.of(new Point(left, band.surface()), new Point(right, band.surface())),
                color));
        // The chart draws each label above the marker head. Anchor water at the saved surface
        // so a clearance ending at deck height does not hide the carrier's name.
        String figure =
            prefix
                + "Water Y"
                + band.surface()
                + " · "
                + band.found()
                + " clear, "
                + asked
                + " asked";
        if (shortfall) figure += " · Short " + (asked - band.found());
        if (asked != band.asked()) figure += " · Saved request " + band.asked();
        markers.add(
            new Marker(
                "water-" + number,
                first,
                band.surface(),
                band.surface(),
                figure,
                shortfall ? MarkerState.WARNING : MarkerState.NORMAL));

        var parts = new ArrayList<Viewport.Primitive>();
        waterLine(parts, first, last, surface, color, budget);
        var at = waterPoint(middle, surface);
        var deckPoint = walk.get(middle).center();
        var top = new Workspace.Point(deckPoint.x(), deckPoint.y(), deckPoint.z() + 5);
        parts.add(new Viewport.Line(deckPoint, top, color, "stroke-selection"));
        if (number < LABELS) {
          parts.add(new Viewport.Label(top, figure, color, "ui-caption"));
        }
        if (band.found() > 0) {
          parts.add(
              new Viewport.Line(
                  at,
                  waterPoint(middle, surface + band.found()),
                  color,
                  "stroke-selection",
                  Viewport.LineStyle.DASHED));
        }
        number++;
        water.add(new Viewport.Pickable(parts, label, () -> pick.accept(middle)));
      }
    }

    /// Preserve bends. For an intricate band sample individual steps without drawing across the
    /// omitted part of the walk.
    private void waterLine(
        List<Viewport.Primitive> parts, int first, int last, int y, String color, int budget) {
      if (first == last) {
        var at = walk.get(first);
        parts.add(
            new Viewport.Outline(
                new Workspace.Point(at.x(), y - 1, at.z()),
                new Workspace.Point(at.x() + 1, y, at.z() + 1),
                color,
                "stroke-selection",
                Viewport.LineStyle.SOLID));
        return;
      }
      if (segments(first, last) > budget) {
        for (int i = 0; i < budget; i++) {
          int index = first + (int) ((long) i * (last - first - 1) / (budget - 1));
          waterSegment(parts, index, index + 1, y, color);
        }
        return;
      }
      int start = first;
      for (int i = first + 1; i <= last; i++) {
        if (i < last && straight(walk.get(i - 1), walk.get(i), walk.get(i + 1))) continue;
        waterSegment(parts, start, i, y, color);
        start = i;
      }
    }

    private void waterSegment(
        List<Viewport.Primitive> parts, int first, int last, int y, String color) {
      parts.add(
          new Viewport.Line(
              waterPoint(first, y),
              waterPoint(last, y),
              color,
              "stroke-selection",
              Viewport.LineStyle.DASHED));
    }

    private Workspace.Point waterPoint(int station, int y) {
      var at = walk.get(station);
      return new Workspace.Point(at.x() + 0.5, y, at.z() + 0.5);
    }

    private int segments(int first, int last) {
      int count = 1;
      for (int i = first + 1; i < last; i++) {
        if (!straight(walk.get(i - 1), walk.get(i), walk.get(i + 1))) count++;
      }
      return count;
    }

    private int group(int index) {
      return (int) ((long) index * SAMPLES / walk.size());
    }

    /// Keep each distinct saved or uncovered run separate, including a single exposed cell.
    private void support(RoadCoverage.Run run, int budget, boolean wet) {
      int first = run.first();
      int last = run.last();
      var at = walk.get(first);
      boolean tunnel = at.support() == 3;
      if (run.surrendered()) surrendered = true;
      String color = run.surrendered() ? RoadMeetingDrawing.SHARED : tunnel ? TUNNEL : BRIDGE;
      String type = run.surrendered() ? "No columns held" : tunnel ? "Tunnel" : "Bridge";
      String text = run.label();
      int middle = (first + last) / 2;
      if (segments(first, last) <= budget) {
        supportRun(first, last, type, color);
      } else {
        for (int i = 0; i < budget; i++) {
          int index = first + (int) ((long) i * (last - first - 1) / (budget - 1));
          supportRun(index, index + 1, type, color);
        }
      }
      if (first == last) outline(at, color);
      if (supportLabels < LABELS) {
        supportLabel(middle, prefix + text, color, run.named(), wet);
        supportLabels++;
      }
      String marker = text + " · " + range(first, last);
      int station = middle;
      if (run.named() && text.startsWith(type + " · Saved ")) {
        // Reserve the middle of a saved span for the water measurement. A label at the far
        // end also has more room beside a corner at the start of the line.
        if (!tunnel) station = last;
        marker = text.substring(type.length() + 3) + " · S" + first;
        if (first != last) marker += " to " + last;
      }
      markers.add(
          new Marker(
              "support-" + first,
              markerDistance(station, false),
              walk.get(station).y(),
              walk.get(station).y(),
              prefix + marker,
              MarkerState.NORMAL));
    }

    private void supportRun(int first, int last, String type, String color) {
      trace(hanging, first, last, color, Viewport.LineStyle.DASHED);
      lines.add(new Line(type, heights(first, last, Height.DECK), color));
    }

    /// A single station has no segment. Its cell outline stays visible around the native grip.
    private void outline(Station at, String color) {
      var low = new Workspace.Point(at.x(), at.y(), at.z());
      var high = new Workspace.Point(at.x() + 1, at.y() + 1, at.z() + 1);
      hanging.add(
          new Viewport.Outline(low, high, color, "stroke-selection", Viewport.LineStyle.SOLID));
    }

    /// Separate coincident marker heads within the same station cell. Both picks round to the
    /// recorded station, including at the two ends.
    private double markerDistance(int index, boolean ground) {
      boolean corner = Collections.binarySearch(corners, index) >= 0;
      boolean gap = walk.get(index).ground() == Integer.MIN_VALUE;
      if (!corner && !gap) return index;
      double offset = ground ? 0.4 : 0.2;
      return index == walk.size() - 1 ? index - offset : index + offset;
    }

    private void supportLabel(int index, String text, String color, boolean named, boolean wet) {
      var at = walk.get(index).center();
      int position = Collections.binarySearch(corners, index);
      double side = position >= 0 ? -cornerSide(position) : 1;
      double offset = side * 8;
      // On a short east/west road the opposite corner would sit under the carrier chip.
      // Extend the leader past the near corner on its outside instead.
      if (position >= 0 && corners.size() == 2) {
        var other = walk.get(corners.get(1 - position));
        if (other.z() == walk.get(index).z() && Math.abs(other.x() - at.x()) < 8) {
          offset = cornerSide(position) * 12;
          // Use the short chip beside the two corners. The chart marker carries the full note.
          if (!named && text.endsWith("Coverage unchecked")) {
            text = prefix + (walk.get(index).support() == 3 ? "Tunnel needed" : "Bridge needed");
          }
        }
      }
      // Lift a wet span's carrier above its deck-level clearance label in the perspective view.
      double height = wet ? Math.min(2047.5, at.y() + 18) : at.y();
      var anchor = new Workspace.Point(at.x() + offset, height, at.z());
      hanging.add(new Viewport.Line(at, anchor, color, "stroke-hairline"));
      hanging.add(new Viewport.Label(anchor, text, color, "ui-caption"));
    }

    private static String range(int first, int last) {
      return first == last ? "Station " + first : "Stations " + first + " to " + last;
    }

    /// Show intermediate station numbers on longer roads, with at most twenty labels. Keep the
    /// corner labels clear of nearby station ticks.
    private void stations(List<Integer> corners) {
      int last = walk.size() - 1;
      int interval = Math.max(16, (last + 19) / 20);
      for (int index = interval; index < last - 4; index += interval) {
        int station = index;
        if (corners.stream().anyMatch(corner -> Math.abs(corner - station) < 4)) continue;
        center.add(label(index, prefix + "S" + index, DECK));
      }
    }

    /// A corner belongs to the station assigned by the solver. Old details with no indices show
    /// station numbers at their ends without claiming to know the original corners.
    private void corners(List<Integer> indices, IntConsumer pick) {
      if (indices.isEmpty()) {
        center.add(label(0, prefix + "S0", CORNER));
        int last = walk.size() - 1;
        center.add(label(last, prefix + "S" + last, CORNER));
      }
      int number = 0;
      for (int index : indices) {
        String name = prefix + "Corner " + ++number + " · S" + index;
        var at = walk.get(index).center();
        double side = cornerSide(number - 1);
        int interval = (indices.size() + LABELS - 1) / LABELS;
        boolean labeled = (number - 1) % interval == 0 || number == indices.size();
        var anchor = new Workspace.Point(at.x() + side * (labeled ? 4 : 1), at.y(), at.z());
        var leader = new Viewport.Line(at, anchor, CORNER, "stroke-hairline");
        var mark = new Viewport.Label(anchor, name, CORNER, "ui-caption");
        center.add(
            new Viewport.Pickable(
                labeled ? List.of(leader, mark) : List.of(leader), name, () -> pick.accept(index)));
        int y = walk.get(index).y();
        markers.add(new Marker("corner-" + index, index, y, y, name, MarkerState.NORMAL));
      }
    }

    /// Face the first label away from the road. Alternate sides on north/south stretches where the
    /// two corners share an X coordinate.
    private double cornerSide(int position) {
      int index = corners.get(position);
      int neighbor = index == 0 ? 1 : index - 1;
      int dx = walk.get(index).x() - walk.get(neighbor).x();
      if (dx == 0) return position % 2 == 0 ? -1 : 1;
      return Math.signum(dx);
    }

    private Viewport.Label label(int index, String text, String color) {
      return new Viewport.Label(walk.get(index).center(), text, color, "ui-caption");
    }

    private void trace(
        List<Viewport.Primitive> layer,
        int first,
        int last,
        String color,
        Viewport.LineStyle style) {
      int start = first;
      for (int i = first + 1; i <= last; i++) {
        if (i < last && straight(walk.get(i - 1), walk.get(i), walk.get(i + 1))) continue;
        Workspace.Point from = walk.get(start).center();
        Workspace.Point to = walk.get(i).center();
        // Studio's native editable wire and its underlay cover the middle four pixels.
        layer.add(new Viewport.Line(from, to, color, "space-8", style));
        start = i;
      }
    }

    private RoadDrawing build(String note) {
      var lineKey =
          List.of(
              new Viewport.LegendEntry("Center line", DECK),
              new Viewport.LegendEntry("Stations", CORNER));
      var supportKey = new ArrayList<Viewport.LegendEntry>();
      supportKey.add(new Viewport.LegendEntry("Bridge", BRIDGE));
      supportKey.add(new Viewport.LegendEntry("Tunnel", TUNNEL));
      if (surrendered)
        supportKey.add(new Viewport.LegendEntry("No columns held", RoadMeetingDrawing.SHARED));
      String evidence = note.isEmpty() ? caption : caption + " · " + note;
      var waterKey =
          List.of(
              new Viewport.LegendEntry("Water clearance", CLEAR),
              new Viewport.LegendEntry("Too little clearance", SHORT));
      return new RoadDrawing(
          List.copyOf(lines),
          List.copyOf(bands),
          List.copyOf(markers),
          new Viewport.Overlay(center, lineKey, caption),
          new Viewport.Overlay(hanging, supportKey, hanging.isEmpty() ? "" : evidence),
          new Viewport.Overlay(water, waterKey, water.isEmpty() ? "" : evidence));
    }
  }
}
