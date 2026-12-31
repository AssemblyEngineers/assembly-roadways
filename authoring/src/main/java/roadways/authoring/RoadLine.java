package roadways.authoring;

import earthworks.authoring.Line;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDeck.Refusal;
import urban_infrastructure.Solved;
import urban_infrastructure.SteppedHeights;

/// The written line and the station of each corner, before the deck determines the steps.
record RoadLine(
    Name road,
    List<Position> corners,
    List<Long> radii,
    Line line,
    Rational grade,
    List<Position> walk,
    List<Integer> cornerStations) {
  static final long MAX_RADIUS = 33_554_432;
  private static final Name LINE = new Name("line");
  static final Name RADIUS = new Name("radius");
  private static final Name WIDTH = new Name("width");
  private static final Name MIN_RADIUS = new Name("min_radius");
  private static final Name MAX_GRADE = new Name("max_grade");

  /// Write a road's line value in design order for an edit or a review.
  static String cornerText(List<Position> corners) {
    return corners.stream()
        .map(p -> "[" + p.x() + ", " + p.y() + ", " + p.z() + "]")
        .collect(Collectors.joining(", ", "[", "]"));
  }

  /// Read the limits even when the road is straight or level. A written zero overrides the type.
  static RoadLine read(Element road, Element type) {
    List<Position> corners = List.copyOf(road.positions(LINE));
    checkCorners(road.name(), corners);
    var limits = limits(road, type, corners.getFirst());
    List<Long> radii = radii(road, limits.minimum(), corners);
    return draw(road.name(), corners, radii, limits.grade());
  }

  /// The draft can change its corners without consulting the captured members again.
  record Limits(long minimum, Rational grade) {
    RoadLine proposed(Name name, List<Position> corners, List<Long> inner, boolean written) {
      checkCorners(name, corners);
      return draw(name, corners, radii(name, corners, inner, written, minimum), grade);
    }
  }

  static Limits limits(@Nullable Element road, Element type, Position start) {
    long minimum = minimumRadius(type, start);
    Rational grade = maximumGrade(type, start);
    if (road != null && road.has(MIN_RADIUS)) {
      minimum = minimumRadius(road, start);
    }
    if (road != null && road.has(MAX_GRADE)) {
      grade = maximumGrade(road, start);
    }
    return new Limits(minimum, grade);
  }

  /// Walk proposed corners with the same limits as a road using its type's defaults.
  static RoadLine proposed(Name road, Element type, List<Position> corners, List<Long> inner) {
    checkCorners(road, corners);
    Position start = corners.getFirst();
    long minimum = minimumRadius(type, start);
    Rational grade = maximumGrade(type, start);
    return draw(road, corners, radii(road, corners, inner, true, minimum), grade);
  }

  private static RoadLine draw(
      Name road, List<Position> corners, List<Long> radii, Rational grade) {
    Line line = lay(road, corners, radii);
    List<Position> walk = walk(road, corners, radii, line);
    List<Integer> stations = locate(road, corners, radii, walk);

    var result = new RoadLine(road, corners, radii, line, grade, walk, stations);
    result.checkGrades(grade);
    return result;
  }

  /// Walk the opposite writing order against the same limits and corner radii.
  RoadLine reversed() {
    return draw(road, corners.reversed(), radii.reversed(), grade);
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

  /// Validate the type's limits even if the road supplies its own.
  static long minimumRadius(Element limits, Position start) {
    long minimum = limits.has(MIN_RADIUS) ? limits.integer(MIN_RADIUS) : 0;
    if (minimum < 0 || minimum > MAX_RADIUS) {
      throw new Refusal(
          new StopSubject(limits.name(), MIN_RADIUS),
          start,
          "min_radius must be between 0 and " + MAX_RADIUS + ", got " + minimum + ".");
    }
    return minimum;
  }

  static Rational maximumGrade(Element limits, Position start) {
    Rational grade = limits.has(MAX_GRADE) ? limits.number(MAX_GRADE) : new Rational(1, 6);
    if (grade.numerator() < 0) {
      throw new Refusal(
          new StopSubject(limits.name(), MAX_GRADE), start, "max_grade must be at least zero.");
    }
    return grade;
  }

  /// Expand the optional inner radii to the full list that a walked line takes.
  private static List<Long> radii(Element road, long minimum, List<Position> corners) {
    boolean written = road.has(RADIUS);
    List<Long> inner = written ? road.integers(RADIUS) : List.of();
    return radii(road.name(), corners, inner, written, minimum);
  }

  private static List<Long> radii(
      Name road, List<Position> corners, List<Long> inner, boolean written, long minimum) {
    if (written && inner.size() != corners.size() - 2) {
      throw new Refusal(
          new StopSubject(road, RADIUS),
          corners.getFirst(),
          "The line needs one radius per inner corner, " + (corners.size() - 2) + " in all.");
    }

    var radii = new ArrayList<Long>();
    radii.add(0L);
    for (int i = 1; i < corners.size() - 1; i++) {
      long radius = written ? inner.get(i - 1) : 0;
      var subject = written ? new StopSubject(road, RADIUS, i - 1) : new StopSubject(road, RADIUS);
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
  static boolean turn(List<Position> corners, int i) {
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
  private void checkGrades(Rational grade) {
    for (int i = 1; i < corners.size(); i++) {
      Position from = corners.get(i - 1);
      Position to = corners.get(i);
      BigInteger rise = BigInteger.valueOf(to.y()).subtract(BigInteger.valueOf(from.y())).abs();
      int run = cornerStations.get(i) - cornerStations.get(i - 1);
      BigInteger actual = rise.multiply(BigInteger.valueOf(grade.denominator()));
      BigInteger allowed = BigInteger.valueOf(run).multiply(BigInteger.valueOf(grade.numerator()));
      if (actual.compareTo(allowed) > 0) {
        throw new Refusal(
            new StopSubject(road, LINE, i),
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

  /// A terminal remains open along its written leg even when an offset ends behind the center.
  static boolean endFace(
      Position at, Position side, Position start, Position finish, List<Position> corners) {
    return at.equals(start) && pointsOut(at, side, corners.getFirst(), corners.get(1))
        || at.equals(finish)
            && pointsOut(at, side, corners.getLast(), corners.get(corners.size() - 2));
  }

  private static boolean pointsOut(Position at, Position side, Position end, Position next) {
    return (side.x() - at.x()) * (end.x() - next.x()) + (side.z() - at.z()) * (end.z() - next.z())
        > 0;
  }

  /// The ends of each offset form the two terminal cross-sections. A slanted offset can begin
  /// nearer an interior station than the written end of the centerline.
  record Terminals(Set<Position> start, Set<Position> finish) {}

  static Terminals terminals(Line line, long width) {
    var start = new LinkedHashSet<Position>();
    var finish = new LinkedHashSet<Position>();
    for (long offset = -width / 2; offset <= width / 2; offset++) {
      var cells = line.path().cells(offset);
      start.add(cells.getFirst().at());
      finish.add(cells.getLast().at());
    }
    return new Terminals(start, finish);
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
      Position station = walk.get(i);
      var cell = new Position(station.x(), heights[i], station.z());
      if (i > 0 && Math.abs(heights[i] - heights[i - 1]) > 1) {
        throw tooHigh(stations.getLast(), cell);
      }
      stations.add(cell);
    }

    checkReturns(stations, width);
    return List.copyOf(stations);
  }

  /// A grade point on a straight leg does not split the sweep into two passes.
  private List<Integer> turnEnds() {
    var ends = new ArrayList<Integer>();
    for (int i = 1; i < corners.size() - 1; i++) {
      if (turn(corners, i)) {
        ends.add(i);
      }
    }
    ends.add(corners.size() - 1);
    return ends;
  }

  /// If each axis advances only toward the end, the line cannot double back. This includes straight
  /// stretches and turns through a quadrant in either direction. A zero total on an axis requires
  /// every leg to stay level on that axis.
  private boolean monotone() {
    Position start = corners.getFirst();
    Position end = corners.getLast();
    int xDirection = Long.compare(end.x(), start.x());
    int zDirection = Long.compare(end.z(), start.z());
    for (int i = 1; i < corners.size(); i++) {
      Position from = corners.get(i - 1);
      Position to = corners.get(i);
      int x = Long.compare(to.x(), from.x());
      int z = Long.compare(to.z(), from.z());
      if ((x != 0 && x != xDirection) || (z != 0 && z != zDirection)) {
        return false;
      }
    }
    return true;
  }

  /// Exact revisits conflict even inside a single leg. Elsewhere a return requires two
  /// non-neighboring stretches of the actual swept deck to cover the same column.
  private void checkReturns(List<Position> stations, long width) {
    if (corners.stream().allMatch(corner -> corner.y() == corners.getFirst().y())) {
      return;
    }

    var center = new HashMap<Position, Long>();
    for (int i = 0; i < walk.size(); i++) {
      Position column = walk.get(i);
      long height = stations.get(i).y();
      Long earlier = center.putIfAbsent(column, height);
      if (earlier != null && earlier != height) {
        throw crossing(column, earlier, height);
      }
    }

    if (monotone()) {
      return;
    }
    List<Integer> ends = turnEnds();
    if (ends.size() >= 3) {
      checkPasses(stations, width, ends);
    }
  }

  /// Follow each full offset in travel order. A corner cuts off the offset of the preceding leg, so
  /// an independent square-ended band would include columns it never actually walks.
  private void checkPasses(List<Position> stations, long width, List<Integer> ends) {
    var legs = new ArrayList<LinkedHashSet<Position>>();
    for (int i = 0; i < ends.size(); i++) {
      legs.add(new LinkedHashSet<>());
    }
    for (long offset = -(width / 2); offset <= width / 2; offset++) {
      List<Path.Cell> cells;
      try {
        cells = line.path().cells(offset);
      } catch (IllegalArgumentException unfit) {
        throw new Refusal(
            new StopSubject(road, WIDTH),
            around(),
            "The deck cannot be walked at offset " + offset + ". " + unfit.getMessage() + ".");
      }
      // Both ends of the road still have an offset when a tight U folds it down to one cell.
      legs.getFirst().add(cells.getFirst().at());
      int start = 0;
      for (int i = 0; i < ends.size(); i++) {
        int corner = ends.get(i);
        int end =
            i == ends.size() - 1 ? cells.size() - 1 : offsetCorner(cells, offset, corner, start);
        // The inside offset can collapse an entire leg. Count each occurrence once, even
        // when two consecutive turns land on the same cell of this offset.
        for (int j = start; j < end; j++) {
          legs.get(i).add(cells.get(j).at());
        }
        if (i > 0 && i + 1 < ends.size() && end == start) {
          Position at = cells.get(start).at();
          if (foldedAcross(at, ends.get(i - 1), corner)) {
            legs.get(i - 1).add(at);
            legs.get(i + 1).add(at);
          }
        }
        start = end;
      }
      legs.getLast().add(cells.getLast().at());
    }

    var visits = new HashMap<Position, Visit>();
    int from = 0;
    for (int i = 0; i < legs.size(); i++) {
      int to = ends.get(i);
      checkVisits(stations, visits, i, from, to, List.copyOf(legs.get(i)));
      from = to;
    }
  }

  /// When an offset folds a middle leg away, the cell at the fold can belong to both arms of a U.
  /// Require opposing parallel arms and the same signed offset from both. An ordinary inside corner
  /// also collapses cells but has only one pass through its turn.
  private boolean foldedAcross(Position at, int first, int second) {
    Position a = corners.get(first);
    Position b = corners.get(second);
    Position before = corners.get(first - 1);
    Position after = corners.get(second + 1);
    long dx = a.x() - before.x();
    long dz = a.z() - before.z();
    long nextX = after.x() - b.x();
    long nextZ = after.z() - b.z();
    if (dx * nextZ != dz * nextX || dx * nextX + dz * nextZ >= 0) {
      return false;
    }
    // The common normal through the cell bisects the two parallel lines.
    return dx * (2 * at.z() - a.z() - b.z()) == dz * (2 * at.x() - a.x() - b.x());
  }

  /// Locate a corner along an offset rather than on a later pass near the same corner. The prefix
  /// ending at the next corner bounds the search where the next turn cuts it short.
  private int offsetCorner(List<Path.Cell> cells, long offset, int corner, int start) {
    int end = offsetEnd(cells, offset, corner + 1, start);
    Position target = walk.get(cornerStations.get(corner));
    int nearest = start;
    long best = Long.MAX_VALUE;
    for (int j = start; j <= end; j++) {
      Position at = cells.get(j).at();
      long dx = at.x() - target.x();
      long dz = at.z() - target.z();
      long distance = dx * dx + dz * dz;
      if (distance < best) {
        best = distance;
        nearest = j;
      }
    }
    return nearest;
  }

  /// The trimmed prefix can fold when the full offset fits. In that case search the remaining walk
  /// itself, which has already passed the full band check.
  private int offsetEnd(List<Path.Cell> cells, long offset, int next, int start) {
    if (next == corners.size() - 1) {
      return cells.size() - 1;
    }
    var cutRadii = new ArrayList<>(radii.subList(0, next));
    cutRadii.add(0L);
    try {
      var cut = new Line(corners.subList(0, next + 1), cutRadii);
      List<Path.Cell> prefix = cut.path().cells(offset);
      int end = start;
      while (end + 1 < prefix.size()
          && end + 1 < cells.size()
          && prefix.get(end + 1).at().equals(cells.get(end + 1).at())) {
        end++;
      }
      return end;
    } catch (IllegalArgumentException unfit) {
      return cells.size() - 1;
    }
  }

  /// Each run or leg uses its own nearest station, with ties going to the earlier one.
  private void checkVisits(
      List<Position> stations,
      Map<Position, Visit> visits,
      int run,
      int from,
      int to,
      List<Position> columns) {
    List<Position> part = stations.subList(cornerStations.get(from), cornerStations.get(to) + 1);
    int[] nearest = SteppedHeights.stationsOf(part, columns);
    for (int i = 0; i < columns.size(); i++) {
      Position column = columns.get(i);
      long height = part.get(nearest[i]).y();
      Visit first = visits.get(column);
      if (first == null) {
        visits.put(column, new Visit(run, height, null));
      } else {
        compareVisit(visits, column, first, run, height);
      }
    }
  }

  /// Retain the first height and the first different height. A difference between adjacent runs is
  /// normal at their shared corner. Any later run must agree with all non-neighbors.
  private record Visit(int run, long height, @Nullable Visit different) {}

  private void compareVisit(
      Map<Position, Visit> visits, Position column, Visit first, int run, long height) {
    if (first.height() != height) {
      if (run - first.run() > 1) {
        throw crossing(column, first.height(), height);
      }
      visits.put(column, new Visit(first.run(), first.height(), new Visit(run, height, null)));
    } else if (first.different() != null && run - first.different().run() > 1) {
      throw crossing(column, first.different().height(), height);
    }
  }

  private Refusal crossing(Position column, long earlier, long later) {
    var a = new Position(column.x(), earlier, column.z());
    var b = new Position(column.x(), later, column.z());
    return new Refusal(
        new StopSubject(road, LINE),
        between(a, b),
        "The line returns over itself at another height at ["
            + column.x()
            + ", "
            + column.z()
            + "], at heights "
            + earlier
            + " and "
            + later
            + ".");
  }

  Refusal tooHigh(Position from, Position to) {
    return new Refusal(
        new StopSubject(road, LINE),
        between(from, to),
        "The line cannot keep steps to one block between "
            + Refusal.coordinates(from)
            + " and "
            + Refusal.coordinates(to)
            + ".");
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

  static Box between(Position a, Position b) {
    return new Box(
        new Position(Math.min(a.x(), b.x()), Math.min(a.y(), b.y()), Math.min(a.z(), b.z())),
        new Position(Math.max(a.x(), b.x()), Math.max(a.y(), b.y()), Math.max(a.z(), b.z())));
  }
}
