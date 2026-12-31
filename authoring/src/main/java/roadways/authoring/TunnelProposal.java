package roadways.authoring;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;
import urban_infrastructure.authoring.StructureEdit;
import urban_infrastructure.authoring.StructureLine;
import urban_infrastructure.authoring.StructureType;
import urban_infrastructure.authoring.TypeTunnel;

/// What the road can establish about a requested tunnel. The written ends bound the request. Only
/// Infrastructure can choose the effective mouths and check the finished lining.
record TunnelProposal(StructureType type, StructureLine line, Rational grade) {
  static final Member KIT = Member.optional(Member.kitFile(roadways.RoadDetail.TUNNEL_KIT));

  /// Resolve the exact places through the same rules that read an existing carrier. A road that
  /// returns to the same place can otherwise give a different stretch on the next solve.
  static StructureLine stretch(Problem problem, Element road, RoadDeck deck, int first, int last) {
    var from = deck.stations().get(first);
    var to = deck.stations().get(last);
    var members =
        Map.<Name, DesignValue>of(
            StructureMembers.FROM_AT.name(), place(from),
            StructureMembers.TO_AT.name(), place(to),
            StructureMembers.MAX_GRADE.name(),
                new DesignValue.NumberValue(BridgeProposal.exactGrade(deck, first, last)));
    var line = CarrierLine.read(problem, road, road.name(), members);
    if (line.first() != first || line.last() != last) {
      throw new RoadDeck.Refusal(
          new StopSubject(road.name(), RoadTool.LINE),
          from,
          "The tunnel ends repeat on this road. Use a different line.");
    }
    return line;
  }

  private static DesignValue.Integers place(Position at) {
    return new DesignValue.Integers(List.of(at.x(), at.y(), at.z()));
  }

  /// Check the requested range, leaving the effective mouths and the approaches to Infrastructure.
  void check(Problem problem, Element host, Set<Position> held) {
    var question =
        new TypeTunnel.Question(
                type,
                line,
                host.kitOrDefault(KIT),
                problem.world(),
                held,
                List.of(),
                host.integer(new Name("width")),
                CarrierLine.roles())
            .withMaxGrade(grade);
    var answer = TypeTunnel.check(problem, question);
    if (answer instanceof TypeTunnel.Refused refused) {
      throw new RoadDeck.Refusal(
          new StopSubject(host.name(), TunnelReview.TYPE),
          line.stations().get(refused.station()),
          "Tunnel "
              + type.name().text()
              + " with tunnel_kit"
              + " at station "
              + refused.station()
              + ". "
              + refused.reason()
              + " Allow a deeper cut or choose another line.");
    }
  }

  /// Reserve a name only for a checked tunnel that this solve can add.
  DesignEdit.NewElement offer(Problem problem, Element host, StringBuilder summary) {
    var name = problem.firstUnused(CarrierLine.names(host.name(), Tunnel.KIND, line.first()));
    var members =
        CarrierLine.members(
            host.name(), type.name(), line, Tunnel.CROSSES.name(), List.of(), false);
    members.add(CarrierLine.gradeMember(grade));
    if (host.has(KIT.name())) {
      members.add(
          Edit.string(StructureMembers.KIT.name(), problem.kitReference(KIT).orElseThrow()));
    }
    summary
        .append(" Proposes tunnel ")
        .append(name.text())
        .append(" at stations ")
        .append(line.first())
        .append(" to ")
        .append(line.last())
        .append(".");
    return StructureEdit.of(StructureEdit.Kind.TUNNEL, name, members);
  }
}
