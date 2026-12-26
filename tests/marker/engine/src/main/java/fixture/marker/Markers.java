package fixture.marker;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Role;
import org.assemblyengine.extension.api.RoleDeclaration;
import org.assemblyengine.extension.api.Scope;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Box;

/// Registers the fixture's two-point marker and its solved survey.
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
      if (survey.remaining() < 2 || survey.get(0) != 1 || marker.positions(POINTS).size() != 2) {
        throw new LoweringRefusal("stale_solution");
      }

      var at = marker.positions(POINTS).get(0);
      return List.of(new Form.Solid(new Box(at, at), Part.of(role, "marker", Stone.block())));
    }
  }
}
