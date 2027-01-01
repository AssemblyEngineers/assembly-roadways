package roadways.authoring;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadForms;

/// Unmarked junctions continue the winning strips through the meeting and around its corners.
final class JunctionSurface {
  private final Kit kit;
  private final StopSubject kitSubject;
  private final JunctionLimit limit;
  private final LinkedHashMap<Position, Part> parts = new LinkedHashMap<>();

  private JunctionSurface(Element junction, JunctionLimit limit) {
    this.limit = limit;
    kit = junction.kitOrDefault(RoadSurface.KIT);
    kitSubject = new StopSubject(junction.name(), RoadSurface.KIT.name());
  }

  /// The source road supplies the role name, including the step role. Only the junction's kit
  /// supplies its block. Do not extend a road's painted lines across the junction.
  static RoadPlacement paint(
      Element junction, @Nullable JunctionOutline outline, List<Element> types) {
    return paint(junction, outline, types, () -> false);
  }

  static RoadPlacement paint(
      Element junction,
      @Nullable JunctionOutline outline,
      List<Element> types,
      BooleanSupplier cancelled) {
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
        RoadSurface.requireRoles(
            junction, Objects.requireNonNull(byName.get(road.typeName())), road, outline.center());
      }
    }

    var surface = new JunctionSurface(junction, limit);
    surface.requireEntries(outline);
    for (var column : outline.columns()) {
      surface.paint(column);
    }
    return new JunctionFittings(outline, surface.kit, limit, surface.parts).place();
  }

  /// Check even a mark that is hidden by the next one or skipped on every walk-only arm.
  private void requireEntries(JunctionOutline outline) {
    var ring = outline.style().ring();
    if (ring != null) {
      requireRole(outline, ring.paint());
      requireRole(outline, ring.curb());
      ring.sidewalk().ifPresent(role -> requireRole(outline, role));
      for (var strip : ring.island()) {
        requireRole(outline, strip.paint());
      }
      ring.centerPart().ifPresent(part -> requirePart(outline, part));
    }
    for (var mark : outline.style().marks()) {
      requireRole(outline, mark.paint());
    }
    for (var part : outline.style().parts()) {
      requirePart(outline, part.part());
    }
  }

  private void requireRole(JunctionOutline outline, Name role) {
    limit.poll();
    if (!kit.hasRole(role)) {
      throw JunctionOutline.stop(
          outline.name(),
          outline.center(),
          "The kit " + kit.name().text() + " lacks the role " + role.text() + ".");
    }
  }

  private void requirePart(JunctionOutline outline, Name part) {
    limit.poll();
    if (!kit.hasPart(part)) {
      throw JunctionOutline.stop(
          outline.name(),
          outline.center(),
          "The kit " + kit.name().text() + " lacks the part " + part.text() + ".");
    }
  }

  private void paint(JunctionOutline.Column column) {
    var at = column.at();
    var strip = column.strip();
    var role = RoadForms.role(strip.use().ordinal());
    var layer = Part.of(role, strip.paint().text(), kit.role(strip.paint()));
    for (long up = 0; up <= column.rise(); up++) {
      limit.poll();
      var top = layer;
      if (up == column.rise()) {
        var paint = column.paint().orElse(strip.paint());
        var state = SurfaceHeight.top(kit, paint, column.height(), kitSubject, at);
        top = Part.of(role, paint.text(), state);
      }
      parts.put(new Position(at.x(), at.y() + up, at.z()), top);
    }
    if (column.step().isPresent()) {
      Name step = column.road().stepRole();
      parts.put(column.step().orElseThrow(), Part.of(role, step.text(), kit.role(step)));
    }
  }
}
