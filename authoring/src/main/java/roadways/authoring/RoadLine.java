package roadways.authoring;

import earthworks.authoring.Line;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadDeck.Refusal;
import urban_infrastructure.Solved;
import urban_infrastructure.SteppedHeights;

/// The written line and the station of each corner, before the deck determines the steps.
record RoadLine(
    Name road,
    List<Position> corners,
    List<Long> radii,
    Line line,
    List<Position> walk,
    List<Integer> cornerStations) {
  static final long MAX_RADIUS = 33_554_432;
  private static final Name LINE = new Name("line");
  private static final Name RADIUS = new Name("radius");
  private static final Name WIDTH = new Name("width");
  private static final Name MIN_RADIUS = new Name("min_radius");
  private static final Name MAX_GRADE = new Name("max_grade");

  /// Read the limits even when the road is straight or level. A written zero overrides the type.
  static RoadLine read(Element road, Element type) {
    List<Position> corners = List.copyOf(road.positions(LINE));
    checkCorners(road.name(), corners);
    List<Long> radii = radii(road, type, corners);
    Line line = lay(road.name(), corners, radii);
    List<Position> walk = walk(road.name(), corners, radii, line);
    List<Integer> stations = locate(road.name(), corners, radii, walk);

    var result = new RoadLine(road.name(), corners, radii, line, walk, stations);
    result.checkGrades(road, type);
    return result;
  }

  /// Bound the work before asking Earthworks to walk. Once in the walked path's coordinate range,
  /// both the length and the turn products fit a long.
  private static void checkCorners(Name road, List<Position> corners) {
    if (corners.size() < 2 || corners.size() > 1024) {
      Position start = corners.isEmpty() ? new Position(0, 0, 0) : corners.getFirst();
      throw new Refusal(
          new StopSubject(road, LINE),
          start,
          "The line needs 2 to 1024 corners, got " + corners.size() + ".");
    }

    long length = 0;
    for (int i = 0; i < corners.size(); i++) {
      Position at = corners.get(i);
      var subject = new StopSubject(road, LINE, i);
      if (at.x() < -MAX_RADIUS
          || at.x() > MAX_RADIUS
          || at.z() < -MAX_RADIUS
          || at.z() > MAX_RADIUS) {
        throw new Refusal(
            subject, at, "Corner " + (i + 1) + " of line lies outside the walked path's range.");
      }
      if (i == 0) {
        continue;
      }

      long leg = distance(corners.get(i - 1), at);
      if (leg == 0) {
        throw new Refusal(
            subject, at, "Corner " + (i + 1) + " of line shares its predecessor's column.");
      }
      length += leg;
      if (length >= Solved.MAX_STATIONS) {
        throw new Refusal(
            subject,
            at,
            "The line exceeds "
                + (Solved.MAX_STATIONS - 1)
                + " blocks along x and z at corner "
                + (i + 1)
                + ".");
      }
    }
  }

  private static long distance(Position a, Position b) {
    return Math.abs(a.x() - b.x()) + Math.abs(a.z() - b.z());
  }

  /// Expand the optional inner radii to the full list that a walked line takes.
  private static List<Long> radii(Element road, Element type, List<Position> corners) {
    Element limits = road.has(MIN_RADIUS) ? road : type;
    long minimum = limits.has(MIN_RADIUS) ? limits.integer(MIN_RADIUS) : 0;
    if (minimum < 0 || minimum > MAX_RADIUS) {
      throw new Refusal(
          new StopSubject(limits.name(), MIN_RADIUS),
          corners.getFirst(),
          "min_radius must be between 0 and " + MAX_RADIUS + ", got " + minimum + ".");
    }

    boolean written = road.has(RADIUS);
    List<Long> inner = written ? road.integers(RADIUS) : List.of();
    if (written && inner.size() != corners.size() - 2) {
      throw new Refusal(
          new StopSubject(road.name(), RADIUS),
          corners.getFirst(),
          "The line needs one radius per inner corner, " + (corners.size() - 2) + " in all.");
    }

    var radii = new ArrayList<Long>();
    radii.add(0L);
    for (int i = 1; i < corners.size() - 1; i++) {
      long radius = written ? inner.get(i - 1) : 0;
      var subject =
          written
              ? new StopSubject(road.name(), RADIUS, i - 1)
              : new StopSubject(road.name(), RADIUS);
      if (radius < 0 || radius > MAX_RADIUS) {
        throw new Refusal(
            subject,
            corners.get(i),
            "The radius at corner " + (i + 1) + " must be between 0 and " + MAX_RADIUS + ".");
      }
      if (turn(corners, i) && radius < minimum) {
        throw new Refusal(
            subject,
            corners.get(i),
            "The radius "
                + radius
                + " at corner "
                + (i + 1)
                + " is below min_radius "
                + minimum
                + ".");
      }
      radii.add(radius);
    }
    radii.add(0L);
    return List.copyOf(radii);
  }

  /// A straight grade change needs no radius, even when the type requires rounded turns.
  private static boolean turn(List<Position> corners, int i) {
    Position a = corners.get(i - 1);
    Position b = corners.get(i);
    Position c = corners.get(i + 1);
    return (b.x() - a.x()) * (c.z() - b.z()) != (b.z() - a.z()) * (c.x() - b.x());
  }

  /// Ask Earthworks for the actual walk. On failure, find the first corner or pair of turns whose
  /// tangents do not fit their legs.
  private static Line lay(Name road, List<Position> corners, List<Long> radii) {
    try {
      return new Line(corners, radii);
    } catch (IllegalArgumentException unfit) {
      for (int i = 1; i < corners.size() - 1; i++) {
        int start = Math.max(0, i - 2);
        List<Position> local = corners.subList(start, i + 2);
        var localRadii = new ArrayList<>(radii.subList(start, i + 2));
        localRadii.set(0, 0L);
        localRadii.set(localRadii.size() - 1, 0L);
        try {
          new Line(local, localRadii);
        } catch (IllegalArgumentException fault) {
          if (!turn(corners, i)) {
            throw new Refusal(
                new StopSubject(road, LINE, i),
                corners.get(i),
                "The line folds back at corner " + (i + 1) + ".");
          }
          throw new Refusal(
              new StopSubject(road, RADIUS, i - 1),
              corners.get(i),
              "The radius at corner " + (i + 1) + " does not fit the adjoining legs.");
        }
      }
      throw new Refusal(
          new StopSubject(road, LINE),
          corners.getFirst(),
          "The line cannot be laid. " + unfit.getMessage() + ".");
    }
  }

  /// The path may fit its tangents but undo too many cells when walked. On failure, find the first
  /// turn whose outgoing leg causes the walk to fail.
  private static List<Position> walk(
      Name road, List<Position> corners, List<Long> radii, Line line) {
    try {
      return line.stations().stream().map(Path.Cell::at).toList();
    } catch (IllegalArgumentException unfit) {
      for (int i = 1; i < corners.size() - 1; i++) {
        try {
          prefix(corners, radii, i + 1);
        } catch (IllegalArgumentException fault) {
          throw folded(road, corners, i, fault);
        }
      }
      throw new Refusal(
          new StopSubject(road, LINE),
          corners.getFirst(),
          "The line cannot be walked. " + unfit.getMessage() + ".");
    }
  }

  private static Refusal folded(
      Name road, List<Position> corners, int i, IllegalArgumentException fault) {
    return new Refusal(
        new StopSubject(road, LINE, i),
        corners.get(i),
        "The line cannot be walked at corner " + (i + 1) + ". " + fault.getMessage() + ".");
  }

  /// A rounded corner uses the carrier's station rule. For a sharp corner the prefix must survive
  /// the next leg, even when an earlier pass already visited the same column.
  private static List<Integer> locate(
      Name road, List<Position> corners, List<Long> radii, List<Position> walk) {
    var stations = new ArrayList<Integer>();
    stations.add(0);
    for (int i = 1; i < corners.size(); i++) {
      int previous = stations.getLast();
      int station;
      try {
        if (i == corners.size() - 1) {
          station = walk.size() - 1;
        } else if (radii.get(i) > 0 && turn(corners, i)) {
          station = SteppedHeights.cornerStation(walk, corners, radii, i, previous);
        } else {
          station = sharpStation(corners, radii, walk, i);
        }
      } catch (IllegalArgumentException fault) {
        throw folded(road, corners, i, fault);
      }

      if (station <= previous) {
        throw new Refusal(
            new StopSubject(road, LINE, i),
            corners.get(i),
            "The line folds back or shares a station at corner " + (i + 1) + ".");
      }
      stations.add(station);
    }
    return List.copyOf(stations);
  }

  /// The last station of the walk ending here. A fold can undo a part of this walk.
  private static int sharpStation(
      List<Position> corners, List<Long> radii, List<Position> walk, int i) {
    List<Path.Cell> prefix = prefix(corners, radii, i);
    if (prefix.size() > walk.size()) {
      return -1;
    }
    for (int j = 0; j < prefix.size(); j++) {
      if (!prefix.get(j).at().equals(walk.get(j))) {
        return -1;
      }
    }
    return prefix.size() - 1;
  }

  /// Walk up to a written corner, ending there without rounding it.
  private static List<Path.Cell> prefix(List<Position> corners, List<Long> radii, int end) {
    var prefixRadii = new ArrayList<>(radii.subList(0, end));
    prefixRadii.add(0L);
    return new Line(corners.subList(0, end + 1), prefixRadii).stations();
  }

  /// Compare exact fractions on the drawn grade, before moving steps. The height difference and
  /// either cross product can exceed a signed long.
  private void checkGrades(Element road, Element type) {
    Element limits = road.has(MAX_GRADE) ? road : type;
    Rational grade = limits.has(MAX_GRADE) ? limits.number(MAX_GRADE) : new Rational(1, 6);
    if (grade.numerator() < 0) {
      throw new Refusal(
          new StopSubject(limits.name(), MAX_GRADE),
          corners.getFirst(),
          "max_grade must be at least zero.");
    }

    for (int i = 1; i < corners.size(); i++) {
      Position from = corners.get(i - 1);
      Position to = corners.get(i);
      BigInteger rise = BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y())).abs();
      int run = cornerStations.get(i) - cornerStations.get(i - 1);
      BigInteger actual = rise.multiply(BigInteger.valueOf(grade.denominator()));
      BigInteger allowed = BigInteger.valueOf(run).multiply(BigInteger.valueOf(grade.numerator()));
      if (actual.compareTo(allowed) > 0) {
        throw new Refusal(
            new StopSubject(road.name(), LINE, i),
            between(from, to),
            "The line from corner "
                + i
                + " to "
                + (i + 1)
                + " changes height by "
                + rise
                + " in "
                + run
                + " stations, above max_grade "
                + grade.numerator()
                + "/"
                + grade.denominator()
                + ".");
      }
      if (rise.compareTo(BigInteger.valueOf(run)) > 0) {
        throw tooHigh(from, to);
      }
    }
  }

  /// The whole walked band, including the cells filled between offsets.
  List<Path.BandCell> band(long width) {
    try {
      return line.cells(width);
    } catch (IllegalArgumentException unfit) {
      throw new Refusal(
          new StopSubject(road, WIDTH),
          around(),
          "The line cannot carry a deck of width " + width + ". " + unfit.getMessage() + ".");
    }
  }

  /// Place the steps once, using the same deck and corner stations as a carrier.
  List<Position> place(SteppedHeights.Deck deck, long width) {
    int[] at = cornerStations.stream().mapToInt(Integer::intValue).toArray();
    long[] heights = SteppedHeights.place(walk, corners, at, List.of(deck), 1);
    if (heights == null) {
      throw new Refusal(
          new StopSubject(road, LINE),
          around(),
          "The line cannot keep steps to one block at width "
              + width
              + ". Lengthen the climb, widen the turn or narrow the deck.");
    }

    var stations = new ArrayList<Position>(walk.size());
    for (int i = 0; i < walk.size(); i++) {
      Position plan = walk.get(i);
      var cell = new Position(plan.x(), heights[i], plan.z());
      if (i > 0 && Math.abs(heights[i] - heights[i - 1]) > 1) {
        throw tooHigh(stations.getLast(), cell);
      }
      stations.add(cell);
    }

    checkReturns(stations, width);
    return List.copyOf(stations);
  }

  /// An exact revisit at another height always conflicts. For nearby stations use the carrier's
  /// one-pass rule. A bend may reverse x or z without returning over the road.
  private void checkReturns(List<Position> stations, long width) {
    if (corners.stream().allMatch(corner -> corner.y() == corners.getFirst().y())) {
      return;
    }
    int[] turns = turnsThroughStation();
    var buckets = new HashMap<Position, List<Integer>>();
    for (int i = 0; i < stations.size(); i++) {
      Position here = stations.get(i);
      long x = Math.floorDiv(here.x(), width);
      long z = Math.floorDiv(here.z(), width);
      for (long bx = x - 1; bx <= x + 1; bx++) {
        for (long bz = z - 1; bz <= z + 1; bz++) {
          List<Integer> earlier = buckets.get(new Position(bx, 0, bz));
          if (earlier != null) {
            checkPass(stations, i, earlier, width, turns);
          }
        }
      }
      buckets.computeIfAbsent(new Position(x, 0, z), key -> new ArrayList<>()).add(i);
    }
  }

  /// Count actual changes in direction, excluding collinear corners that only change the grade.
  private int[] turnsThroughStation() {
    int[] turns = new int[walk.size()];
    for (int i = 1; i < corners.size() - 1; i++) {
      if (turn(corners, i)) {
        turns[cornerStations.get(i)] = 1;
      }
    }
    for (int i = 1; i < turns.length; i++) {
      turns[i] += turns[i - 1];
    }
    return turns;
  }

  /// A bucket is a width wide on both axes, so only this bucket and the eight around it matter.
  private void checkPass(
      List<Position> stations, int i, List<Integer> earlier, long width, int[] turns) {
    Position here = stations.get(i);
    for (int j : earlier) {
      Position there = stations.get(j);
      if (here.y() != there.y()
          && Math.abs(here.x() - there.x()) <= width
          && Math.abs(here.z() - there.z()) <= width
          && (distance(here, there) == 0 || (i - j > 2 * width && turns[i - 1] - turns[j] > 1))) {
        throw new Refusal(
            new StopSubject(road, LINE),
            between(there, here),
            "The line returns within its width at another height between stations "
                + j
                + " and "
                + i
                + ", at "
                + here
                + ".");
      }
    }
  }

  Refusal tooHigh(Position from, Position to) {
    return new Refusal(
        new StopSubject(road, LINE),
        between(from, to),
        "The line cannot keep steps to one block between " + from + " and " + to + ".");
  }

  /// The extent of the written line for a failure involving the whole deck.
  private Box around() {
    Position min = corners.getFirst();
    Position max = min;
    for (Position corner : corners) {
      min = between(min, corner).min();
      max = between(max, corner).max();
    }
    return new Box(min, max);
  }

  private static Box between(Position a, Position b) {
    return new Box(
        new Position(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
        new Position(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z())));
  }
}
