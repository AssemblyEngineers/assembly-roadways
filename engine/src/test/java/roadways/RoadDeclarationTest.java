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
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.MemberPresentation.NumberValue;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.read.Read;
import org.junit.jupiter.api.Test;
import urban_infrastructure.Solved;

/// Holds the declarations to the road contract before solvers start reading their members.
class RoadDeclarationTest {
  @Test
  void bothWritersCanTakeOutEveryStandingRoleAndLeaveRestoredGround() {
    var takeOut = RoadForms.takeOut();
    assertEquals(new Name("remove"), takeOut.member());
    assertEquals("yes", takeOut.value());
    assertEquals(
        List.of("roadways:surface", "roadways:edge", "roadways:body"),
        takeOut.roles().stream().map(role -> role.name().text()).toList());
    assertEquals(
        List.of(SpatialClass.SURFACE, SpatialClass.EDGE, SpatialClass.BODY),
        takeOut.roles().stream().map(role -> role.spatialClass()).toList());
    assertEquals(List.of(RoadForms.role(0), RoadForms.role(1), RoadForms.role(3)), takeOut.roles());
    assertEquals(RoadForms.role(1), RoadForms.role(2));

    var remove = Member.optional(Member.choice(takeOut.member(), "no", takeOut.value()));
    for (var kind : List.of(Road.declaration(), Junction.declaration())) {
      assertTrue(kind.members().contains(remove), kind.name().text());
      assertEquals(new ChoiceValue("no"), defaultOf(kind.presentation(), "remove"));
    }
  }

  @Test
  void thePlaceCoversBandHolesArcsAndRaisedClearanceButLeavesFollowedLinesUnknown() {
    var place = Engine.roadPlace();
    assertEquals(List.of(new Name("line")), place.geometry());
    assertEquals(
        List.of(new Name("width"), new Name("radius"), new Name("widen_by")), place.distances());
    assertEquals(List.of(new Name("radius")), place.omittedAsZero());
    assertTrue(place.horizontal() >= 2);
    assertTrue(place.up() >= Solved.MAX_HEIGHT - Solved.MIN_HEIGHT + 64);
    assertTrue(place.down() >= Solved.MAX_HEIGHT - Solved.MIN_HEIGHT);
    assertEquals(
        List.of(
            new Name("type"), new Name("bridge_type"), RoadDetail.BRIDGES, new Name("tunnel_type")),
        place.coveredReferences());
  }

  @Test
  void roadHasTheHostLineAndOnlyExplicitStructureReads() {
    var road = Road.declaration();

    assertFalse(road.dataOnly());
    assertEquals(
        List.of(
            "line",
            "radius",
            "width",
            "widen_by",
            "widen",
            "type",
            "kit",
            "walk_ends",
            "min_radius",
            "max_grade",
            "structures",
            "bridge_type",
            "bridge_kit",
            "bridges",
            "tunnel_type",
            "tunnel_kit",
            "follows",
            "move",
            "remove",
            "solved",
            "formation",
            "detail"),
        road.members().stream().map(m -> m.name().text()).toList());
    assertEquals(new Member(new Name("line"), Member.Type.POSITIONS), road.members().getFirst());
    assertEquals(Member.optional(new Name("radius"), Member.Type.INTEGERS), road.members().get(1));
    assertEquals(new Member(new Name("width"), Member.Type.INTEGER), road.members().get(2));
    assertEquals(
        List.of(
            new Read.OfDigest(new Name("type")),
            new Read.OfDigest(new Name("bridge_type")),
            new Read.OfDigest(new Name("bridges")),
            new Read.OfDigest(new Name("tunnel_type")),
            new Read.OfDigest(new Name("follows"), RoadDetail.SOLVED)),
        road.reads());
    assertEquals(
        Member.optional(Member.elements(new Name("bridges"))),
        member(road.presentation(), "bridges").member());
    for (String name : List.of("bridge_type", "tunnel_type", "follows")) {
      var reference = member(road.presentation(), name);
      assertEquals(Member.optional(new Name(name), Member.Type.ELEMENT), reference.member());
      assertTrue(reference.facts().defaultValue().isEmpty());
    }
    for (String name : List.of("solved", "formation", "detail")) {
      assertEquals(
          Member.solvedDataFile(new Name(name)), member(road.presentation(), name).member());
    }
    assertEquals(
        Member.optional(Member.kitFile(new Name("kit"))),
        member(road.presentation(), "kit").member());
    assertEquals(
        new DataFileValue("roadways:kits/plain.aekit"), defaultOf(road.presentation(), "kit"));
    for (String kit : List.of("bridge_kit", "tunnel_kit")) {
      assertEquals(
          Member.optional(Member.kitFile(new Name(kit))),
          member(road.presentation(), kit).member());
      assertEquals(
          new DataFileValue("urban_infrastructure:kits/plain_stone.aekit"),
          defaultOf(road.presentation(), kit));
    }
    assertTrue(member(road.presentation(), "min_radius").facts().defaultValue().isEmpty());
    assertTrue(member(road.presentation(), "max_grade").facts().defaultValue().isEmpty());
  }

