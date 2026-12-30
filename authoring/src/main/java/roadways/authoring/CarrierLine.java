package roadways.authoring;

import earthworks.authoring.Formation;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadForms;
import urban_infrastructure.Bridge;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;
import urban_infrastructure.authoring.Host;
import urban_infrastructure.authoring.StructureLine;
import urban_infrastructure.authoring.Supports;
import urban_infrastructure.authoring.TypeRoles;

/// The members that a carried stretch gives to Infrastructure's line reader.
final class CarrierLine {
  private static final Name CARRIES = StructureMembers.CARRIES.name();
  private static final Name GRADE = StructureMembers.MAX_GRADE.name();

  private CarrierLine() {}

  /// The layout uses only the road's body, surface and edge roles. No layout part takes a fixture.
  static TypeRoles roles() {
    return new TypeRoles(RoadForms.role(3), RoadForms.role(0), RoadForms.role(1), Bridge.FIXTURE);
  }

  /// Reserve the first available name only after the proposal has passed its trial.
  static List<Name> names(Name road, Name kind, int first) {
    String stem = road.text() + "_" + kind.text() + "_" + first;
    var candidates = new ArrayList<Name>();
    candidates.add(new Name(stem));
    for (int i = 2; i <= 1024; i++) {
      candidates.add(new Name(stem + "_" + i));
    }
    return List.copyOf(candidates);
  }

  /// A bridge on a following line takes its ends by station on that line.
  static List<Edit> members(
      Name road,
      Name type,
      StructureLine line,
      Name crosses,
      List<Supports.Below> crossings,
      boolean byStation) {
    var members = new ArrayList<Edit>();
    members.add(Edit.word(CARRIES, road));
    members.add(Edit.word(StructureMembers.TYPE.name(), type));
    if (byStation) {
      members.add(new Edit(StructureMembers.FROM.name(), Integer.toString(line.first())));
      members.add(new Edit(StructureMembers.TO.name(), Integer.toString(line.last())));
    } else {
      members.add(place(StructureMembers.FROM_AT.name(), line.stations().get(line.first())));
      members.add(place(StructureMembers.TO_AT.name(), line.stations().get(line.last())));
    }
    if (!crossings.isEmpty()) {
      members.add(Edit.words(crosses, crossings.stream().map(Supports.Below::name).toList()));
    }
    return members;
  }

  static Edit gradeMember(Rational grade) {
    String value =
        grade.denominator() == 1
            ? Long.toString(grade.numerator())
            : grade.numerator() + "/" + grade.denominator();
    return new Edit(GRADE, value);
  }

  private static Edit place(Name member, Position at) {
    return new Edit(member, "[" + at.x() + ", " + at.y() + ", " + at.z() + "]");
  }

  /// Intersect the held claims with the whole deck, keeping the reference layer for bridge
  /// supports.
  static Set<Position> held(List<Formation.Claim> claims, Host host) {
    var cells = new TreeSet<Position>();
    for (var claim : claims) {
      if (claim.holding() == Formation.Holding.HELD) {
        for (long y = claim.fromY(); y <= claim.toY(); y++) {
          cells.add(new Position(claim.x(), y, claim.z()));
        }
      }
    }
    cells.retainAll(host.deck());
    return Collections.unmodifiableSet(cells);
  }

  /// Use the worker's original subject for the guarded question, including on a following road.
  static DesignLink bridgeLink(Element subject) {
    return link(
        subject, Bridge.KIND, List.of(Bridge.CROSSES.name(), StructureMembers.REMOVE.name()));
  }

  static DesignLink tunnelLink(Element subject) {
    return link(
        subject,
        Tunnel.KIND,
        List.of(
            Tunnel.CROSSES.name(),
            Tunnel.CLEAR_WIDTH.name(),
            Tunnel.MIN_COVER.name(),
            StructureMembers.TYPE.name(),
            StructureMembers.SECTION.name(),
            StructureMembers.KEEP.name()));
  }

  static DesignLink link(Element subject, Name kind, List<Name> extra) {
    var members =
        new ArrayList<>(
            List.of(
                StructureMembers.PATH.name(),
                StructureMembers.RADIUS.name(),
                StructureMembers.FROM.name(),
                StructureMembers.TO.name(),
                StructureMembers.FROM_AT.name(),
                StructureMembers.TO_AT.name(),
                GRADE));
    members.addAll(extra);
    return new DesignLink(subject, "urban_infrastructure", kind, CARRIES, members);
  }

  /// Read the projected bounds with Infrastructure's own endpoint and grade rules. The host can be
  /// the edited target, even though the question must use the original captured element.
  static StructureLine read(
      Problem problem, Element host, Name name, Map<Name, DesignValue> written) {
    var carrier =
        CapturedView.forward(
            Element.class,
            host,
            (method, args) ->
                switch (method) {
                  case "name" -> name;
                  case "has" ->
                      CARRIES.equals(Objects.requireNonNull(args)[0])
                          || written.containsKey(Objects.requireNonNull(args)[0]);
                  case "element" -> host.name();
                  case "integer" ->
                      ((DesignValue.IntegerValue)
                              Objects.requireNonNull(written.get(Objects.requireNonNull(args)[0])))
                          .value();
                  case "integers" ->
                      ((DesignValue.Integers)
                              Objects.requireNonNull(written.get(Objects.requireNonNull(args)[0])))
                          .values();
                  case "numberOrDefault" ->
                      written.get(GRADE) instanceof DesignValue.NumberValue grade
                          ? grade.value()
                          : new Rational(1, 6);
                  default -> throw new IllegalStateException("Unexpected carrier member " + method);
                });
    var view =
        CapturedView.forward(
            Problem.class,
            problem,
            (method, args) ->
                switch (method) {
                  case "element" -> carrier;
                  case "named" -> host;
                  default -> null;
                });
    return StructureLine.read(view);
  }
}
