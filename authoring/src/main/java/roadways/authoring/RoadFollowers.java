package roadways.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.StructureMembers;

/// A structure can put back the very block that its first write found. The index still names the
/// structure until a later plan takes the cell. Only a direct follower of this road can yield its
/// returned cover to the road before solving again.
final class RoadFollowers {
  private RoadFollowers() {}

  static boolean carries(Problem problem, Builder builder) {
    return builder.followsTarget()
        && problem.namedBy(StructureMembers.CARRIES.name()).contains(builder.element());
  }

  /// Compare the whole state, including the direction and count of a patch of petals. A planted
  /// block over air or a different plant, or a run with no first block, still belongs to its
  /// builder.
  static boolean returnedPlant(Problem problem, Position at, BlockState before, Builder builder) {
    return RoadMaterials.growsOnSoil(before)
        && carries(problem, builder)
        && before.equals(problem.firstBlocks(List.of(at)).get(at));
  }

  /// A carries reference identifies the host but does not tell us the kind of structure.
  static String fixtureAdvice(Problem problem, Builder builder) {
    if (builder == null || !carries(problem, builder)) {
      return "";
    }
    return " If "
        + builder.element().text()
        + " is a fixtures element, try a keep box over the fixtures. Solve and build, then remove"
        + " the box and move the road in the same edit.";
  }
}
