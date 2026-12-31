package roadways.studio;

import java.io.FileNotFoundException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// Combine accepted history with the effective design. A proposal records an offer, never a promise
/// that its road still exists or still follows this turn.
record InterchangeSelection(
    String name,
    String file,
    String text,
    @Nullable SolveState state,
    @Nullable String fingerprint,
    @Nullable InterchangePlan plan,
    List<Turn> turns,
    boolean firstReference)
    implements SolveTarget {
  record Turn(String name, boolean active, InterchangePlan.@Nullable Line line, List<Ramp> ramps) {}

  record Ramp(String name, String status, @Nullable String grade) {}

  @Override
  public String kind() {
    return "interchange";
  }

  static @Nullable InterchangeSelection read(
      SiteFiles files, Workspace.Element element, RoadTypes types) throws Exception {
    String file = element.file().orElseThrow();
    String text = files.readDesignText(file);
    for (var block : Design.blocks(text)) {
      if (block.name().equals(element.id()) && block.kind().equals("interchange")) {
        return read(files, block, types, element.solved().get("solved"), file, text);
      }
    }
    return null;
  }

  private static InterchangeSelection read(
      SiteFiles files,
      Design.Block block,
      RoadTypes types,
      @Nullable SolveState state,
      String file,
      String text)
      throws Exception {
    String name = block.name();
    InterchangePlan plan = null;
    String fingerprint = null;
    if (state == SolveState.CURRENT || state == SolveState.STALE) {
      try {
        var bytes = files.readBytes("data/solved/" + name + ".solved", RoadDetail.MAX_FILE);
        plan = InterchangePlan.fromFile(bytes, name);
        fingerprint = RoadSelection.fingerprint(bytes);
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception unreadable) {
        state = SolveState.INVALID;
      }
    }
    var type = type(block, types);
    if (state == SolveState.CURRENT && !matches(block, type, plan)) state = SolveState.STALE;
    var turns = turns(files, name, type, plan, types);
    boolean firstReference =
        state == SolveState.ABSENT || state == null && missingPlan(files, name);
    return new InterchangeSelection(
        name, file, text, state, fingerprint, plan, turns, firstReference);
  }

  /// Studio can still be waiting for the member state. A missing file permits a reference for this
  /// comparison only. Keep the engine state unknown for saved history and reports.
  private static boolean missingPlan(SiteFiles files, String name) throws InterruptedException {
    try {
      files.readBytes("data/solved/" + name + ".solved", 0);
      return false;
    } catch (NoSuchFileException | FileNotFoundException missing) {
      return true;
    } catch (InterruptedException cancelled) {
      throw cancelled;
    } catch (Exception unavailable) {
      return false;
    }
  }

  /// A selection may arrive while Studio still has the result of a previous design check.
  private static boolean matches(
      Design.Block block, @Nullable InterchangeType type, @Nullable InterchangePlan plan) {
    if (type == null || plan == null || !plan.pattern().equals(type.name())) return false;
    var current = type.moves().stream().map(InterchangeType.Move::name).sorted().toList();
    var saved = plan.lines().stream().map(InterchangePlan.Line::name).toList();
    if (!current.equals(saved)) return false;

    try {
      var fields = block.fields();
      var roads =
          Objects.requireNonNull(fields.get("roads")).items().stream()
              .map(Design.Value::scalar)
              .toList();
      int width = Integer.parseInt(Design.scalar(fields, "width", "7"));
      return plan.ramp().equals(Design.scalar(fields, "ramp", ""))
          && plan.roads().equals(roads)
          && plan.lines().stream().allMatch(line -> line.width() == width);
    } catch (IllegalArgumentException | NullPointerException invalid) {
      return false;
    }
  }

  private static @Nullable InterchangeType type(Design.Block block, RoadTypes types) {
    try {
      return types.interchange(Design.scalar(block.fields(), "type", ""));
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  /// Preserve design order, then the order of retired lines and older proposals. A manually
  /// attached road may share a turn with an earlier deleted road.
  private static List<Turn> turns(
      SiteFiles files,
      String owner,
      @Nullable InterchangeType type,
      @Nullable InterchangePlan plan,
      RoadTypes types)
      throws Exception {
    var active = new ArrayList<String>();
    if (type != null) {
      for (var move : type.moves()) active.add(move.name());
    }
    var lines = new LinkedHashMap<String, InterchangePlan.Line>();
    var history = new LinkedHashMap<String, List<String>>();
    for (var name : active) history.put(name, new ArrayList<>());
    if (plan != null) {
      for (var line : plan.lines()) {
        lines.put(line.name(), line);
        history.putIfAbsent(line.name(), new ArrayList<>());
      }
      for (var proposal : plan.history()) {
        history.computeIfAbsent(proposal.turn(), _ -> new ArrayList<>()).add(proposal.road());
      }
    }
    addFollowers(owner, types, history);

    var result = new ArrayList<Turn>();
    for (var entry : history.entrySet()) {
      String turn = entry.getKey();
      var ramps = new ArrayList<Ramp>();
      for (var road : entry.getValue()) {
        ramps.add(ramp(files, owner, turn, road, types, lines.get(turn)));
      }
      result.add(new Turn(turn, active.contains(turn), lines.get(turn), List.copyOf(ramps)));
    }
    return List.copyOf(result);
  }

  private static void addFollowers(
      String owner, RoadTypes types, Map<String, List<String>> history) {
    for (var source : types.roads()) {
      if (types.ambiguous(source.block().name())) continue;
      try {
        var fields = source.block().fields();
        if (!Design.scalar(fields, "follows", "").equals(owner)) continue;
        String turn = Design.scalar(fields, "move", "");
        if (turn.isEmpty()) continue;
        var ramps = history.computeIfAbsent(turn, _ -> new ArrayList<>());
        if (!ramps.contains(source.block().name())) ramps.add(source.block().name());
      } catch (IllegalArgumentException malformed) {
        // A damaged road cannot establish a new attachment.
      }
    }
  }

  private static Ramp ramp(
      SiteFiles files,
      String owner,
      String turn,
      String road,
      RoadTypes types,
      InterchangePlan.@Nullable Line line)
      throws Exception {
    if (types.ambiguous(road)) return new Ramp(road, "Ambiguous name", null);
    var source = types.element(road);
    if (source == null) return new Ramp(road, types.complete() ? "Deleted" : "Unverified", null);
    if (!source.block().kind().equals("road"))
      return new Ramp(road, "Name now used by another element", null);
    try {
      var fields = source.block().fields();
      String follows = Design.scalar(fields, "follows", "");
      if (Design.scalar(fields, "remove", "no").equals("yes"))
        return new Ramp(road, "Marked for removal", null);
      boolean sameTurn = Design.scalar(fields, "move", "").equals(turn);
      if (follows.isEmpty()) {
        return new Ramp(road, sameTurn ? "Detached" : "Unverified", null);
      }
      if (!follows.equals(owner) || !sameTurn) {
        return new Ramp(road, "Follows another line", null);
      }
      return new Ramp(road, "Follows this turn", grade(files, road, fields, line));
    } catch (IllegalArgumentException malformed) {
      return new Ramp(road, "Check the road design", null);
    }
  }

  /// With no follower currency in the selection API, identify the measurement as saved. Use it only
  /// for the identical written line with the same endpoints and matching corner count.
  static @Nullable String grade(
      SiteFiles files,
      String road,
      Map<String, Design.Value> fields,
      InterchangePlan.@Nullable Line line)
      throws Exception {
    if (line == null || !matches(fields, line)) return null;
    try {
      var bytes = files.readBytes("data/solved/" + road + ".detail", RoadDetail.MAX_FILE);
      var detail = RoadDetail.fromFile(bytes, road);
      if (detail.cornerStations().size() != line.corners().size()) return null;
      for (int i = 0; i < line.corners().size(); i++) {
        var point = line.corners().get(i);
        var station = detail.stations().get(detail.cornerStations().get(i));
        if (station.y() != point.y()) return null;
        if (i > 0 && i < line.corners().size() - 1 && line.radii().get(i - 1) > 0) continue;
        if (station.x() != point.x() || station.z() != point.z()) return null;
      }
      return RoadMeasurements.of(fields, detail).map(RoadMeasurements::grade).orElse(null);
    } catch (InterruptedException cancelled) {
      throw cancelled;
    } catch (Exception missing) {
      return null;
    }
  }

  private static boolean matches(Map<String, Design.Value> fields, InterchangePlan.Line line) {
    var corners = fields.get("line");
    var radii = fields.get("radius");
    if (corners == null || corners.items().size() != line.corners().size()) return false;
    for (int i = 0; i < line.corners().size(); i++) {
      var point = line.corners().get(i);
      var axes = corners.items().get(i).items();
      if (axes.size() != 3
          || Integer.parseInt(axes.get(0).scalar()) != point.x()
          || Integer.parseInt(axes.get(1).scalar()) != point.y()
          || Integer.parseInt(axes.get(2).scalar()) != point.z()) return false;
    }
    if (radii == null) return line.radii().stream().allMatch(radius -> radius == 0);
    return radii.items().stream()
        .map(item -> Integer.parseInt(item.scalar()))
        .toList()
        .equals(line.radii());
  }
}
