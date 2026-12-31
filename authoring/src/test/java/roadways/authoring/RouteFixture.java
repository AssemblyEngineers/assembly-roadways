package roadways.authoring;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Only directly named inputs are available. A peer query or an untracked block read fails a test.
final class RouteFixture implements Job {
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState WATER = new BlockState("minecraft:water", Map.of());
  final Map<String, Object> members = new TreeMap<>();
  final Map<String, ByteBuffer> stores = new TreeMap<>();
  final Map<String, Element> roads = new TreeMap<>();
  final Map<Position, Builder> builders = new TreeMap<>();
  final Map<Position, BlockState> changed = new TreeMap<>();
  final List<Box> protections = new ArrayList<>();
  final List<String> checks = new ArrayList<>();
  final List<Long> progress = new ArrayList<>();
  Box bounds = new Box(new Position(-8, 40, -112), new Position(240, 100, 112));
  Element type = type(6, new Rational(1, 8));
  BiFunction<Integer, Integer, Integer> height = (x, z) -> 64;
  BiFunction<Integer, Integer, Integer> water = (x, z) -> -64;
  Position missing;
  int cancelAfter = Integer.MAX_VALUE;
  int reads;
  long clearOverWater;

  RouteFixture() {
    members.put("through", List.of(new Position(0, 65, 0), new Position(224, 65, 0)));
    members.put("width", 13L);
    members.put("type", new Name("custom"));
  }

  static Element type(long radius, Rational grade) {
    return RoadMembers.type(
        Map.of(
            "min_radius",
            radius,
            "max_grade",
            grade,
            "strips",
            List.of(
                RoadMembers.strip("edge", 1, 1),
                RoadMembers.remainder("lane", 0),
                RoadMembers.strip("walk", 2, 1))));
  }

  void avoid(Box box) {
    members.put(
        "avoid",
        List.of(
            proxy(
                RecordValue.class,
                (method, args) -> {
                  if (method.equals("box")) {
                    return box;
                  }
                  throw new AssertionError(method);
                })));
  }

  Problem problem() {
    var route = proxy(Element.class, this::element);
    var snapshot = proxy(SnapshotWorld.class, this::world);
    return proxy(
        Problem.class,
        (method, args) ->
            switch (method) {
              case "element" -> route;
              case "requireUnused", "requireUnlinked", "reportPrevious" -> {
                checks.add(method);
                yield null;
              }
              case "named" ->
                  type.name().equals(args[0]) ? type : roads.get(((Name) args[0]).text());
              case "setting" -> setting((Name) args[1]);
              case "bounds" -> bounds;
              case "world" -> snapshot;
              case "protections" -> protections;
              case "storeFile" -> Optional.ofNullable(stores.get(((StoreName) args[0]).path()));
              case "builders" -> builders((List<?>) args[0]);
              default -> throw new AssertionError(method);
            });
  }

  private Map<Position, Builder> builders(List<?> positions) {
    var result = new TreeMap<Position, Builder>();
    for (var value : positions) {
      var at = (Position) value;
      if (builders.containsKey(at)) {
        result.put(at, builders.get(at));
      }
    }
    return result;
  }

  private Object element(String method, Object[] args) {
    if (method.equals("name") && args == null) {
      return new Name("ridge");
    }
    if (method.equals("digest")) {
      return ByteBuffer.allocate(32)
          .putInt(
              0,
              members.keySet().stream().filter(key -> !key.equals("solved")).toList().hashCode());
    }
    String name = ((Name) args[0]).text();
    var value = members.get(name);
    return switch (method) {
      case "has" -> members.containsKey(name);
      case "positions", "element", "integer", "choice", "dataFile", "name" -> value;
      case "setting" -> setting((Name) args[0]);
      case "digestOf" -> ByteBuffer.allocate(32).putInt(0, name.hashCode());
      case "count" -> ((List<?>) value).size();
      case "record" -> ((List<?>) value).get((int) args[1]);
      default -> throw new AssertionError(method);
    };
  }

  private Setting setting(Name name) {
    return proxy(
        Setting.class,
        (method, args) ->
            switch (method) {
              case "has" -> false;
              case "choiceOrDefault" -> 0;
              case "integerOrDefault" ->
                  switch (name.text()) {
                    case "max_fill" -> 6L;
                    case "max_cut" -> 8L;
                    case "clear_over_road" -> 4L;
                    case "clear_over_water" -> clearOverWater;
                    default -> throw new AssertionError(name);
                  };
              default -> throw new AssertionError(method);
            });
  }

  private Object world(String method, Object[] args) {
    if (method.equals("hasBlockEntity")) {
      return false;
    }
    if (!method.equals("blockState")) {
      throw new AssertionError(method);
    }
    int x = (int) args[0];
    int y = (int) args[1];
    int z = (int) args[2];
    reads++;
    if (missing != null && missing.equals(new Position(x, y, z))) {
      throw new IllegalStateException("Missing terrain");
    }
    var state = changed.get(new Position(x, y, z));
    if (state != null) {
      return state;
    }
    if (y <= height.apply(x, z)) {
      return STONE;
    }
    return y <= water.apply(x, z) ? WATER : AIR;
  }

  private static <T> T proxy(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (_, method, args) -> read.apply(method.getName(), args)));
  }

  Outcome solve() {
    return new RouteSolver().solve(problem(), this);
  }

  @Override
  public void progress(long done) {
    progress.add(done);
  }

  @Override
  public void progress(long done, long total) {
    throw new AssertionError("The total work depends on the fitted decks.");
  }

  @Override
  public boolean cancelled() {
    return progress.size() >= cancelAfter;
  }
}
