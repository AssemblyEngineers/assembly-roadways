package roadways.authoring;

import java.util.ArrayList;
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
import roadways.JunctionDetail;

/// Resolve the exact states of the participant's own layers before taking any ground.
record RoadPlacement(
    List<? extends StandingColumn> columns,
    Map<Position, Part> parts,
    Map<Position, JunctionDetail.Fitting> fittings,
    Map<Position, Long> peaks,
    List<Form> stamps,
    List<String> notices) {
  RoadPlacement(
      List<? extends StandingColumn> columns,
      Map<Position, Part> parts,
      Map<Position, JunctionDetail.Fitting> fittings,
      Map<Position, Long> peaks,
      List<Form> stamps) {
    this(columns, parts, fittings, peaks, stamps, List.of());
  }

  RoadPlacement(List<? extends StandingColumn> columns, Map<Position, Part> parts) {
    this(columns, parts, Map.of(), Map.of(), List.of());
  }

  /// A fitting can leave a gap above the deck. Its peak only extends the clearance request.
  long formationTop(StandingColumn column) {
    return peaks.getOrDefault(column.at(), column.top());
  }

  /// Ask the Engine to rotate both the paint and the offsets of each model.
  private List<Form> forms() {
    if (stamps.isEmpty()) {
      return List.of(new Form.Cells(parts));
    }
    var deck = new LinkedHashMap<>(parts);
    fittings.keySet().forEach(deck::remove);
    var forms = new ArrayList<Form>();
    forms.add(new Form.Cells(deck));
    forms.addAll(stamps);
    return forms;
  }

  /// Include the Engine's default properties, such as a slab's waterlogging.
  Map<Position, BlockState> paint(Problem problem) {
    if (parts.isEmpty()) {
      return Map.of();
    }
    var result = problem.lower(forms());
    if (result instanceof LoweringRefused refused) {
      throw new IllegalArgumentException("The Engine refused the blocks. " + refused.causes());
    }
    var lowered = (Lowered) result;
    if (lowered.cells().size() != parts.size()) {
      throw new IllegalArgumentException("The lowered cells do not match the occupied positions.");
    }
    var states = new LinkedHashMap<Position, BlockState>();
    for (var entry : parts.entrySet()) {
      var block = lowered.cells().get(entry.getKey());
      if (block == null
          || block.part().isEmpty()
          || block.state().block().equals("minecraft:air")) {
        throw new IllegalArgumentException(
            "The role "
                + entry.getValue().tag()
                + " must lay a block at "
                + RoadDeck.Refusal.coordinates(entry.getKey())
                + ".");
      }
      states.put(entry.getKey(), block.state());
    }
    return states;
  }
}
