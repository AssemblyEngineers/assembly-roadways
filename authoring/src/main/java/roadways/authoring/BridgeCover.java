package roadways.authoring;

import earthworks.authoring.Refusal;
import java.util.BitSet;
import java.util.List;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import urban_infrastructure.Bridge;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.authoring.StructureLine;

/// The written bounds and crossings of a bridge that names a road, in any design file.
record BridgeCover(Name name, StructureLine line, List<Name> crosses) {
  private static final Name CROSSES = Bridge.CROSSES.name();

  static DesignLink link(Element subject) {
    return CarrierLine.bridgeLink(subject);
  }

  /// Query the captured road, but resolve the inclusive ends on its proposed line. A refused range
  /// supplies no railing coverage. The bridge review reports the reason separately.
  static BitSet railStations(Problem problem, Element subject, Element host) {
    var carried = new BitSet();
    for (var row : problem.incoming(link(subject))) {
      if (removed(row)) {
        continue;
      }
      try {
        var line = read(problem, host, row).line();
        carried.set(line.first(), line.last() + 1);
      } catch (Refusal refused) {
        continue;
      }
    }
    return carried;
  }

  static boolean removed(DesignRow row) {
    return row.written().get(StructureMembers.REMOVE.name()) instanceof DesignValue.Word word
        && word.value().text().equals("yes");
  }

  static BridgeCover read(Problem problem, Element host, DesignRow row) {
    var line = CarrierLine.read(problem, host, row.name(), row.written());
    var crosses =
        row.written().get(CROSSES) instanceof DesignValue.Words words
            ? words.values()
            : List.<Name>of();
    return new BridgeCover(row.name(), line, crosses);
  }
}
