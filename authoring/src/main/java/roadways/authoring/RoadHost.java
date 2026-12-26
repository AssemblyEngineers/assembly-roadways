package roadways.authoring;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.Lowering;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadForms;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.HostSlots;
import urban_infrastructure.SolvedCell;
import urban_infrastructure.SolvedLine;
import urban_infrastructure.StructureRoles;
import urban_infrastructure.authoring.SolvedWriter;

/// The AEUI projection of the standing cells. Only AERD gives a restoration or a guarded write to
/// the road itself.
final class RoadHost {
  private final Problem problem;
  private final RoadDeck deck;
  private final Map<Position, Part> parts = new LinkedHashMap<>();

  RoadHost(Problem problem, RoadDeck deck) {
    this.problem = problem;
    this.deck = deck;
  }

  /// Resolve all properties through the Engine, including the default waterlogging of a slab.
  Map<Position, BlockState> paint() {
    if (deck == null) {
      return Map.of();
    }
    var type = problem.named(problem.element().element(new Name("type")));
    List<RoadSurface.Cell> painted = RoadSurface.paint(problem.element(), type, deck);
    int index = 0;
    for (var column : deck.ownedColumns()) {
      var role = RoadForms.role(column.strip().use().ordinal());
      long size = 1 + column.strip().up() + (column.step().isPresent() ? 1 : 0);
      for (long i = 0; i < size; i++) {
        var cell = painted.get(index++);
        parts.put(cell.at(), Part.of(role, cell.role().text(), cell.block()));
      }
    }

    if (parts.isEmpty()) {
      return Map.of();
    }
    var lowered = lower(List.of(new Form.Cells(parts)));
    var states = new LinkedHashMap<Position, BlockState>();
    for (var entry : parts.entrySet()) {
      var block = lowered.cells().get(entry.getKey());
      if (block == null
          || block.part().isEmpty()
          || block.state().block().equals("minecraft:air")) {
        throw new IllegalArgumentException(
            "The role " + entry.getValue().tag() + " must lay a block at " + entry.getKey() + ".");
      }
      states.put(entry.getKey(), block.state());
    }
    return states;
  }

  String role(Position at) {
    return parts.get(at).tag();
  }

  /// A named sweep section can supply only real blocks and must reproduce the deck at bends. Until
  /// ASS-455 provides those sections, use an empty key and explicit cells throughout.
  private SolvedLine line() {
    if (deck == null) {
      return null;
    }
    long base = deck.corners().getFirst().y();
    var path = new ArrayList<Anchor>();
    for (Position corner : deck.corners()) {
      path.add(new Anchor.At(new Position(corner.x(), base, corner.z())));
    }
    var sweep =
        new Form.Sweep(
            path,
            deck.radii(),
            Path.Laying.WALKED,
            List.of(),
            List.of(),
            List.of(new Key(new Place.Station(0), List.of())),
            List.of());
    int count = deck.stations().size();
    return new SolvedLine(count, 0, count - 1, sweep, List.of(), List.of());
  }

  /// Read the published file as a fixture would and compare its full projection.
  ByteBuffer encode(ByteBuffer formation, Map<Position, Write> writes) throws LoweringRefusal {
    var cells = new ArrayList<SolvedCell>();
    var clears = new ArrayList<Position>();
    for (var entry : writes.entrySet()) {
      Position at = entry.getKey();
      Write write = entry.getValue();
      // A withdrawal publishes no host cells. A stranded plant is cleared only in AERD.
      if (write.action() == 1 && deck != null) {
        clears.add(at);
        cells.add(new SolvedCell(at, write.predecessor(), null));
      } else if (write.action() == 0) {
        Part part = parts.get(at);
        var role =
            part.role().spatialClass() == SpatialClass.SURFACE
                ? StructureRoles.SURFACE
                : StructureRoles.EDGE;
        cells.add(new SolvedCell(at, null, Part.of(role, part.tag(), write.target())));
      }
    }

    ByteBuffer bytes =
        SolvedWriter.write(1, RoadForms.inputs(problem.element()), formation, line(), cells);
    verifyProjection(bytes, writes, clears);
    return bytes;
  }

  /// Compare every explicit cell and clear after the Engine resolves the projection.
  private void verifyProjection(
      ByteBuffer bytes, Map<Position, Write> writes, List<Position> clears) throws LoweringRefusal {
    var host = HostSlots.read(bytes.duplicate());
    var lowered = lower(project(host.forms()));
    if (!host.cleared().equals(clears)
        || !host.slots().isEmpty()
        || !lowered.slots().isEmpty()
        || lowered.cells().size() != parts.size()) {
      throw new IllegalArgumentException("The host projection differs from the road.");
    }
    for (var entry : parts.entrySet()) {
      Position at = entry.getKey();
      var cell = lowered.cells().get(at);
      var part = entry.getValue();
      if (cell == null
          || !cell.state().equals(writes.get(at).target())
          || cell.part().isEmpty()
          || !cell.part().get().tag().equals(part.tag())
          || !cell.part().get().role().equals(part.role())) {
        throw new IllegalArgumentException("The host projection differs at " + at + ".");
      }
    }
  }

  /// HostSlots assigns Urban Infrastructure's roles. Problem.lower accepts only our own, so
  /// translate just the role name, retaining the spatial class and the exact host content.
  private List<Form> project(List<Form> forms) {
    var result = new ArrayList<Form>();
    for (Form form : forms) {
      if (form instanceof Form.Cells cells) {
        var projected = new LinkedHashMap<Position, Part>();
        for (var entry : cells.parts().entrySet()) {
          Part part = entry.getValue();
          int use = part.role().spatialClass() == SpatialClass.SURFACE ? 0 : 1;
          projected.put(entry.getKey(), Part.of(RoadForms.role(use), part.tag(), part.content()));
        }
        result.add(new Form.Cells(projected));
      } else {
        result.add(form);
      }
    }
    return result;
  }

  private Lowered lower(List<Form> forms) {
    Lowering lowered = problem.lower(forms);
    if (lowered instanceof LoweringRefused refused) {
      throw new IllegalArgumentException(
          "The Engine refused the road's blocks. " + refused.causes());
    }
    return (Lowered) lowered;
  }
}
