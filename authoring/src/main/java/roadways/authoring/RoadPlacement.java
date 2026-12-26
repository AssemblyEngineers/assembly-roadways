package roadways.authoring;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweringRefused;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;

/// Resolve the exact states of the participant's own layers before taking any ground.
record RoadPlacement(List<? extends StandingColumn> columns, Map<Position, Part> parts) {
  /// Include the Engine's default properties, such as a slab's waterlogging.
  Map<Position, BlockState> paint(Problem problem) {
    if (parts.isEmpty()) {
      return Map.of();
    }
    var result = problem.lower(List.of(new Form.Cells(parts)));
    if (result instanceof LoweringRefused refused) {
      throw new IllegalArgumentException("The Engine refused the blocks. " + refused.causes());
    }
    var lowered = (Lowered) result;
    var states = new LinkedHashMap<Position, BlockState>();
    for (var entry : parts.entrySet()) {
      var block = lowered.cells().get(entry.getKey());
      if (block == null
          || block.part().isEmpty()
          || block.state().block().equals("minecraft:air")) {
        throw new IllegalArgumentException(
            "The role " + entry.getValue().tag() + " must lay a block at " + entry.getKey() + ".");
      }
      states.put(entry.getKey(), block.state());
    }
    return states;
  }
}
