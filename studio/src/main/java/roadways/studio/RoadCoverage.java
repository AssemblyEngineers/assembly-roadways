package roadways.studio;

import java.io.FileNotFoundException;
import java.nio.ByteBuffer;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import org.assemblyengine.studio.api.SiteFiles;
import org.jspecify.annotations.Nullable;
import roadways.studio.CarrierFile.Band;
import roadways.studio.CarrierFile.Span;
import roadways.studio.RoadSelection.Stretch;

/// Saved carrier observations for one selected road. Work is limited to its design candidates, with
/// a separate budget for the total bytes read and the number of drawing bands published.
record RoadCoverage(List<Run> runs, List<Measurement> water, List<Crossing> roads, String note) {
  private static final int MAX_CANDIDATES = 32;
  private static final int MAX_BANDS = 256;
  private static final int MAX_BYTES = 32 * 1024 * 1024;
  private static final String AMBIGUOUS = "Ambiguous carriers";
  private static final String MISMATCH = "Mismatched saved line, input or deck";
  private static final String DAMAGED = "Damaged or unsupported solve";
  private static final String MISSING = "Missing solve";
  private static final String LIMITED = "Coverage limit reached";
  private static final String UNCHECKED = "Coverage unchecked";
  private static final String BINDING = "Carrier binding unchecked";

  record Run(int first, int last, String label, boolean named, boolean surrendered) {}

  record Measurement(String name, Band band, int asked) {}

  record Crossing(String carrier, String below, Band band) {}

  private record Candidate(String name, boolean tunnel, Span span, String rangeNote) {}

  private static final class Evidence {
    private final List<Candidate> candidates = new ArrayList<>();
    private final List<Measurement> water = new ArrayList<>();
    private final List<Crossing> roads = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    private int remaining = MAX_BYTES;
    private int candidatesLeft = MAX_CANDIDATES;

    private byte[] file(SiteFiles files, String name) throws Exception {
      if (remaining <= 0) throw new IllegalArgumentException(LIMITED);
      var bytes = files.readBytes("data/solved/" + name + ".solved", remaining);
      remaining -= bytes.length;
      return bytes;
    }

    private void collect(SiteFiles files, RoadTypes types, String road, RoadDetail detail)
        throws InterruptedException {
      var blocks = types.carriers(road);
      if (types.ambiguous(road)) {
        problems.add(AMBIGUOUS);
        return;
      }
      if (types.incompleteCarriers()) problems.add("Incomplete carrier design");
      if (blocks.isEmpty()) return;
      if (blocks.size() > candidatesLeft) {
        problems.add(LIMITED);
        return;
      }

      candidatesLeft -= blocks.size();
      ByteBuffer host;
      try {
        host = CarrierFile.host(file(files, road), detail);
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception failure) {
        problems.add("Road host · " + problem(failure));
        return;
      }
      for (var block : blocks) {
        if (Thread.interrupted()) throw new InterruptedException();
        String name = block.name();
        if (types.ambiguous(name) || !name.matches("[a-z][a-z0-9_]{0,254}")) {
          problems.add(AMBIGUOUS);
          continue;
        }
        try {
          var span = CarrierFile.read(file(files, name), block.kind(), detail, host);
          String note = rangeNote(block, span, detail.stations());
          if (!note.isEmpty()) problems.add(name + note);
          candidates.add(new Candidate(name, block.kind().equals("tunnel"), span, note));
        } catch (InterruptedException cancelled) {
          throw cancelled;
        } catch (Exception failure) {
          problems.add(name + " · " + problem(failure));
        }
      }
      measurements(types.waterClearance());
    }

    private static String problem(Exception failure) {
      if (failure instanceof NoSuchFileException || failure instanceof FileNotFoundException)
        return MISSING;
      if (failure instanceof CarrierFile.Mismatch) return MISMATCH;
      if (failure instanceof CarrierFile.Limited || LIMITED.equals(failure.getMessage()))
        return LIMITED;
      return DAMAGED;
    }

    /// Compare the written ends against the saved walk. A place takes its first occurrence.
    /// Unresolved edits cannot establish a different range or move the saved geometry.
    private static String rangeNote(Design.Block block, Span span, List<RoadDetail.Station> walk)
        throws InterruptedException {
      try {
        var fields = block.fields();
        int first = endpoint(fields, "from", 0, walk);
        int last = endpoint(fields, "to", walk.size() - 1, walk);
        if (first > last) return " · Range unchecked";
        return first == span.first() && last == span.last() ? "" : " · Range changed";
      } catch (IllegalArgumentException malformed) {
        return " · Range unchecked";
      }
    }

    private static int endpoint(
        Map<String, Design.Value> fields, String key, int fallback, List<RoadDetail.Station> walk)
        throws InterruptedException {
      var place = fields.get(key + "_at");
      if (place == null) {
        int index = Integer.parseInt(Design.scalar(fields, key, Integer.toString(fallback)));
        if (index < 0 || index >= walk.size()) throw new IllegalArgumentException();
        return index;
      }
      if (fields.containsKey(key)) throw new IllegalArgumentException();
      var point = RoadLine.point(place);
      for (int index = 0; index < walk.size(); index++) {
        if (Thread.interrupted()) throw new InterruptedException();
        var at = walk.get(index);
        if (at.x() == point.x() && at.y() == point.y() && at.z() == point.z()) return index;
      }
      throw new IllegalArgumentException();
    }

