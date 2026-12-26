package roadways.authoring;

import earthworks.authoring.GroundHistory;
import earthworks.authoring.NaturalGround;
import earthworks.authoring.VanillaTraits;
import earthworks.authoring.VegetationClearing;
import java.util.ArrayList;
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

  RoadChanges(Problem problem, RoadHistory history, RoadHost host) {
    this.problem = problem;
    this.history = history;
    this.host = host;
    full = history.full();
  }

  /// Plan a single edit, then independently check the exact guard and permission at every cell.
  Map<Position, Write> finish(RoadDeck deck, int clearance) {
    targets.putAll(host.paint());
    if (deck != null) {
      findRoom(deck, clearance);
      clearVegetation();
    }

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
    for (var restore : changes.restorations()) {
      var at = restore.cell();
      if (writes.put(at, new Write(2, "restore", restore.predecessor(), restore.original()))
          != null) {
        throw stop(at, "The road would both write and restore " + at + ".");
      }
    }
    verify();
    return writes;
  }

  /// A road must have room for all its layers and the space above them. A built obstruction in that
  /// space cannot be cut away by an earthwork. The road's own old layer can be retired.
  private void findRoom(RoadDeck deck, int clearance) {
    for (var column : deck.columns()) {
      Position at = column.at();
      long top = column.step().map(Position::y).orElse(at.y() + column.strip().up());
      long highest = Math.min(problem.bounds().max().y(), top + clearance);
      for (long y = at.y(); y <= highest; y++) {
        room.add(new Position(at.x(), y, at.z()));
      }
    }
    var own = problem.ownBlocks(List.copyOf(room));
    for (Position at : room) {
      BlockState current = captured(at);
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

  private BlockState captured(Position at) {
    return problem
        .world()
        .blockState(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
  }

  /// Ask Earthworks for whole trees and plants. Include unsupported foliage until the edit is
  /// stable. The clearance may reach outside the deck, but each clear remains guarded.
  private void clearVegetation() {
    var own = problem.ownBlocks(List.copyOf(room));
    while (true) {
      var removed = VegetationClearing.plan(problem, room, own::contains);
      var gone = new ArrayList<Position>();
      for (var clear : removed) {
        if (!targets.containsKey(clear.cell())) {
          gone.add(clear.cell());
        }
      }
      // A road above the ground can be waiting for an earthwork. Only blocks the road
      // leaves standing need an extra vegetation clear or a stop here.
      var stranded =
          problem.stranded(gone, targets).stream().filter(at -> !targets.containsKey(at)).toList();
      if (stranded.isEmpty()) {
        for (var clear : removed) {
          clear(clear);
        }
        return;
      }
      for (Position at : stranded) {
        String block = captured(at).block();
        if (!VanillaTraits.foliage().contains(block) || !room.add(at)) {
          throw stop(at, "The road would leave " + block + " unsupported at " + at + ".");
        }
      }
    }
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
