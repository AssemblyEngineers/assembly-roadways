package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// Only directly named roads and the type can precede a route.
class RouteDeclarationTest {
  @Test
  void declaresTheWrittenRouteAndNoImplicitChoice() {
    var route = Route.declaration();

    assertFalse(route.dataOnly());
    assertTrue(route.requiresEmptyForms());
    assertTrue(route.features().isEmpty());
    assertEquals(
        List.of(
            Member.required(new Name("through"), Member.Type.POSITIONS),
            Member.required(new Name("type"), Member.Type.ELEMENT),
            Member.required(new Name("width"), Member.Type.INTEGER),
            Member.optional(
                Member.records(
                    new Name("avoid"), Member.required(new Name("box"), Member.Type.BOX))),
            Member.optional(new Name("start_road"), Member.Type.ELEMENT),
            Member.optional(new Name("end_road"), Member.Type.ELEMENT),
            Member.optional(Member.choice(new Name("choice"), "follow_ground", "favor_shorter")),
            Member.optional(Member.definesName(new Name("road"), new Name("road"))),
            Member.solvedDataFile(new Name("solved"))),
        route.members());
    assertEquals(
        List.of(
            new Read.OfDigest(new Name("type")),
            new Read.OfDigest(new Name("start_road")),
            new Read.OfDigest(new Name("end_road"))),
        route.reads());
    assertTrue(route.presentation().members().get(6).facts().defaultValue().isEmpty());
  }

  @Test
  void rejectsAnUnsolvedRoute() {
    var route = RoadPlanTest.route(null);

    assertThrows(LoweringRefusal.class, () -> Route.declaration().lowerer().lower(route));
  }
}
