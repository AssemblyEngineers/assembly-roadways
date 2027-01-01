package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.ChoiceValue;
import org.assemblyengine.extension.api.MemberPresentation.DataFileValue;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.IntegerValue;
import org.assemblyengine.extension.api.MemberPresentation.NumberValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;

/// Keep the junction design shape and its dependencies usable by the solver and lowerer.
class JunctionDeclarationTest {
  @Test
  void aMeetingReadsEachRoadAndItsTypeAndHasAStandingFormation() {
    var junction = Junction.declaration();

    assertFalse(junction.dataOnly());
    assertEquals(
        List.of("roads", "at", "type", "kit", "remove", "solved", "formation"),
        junction.members().stream().map(member -> member.name().text()).toList());
    assertEquals(Member.elements(new Name("roads")), junction.members().getFirst());
    assertEquals(Member.integers(new Name("at")), junction.members().get(1));
    assertEquals(new Member(new Name("type"), Member.Type.ELEMENT), junction.members().get(2));
    assertEquals(
        List.of(new Read.OfDigest(new Name("roads")), new Read.OfDigest(new Name("type"))),
        junction.reads());
    assertEquals(Member.optional(Member.kitFile(new Name("kit"))), junction.members().get(3));
    assertEquals(
        new DataFileValue("roadways:kits/plain.aekit"),
        junction.presentation().members().get(3).facts().defaultValue().orElseThrow());
    assertEquals(
        Member.optional(Member.choice(new Name("remove"), "no", "yes")), junction.members().get(4));
    assertEquals(
        new ChoiceValue("no"),
        junction.presentation().members().get(4).facts().defaultValue().orElseThrow());
    assertEquals(Member.solvedDataFile(new Name("solved")), junction.members().get(5));
    assertEquals(Member.solvedDataFile(new Name("formation")), junction.members().get(6));
  }

  @Test
  void anUnsolvedJunctionRefusesToPlan() {
    var refusal =
        assertThrows(LoweringRefusal.class, () -> Junction.declaration().lowerer().lower(null));

    assertEquals("missing_solution", refusal.getMessage());
  }

  @Test
  void marksHaveLocalNamesAndPartsReferToTheKit() {
    var type = JunctionType.declaration();
    var members = type.presentation().members();

    assertTrue(type.dataOnly());
    assertEquals(
        List.of("corner", "marks", "parts", "ring", "island"),
        type.members().stream().map(member -> member.name().text()).toList());
    assertEquals(new IntegerValue(0), members.getFirst().facts().defaultValue().orElseThrow());
    for (var list : members.subList(1, members.size())) {
      assertEquals(Member.Type.RECORDS, list.member().type());
      assertEquals(Member.Presence.OPTIONAL, list.member().presence());
    }

    var marks = members.get(1);
    assertEquals(
        Member.definesName(new Name("name"), new Name("mark")), field(marks, "name").member());
    assertEquals(List.of("all", "entering"), field(marks, "lanes").member().choices());
    assertEquals(
        new ChoiceValue("all"), field(marks, "lanes").facts().defaultValue().orElseThrow());
    assertEquals(new IntegerValue(1), field(marks, "on").facts().defaultValue().orElseThrow());
    assertEquals(new IntegerValue(0), field(marks, "off").facts().defaultValue().orElseThrow());
    assertEquals(
        new NumberValue(new Rational(0, 1)),
        field(marks, "up").facts().defaultValue().orElseThrow());
    assertEquals(
        Member.openName(new Name("paint"), new Name("role")), field(marks, "paint").member());

    var parts = members.get(2);
    assertEquals(
        Member.openName(new Name("part"), new Name("part")), field(parts, "part").member());
    assertEquals(
        new ChoiceValue("near"), field(parts, "side").facts().defaultValue().orElseThrow());
    assertEquals(List.of("near", "far", "both"), field(parts, "side").member().choices());
  }

  @Test
  void aRingCanSurroundAPlazaWithACenterPart() {
    var members = JunctionType.declaration().presentation().members();
    var ring = members.get(3);
    var island = members.get(4);

    assertEquals(List.of("round", "square"), field(ring, "shape").member().choices());
    assertEquals(
        new ChoiceValue("round"), field(ring, "shape").facts().defaultValue().orElseThrow());
    assertEquals(new IntegerValue(1), field(ring, "lanes").facts().defaultValue().orElseThrow());
    assertEquals(new IntegerValue(0), field(ring, "splitter").facts().defaultValue().orElseThrow());
    assertEquals(Member.Presence.REQUIRED, field(ring, "width").member().presence());
    assertEquals(Member.Presence.OPTIONAL, field(island, "width").member().presence());
    assertEquals(
        Member.optional(Member.openName(new Name("part"), new Name("part"))),
        field(island, "part").member());
  }

  private static Declaration field(Declaration list, String name) {
    return list.fields().stream()
        .filter(field -> field.member().name().text().equals(name))
        .findFirst()
        .orElseThrow();
  }
}
