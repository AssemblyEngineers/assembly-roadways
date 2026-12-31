package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.IntegerValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// The plan depends on its inputs. Its proposed roads depend on the plan.
class InterchangeDeclarationTest {
  @Test
  void onlyTheMainRoadsAndTypesAreRead() {
    var interchange = Interchange.declaration();

    assertFalse(interchange.dataOnly());
    assertTrue(interchange.requiresEmptyForms());
    assertEquals(
        List.of("roads", "at", "type", "ramp", "width", "loop_radius", "requests", "solved"),
        interchange.members().stream().map(member -> member.name().text()).toList());
    assertEquals(Member.elements(new Name("roads")), interchange.members().getFirst());
    assertEquals(Member.integers(new Name("at")), interchange.members().get(1));
    assertEquals(new Member(new Name("type"), Member.Type.ELEMENT), interchange.members().get(2));
    assertEquals(new Member(new Name("ramp"), Member.Type.ELEMENT), interchange.members().get(3));
    assertEquals(
        List.of(
            new Read.OfDigest(new Name("roads")),
            new Read.OfDigest(new Name("type")),
            new Read.OfDigest(new Name("ramp"))),
        interchange.reads());
    assertEquals(
        Member.optional(new Name("width"), Member.Type.INTEGER), interchange.members().get(4));
    assertEquals(
        new IntegerValue(7),
        interchange.presentation().members().get(4).facts().defaultValue().orElseThrow());
    assertEquals(
        Member.optional(new Name("loop_radius"), Member.Type.INTEGER),
        interchange.members().get(5));
    assertEquals(Member.solvedDataFile(new Name("solved")), interchange.members().getLast());
    assertTrue(interchange.features().isEmpty());
  }

  @Test
  void aRequestedRoadNeedNotExistAndDoesNotCreateAReverseDependency() {
    var requests = Interchange.declaration().members().get(6);

    assertEquals(
        Member.optional(
            Member.records(
                new Name("requests"),
                Member.definesName(new Name("move"), new Name("move")),
                Member.definesName(new Name("road"), new Name("road")))),
        requests);
  }

  @Test
  void turnsHaveStableLocalNamesAndTwoDirectedEnds() {
    var type = InterchangeType.declaration();

    assertTrue(type.dataOnly());
    assertEquals(
        List.of(
            Member.records(
                new Name("moves"),
                Member.definesName(new Name("name"), new Name("move")),
                Member.choice(new Name("from"), "first", "second"),
                Member.choice(new Name("depart"), "forward", "backward"),
                Member.choice(new Name("to"), "first", "second"),
                Member.choice(new Name("arrive"), "forward", "backward", "near"),
                Member.choice(new Name("form"), "direct", "loop", "over"),
                Member.optional(new Name("loop_radius"), Member.Type.INTEGER),
                Member.optional(Member.choice(new Name("meeting"), "auto", "junction")),
                new Member(new Name("level"), Member.Type.INTEGER))),
        type.members());
    var level = type.presentation().members().getFirst().fields().getLast().facts();
    assertTrue(level.minimum().isEmpty());
    assertTrue(level.maximum().isEmpty());
  }

  @Test
  void anUnsolvedInterchangeRefusesToPlan() {
    var refusal =
        assertThrows(LoweringRefusal.class, () -> Interchange.declaration().lowerer().lower(null));

    assertTrue(refusal.getMessage().contains("need a solution"));
  }
}
