package roadways.authoring;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.Lowering;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Key;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.Place;
import org.assemblyengine.extension.api.lowering.Slot;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadForms;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.HostSlots;
import urban_infrastructure.SolvedCell;
import urban_infrastructure.SolvedLine;
import urban_infrastructure.SolvedSlotPoint;
import urban_infrastructure.StructureRoles;
import urban_infrastructure.authoring.SolvedWriter;

/// The AEUI projection of the road cells. Only AERD gives a restoration or a guarded write to the
/// road itself.
final class RoadHost {
  private final Problem problem;
  private final @Nullable RoadDeck deck;
  private final Map<Position, Part> parts = new LinkedHashMap<>();

  RoadHost(Problem problem, @Nullable RoadDeck deck) {
    this.problem = problem;
    this.deck = deck;
  }

  /// Keep the exact parts for the host projection after the common placement has been checked.
  RoadPlacement placement(RoadMeetings meetings, RoadGround ground) {
    if (deck == null) {
      return new RoadPlacement(List.of(), parts);
    }
    var type = problem.named(problem.element().element(new Name("type")));
    List<RoadSurface.Cell> painted = RoadSurface.paint(problem.element(), type, deck);
    int index = 0;
    for (var column : Objects.requireNonNull(deck).ownedColumns()) {
      var role = RoadForms.role(column.strip().use().ordinal());
      long size = 1 + column.strip().up() + (column.step().isPresent() ? 1 : 0);
      for (long i = 0; i < size; i++) {
        var cell = painted.get(index++);
        parts.put(cell.at(), Part.of(role, cell.role().text(), cell.block()));
      }
    }

    parts.putAll(RoadRailings.paint(problem, type, meetings, ground));
    var peaks = new LinkedHashMap<Position, Long>();
    for (var column : ground.standing(deck)) {
      var base = column.at();
      var above = new Position(base.x(), column.top() + 1, base.z());
      if (parts.containsKey(above)) {
        peaks.put(base, above.y());
      }
    }
    return new RoadPlacement(deck.ownedColumns(), parts, Map.of(), peaks, List.of());
  }

  /// Keep declarations apart from the sweep. An unfollowed sweep slot would give the Engine a point
  /// at every station, including a lost strip.
  private @Nullable SolvedLine line(Map<Name, List<SolvedSlotPoint>> places) {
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
    var slots = new ArrayList<Slot>();
    var points = new ArrayList<List<SolvedSlotPoint>>();
    for (var entry : places.entrySet()) {
      slots.add(new Slot(entry.getKey(), 0, 1, 1));
      points.add(entry.getValue());
    }
    var line =
        new SolvedLine(count, 0, count - 1, sweep, slots, points, List.of(), Optional.empty());
    return SolvedWriter.withLanes(line, lanes());
  }

  /// The stepped, raised surface of the final winning strip is the block driven on.
  private LinkedHashSet<Position> lanes() {
    var lanes = new LinkedHashSet<Position>();
    for (var column : Objects.requireNonNull(deck).ownedColumns()) {
      if (column.strip().use() == Use.DRIVE) {
        var at = column.at();
        lanes.add(new Position(at.x(), column.top(), at.z()));
      }
    }
    return lanes;
  }

  /// Read the published file as a fixture would and compare its full projection.
  ByteBuffer encode(
      Element road,
      ByteBuffer formation,
      Map<Position, Write> writes,
      Map<Name, List<SolvedSlotPoint>> slots)
      throws LoweringRefusal {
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
        Part part = Objects.requireNonNull(parts.get(at));
        var role =
            switch (part.role().spatialClass()) {
              case SURFACE -> StructureRoles.SURFACE;
              case BODY -> StructureRoles.BODY;
              default -> StructureRoles.EDGE;
            };
        cells.add(new SolvedCell(at, null, Part.of(role, part.tag(), write.target())));
      }
    }

    var line = line(slots);
    ByteBuffer bytes = SolvedWriter.write(1, RoadForms.inputs(road), formation, line, cells);
    verifyProjection(bytes, line, writes, clears);
    return bytes;
  }

  /// Compare every explicit cell and clear after the Engine resolves the projection.
  private void verifyProjection(
      ByteBuffer bytes,
      @Nullable SolvedLine line,
      Map<Position, Write> writes,
      List<Position> clears)
      throws LoweringRefusal {
    var host = HostSlots.read(bytes.duplicate());
    verifyLine(host, line);
    var lowered = lower(project(host.forms()));
    if (!host.cleared().equals(clears)
        || !lowered.slots().isEmpty()
        || lowered.cells().size() != parts.size()) {
      throw new IllegalArgumentException("The host projection differs from the road.");
    }
    for (var entry : parts.entrySet()) {
      Position at = entry.getKey();
      var cell = lowered.cells().get(at);
      var part = entry.getValue();
      if (cell == null
          || !cell.state().equals(Objects.requireNonNull(writes.get(at)).target())
          || cell.part().isEmpty()
          || !cell.part().get().tag().equals(part.tag())
          || !cell.part().get().role().equals(part.role())) {
        throw new IllegalArgumentException("The host projection differs at " + at + ".");
      }
    }
  }

  /// Compare what a fixture can read, including empty places and the distinction between an empty
  /// lane declaration and a withdrawn road.
  private static void verifyLine(HostSlots host, @Nullable SolvedLine expected) {
    var line = host.line();
    if (expected == null && line == null && host.slots().isEmpty() && host.lanes().isEmpty()) {
      return;
    }
    if (expected == null
        || line == null
        || line.stations() != expected.stations()
        || line.first() != expected.first()
        || line.last() != expected.last()
        || !line.sweep().equals(expected.sweep())
        || !host.slots().equals(expected.slots())
        || !host.lanes().equals(expected.lanes())) {
      throw new IllegalArgumentException("The host line differs from the road.");
    }
    verifyPoints(host, expected);
  }

  /// SolvedSlotPoint has identity equality. Compare all three fields in wire order.
  private static void verifyPoints(HostSlots host, SolvedLine expected) {
    for (int i = 0; i < host.slots().size(); i++) {
      var actual = host.points(i);
      var points = expected.points(i);
      if (actual.size() != points.size()) {
        throw new IllegalArgumentException("The host changed the number of places.");
      }
      for (int j = 0; j < points.size(); j++) {
        var point = points.get(j);
        var saved = actual.get(j);
        if (point.station() != saved.station()
            || !point.at().equals(saved.at())
            || point.facing() != saved.facing()) {
          throw new IllegalArgumentException("The host changed the place at " + point.at() + ".");
        }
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
          int use =
              switch (part.role().spatialClass()) {
                case SURFACE -> 0;
                case BODY -> 3;
                default -> 1;
              };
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
