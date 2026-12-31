package roadways.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.extension.api.Name;

/// The Roadways entry the isolated authoring worker loads.
public final class Library implements Authoring {
  @Override
  public void register(AuthoringRegistry registry) {
    var kind = new Name("road");
    registry.solver(new SolverDeclaration(kind, List.of(kind), new RoadSolver()));
    var junction = new Name("junction");
    registry.solver(new SolverDeclaration(junction, List.of(junction), new JunctionSolver()));
    var route = new Name("route");
    registry.solver(new SolverDeclaration(route, List.of(route), new RouteSolver()));
    var interchange = new Name("interchange");
    registry.solver(
        new SolverDeclaration(interchange, List.of(interchange), new InterchangeSolver()));
    registry.tool(RoadTool.declaration());
    registry.tool(RouteTool.declaration());
    registry.survey(StreetGrid.declaration());
  }
}
