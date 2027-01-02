package roadways.authoring;

import earthworks.authoring.NaturalGround;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.authoring.RoadDeck.Refusal;
import roadways.authoring.RoadHistory.Survey;

/// The height and water first found under each station, and the cut or fill to reach the pins.
final class RoadGround {
  private final Problem problem;
  private final RoadHistory history;
  private final NaturalGround natural;
  private final Map<Position, Survey> stations = new LinkedHashMap<>();
  private final List<Integer> supports = new ArrayList<>();
  private BitSet railed = new BitSet();
  private final long maxFill;
  private final long maxCut;
  private long fill;
  private long cut;
  private long replaced;
  private @Nullable Position firstHighGround;
  private @Nullable Position unsupportedPin;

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

  /// The surveyed bearing in the first column with ground above the deck, even after a cut.
  @Nullable Position firstHighGround() {
    return firstHighGround;
  }

  Optional<Position> unsupportedPin() {
    return Optional.ofNullable(unsupportedPin);
  }

  /// A station keeps its original survey across a build, even where the earthwork has filled
  /// beneath it. New stations look through the earlier road's writes to the original ground.
  void survey(@Nullable RoadDeck deck, Job job) {
    survey(deck, job, problem.element(), new BitSet());
  }

  void survey(@Nullable RoadDeck deck, Job job, Element captured, BitSet offered) {
    if (deck == null) {
      return;
    }
    List<Position> points = deck.stations();
    for (int i = 0; i < points.size(); i++) {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The road solve was canceled.");
      }
      Position at = points.get(i);
      Survey found = history.survey(at).orElseGet(() -> ground(at, history::original));
      stations.put(at, found);
      int support = support(at, found);
      supports.add(support);
      if (support != 0) {
        requireCarrierRoom(deck, i, support);
      }
      job.progress(i + 1L, points.size());
    }
    var banks = BridgeCover.railStations(problem, captured, problem.element());
    if (deck.widened()) {
      for (int station = banks.nextSetBit(0);
          station >= 0;
          station = banks.nextSetBit(station + 1)) {
        deck.requireCarrierRoom(station, station);
      }
    }
    banks.or(offered);
    railed = deck.railRule().stations(supports.size(), this::support, banks);
  }

  BitSet railed() {
    return railed;
  }

  /// Ask about this peer's written carriers rather than borrowing the target's bridge coverage.
  BitSet peerBanks(RoadDeck peer) {
    var host = problem.peer(new Name("road"), peer.name());
    return host.map(road -> BridgeCover.railStations(problem, road, road)).orElseGet(BitSet::new);
  }

  /// A peer can require a rail at a formerly occupied layer before its own solve. Its written
  /// center uses the same first survey as the target, without adding a new station to this road.
  int peerSupport(Position at) {
    return support(at, history.survey(at).orElseGet(() -> ground(at, history::original)));
  }

  int support(int station) {
    return supports.get(station);
  }

  /// Only the owned standing columns contribute pins and earthwork measurements.
  List<RoadDeck.Column> standing(@Nullable RoadDeck deck) {
    if (deck == null) {
      return List.of();
    }
    return deck.ownedColumns().stream().filter(column -> support(column.station()) == 0).toList();
  }

  /// Original center bearing and limits for explaining a blocked lane over low ground.
  record Bank(Position center, int ground, long maxFill, long maxCut, boolean retained) {}

  /// A standing rail still needs a pin. Only actual hanging bases may rely on a carrier.
  record Bases(
      Map<Position, Integer> hanging,
      Set<Position> standingRails,
      Function<Position, Optional<Bank>> bank) {
    Bases(Map<Position, Integer> hanging, Set<Position> standingRails) {
      this(hanging, standingRails, at -> Optional.empty());
    }

    boolean hasRailBases() {
      return !hanging.isEmpty() || !standingRails.isEmpty();
    }

    boolean canRail(Position at) {
      return hanging.containsKey(at) || standingRails.contains(at);
    }
  }

  /// Keep the reason for each hanging base and the railed standing bases separately.
  Bases bases(@Nullable RoadDeck deck) {
    var result = new LinkedHashMap<Position, Integer>();
    var standingRails = new HashSet<Position>();
    if (deck != null) {
      for (var column : deck.ownedColumns()) {
        int support = support(column.station());
        if (support != 0) {
          result.put(column.at(), support);
        } else if (railed.get(column.station())) {
          standingRails.add(column.at());
        }
      }
    }
    return new Bases(result, standingRails, at -> bank(deck, at));
  }

  /// Look up the station that owns the blocked lane only when a clearance stop needs it.
  private Optional<Bank> bank(@Nullable RoadDeck deck, Position base) {
    if (deck == null) {
      return Optional.empty();
    }
    for (var column : deck.ownedColumns()) {
      if (!column.at().equals(base) || column.strip().use() != RoadDeck.Use.DRIVE) {
        continue;
      }
      var center = deck.stations().get(column.station());
      var survey = Objects.requireNonNull(stations.get(center));
      if (support(column.station()) == 1 && survey.height() != Integer.MIN_VALUE) {
        return Optional.of(
            new Bank(center, survey.height(), maxFill, maxCut, history.survey(center).isPresent()));
      }
    }
    return Optional.empty();
  }

  /// A slanted cross section can reach high ground a few stations before the center reaches it.
  /// This only explains a clearance stop.
  boolean slantedCliff(RoadDeck deck, Position at) {
    for (var column : deck.ownedColumns()) {
      Position base = column.at();
      if (base.x() != at.x() || base.z() != at.z()) {
        continue;
      }
      int station = column.station();
      return (slantedJoint(deck, station, -1) || slantedJoint(deck, station, 1))
          && peerSupport(base) == 3;
    }
    return false;
  }

  /// Look for a change from bridge to tunnel within the reach of the deck, in either direction.
  private boolean slantedJoint(RoadDeck deck, int station, int direction) {
    int neighbor = station;
    for (long distance = 0; distance <= deck.width() / 2; distance++) {
      neighbor += direction;
      if (neighbor < 0 || neighbor >= supports.size() || support(neighbor) == 0) {
        return false;
      }
      if (support(neighbor) == 3) {
        return slantedSegment(deck, Math.min(station, neighbor), Math.max(station, neighbor));
      }
    }
    return false;
  }

  /// Use the written segment, since individual steps of a slant can run along x or z.
  private boolean slantedSegment(RoadDeck deck, int first, int last) {
    for (int i = 1; i < deck.cornerStations().size(); i++) {
      if (first >= deck.cornerStations().get(i - 1) && last <= deck.cornerStations().get(i)) {
        Position from = deck.corners().get(i - 1);
        Position to = deck.corners().get(i);
        return from.x() != to.x() && from.z() != to.z();
      }
    }
    return false;
  }

  /// Read back the survey and every station assignment, including columns surrendered to a peer.
  void verify(@Nullable RoadDeck deck, RoadDetail detail) {
    if (deck == null) {
      return;
    }
    if (detail.stations().size() != supports.size()
        || detail.columns().size() != deck.columns().size()) {
      throw new IllegalArgumentException("The saved road differs from the surveyed deck.");
    }
    for (int i = 0; i < supports.size(); i++) {
      var saved = detail.stations().get(i);
      var at = deck.stations().get(i);
      if (!saved.at().equals(at)
          || saved.ground() != Objects.requireNonNull(stations.get(at)).height()
          || saved.support() != support(i)
          || saved.carrier() != null) {
        throw new IllegalArgumentException("The saved support differs at station " + i + ".");
      }
    }
    var saved = detail.columns().iterator();
    for (var column :
        deck.columns().stream()
            .sorted((a, b) -> RoadSolver.ORDER.compare(a.at(), b.at()))
            .toList()) {
      var actual = saved.next();
      if (!actual.at().equals(column.at())
          || actual.station() != column.station()
          || !actual.winner().equals(deck.winner(column))) {
        throw new IllegalArgumentException("The saved deck differs at " + column.at() + ".");
      }
    }
  }

  /// Report every maximal run even if another road wins all of its columns.
  String spans(BridgeReview bridges, TunnelReview tunnels) {
    var summary = new StringBuilder();
    int first = 0;
    while (first < supports.size()) {
      int support = support(first);
      int end = first + 1;
      while (end < supports.size() && support(end) == support) {
        end++;
      }
      if (support != 0) {
        String label =
            end == first + 1 ? "station " + first : "stations " + first + " to " + (end - 1);
        summary
            .append(" Hangs ")
            .append(reason(support))
            .append(" at ")
            .append(label)
            .append(support == 3 ? tunnels.need(first, end) : bridges.need(first, end));
      }
      first = end;
    }
    return summary
        .append(" Maximum fill ")
        .append(maxFill)
        .append(" blocks. Maximum cut ")
        .append(maxCut)
        .append(" blocks.")
        .toString();
  }

  /// Every junction column stands, including the corners outside the original road bands. Survey
  /// these at deck height, keeping the first bearing even where a fitted earthwork has moved it.
  void surveyJunction(List<? extends StandingColumn> columns, Job job) {
    for (var column : columns) {
      if (job.cancelled()) {
        throw new IllegalArgumentException("The junction solve was canceled.");
      }
      Position at = column.at();
      stations.put(at, standingJunction(at));
      job.progress(stations.size(), columns.size());
    }
  }

  /// The same bearing rule applies to a proposed move. A trial never records stations or publishes
  /// progress for a solution the builder has not requested.
  void checkJunction(List<? extends StandingColumn> columns, JunctionLimit limit) {
    for (var column : columns) {
      limit.poll();
      standingJunction(column.at());
    }
  }

  /// During a road solve the junction's kit and full solution are unavailable. Its original bearing
  /// still comes from the shared record and the capture under every outline column.
  static void checkPeerJunction(
      Problem problem, JunctionOutline trial, int clearance, JunctionLimit limit) {
    RoadHistory.Saved saved;
    try {
      saved = RoadHistory.Saved.read(problem);
    } catch (LoweringRefusal invalid) {
      throw JunctionOutline.stop(
          trial.name(), trial.center(), "The recorded ground cannot be verified.");
    }
    var settings = RoadSettings.read(problem);
    var natural = NaturalGround.read(problem);
    for (var column : trial.columns()) {
      limit.poll();
      var at = column.at();
      var found = saved.catalog().surveys.get(GroundWire.column(at));
      if (found == null) {
        try {
          found = ground(problem, natural, at, cell -> saved.original(problem, cell));
        } catch (IllegalStateException missing) {
          throw JunctionOutline.stop(trial.name(), at, "The capture misses the proposed crossing.");
        }
      }
      requireStanding(trial.name(), at, support(at, found, settings.fill(), settings.cut()));
      checkPeerRoom(problem, trial.name(), column, clearance, saved.catalog(), natural, limit);
    }
  }

  /// The peer's kit is unavailable. Check the space above the walked surface against the capture,
  /// allowing natural cover and exact recorded placements that can take part in a handover.
  private static void checkPeerRoom(
      Problem problem,
      Name name,
      JunctionOutline.Column column,
      int clearance,
      GroundCatalog catalog,
      NaturalGround natural,
      JunctionLimit limit) {
    var base = column.at();
    long highest = Math.min(problem.bounds().max().y(), column.top() + clearance);
    for (long y = column.top() + 1; y <= highest; y++) {
      limit.poll();
      var at = new Position(base.x(), y, base.z());
      BlockState state;
      try {
        state =
            problem
                .world()
                .blockState(Math.toIntExact(at.x()), Math.toIntExact(y), Math.toIntExact(at.z()));
      } catch (IllegalStateException missing) {
        throw JunctionOutline.stop(name, at, "The capture misses the proposed crossing.");
      }
      var entry = catalog.entries.get(at);
      if (!RoadCheck.air(state)
          && natural.kindOf(state) == NaturalGround.Kind.NONE
          && (entry == null || !entry.target().equals(state))) {
        throw JunctionOutline.stop(name, at, "The proposed crossing needs clear space.");
      }
    }
  }

  private Survey standingJunction(Position at) {
    Survey found = history.survey(at).orElseGet(() -> ground(at, history::original));
    requireStanding(problem.element().name(), at, support(at, found));
    return found;
  }

  private static void requireStanding(Name name, Position at, int support) {
    if (support != 0) {
      throw JunctionOutline.stop(
          name,
          at,
          "Junction "
              + name.text()
              + " would hang "
              + reason(support)
              + " at "
              + Refusal.coordinates(at)
              + ". Move the meeting or change its standing limits.");
    }
  }

  /// Count from the column the finished history will retain. A newly occupied elevation may record
  /// a new original in that column, even when the previous road had a different layer.
  void measure(List<? extends StandingColumn> columns) {
    measure(columns, Map.of());
  }

  /// Use the checked placement's additional layers for the road's standing columns.
  void measure(List<? extends StandingColumn> columns, Map<Position, Long> peaks) {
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
        // The pin remains under the deck even when a bank railing occupies another layer.
        long top = peaks.getOrDefault(at, column.top());
        replaced += Math.min(bearing, top) - pin;
        if (firstHighGround == null && bearing > top) {
          firstHighGround = new Position(at.x(), bearing, at.z());
        }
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

  private int support(Position at, Survey found) {
    return support(at, found, maxFill, maxCut);
  }

  private static int support(Position at, Survey found, long maxFill, long maxCut) {
    if (found.water()) {
      return 2;
    }
    if (found.height() == Integer.MIN_VALUE || at.y() - found.height() > maxFill) {
      return 1;
    }
    return found.height() - at.y() > maxCut ? 3 : 0;
  }

  private static String reason(int support) {
    return switch (support) {
      case 1 -> "over low ground";
      case 2 -> "over water";
      case 3 -> "through high ground";
      default -> throw new IllegalArgumentException("Expected a hanging station.");
    };
  }

  /// A tapered approach must stand. The bridge limit applies to the full written deck.
  static void requireCarrierRoom(RoadDeck deck, int station, int support) {
    Position at = deck.stations().get(station);
    deck.requireCarrierRoom(station, station);
    var end = deck.taperedEnd(station);
    if (end.isPresent()) {
      var point = end.orElseThrow();
      int corner = point.equals(deck.corners().getFirst()) ? 0 : deck.corners().size() - 1;
      throw new Refusal(
          new StopSubject(deck.name(), new Name("line"), corner),
          at,
          "Road "
              + deck.name().text()
              + " hangs "
              + reason(support)
              + " at station "
              + station
              + " inside its taper. Move the "
              + (corner == 0 ? "first" : "last")
              + " end at "
              + Refusal.coordinates(point)
              + " so the taper stands on the ground.");
    }
    if (support != 3 && deck.width() > 33) {
      throw new Refusal(
          new StopSubject(deck.name(), new Name("width")),
          at,
          "A bridge can carry at most 33 blocks. Road "
              + deck.name().text()
              + " is "
              + deck.width()
              + " blocks wide at station "
              + station
              + ". Narrow the road or move the line onto standing ground.");
    }
  }

  /// Look past vegetation and built blocks. The road cannot use water as a bearing layer.
  private Survey ground(Position at, Function<Position, BlockState> originalBlock) {
    return ground(problem, natural, at, originalBlock);
  }

  private static Survey ground(
      Problem problem,
      NaturalGround natural,
      Position at,
      Function<Position, BlockState> originalBlock) {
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
}
