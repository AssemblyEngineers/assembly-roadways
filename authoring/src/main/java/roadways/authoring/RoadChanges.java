package roadways.authoring;

import earthworks.authoring.GroundHistory;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import earthworks.authoring.VegetationClearing;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadWriter.Write;

/// The road's full edit, including clears and returns. A clear beyond the deck that belongs to a
/// felled tree has no original to restore. A plant taken by the deck needs both halves recorded.
final class RoadChanges {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private final Problem problem;
  private final RoadHistory history;
  private final RoadHost host;
  private final GroundHistory full;
  private final Map<Position, Write> writes = new TreeMap<>(RoadSolver.ORDER);
  private final Map<Position, BlockState> targets = new TreeMap<>(RoadSolver.ORDER);
  private final Set<Position> clears = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> room = new TreeSet<>(RoadSolver.ORDER);
  private final Set<Position> own;
  private final Set<Position> byPeer = new TreeSet<>(RoadSolver.ORDER);

  RoadChanges(Problem problem, RoadHistory history, RoadHost host) {
    this.problem = problem;
    this.history = history;
    this.host = host;
    full = history.full();
    own = problem.ownBlocks(history.previousPositions());
  }

  /// Plan a single edit, then independently check the exact guard and permission at every cell.
  Map<Position, Write> finish(RoadMeetings meetings, int clearance) {
    RoadDeck deck = meetings == null ? null : meetings.deck();
    targets.putAll(host.paint());
    if (deck != null) {
      findRoom(deck, clearance);
    }

    while (true) {
      clearVegetation(meetings, clearance);
      record(deck);
      if (!expandRoom()) {
        verify();
        return writes;
      }
      history.retrySelection();
      writes.clear();
      clears.clear();
    }
  }

  /// Every attempt finishes its own selection. A larger clearance needs a new one so Earthworks can
  /// account for the additional removals when it decides restorations.
  private void record(RoadDeck deck) {
    GroundHistory selected = history.select(List.copyOf(targets.keySet()));
    for (Position at : clears) {
      selected.noteRemoval(at);
    }
    targets.forEach(selected::write);
    var changes = selected.finish();
    for (var guard : changes.sourceGuards()) {
      Position at = guard.cell();
      boolean clear = targets.get(at).equals(AIR);
      writes.put(
          at,
          new Write(
              clear ? 1 : 0,
              clear ? "clear" : host.role(at),
              guard.predecessor(),
              targets.get(at)));
    }
    if (deck != null && !changes.restorations().isEmpty()) {
      checkLosses(deck, changes.restorations());
    }
    for (var restore : changes.restorations()) {
      var at = restore.cell();
      if (writes.put(at, new Write(2, "restore", restore.predecessor(), restore.original()))
          != null) {
        throw stop(at, "The road would both write and restore " + at + ".");
      }
    }
  }

  /// A built loss needs a handover. Until that is available, a keeper cannot offer a restoration in
  /// the same column as the winning road, even if the other solver has yet to run.
  private void checkLosses(RoadDeck deck, List<GroundHistory.Restoration> restorations) {
    var losses = new HashMap<Position, Name>();
    for (var column : deck.columns()) {
      if (!deck.owns(column)) {
        losses.put(GroundWire.column(column.at()), deck.winner(column));
      }
    }
    for (var restore : restorations) {
      var at = restore.cell();
      var winner = losses.get(GroundWire.column(at));
      if (winner != null) {
        throw stop(
            at,
            "Road "
                + deck.name().text()
                + " holds ground at "
                + at
                + " now won by "
                + winner.text()
                + ". This meeting needs a handover before restoring the ground.");
      }
    }
  }

  /// A road must have room for all its layers and the space above them. A built obstruction in that
  /// space cannot be cut away by an earthwork. The road's own old layer can be retired.
  private void findRoom(RoadDeck deck, int clearance) {
    for (var column : deck.ownedColumns()) {
      Position at = column.at();
      long top = column.top();
      long highest = Math.min(problem.bounds().max().y(), top + clearance);
      for (long y = at.y(); y <= highest; y++) {
        room.add(new Position(at.x(), y, at.z()));
      }
    }
    for (Position at : room) {
      BlockState current = history.captured(at);
      String original = full.originalBlock(at);
      if (!targets.containsKey(at) && !full.fillAllows(current.block()) && !own.contains(at)) {
        throw stop(
            at,
            "Road "
                + problem.element().name().text()
                + " needs clear space at "
                + at
                + ". Move the "
                + current.block()
                + " or the road.");
      }
      if (!targets.containsKey(at)
          && !current.block().equals(original)
          && NaturalGround.vegetation().contains(original)) {
        targets.put(at, AIR);
      }
    }
  }

  /// Earthworks follows connected logs beyond the new room. Its own-block predicate must also
  /// recognize the road being withdrawn, even where that deck is outside the room.
  private void clearVegetation(RoadMeetings meetings, int clearance) {
    if (room.isEmpty()) {
      return;
    }
    var removals = VegetationClearing.plan(problem, room, own::contains);
    byPeer.clear();
    if (meetings != null && !meetings.others().isEmpty() && !removals.isEmpty()) {
      var vegetation = removals.stream().map(VegetationClearing.Clear::cell).toList();
      assignRemovals(meetings, vegetation, clearance);
    }
    for (var clear : removals) {
      if (room.contains(clear.cell()) || !byPeer.contains(clear.cell())) {
        clear(clear);
      }
    }
  }

