package roadways.studio;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;
import roadways.studio.RoadColumns.Column;

/// One bounded saved column index per effective design. Studio supplies currency only for the
/// selection. Refresh that member on every read and treat all other details as unverified.
final class RoadNetwork {
  private static final int MAX_FILES = 256;
  private static final int MAX_BYTES = 32 * 1024 * 1024;
  private static final int MAX_COLUMNS = 262_144;
  private final Map<Long, List<Face>> plans = new HashMap<>();
  private final Map<String, RoadDetail> carried = new HashMap<>();
  private final Map<String, RoadColumns> members = new HashMap<>();
  private final Set<String> listed = new HashSet<>();
  private final Set<String> observed = new HashSet<>();
  private boolean dataDirectory;
  private boolean scanned;
  private boolean incomplete;
  private int size;

  record Face(String road, int clearance, Column column, boolean stale) {}

  void observe(List<String> paths) {
    for (String path : paths) {
      if (path.equals("data") || path.equals("data/solved")) dataDirectory = true;
      if (path.startsWith("data/solved/") && path.endsWith(".detail")) listed.add(path);
    }
  }

  /// An unreadable meeting table must not lose the selected road's checked station drawing.
  synchronized RoadMeetings read(
      SiteFiles files,
      RoadTypes types,
      String name,
      RoadDetail detail,
      @Nullable RoadColumns own,
      RoadCoverage coverage,
      SolveState state)
      throws InterruptedException {
    remove(name);
    if (own == null) return RoadMeetings.unknown("Saved columns unavailable");
    if (!scanned) scan(files, types, name);
    if (types.ambiguous(name)) return RoadMeetings.unknown("Ambiguous road");
    var bands = new LinkedHashMap<String, List<RoadCoverage.Crossing>>();
    bands.put(name, coverage.roads());
    boolean limited = RoadCoverage.peers(files, types, own, plans, carried, bands);
    var result =
        RoadMeetings.find(
            own,
            plans,
            incomplete || limited,
            state == SolveState.STALE,
            types.roadClearance(),
            bands);
    if (size + own.columns().size() <= MAX_COLUMNS) {
      add(own, state == SolveState.STALE);
      if (!types.carriers(name).isEmpty()) carried.put(name, detail);
    } else incomplete = true;
    return result;
  }

  /// The root listing already covers nested paths in the testkit. The host lists immediate
  /// children, so follow its data directory once and read only named, listed road details.
  private void scan(SiteFiles files, RoadTypes types, String selected) throws InterruptedException {
    if (dataDirectory) list(files);
    int remaining = MAX_BYTES;
    int count = 0;
    for (var source : types.roads()) {
      if (Thread.interrupted()) throw new InterruptedException();
      String name = source.block().name();
      if (name.equals(selected) || observed.contains(name) || members.containsKey(name)) continue;
      String path = "data/solved/" + name + ".detail";
      if (!readablePeer(types, name, path)) {
        incomplete = true;
        continue;
      }
      if (++count > MAX_FILES || remaining <= 0) {
        incomplete = true;
        break;
      }

      try {
        byte[] bytes = files.readBytes(path, remaining);
        remaining -= bytes.length;
        var detail = RoadDetail.fromFile(bytes, name);
        var peer = RoadColumns.read(name, detail);
        if (size + peer.columns().size() > MAX_COLUMNS) {
          incomplete = true;
          break;
        }
        add(peer, false);
        if (!types.carriers(name).isEmpty()) carried.put(name, detail);
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception damaged) {
        incomplete = true;
      }
    }
    scanned = true;
  }

  /// Read only listed details with an unambiguous, valid road name.
  private boolean readablePeer(RoadTypes types, String name, String path) {
    return listed.contains(path) && !types.ambiguous(name) && name.matches("[a-z][a-z0-9_]{0,254}");
  }

  private void list(SiteFiles files) throws InterruptedException {
    try {
      observe(files.list("data/solved"));
    } catch (InterruptedException cancelled) {
      throw cancelled;
    } catch (Exception unavailable) {
      incomplete = true;
    }
  }

  private void add(RoadColumns road, boolean stale) {
    members.put(road.name(), road);
    size += road.columns().size();
    for (var column : road.columns().values()) {
      var face = new Face(road.name(), road.clearance(), column, stale);
      plans.computeIfAbsent(column.key(), _ -> new ArrayList<>()).add(face);
    }
  }

  synchronized void remove(String name) {
    observed.add(name);
    carried.remove(name);
    var prior = members.remove(name);
    if (prior == null) return;
    size -= prior.columns().size();
    for (var column : prior.columns().values()) {
      var faces = Objects.requireNonNull(plans.get(column.key()));
      faces.removeIf(face -> face.road().equals(name));
      if (faces.isEmpty()) plans.remove(column.key());
    }
  }
}
