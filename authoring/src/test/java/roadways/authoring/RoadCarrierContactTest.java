package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import urban_infrastructure.StructureMembers;

/// Only the builder of the obstruction can explain this road's stop.
final class RoadCarrierContactTest {
  private final Position at = new Position(36, 64, 37);
  private final Name span = new Name("span");
  private final Builder builder = new Builder(span, true);

  @Test
  void onlyTheExactFollowerNamedByCarriesCanExplainTheObstruction() {
    var problem = problem(List.of());
    assertEquals("", RoadFollowers.placementAdvice(problem, at, null));
    assertEquals("", RoadFollowers.placementAdvice(problem, at, new Builder(span, false)));
    var stranger = new Builder(new Name("other"), true);
    assertEquals("", RoadFollowers.placementAdvice(problem, at, stranger));
    assertEquals("", RoadFollowers.clearanceAdvice(problem, at, stranger));
  }

  @Test
  void aProtectedCellSuppressesBothRemedies() {
    var protectedCell = problem(List.of(new Box(at, at)));
    assertEquals("", RoadFollowers.placementAdvice(protectedCell, at, builder));
    assertEquals("", RoadFollowers.clearanceAdvice(protectedCell, at, builder));
    var above = new Position(36, 65, 37);
    var otherCell = problem(List.of(new Box(above, above)));
    assertTrue(
        RoadFollowers.placementAdvice(otherCell, at, builder).contains("If span is a bridge"));
  }

  private Problem problem(List<Box> protections) {
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "element" -> RoadMembers.element("artery", Map.of());
                  case "namedBy" -> {
                    assertEquals(StructureMembers.CARRIES.name(), args[0]);
                    yield List.of(span);
                  }
                  case "protections" -> protections;
                  default -> throw new AssertionError(method);
                });
  }
}
