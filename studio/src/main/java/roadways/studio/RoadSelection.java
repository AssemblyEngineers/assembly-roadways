package roadways.studio;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import roadways.studio.RoadDetail.Station;

/// An Inspector snapshot of one road, with the type and saved observations read off the EDT.
record RoadSelection(
    String name,
    String file,
    String text,
    Map<String, Design.Value> fields,
    RoadTypes.Source type,
    Optional<CrossSection> section,
    SolveState state,
    Saved saved) {
  record Stretch(int first, int last, Station start, int low, int high) {
    String description() {
      String range = first == last ? "Station " + first : "Stations " + first + " to " + last;
      String ground =
          low == Integer.MIN_VALUE
              ? "No bearing ground"
              : low == high ? "Ground at " + low : "Ground from " + low + " to " + high;
      return range + ". " + start.reason() + ". " + ground + ".";
    }
  }

  record Saved(
      int length,
      List<Stretch> stretches,
      Optional<RoadMeasurements> measurements,
      String fingerprint) {}

  /// Only a road block of the selected name in the selected file can supply this section.
  static RoadSelection read(SiteFiles files, Workspace.Element element, RoadTypes types)
      throws Exception {
    String file = element.file().orElseThrow();
    String text = files.readDesignText(file);
    for (var block : Design.blocks(text)) {
      if (block.name().equals(element.id()) && block.kind().equals("road")) {
        var fields = block.fields();
        var type = types.source(Design.scalar(fields, "type", ""));
        long width = Long.parseLong(Design.scalar(fields, "width", "-1"));
        var section =
            type == null || width <= 0
                ? Optional.<CrossSection>empty()
                : CrossSection.of(type.block(), width);
        var state = element.solved().get("detail");
        Saved saved = null;
        try {
          saved = readSaved(files, element.id(), fields, state);
        } catch (InterruptedException cancelled) {
          throw cancelled;
        } catch (Exception unreadable) {
          // Preflight checks the envelope. The road remains editable if its detail is damaged.
          state = SolveState.INVALID;
        }
        return new RoadSelection(element.id(), file, text, fields, type, section, state, saved);
      }
    }
    return null;
  }

  private static Saved readSaved(
      SiteFiles files, String name, Map<String, Design.Value> fields, SolveState state)
      throws Exception {
    if (state != SolveState.CURRENT && state != SolveState.STALE) return null;
    var bytes = files.readBytes("data/solved/" + name + ".detail", RoadDetail.MAX_FILE);
    var detail = RoadDetail.fromFile(bytes, name);
    var stations = detail.stations();
    String fingerprint = fingerprint(bytes);
    if (stations.isEmpty()) return new Saved(0, List.of(), Optional.empty(), fingerprint);
    var measurements =
        state == SolveState.CURRENT
            ? RoadMeasurements.of(fields, detail)
            : Optional.<RoadMeasurements>empty();
    return new Saved(stations.size() - 1, stretches(stations), measurements, fingerprint);
  }

  /// Bind an optional review summary to the entire solved envelope, including its context.
  static String fingerprint(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
  }

  /// Merge consecutive stations only when the support and the named carrier agree.
  private static List<Stretch> stretches(List<Station> stations) {
    var result = new ArrayList<Stretch>();
    int first = 0;
    while (first < stations.size()) {
      var start = stations.get(first);
      int low = start.ground();
      int high = low;
      int end = first + 1;
      while (end < stations.size()) {
        var next = stations.get(end);
        if (next.support() != start.support() || !next.carrier().equals(start.carrier())) break;
        low = Math.min(low, next.ground());
        high = Math.max(high, next.ground());
        end++;
      }
      result.add(new Stretch(first, end - 1, start, low, high));
      first = end;
    }
    return List.copyOf(result);
  }

  String limit(String member, String fallback) {
    String value = type == null ? fallback : Design.scalar(type.block().fields(), member, fallback);
    return Design.scalar(fields, member, value);
  }
}
