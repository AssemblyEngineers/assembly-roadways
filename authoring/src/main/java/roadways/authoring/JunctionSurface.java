package roadways.authoring;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadForms;

/// Unmarked junctions continue the winning strips through the meeting and around its corners.
final class JunctionSurface {
  private final Kit kit;
  private final JunctionLimit limit;
  private final LinkedHashMap<Position, Part> parts = new LinkedHashMap<>();

  private JunctionSurface(Element junction, JunctionLimit limit) {
    this.limit = limit;
    kit = junction.kitOrDefault(RoadSurface.KIT);
  }

  /// The source road supplies the role name, including the step role. Only the junction's kit
  /// supplies its block. Do not extend a road's painted lines across the junction.
  static RoadPlacement paint(Element junction, JunctionOutline outline, List<Element> types) {
    return paint(junction, outline, types, () -> false);
  }

  static RoadPlacement paint(
      Element junction, JunctionOutline outline, List<Element> types, BooleanSupplier cancelled) {
    if (outline == null) {
      return new RoadPlacement(List.of(), java.util.Map.of());
    }
    var limit = new JunctionLimit(outline.name(), outline.center(), cancelled);
    limit.layers(outline.columns());
    var byName = new HashMap<Name, Element>();
    types.forEach(type -> byName.put(type.name(), type));
    var checked = new LinkedHashSet<Name>();
    for (var arm : outline.arms()) {
      var road = arm.road();
      if (checked.add(road.name())) {
        RoadSurface.requireRoles(junction, byName.get(road.typeName()), road, outline.center());
      }
    }

    var surface = new JunctionSurface(junction, limit);
    for (var column : outline.columns()) {
      surface.paint(column);
    }
    return new RoadPlacement(outline.columns(), surface.parts);
  }

  private void paint(JunctionOutline.Column column) {
    var at = column.at();
    var strip = column.strip();
    var role = RoadForms.role(strip.use().ordinal());
    var layer = Part.of(role, strip.paint().text(), kit.role(strip.paint()));
    for (long up = 0; up <= strip.up(); up++) {
      limit.poll();
      parts.put(new Position(at.x(), at.y() + up, at.z()), layer);
    }
    if (column.step().isPresent()) {
      Name step = column.road().stepRole();
      parts.put(column.step().orElseThrow(), Part.of(role, step.text(), kit.role(step)));
    }
  }
}
