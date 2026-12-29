package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.List;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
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
  static boolean returnedPlant(
      Problem problem,
      NaturalGround ground,
      Function<Position, @Nullable BlockState> capture,
      Position at,
      BlockState before,
      Builder builder) {
    if (RoadMaterials.soilPlantHalf(before)) {
      return carries(problem, builder)
          && returnedPair(problem, ground, capture, at, before, builder);
    }
    var below = new Position(at.x(), at.y() - 1, at.z());
    return RoadMaterials.growsOnSoil(before)
        && carries(problem, builder)
        && before.equals(problem.firstBlocks(List.of(at)).get(at))
        && RoadMaterials.rootedPlant(ground, before, capture.apply(below));
  }

  /// The same follower must have returned both exact originals. Never borrow the other half from a
  /// player, another builder or a different run of writes.
  private static boolean returnedPair(
      Problem problem,
      NaturalGround ground,
      Function<Position, @Nullable BlockState> capture,
      Position at,
      BlockState before,
      Builder builder) {
    var lower = RoadMaterials.lowerHalf(at, before);
    var upper = new Position(lower.x(), lower.y() + 1, lower.z());
    var soil = new Position(lower.x(), lower.y() - 1, lower.z());
    var pair = List.of(lower, upper);
    var owners = problem.builders(pair);
    if (!builder.equals(owners.get(lower))
        || !builder.equals(owners.get(upper))
        || !problem.ownBlocks(pair).isEmpty()) {
      return false;
    }
    var first = problem.firstBlocks(pair);
    var low = capture.apply(lower);
    var high = capture.apply(upper);
    return low != null
        && high != null
        && RoadHandover.plantPair(high, low)
        && low.equals(first.get(lower))
        && high.equals(first.get(upper))
        && RoadMaterials.rootedInSoil(ground, low, capture.apply(soil));
  }

  /// The index gives the builder and carries gives its host. Neither identifies its kind.
  private static boolean canAdvise(Problem problem, Position at, Builder builder) {
    return carries(problem, builder)
        && problem.protections().stream().noneMatch(box -> JunctionOutline.inside(box, at));
  }

  /// A fixture can vacate the road's clearance before the line moves. A placement that would take a
  /// built block has no such clearance remedy.
  static String clearanceAdvice(Problem problem, Position at, @Nullable Builder builder) {
    if (builder == null || !canAdvise(problem, at, builder)) {
      return "";
    }
    return contact(problem, builder) + fixtureAdvice(builder);
  }

  static String placementAdvice(Problem problem, Position at, @Nullable Builder builder) {
    return builder != null && canAdvise(problem, at, builder) ? contact(problem, builder) : "";
  }

  /// Require a check of the named element before taking any steps specific to a kind.
  private static String contact(Problem problem, Builder builder) {
    String owner = builder.element().text();
    String road = problem.element().name().text();
    return " The indexed builder "
        + owner
        + " carries "
        + road
        + ". Check its declaration. If "
        + owner
        + " is a bridge, restore the last built road design. Before removing the bridge, verify"
        + " on a separate copy that its supports fit the proposed road. If they do, set"
        + " remove = yes on "
        + owner
        + " alone. Solve and check the plan. Only if the bridge removal accounts for every"
        + " uncovered span, temporarily downgrade AE4173 on "
        + road
        + ". Solve and recheck every uncovered span before each downgraded build, including"
        + " the removal and each road edit. Check for an empty repeat plan after each build."
        + " Set remove = no on "
        + owner
        + ", solve and build again. Remove the downgrade after AE5470 and check the final plan."
        + " For a tunnel, restore the last built road design and check the plan before retrying.";
  }

  static String supportAdvice(Problem problem, Position at, @Nullable Builder builder) {
    return builder != null && canAdvise(problem, at, builder) ? fixtureAdvice(builder) : "";
  }

  private static String fixtureAdvice(Builder builder) {
    return " If "
        + builder.element().text()
        + " is a fixtures element, try a keep box over the fixtures. Solve and build, then remove"
        + " the box and move the road in the same edit.";
  }
}
