package roadways.authoring;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.Position;

/// Member-only fixtures with the default traffic side. Other settings, kits and files are absent.
final class RoadMembers {
  private RoadMembers() {}

  static Element road(long width, List<Position> line, Long... radius) {
    if (radius.length == 0) {
      return road(Map.of("line", line, "width", width));
    }
    return road(Map.of("line", line, "width", width, "radius", List.of(radius)));
  }

  static Element road(Map<String, ?> members) {
    return element("street", members);
  }

  static Element type(RecordValue... strips) {
    return type(Map.of("strips", List.of(strips)));
  }

  static Element type(Map<String, ?> members) {
    return element("custom", members);
  }

  static RecordValue strip(String name, int use, long width) {
    return strip(
        Map.of("name", new Name(name), "use", use, "paint", new Name("stone"), "width", width));
  }

  static RecordValue remainder(String name, int use) {
    return strip(Map.of("name", new Name(name), "use", use, "paint", new Name("brick")));
  }

  static RecordValue strip(Map<String, ?> fields) {
    return view(RecordValue.class, "strip", fields);
  }

  static Element element(String name, Map<String, ?> members) {
    return view(Element.class, name, members);
  }

  /// Small fixtures put matching elements in range. A neighborhood excludes its subject.
  static List<Element> nearby(List<Element> roads, List<Element> junctions, Object[] args) {
    if (args[0] instanceof Element subject) {
      return candidates(roads, junctions, args[1]).stream()
          .filter(peer -> !peer.name().equals(subject.name()))
          .toList();
    }
    return candidates(roads, junctions, args[0]);
  }

  /// Match written endpoints only, excluding the subject and the solver target.
  static List<Element> atEnds(List<Element> roads, Name target, Object[] args) {
    var subject = (Element) args[0];
    var member = (Name) args[1];
    if (!member.equals(new Name("line")) || subject.name().equals(target)) {
      throw new AssertionError(subject.name());
    }
    var line = subject.positions(member);
    if (line.isEmpty()) {
      return List.of();
    }
    var ends = List.of(line.getFirst(), line.getLast());
    return roads.stream()
        .filter(peer -> !peer.name().equals(target) && !peer.name().equals(subject.name()))
        .filter(peer -> {
          var other = peer.positions(member);
          return !other.isEmpty()
              && (ends.contains(other.getFirst()) || ends.contains(other.getLast()));
        })
        .toList();
  }

  static Optional<Element> named(List<Element> roads, List<Element> junctions, Object[] args) {
    return candidates(roads, junctions, args[0]).stream()
        .filter(peer -> peer.name().equals(args[1]))
        .findFirst();
  }

  private static List<Element> candidates(
      List<Element> roads, List<Element> junctions, Object kind) {
    return switch (((Name) kind).text()) {
      case "road" -> roads;
      case "junction" -> junctions;
      default -> throw new AssertionError(kind);
    };
  }

  /// Allow only the member reads needed by the geometry library.
  private static <T> T view(Class<T> kind, String name, Map<String, ?> members) {
    return kind.cast(
        Proxy.newProxyInstance(
            kind.getClassLoader(),
            new Class<?>[] {kind},
            (proxy, method, args) -> {
              if (method.getName().equals("name") && args == null) {
                return new Name(name);
              }
              String key = ((Name) args[0]).text();
              Object value = members.get(key);
              return switch (method.getName()) {
                case "has" -> members.containsKey(key);
                case "setting" -> {
                  if (!key.equals("drive_on")) {
                    throw new AssertionError(key);
                  }
                  yield Proxy.newProxyInstance(
                      Setting.class.getClassLoader(),
                      new Class<?>[] {Setting.class},
                      (_, read, _) -> {
                        if (!read.getName().equals("choiceOrDefault")) {
                          throw new AssertionError(read);
                        }
                        return 0;
                      });
                }
                case "count" -> ((List<?>) value).size();
                case "record" -> ((List<?>) value).get((int) args[1]);
                case "element" -> args.length == 1 ? value : ((List<?>) value).get((int) args[1]);
                case "positions" -> value == null ? List.of() : value;
                case "number" -> value instanceof Long whole ? new Rational(whole, 1) : value;
                case "integers", "integer", "choice", "name", "dataFile" -> value;
                default -> throw new AssertionError("Unexpected member read " + method);
              };
            }));
  }
}
