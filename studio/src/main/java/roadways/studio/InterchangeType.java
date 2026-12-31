package roadways.studio;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Contributions.Picture.Point;
import org.assemblyengine.studio.api.Contributions.Picture.Stroke;
import org.jspecify.annotations.Nullable;

/// The turns in the effective design, in declaration order. The measured examples match by directed
/// geometry, even if the builder renames the type, renames turns or reorders them.
record InterchangeType(String name, List<Move> moves, @Nullable Picture picture) {
  private static final Map<String, Picture> EXAMPLES = examples();

  record Move(String name, String direction, String form, String meeting, long level) {
    String key() {
      return direction + ":" + form + ":" + meeting + ":" + level;
    }
  }

  static Optional<InterchangeType> read(Design.Block block) {
    try {
      if (!block.name().matches("[a-z][a-z0-9_]*") || block.name().length() > 255)
        return Optional.empty();
      var moves = new ArrayList<Move>();
      var names = new TreeSet<String>();
      var directions = new TreeSet<String>();
      for (var row : Objects.requireNonNull(block.fields().get("moves")).items()) {
        var move = move(row.fields());
        if (!names.add(move.name()) || !directions.add(move.direction())) return Optional.empty();
        moves.add(move);
      }
      if (moves.isEmpty() || moves.size() > 8) return Optional.empty();
      String key = String.join(" ", moves.stream().map(Move::key).sorted().toList());
      return Optional.of(new InterchangeType(block.name(), List.copyOf(moves), EXAMPLES.get(key)));
    } catch (IllegalArgumentException | NullPointerException invalid) {
      return Optional.empty();
    }
  }

  private static Move move(Map<String, Design.Value> fields) {
    String name = Design.scalar(fields, "name", "");
    String from = choice(fields, "from", "first", "second");
    String to = choice(fields, "to", "first", "second");
    String depart = choice(fields, "depart", "forward", "backward");
    String arrive = choice(fields, "arrive", "forward", "backward", "near");
    String form = choice(fields, "form", "direct", "loop", "over");
    String meeting = Design.scalar(fields, "meeting", "auto");
    if (!name.matches("[a-z][a-z0-9_]*")
        || name.length() > 255
        || from.equals(to)
        || arrive.equals("near") && !form.equals("direct")
        || !(meeting.equals("auto") || meeting.equals("junction") && form.equals("direct"))) {
      throw new IllegalArgumentException("Invalid turn.");
    }
    return new Move(
        name,
        from + ":" + depart + ":" + arrive,
        form,
        meeting,
        Long.parseLong(Design.scalar(fields, "level", "")));
  }

  private static String choice(Map<String, Design.Value> fields, String name, String... choices) {
    String value = Design.scalar(fields, name, "");
    if (!List.of(choices).contains(value)) throw new IllegalArgumentException("Invalid " + name);
    return value;
  }

  @Override
  public String toString() {
    return name + " " + description();
  }

  String description() {
    return moves.size()
        + (moves.size() == 1 ? " turn" : " turns")
        + " · "
        + String.join(", ", moves.stream().map(Move::form).distinct().toList());
  }

  /// One normalized stroke per measured centerline. The first two are the main roads. The diamond
  /// uses the near-side version of the same four physical turns.
  private static Map<String, Picture> examples() {
    var result = new LinkedHashMap<String, Picture>();
    var data = InterchangeType.class.getResourceAsStream("interchanges.txt");
    if (data == null) return result;
    try (var reader = new BufferedReader(new InputStreamReader(data, StandardCharsets.US_ASCII))) {
      String key;
      while ((key = reader.readLine()) != null) {
        var paths = new ArrayList<Stroke>();
        String line;
        while ((line = reader.readLine()) != null && !line.isEmpty()) {
          var points = new ArrayList<Point>();
          for (var pair : line.split(" ")) {
            var axes = pair.split(",");
            points.add(new Point(Integer.parseInt(axes[0]), Integer.parseInt(axes[1])));
          }
          String color = paths.size() < 2 ? "text-secondary" : "cad-role-4";
          paths.add(new Stroke(points, false, color));
        }
        result.put(key, new Picture(1000, 1000, paths));
      }
    } catch (IOException unavailable) {
      return Map.of();
    }
    return result;
  }
}
