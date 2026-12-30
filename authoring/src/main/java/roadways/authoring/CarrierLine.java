package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import urban_infrastructure.Bridge;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;

/// The written stretches and choices that can change a carrier's use of a road.
final class CarrierLine {
  private CarrierLine() {}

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

  private static DesignLink link(Element subject, Name kind, List<Name> extra) {
    var members =
        new ArrayList<>(
            List.of(
                StructureMembers.PATH.name(),
                StructureMembers.RADIUS.name(),
                StructureMembers.FROM.name(),
                StructureMembers.TO.name(),
                StructureMembers.FROM_AT.name(),
                StructureMembers.TO_AT.name(),
                StructureMembers.MAX_GRADE.name()));
    members.addAll(extra);
    return new DesignLink(
        subject, "urban_infrastructure", kind, StructureMembers.CARRIES.name(), members);
  }
}
