package roadways;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.ReferencePlace;
import org.assemblyengine.extension.api.ReferencePlace.Path;
import org.assemblyengine.extension.api.ReferencePlace.Projection;

/// Use the complete scalar and record declarations of the two types. The Engine treats a populated
/// reference outside the paths as unknown. In particular a follower's written line cannot stand in
/// for the line supplied by its plan.
final class JunctionPlace implements ReferencePlace.Calculation {
  static ReferencePlace declaration() {
    var roads = values(Road.declaration().members());
    roads.add(type("road_type", RoadType.declaration().members()));
    var inputs = values(Junction.declaration().members());
    inputs.add(Path.reference("roads", Member.Type.ELEMENTS, "roadways", "road", roads));
    inputs.add(type("junction_type", JunctionType.declaration().members()));
    return new ReferencePlace("roadways.junction.axial.1", inputs, new JunctionPlace());
  }

  private static Path type(String kind, List<Member> members) {
    return Path.reference("type", Member.Type.ELEMENT, "roadways", kind, values(members));
  }

  /// The kit and solved files are outside design projections. Every occupied fitting must project
  /// onto an outline column and fit within the host height regardless of its kit.
  private static List<Path> values(List<Member> members) {
    var paths = new ArrayList<Path>();
    for (var member : members) {
      var type = member.type();
      if (type == Member.Type.DATA_FILE
          || type == Member.Type.ELEMENT
          || type == Member.Type.ELEMENTS) {
        continue;
      }
      String name = member.name().text();
      var path =
          type == Member.Type.RECORDS
              ? Path.records(name, values(member.fields()))
              : Path.value(name, type);
      if (member.presence() == Member.Presence.OPTIONAL) {
        path = path.allowOmission();
        if (type == Member.Type.RECORDS || type == Member.Type.INTEGERS) {
          path = path.allowEmpty();
        }
      }
      paths.add(path);
    }
    return paths;
  }

  @Override
  public Optional<ReferencePlace.Bound> calculate(Projection design) {
    return JunctionExtent.bound(design);
  }
}
