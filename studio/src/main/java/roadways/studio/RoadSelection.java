package roadways.studio;

import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;
import roadways.studio.RoadDetail.Station;

/// An Inspector snapshot of one road, with the type and saved observations read off the EDT.
record RoadSelection(
    String name,
    String file,
    String text,
    Design.@Nullable Value reference,
    RoadTypes.@Nullable Source type,
    Surface surface,
    @Nullable SolveState state,
    @Nullable Saved saved,
    @Nullable RampDetach detach,
    List<RoadContacts.Meeting> meetings)
    implements TypeTarget {
  @Override
  public String kind() {
    return "road";
  }

  @Override
  public @Nullable String fingerprint() {
    return saved == null ? null : saved.fingerprint();
  }

  /// Only display-ready values cross to the Inspector. Keep a usable type reference when a
  /// different field is malformed so that the builder can still open and repair the type.
  record Surface(
      String name,
      String width,
      Optional<CrossSection> section,
      @Nullable String limits,
      @Nullable String warning) {}

  record Stretch(
      int first, int last, Station start, int low, int high, boolean unknown, boolean surrendered) {
    String description() {
      String range = first == last ? "Station " + first : "Stations " + first + " to " + last;
      if (surrendered) return range + ". This road holds no columns here.";
      String ground =
          low == Integer.MIN_VALUE
              ? "No bearing ground"
              : low == high ? "Ground at " + low : "Ground from " + low + " to " + high;
      if (unknown && high != Integer.MIN_VALUE) ground += ", with gaps in bearing";
      return range + ". " + start.reason() + ". " + ground + ".";
    }
  }

  record Saved(
      int length,
      List<Stretch> stretches,
      Optional<RoadMeasurements> measurements,
      String fingerprint,
      RoadProfile.@Nullable Walk profile) {}

  /// Only a block of the selected name in the selected file can supply this section.
  static @Nullable TypeTarget read(SiteFiles files, Workspace.Element element, RoadTypes types)
      throws Exception {
    String file = element.file().orElseThrow();
    String text = files.readDesignText(file);
    for (var block : Design.blocks(text)) {
      if (!block.name().equals(element.id())) continue;
      if (block.kind().equals("route")) {
        return RouteSelection.read(files, file, text, block, types, element.solved().get("solved"));
      }
      if (block.kind().equals("road")) {
        var fields = block.fields();
        var reference = fields.get("type");
        var type = types.source(scalar(fields, "type", ""));
        var surface = surface(fields, type);
        var state = element.solved().get("detail");
        Saved saved = null;
        try {
          saved = readSaved(files, element.id(), fields, state, types);
        } catch (InterruptedException cancelled) {
          throw cancelled;
        } catch (Exception unreadable) {
          // Preflight checks the envelope. The road remains editable if its detail is damaged.
          state = SolveState.INVALID;
        }
        var detach = RampDetach.forRoad(files, types, file, text, block, fields);
        var source = types.writtenRoad(element.id());
        var line = types.line(element.id());
        var meetings =
            source != null
                    && line != null
                    && source.file().equals(file)
                    && source.text().equals(text)
                ? RoadContacts.describe(line, types).meetings()
                : List.<RoadContacts.Meeting>of();
        return new RoadSelection(
            element.id(), file, text, reference, type, surface, state, saved, detach, meetings);
      }
    }
    return null;
  }

  private static @Nullable Saved readSaved(
      SiteFiles files,
      String name,
      Map<String, Design.Value> fields,
      @Nullable SolveState state,
      RoadTypes types)
      throws Exception {
    // A failed, absent or withdrawn member cannot keep supplying another road's measurements.
    types.network().remove(name);
    if (state != SolveState.CURRENT && state != SolveState.STALE) return null;
    var bytes = files.readBytes("data/solved/" + name + ".detail", RoadDetail.MAX_FILE);
    var detail = RoadDetail.fromFile(bytes, name);
    var stations = detail.stations();
    String fingerprint = fingerprint(bytes);
    if (stations.isEmpty()) return new Saved(0, List.of(), Optional.empty(), fingerprint, null);
    var measurements =
        state == SolveState.CURRENT
            ? RoadMeasurements.of(fields, detail)
            : Optional.<RoadMeasurements>empty();
    var columns = RoadColumns.checked(name, detail);
    var stretches = stretches(stations, columns);
    var coverage = RoadCoverage.read(files, types, name, detail, stretches);
    var meetings = types.network().read(files, types, name, detail, columns, coverage, state);
    var profile = new RoadProfile.Walk(name, detail, state == SolveState.STALE, coverage, meetings);
    return new Saved(stations.size() - 1, stretches, measurements, fingerprint, profile);
  }

  /// Bind an optional review summary to the entire solved envelope, including its context.
  static String fingerprint(byte[] bytes) {
    return fingerprint(ByteBuffer.wrap(bytes));
  }

  static String fingerprint(ByteBuffer bytes) {
    try {
      var digest = MessageDigest.getInstance("SHA-256");
      digest.update(bytes.duplicate());
      return HexFormat.of().formatHex(digest.digest());
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }

  /// Merge consecutive stations only when the support and the named carrier agree.
  static List<Stretch> stretches(List<Station> stations) {
    return stretches(stations, null);
  }

  /// A station still needs support if even one of its columns belongs to this road.
  static List<Stretch> stretches(List<Station> stations, @Nullable RoadColumns columns) {
    var owned = ownedStations(columns);
    var result = new ArrayList<Stretch>();
    int first = 0;
    while (first < stations.size()) {
      var start = stations.get(first);
      boolean surrendered = start.support() != 0 && owned != null && !owned.get(first);
      int low = start.ground() == Integer.MIN_VALUE ? Integer.MAX_VALUE : start.ground();
      int high = start.ground();
      boolean unknown = start.ground() == Integer.MIN_VALUE;
      int end = first + 1;
      while (end < stations.size()) {
        var next = stations.get(end);
        if (next.support() != start.support() || !next.carrier().equals(start.carrier())) break;
        if (next.support() != 0 && owned != null && surrendered == owned.get(end)) break;
        if (next.ground() == Integer.MIN_VALUE) unknown = true;
        else low = Math.min(low, next.ground());
        high = Math.max(high, next.ground());
        end++;
      }
      result.add(
          new Stretch(
              first,
              end - 1,
              start,
              high == Integer.MIN_VALUE ? high : low,
              high,
              unknown,
              surrendered));
      first = end;
    }
    return List.copyOf(result);
  }

  private static @Nullable BitSet ownedStations(@Nullable RoadColumns columns) {
    if (columns == null) return null;
    var owned = new BitSet();
    for (var column : columns.columns().values()) {
      if (column.built()) owned.set(column.station());
    }
    return owned;
  }

  /// A structured value in place of a scalar is common while editing a design. Use a repair prompt
  /// in place of malformed names and dimensions.
  private static String scalar(Map<String, Design.Value> fields, String key, String fallback) {
    try {
      return Design.scalar(fields, key, fallback);
    } catch (IllegalArgumentException invalid) {
      return fallback;
    }
  }

  private static Surface surface(
      Map<String, Design.Value> fields, RoadTypes.@Nullable Source type) {
    String name = type == null ? scalar(fields, "type", "Choose a road type") : type.block().name();
    String width = scalar(fields, "width", "?");
    if (type == null) {
      return new Surface(name, width, Optional.empty(), null, "Check the road type in the design.");
    }
    Optional<CrossSection> section;
    try {
      long blocks = Long.parseLong(width);
      section = blocks > 0 ? CrossSection.of(type.block(), blocks) : Optional.empty();
    } catch (NumberFormatException invalid) {
      width = "?";
      section = Optional.empty();
    }

    try {
      var defaults = type.block().fields();
      String radius =
          Design.scalar(fields, "min_radius", Design.scalar(defaults, "min_radius", "0"));
      String grade =
          Design.scalar(fields, "max_grade", Design.scalar(defaults, "max_grade", "1/6"));
      String limits = "Minimum radius " + radius + " blocks\nMaximum grade " + grade;
      String warning = section.isEmpty() ? "Check the road width and type strips." : null;
      return new Surface(name, width, section, limits, warning);
    } catch (IllegalArgumentException invalid) {
      return new Surface(
          name,
          width,
          section,
          null,
          "Check minimum radius and maximum grade in the road and its type.");
    }
  }
}
