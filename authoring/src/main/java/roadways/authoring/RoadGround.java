package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadHistory.Survey;

/// The height and water first found under each station, and the cut or fill to reach the pins.
final class RoadGround {
  private final Problem problem;
  private final RoadHistory history;
  private final NaturalGround natural;
  private final Map<Position, Survey> stations = new LinkedHashMap<>();
  private final long maxFill;
  private final long maxCut;
  private long fill;
  private long cut;
  private long replaced;
  private Position unsupportedPin;

  RoadGround(Problem problem, RoadHistory history, long maxFill, long maxCut) {
    this.problem = problem;
    this.history = history;
    this.maxFill = maxFill;
    this.maxCut = maxCut;
    natural = NaturalGround.read(problem);
  }

  Map<Position, Survey> stations() {
    return stations;
  }

  long fill() {
    return fill;
  }

  long cut() {
    return cut;
  }

  long replaced() {
    return replaced;
  }

  Optional<Position> unsupportedPin() {
    return Optional.ofNullable(unsupportedPin);
  }

  /// A station keeps its original survey across a build, even where the earthwork has filled
  /// beneath it. New stations look through the earlier road's writes to the original ground.
  void survey(RoadDeck deck, Job job) {
    if (deck == null) {
      return;
    }
    List<Position> points = deck.stations();
    int first = -1;
    String reason = "";
    for (int i = 0; i < points.size(); i++) {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The road solve was canceled.");
      }
      Position at = points.get(i);
      Survey found = history.survey(at).orElseGet(() -> ground(at, history::original));
      stations.put(at, found);
      if (first < 0) {
        reason = support(at, found);
        if (!reason.isEmpty()) {
          first = i;
        }
      } else if (!support(at, found).equals(reason)) {
        throw hanging(deck, first, i - 1, reason);
      }
      job.progress(i + 1L, points.size());
    }
    if (first >= 0) {
      throw hanging(deck, first, points.size() - 1, reason);
    }
  }

  /// Every junction column stands, including the corners outside the original road bands. Survey
  /// these at deck height, keeping the first bearing even where a fitted earthwork has moved it.
  void surveyJunction(List<? extends StandingColumn> columns, Job job) {
    Name name = problem.element().name();
    for (var column : columns) {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The junction solve was canceled.");
      }
      Position at = column.at();
      Survey found = history.survey(at).orElseGet(() -> ground(at, history::original));
      String reason = support(at, found);
      if (!reason.isEmpty()) {
        throw JunctionOutline.stop(
            name,
            at,
            "Junction "
                + name.text()
                + " would hang "
                + reason
                + " at "
                + at
                + ". Move the meeting or change its standing limits.");
      }
      stations.put(at, found);
      job.progress(stations.size(), columns.size());
    }
  }

  /// Count from the column the finished history will retain. A newly occupied elevation may record
  /// a new original in that column, even when the previous road had a different layer.
  void measure(List<? extends StandingColumn> columns) {
    for (var column : columns) {
      Position at = column.at();
      Survey found = stations.get(at);
      if (found == null) {
        found = ground(at, history::firstBlock);
      }
      long bearing =
          found.height() == Integer.MIN_VALUE ? problem.bounds().min().y() - 1 : found.height();
      long pin = at.y() - 1;
      if (bearing < pin) {
        fill += pin - bearing;
      } else {
        cut += bearing - pin;
        // The road itself takes the ground through its highest layer, including a step or raise.
        replaced += Math.min(bearing, column.top()) - pin;
        checkSupport(new Position(at.x(), pin, at.z()));
      }
    }
  }

  /// A surface can hide a cavity. Keep the first gap recorded in the original column and also check
  /// the capture in case the road lost support after its first survey.
  private void checkSupport(Position pin) {
    if (unsupportedPin == null
        && (!RoadLanes.bearing(history.firstBlock(pin))
            || !RoadLanes.bearing(history.captured(pin)))) {
      unsupportedPin = pin;
    }
  }

  private String support(Position at, Survey found) {
    if (found.water()) {
      return "over water";
    }
    if (found.height() == Integer.MIN_VALUE || at.y() - found.height() > maxFill) {
      return "over low ground";
    }
    if (found.height() - at.y() > maxCut) {
      return "through high ground";
    }
    return "";
  }

  private Refusal hanging(RoadDeck deck, int first, int last, String reason) {
    List<Position> points = deck.stations();
    Position min = points.get(first);
    Position max = min;
    for (int i = first + 1; i <= last; i++) {
      Position at = points.get(i);
      min =
          new Position(
              Math.min(min.x(), at.x()), Math.min(min.y(), at.y()), Math.min(min.z(), at.z()));
      max =
          new Position(
              Math.max(max.x(), at.x()), Math.max(max.y(), at.y()), Math.max(max.z(), at.z()));
    }
    for (int i = first; i <= last; i++) {
      var end = deck.taperedEnd(i);
      if (end.isPresent()) {
        var point = end.orElseThrow();
        int corner = point.equals(deck.corners().getFirst()) ? 0 : deck.corners().size() - 1;
        return new Refusal(
            new StopSubject(deck.name(), new Name("line"), corner),
            new Box(min, max),
            "Road "
                + deck.name().text()
                + " hangs "
                + reason
                + " at station "
                + i
                + " inside its taper. Move the "
                + (corner == 0 ? "first" : "last")
                + " end at "
                + point
                + " so the taper stands on the ground.");
      }
    }

    String stretch = first == last ? "station " + first : "stations " + first + " to " + last;
    return new Refusal(
        subject(),
        new Box(min, max),
        "Road "
            + problem.element().name().text()
            + " hangs "
            + reason
            + " at "
            + stretch
            + ". Change the line or its standing limits.");
  }

  /// Look past vegetation and built blocks. The road cannot use water as a bearing layer.
  private Survey ground(Position at, Function<Position, BlockState> originalBlock) {
    boolean water = false;
    for (long y = problem.bounds().max().y(); y >= problem.bounds().min().y(); y--) {
      var cell = new Position(at.x(), y, at.z());
      BlockState original = originalBlock.apply(cell);
      var kind = natural.kindOf(original);
      water |=
          switch (original.block()) {
            case "minecraft:water",
                "minecraft:bubble_column",
                "minecraft:kelp",
                "minecraft:kelp_plant",
                "minecraft:seagrass",
                "minecraft:tall_seagrass" ->
                true;
            default -> original.property("waterlogged", "false").equals("true");
          };
      if (kind == NaturalGround.Kind.ROCK || kind == NaturalGround.Kind.SOIL) {
        return new Survey(Math.toIntExact(y), water);
      }
    }
    return new Survey(Integer.MIN_VALUE, water);
  }

  private StopSubject subject() {
    return new StopSubject(problem.element().name(), new Name("line"));
  }
}
