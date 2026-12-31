package fixture.marker;

import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PartKind;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.lowering.PartLowerer;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Registers the fixture's marker and its solved survey.
public final class Markers implements Component {
  private static final Name POINTS = new Name("points");
  private static final Name SURVEY = new Name("survey");

  @Override
  public void register(Registry registry) {
    var role =
        registry.role(new RoleDeclaration(new Name("stone"), SpatialClass.BODY, Scope.UNSCOPED));
    registry.elementKind(
        new ElementKind(
            new Name("fixture_marker"),
            List.of(new Member(POINTS, Member.Type.POSITIONS), Member.solvedDataFile(SURVEY)),
            List.of(),
            List.of(),
            new Marker(role)));

    var staff =
        registry.role(new RoleDeclaration(new Name("staff"), SpatialClass.FIXTURE, Scope.UNSCOPED));
    registry.partKind(new PartKind(new Name("pennant"), List.of(), new Pennant(staff)));
  }

  /// The road gives the free cell above the strip, so the staff starts at the slot origin.
  private static final class Pennant implements PartLowerer {
    private final Role role;

    Pennant(Role role) {
      this.role = role;
    }

    @Override
    public Map<Position, Part> lower(Element pennant) {
      var stone = new BlockState("minecraft:polished_andesite", Map.of());
      return Map.of(new Position(0, 0, 0), Part.of(role, "staff", stone));
    }
  }

  /// Places a single stone at the first point once the survey has been accepted.
  private static final class Marker implements Lowerer {
    private final Role role;

    Marker(Role role) {
      this.role = role;
    }

    @Override
    public List<Form> lower(Element marker) throws LoweringRefusal {
      ByteBuffer survey;
      try {
        survey = marker.dataFile(SURVEY);
      } catch (IllegalStateException absent) {
        throw new LoweringRefusal("missing_solution");
      }
      var points = marker.positions(POINTS);
      if (survey.remaining() < 2 || survey.get(0) != 1 || points.size() < 2 || points.size() > 3) {
        throw new LoweringRefusal("stale_solution");
      }

      var at = points.get(0);
      var stone = new Form.Solid(new Box(at, at), Part.of(role, "marker", Stone.block()));
      if (points.size() == 2) {
        return List.of(stone);
      }
      var old = points.get(2);
      return List.of(stone, new Form.Clear(new Box(old, old)));
    }
  }
}