    /// A mixture of host digests cannot describe a single saved road. Withhold all measurements in
    /// that case. A water band is one group, even where the road changes support within it.
    private void measurements(@Nullable Integer requested) {
      if (candidates.stream().map(c -> c.span().carries()).distinct().count() > 1) {
        candidates.clear();
        problems.add("Mismatched carries inputs");
        return;
      }
      candidates.sort(Comparator.comparingInt(c -> c.span().first()));
      for (var candidate : candidates) {
        String name = candidate.name() + candidate.rangeNote();
        for (var crossing : candidate.span().roads()) {
          if (roads.size() == MAX_BANDS) {
            problems.add("Road bands limited");
            break;
          }
          roads.add(new Crossing(name, crossing.name(), crossing.band()));
        }
        for (var band : candidate.span().water()) {
          if (water.size() == MAX_BANDS) {
            problems.add("Water bands limited");
            return;
          }
          water.add(new Measurement(name, band, requested == null ? band.asked() : requested));
        }
      }
    }
  }

  /// On a lower road, consult only carriers of upper roads that actually touch its columns. Share
  /// the read budget across all these peers and keep their host checks independent.
  static boolean peers(
      SiteFiles files,
      RoadTypes types,
      RoadColumns own,
      Map<Long, List<RoadNetwork.Face>> plans,
      Map<String, RoadDetail> carried,
      Map<String, List<Crossing>> bands)
      throws InterruptedException {
    if (carried.isEmpty()) return false;
    var upper = new LinkedHashSet<String>();
    int remaining = 65_536;
    for (var column : own.columns().values()) {
      if (Thread.interrupted()) throw new InterruptedException();
      for (var peer : plans.getOrDefault(column.key(), List.of())) {
        if (--remaining < 0) return true;
        if (!peer.column().built() || !carried.containsKey(peer.road())) continue;
        boolean winner = !column.built() && peer.road().equals(column.winner());
        if (winner || peer.column().base() > column.base() + 1) upper.add(peer.road());
      }
    }
    var evidence = new Evidence();
    for (var name : upper) {
      evidence.candidates.clear();
      evidence.roads.clear();
      evidence.water.clear();
      evidence.collect(files, types, name, Objects.requireNonNull(carried.get(name)));
      bands.put(name, List.copyOf(evidence.roads));
    }
    return !evidence.problems.isEmpty();
  }

  static RoadCoverage read(
      SiteFiles files, RoadTypes types, String road, RoadDetail detail, List<Stretch> stretches)
      throws InterruptedException {
    var evidence = new Evidence();
    if (stretches.stream().anyMatch(s -> s.start().support() != 0)
        || !types.carriers(road).isEmpty()) {
      evidence.collect(files, types, road, detail);
    }
    return split(stretches, evidence);
  }

  /// Legacy station names still take precedence. Without a catalog, leave coverage open.
  static RoadCoverage unchecked(List<Stretch> stretches) throws InterruptedException {
    var evidence = new Evidence();
    evidence.problems.add(UNCHECKED);
    return split(stretches, evidence);
  }

  private static RoadCoverage split(List<Stretch> stretches, Evidence evidence)
      throws InterruptedException {
    var runs = new ArrayList<Run>();
    var boundaries = new TreeSet<Integer>();
    for (var candidate : evidence.candidates) {
      boundaries.add(candidate.span().first());
      boundaries.add(candidate.span().last() + 1);
    }
    for (var stretch : stretches) {
      if (Thread.interrupted()) throw new InterruptedException();
      if (stretch.start().support() == 0) continue;
      if (stretch.surrendered()) {
        runs.add(new Run(stretch.first(), stretch.last(), "No columns held", false, true));
        continue;
      }
      int first = stretch.first();
      int last = stretch.last();
      for (int next : boundaries.subSet(first, false, last, true)) {
        runs.add(run(stretch, first, next - 1, evidence));
        first = next;
      }
      runs.add(run(stretch, first, last, evidence));
    }
    String note = evidence.candidates.isEmpty() ? "" : BINDING;
    if (!evidence.problems.isEmpty()) {
      String problem = evidence.problems.getFirst();
      if (evidence.problems.size() > 1) problem += " · More unknown";
      note = note.isEmpty() ? problem : note + " · " + problem;
    }
    return new RoadCoverage(
        List.copyOf(runs), List.copyOf(evidence.water), List.copyOf(evidence.roads), note);
  }

  private static Run run(Stretch stretch, int first, int last, Evidence evidence) {
    var station = stretch.start();
    boolean tunnel = station.support() == 3;
    String type = tunnel ? "Tunnel" : "Bridge";
    if (!station.carrier().isEmpty()) {
      return new Run(first, last, type + " · " + station.carrier(), true, false);
    }
    Candidate match = null;
    for (var candidate : evidence.candidates) {
      if (first < candidate.span().first() || first > candidate.span().last()) continue;
      if (match != null) return new Run(first, last, type + " · " + AMBIGUOUS, false, false);
      match = candidate;
    }
    if (match != null && match.tunnel() == tunnel) {
      String label = type + " · Saved " + match.name() + match.rangeNote();
      return new Run(first, last, label, true, false);
    }
    String reason = evidence.problems.isEmpty() ? "Uncarried" : evidence.problems.getFirst();
    if (match != null) reason = "Mismatched carrier kind";
    return new Run(first, last, type + " needed · " + reason, false, false);
  }
}