  @Test
  void anUnsolvedRoadCannotSilentlyProduceAnEmptyPlan() {
    var refusal =
        assertThrows(LoweringRefusal.class, () -> Road.declaration().lowerer().lower(null));

    assertEquals("missing_solution", refusal.getMessage());
  }

  @Test
  void stripNamesAreLocalAndMarkingsReferToThem() {
    var type = RoadType.declaration();
    var strips = member(type.presentation(), "strips");
    var lines = member(type.presentation(), "lines");

    assertTrue(type.dataOnly());
    assertEquals(Member.Presence.REQUIRED, strips.member().presence());
    assertEquals(Member.Presence.OPTIONAL, lines.member().presence());
    assertEquals(
        Member.definesName(new Name("name"), new Name("strip")),
        strips.member().fields().getFirst());
    assertEquals(
        Member.refersToName(new Name("on_strip"), new Name("strip")),
        lines.member().fields().getFirst());
    assertEquals(
        Member.openName(new Name("paint"), new Name("role")), strips.member().fields().getLast());
    assertEquals(List.of("drive", "edge", "walk"), strips.member().fields().get(1).choices());
    assertEquals(
        Member.optional(Member.choice(new Name("opens_walk"), "no", "yes")),
        strips.member().fields().get(2));
    assertEquals(
        Member.optional(Member.choice(new Name("fixtures"), "no", "yes")),
        strips.member().fields().get(3));
    assertEquals(
        new ChoiceValue("no"), strips.fields().get(3).facts().defaultValue().orElseThrow());
    assertEquals(new NumberValue(new Rational(1, 6)), defaultOf(type.presentation(), "max_grade"));
    assertEquals(new IntegerValue(0), defaultOf(type.presentation(), "min_radius"));
    assertEquals(new ChoiceValue("no"), defaultOf(type.presentation(), "tunnel_railings"));
    assertEquals(
        Member.optional(Member.choice(new Name("merge_only"), "no", "yes")),
        member(type.presentation(), "merge_only").member());
    assertEquals(new ChoiceValue("no"), defaultOf(type.presentation(), "merge_only"));
    assertEquals(new IntegerValue(0), defaultOf(type.presentation(), "standing_rail_limit"));
    assertEquals(new IntegerValue(1), lines.fields().get(3).facts().defaultValue().orElseThrow());
    assertEquals(new IntegerValue(0), lines.fields().get(4).facts().defaultValue().orElseThrow());
  }

  @Test
  void siteDefaultsMatchTheGroundAndTrafficRules() {
    var settings = Engine.settings();

    assertEquals(new Name("roadways"), settings.group());
    assertEquals(new ChoiceValue("right"), defaultOf(settings.presentation(), "drive_on"));
    assertEquals(new IntegerValue(6), defaultOf(settings.presentation(), "max_fill"));
    assertEquals(new IntegerValue(8), defaultOf(settings.presentation(), "max_cut"));
  }

  @Test
  void everyInspectorEntryHasALabelAndGroupAndEveryMeasurementHasAUnit() {
    for (Kind kind :
        List.of(
            Road.declaration().presentation(),
            RoadType.declaration().presentation(),
            Junction.declaration().presentation(),
            JunctionType.declaration().presentation(),
            Engine.settings().presentation())) {
      for (Declaration declaration : kind.members()) {
        checkPresentation(kind, declaration);
        for (Declaration field : declaration.fields()) {
          checkPresentation(kind, field);
        }
      }
    }
  }

  /// Record fields have their own labels and units within the enclosing kind's groups.
  private static void checkPresentation(Kind kind, Declaration declaration) {
    var facts = declaration.facts();
    var name = declaration.member().name().text();
    assertFalse(facts.label().orElseThrow().isBlank(), name);
    assertTrue(
        kind.groups().stream().anyMatch(g -> g.id().equals(facts.group().orElseThrow())), name);
    var type = declaration.member().type();
    boolean measured =
        type == Member.Type.INTEGER || type == Member.Type.INTEGERS || type == Member.Type.NUMBER;
    assertEquals(measured && !name.equals("rank"), facts.unit().isPresent(), name);
  }

  private static Declaration member(Kind kind, String name) {
    return kind.members().stream()
        .filter(d -> d.member().name().text().equals(name))
        .findFirst()
        .orElseThrow();
  }

  private static Object defaultOf(Kind kind, String name) {
    return member(kind, name).facts().defaultValue().orElseThrow();
  }
}