  /// The winning room has priority. Outside it, a road that clears a tree keeps its own vertical
  /// columns through the crown. Only a peer that actually needs a cell removed can take it. Equal
  /// claims go to the earlier name, including where neither road covers the column.
  private void assignRemovals(RoadMeetings meetings, List<Position> vegetation, int clearance) {
    var rooms = meetings.vegetationRooms(vegetation, clearance);
    Name name = meetings.deck().name();
    var here = rooms.get(name);
    for (var entry : rooms.entrySet()) {
      var peer = entry.getValue();
      if (entry.getKey().equals(name) || peer.triggers().isEmpty()) {
        continue;
      }
      boolean earlier = entry.getKey().text().compareTo(name.text()) < 0;
      byPeer.addAll(peer.triggers());
      for (var clear : VegetationClearing.plan(problem, peer.triggers(), own::contains)) {
        var at = clear.cell();
        boolean ours = here != null && here.owns(at);
        boolean theirs = peer.owns(at);
        if (theirs != ours ? theirs : earlier) {
          byPeer.add(at);
        }
      }
    }
  }

  /// Include every restoration in the simultaneous edit, including on removal. Only the road's new
  /// deck may wait for fill. A restoration must stand on the resulting ground.
  private boolean expandRoom() {
    var gone = new ArrayList<Position>();
    var replacements = new TreeMap<Position, BlockState>(RoadSolver.ORDER);
    writes.forEach((at, write) -> {
      if (write.target().equals(AIR)) {
        gone.add(at);
      } else {
        replacements.put(at, write.target());
      }
    });

    boolean expanded = false;
    for (Position at : problem.stranded(gone, replacements)) {
      if (targets.containsKey(at) || byPeer.contains(at)) {
        continue;
      }
      if (replacements.containsKey(at)) {
        throw stop(
            at,
            "The restoration of "
                + replacements.get(at).block()
                + " would be unsupported at "
                + at
                + ".");
      }
      String block = history.captured(at).block();
      if (!VanillaTraits.foliage().contains(block) || !room.add(at)) {
        throw stop(at, "The road would leave " + block + " unsupported at " + at + ".");
      }
      expanded = true;
    }
    return expanded;
  }

  /// Covering the upper half cannot take the lower half of a plant out of a formation pin.
  private void clear(VegetationClearing.Clear clear) {
    Position at = clear.cell();
    if (targets.containsKey(at)) {
      return;
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    var above = new Position(at.x(), at.y() + 1, at.z());
    String half = clear.predecessor().property("half", "");
    if (half.equals("lower") && targets.containsKey(above)) {
      throw stop(
          at,
          "The road covers only the top of "
              + clear.predecessor().block()
              + " at "
              + above
              + ". Raise or lower the line.");
    }
    if (half.equals("upper") && targets.containsKey(below)) {
      targets.put(at, AIR);
      return;
    }
    clears.add(at);
    writes.put(at, new Write(1, "clear", clear.predecessor(), AIR));
  }

  /// The full accepted record, never a peer's footprint, authorizes the actual predecessor.
  private void verify() {
    var positions = List.copyOf(writes.keySet());
    var own = problem.ownBlocks(positions);
    var builders = problem.builders(positions);
    var fits = problem.namedBy(new Name("fits"));
    var ground = NaturalGround.read(problem);
    for (var entry : writes.entrySet()) {
      var at = entry.getKey();
      var write = entry.getValue();
      full.verifyPermission(at);
      var guard = full.requireGuard(at, write.target());
      if (!guard.predecessor().equals(write.predecessor())) {
        throw stop(at, "The guard for " + at + " differs from the captured block.");
      }
      if (write.predecessor().equals(write.target())) {
        continue;
      }
      var builder = builders.get(at);
      // A fitted earthwork can grade a column that a later road edition crosses. Its ground
      // still needs the same exact predecessor, normal permission and history checks.
      if (builder != null && builder.followsTarget() && fits.contains(builder.element())) {
        var kind = ground.kindOf(write.predecessor());
        if (kind == NaturalGround.Kind.ROCK || kind == NaturalGround.Kind.SOIL) {
          continue;
        }
      }
      if (builder != null) {
        throw stop(
            at,
            "The road would replace "
                + write.predecessor().block()
                + " at "
                + at
                + ", built by "
                + builder.element().text()
                + ".");
      }
      if (!own.contains(at) && !full.fillAllows(write.predecessor().block())) {
        throw stop(
            at,
            "The road cannot replace "
                + write.predecessor().block()
                + " at "
                + at
                + " without evidence that it built it.");
      }
    }
  }

  private Refusal stop(Position at, String reason) {
    return new Refusal(new StopSubject(problem.element().name(), new Name("line")), at, reason);
  }
}
