package roadways.authoring;

import earthworks.authoring.Refusal;
import java.util.List;
import java.util.OptionalLong;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.Tunnel;
import urban_infrastructure.authoring.StructureLine;

/// A written range on a road. Only the tunnel solver can decide where its lining and mouths go.
record TunnelCover(
    Name name, StructureLine line, List<Name> crosses, Name type, OptionalLong width) {
  private static final Name CROSSES = Tunnel.CROSSES.name();
  private static final Name WIDTH = Tunnel.CLEAR_WIDTH.name();
  private static final Name COVER = Tunnel.MIN_COVER.name();

  /// Reject unusable overrides before counting a written stretch as occupied.
  static TunnelCover read(Problem problem, Element host, DesignRow row) {
    var line = CarrierLine.read(problem, host, row.name(), row.written());
    long width = host.integer(new Name("width"));
    if (width > 65
        || row.written().get(WIDTH) instanceof DesignValue.IntegerValue clear
            && (clear.value() < width || clear.value() > 65)) {
      throw new Refusal(
          "The tunnel needs a clear width from " + width + " to 65 blocks.", problem.bounds());
    }
    if (row.written().get(COVER) instanceof DesignValue.IntegerValue cover
        && (cover.value() < 2 || cover.value() > 384)) {
      throw new Refusal("Set min_cover from 2 to 384 blocks.", problem.bounds());
    }
    var crosses =
        row.written().get(CROSSES) instanceof DesignValue.Words words
            ? words.values()
            : List.<Name>of();
    var type =
        row.written().get(StructureMembers.TYPE.name()) instanceof DesignValue.Word word
            ? word.value()
            : new Name(StructureMembers.TUNNEL_TYPE);
    var override =
        row.written().get(WIDTH) instanceof DesignValue.IntegerValue clear
            ? OptionalLong.of(clear.value())
            : OptionalLong.empty();
    return new TunnelCover(row.name(), line, crosses, type, override);
  }
}
