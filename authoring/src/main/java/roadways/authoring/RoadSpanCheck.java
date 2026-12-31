package roadways.authoring;

import earthworks.authoring.Formation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;

/// Check the lowerer's spans and the formation independently against the saved road.
final class RoadSpanCheck {
  private RoadSpanCheck() {}

  /// Each winning base must be built and have exactly one support, a pin or a labeled span.
  static void verify(RoadDetail detail, List<Form> forms, Formation.Decoded formation)
      throws LoweringRefusal {
    var labels = labels(detail.stations());
    var spans = new LinkedHashMap<Position, String>();
    var pins = new ArrayList<Formation.Row>();
    var tops = new LinkedHashMap<Position, Long>();
    for (var cell : detail.cells()) {
      if (cell.action() == 0) {
        var at = cell.at();
        tops.put(new Position(at.x(), 0, at.z()), at.y());
      }
    }

    for (var column : detail.columns()) {
      var at = column.at();
      var station = detail.stations().get(column.station());
      if (at.y() != station.at().y()) {
        throw new LoweringRefusal("The road column at " + at + " has the wrong station height.");
      }
      if (!column.winner().equals(detail.name())) {
        continue;
      }
      Long top = tops.remove(new Position(at.x(), 0, at.z()));
      if (top == null || top < at.y()) {
        throw new LoweringRefusal("The road column at " + at + " is missing its deck.");
      }
      String label = labels[column.station()];
      if (label == null) {
        int clearance = (int) (top - at.y() + 1) + detail.clearance();
        pins.add(new Formation.Row((int) at.x(), (int) at.z(), (int) at.y() - 1, clearance, 0));
      } else {
        spans.put(at, label);
      }
    }

    if (!tops.isEmpty()) {
      throw new LoweringRefusal("The road has a block outside its winning columns.");
    }
    if (!pins.equals(formation.rows())) {
      throw new LoweringRefusal(
          "The road pins must match the standing columns and their clearance.");
    }
    verifyBlocks(detail, forms);
    for (var form : forms) {
      if (form instanceof Form.Span span) {
        consume(span, spans);
      }
    }
    if (!spans.isEmpty()) {
      throw new LoweringRefusal(
          "The road span is missing the deck at " + spans.firstEntry().getKey() + ".");
    }
  }

  /// A change of support or carrier starts a new stretch, even at the same height.
  private static String[] labels(List<RoadDetail.Station> stations) {
    var labels = new String[stations.size()];
    int first = 0;
    while (first < stations.size()) {
      var start = stations.get(first);
      int end = first + 1;
      while (end < stations.size()
          && stations.get(end).support() == start.support()
          && Objects.equals(stations.get(end).carrier(), start.carrier())) {
        end++;
      }
      if (start.support() != 0) {
        String label =
            end == first + 1 ? "station " + first : "stations " + first + " to " + (end - 1);
        Arrays.fill(labels, first, end, label);
      }
      first = end;
    }
    return labels;
  }

  /// A span cannot substitute for a guarded placement or count a restoration as deck.
  private static void verifyBlocks(RoadDetail detail, List<Form> forms) throws LoweringRefusal {
    var blocks = new LinkedHashMap<Position, RoadDetail.Cell>();
    for (var cell : detail.cells()) {
      if (!cell.target().block().equals("minecraft:air")) {
        blocks.put(cell.at(), cell);
      }
    }

    for (var form : forms) {
      if (form instanceof Form.GuardedSolid solid) {
        var at = solid.box().min();
        var cell = blocks.remove(at);
        boolean earth = solid.part().role().spatialClass() == SpatialClass.EARTH;
        if (!solid.box().max().equals(at)
            || cell == null
            || earth != (cell.action() == 2)
            || !solid.part().content().equals(cell.target())) {
          throw new LoweringRefusal("The road has an unexpected or duplicate block at " + at + ".");
        }
      } else if (form instanceof Form.Sweep sweep) {
        requireEmpty(sweep);
      } else if (!(form instanceof Form.Span || form instanceof Form.Removal)) {
        throw new LoweringRefusal("The road has an unexpected form.");
      }
    }
    if (!blocks.isEmpty()) {
      throw new LoweringRefusal(
          "The road is missing a block at " + blocks.firstEntry().getKey() + ".");
    }
  }

  private static void requireEmpty(Form.Sweep sweep) throws LoweringRefusal {
    if (!sweep.profile().isEmpty() || !sweep.keys().isEmpty() || !sweep.braces().isEmpty()) {
      throw new LoweringRefusal("A road slot sweep must not place blocks.");
    }
  }

  /// Reject oversized boxes before walking cells. Each visit consumes one expected base.
  private static void consume(Form.Span span, Map<Position, String> remaining)
      throws LoweringRefusal {
    var min = span.box().min();
    var max = span.box().max();
    long width = max.x() - min.x() + 1;
    long depth = max.z() - min.z() + 1;
    if (min.y() != max.y()
        || width <= 0
        || depth <= 0
        || width > remaining.size()
        || depth > remaining.size()
        || width * depth > remaining.size()) {
      throw new LoweringRefusal("The road span at " + min + " exceeds the hanging deck.");
    }

    for (long dx = 0; dx < width; dx++) {
      for (long dz = 0; dz < depth; dz++) {
        var at = new Position(min.x() + dx, min.y(), min.z() + dz);
        if (!span.label().equals(remaining.remove(at))) {
          throw new LoweringRefusal("The road span at " + at + " has a wrong label or extra cell.");
        }
      }
    }
  }
}
