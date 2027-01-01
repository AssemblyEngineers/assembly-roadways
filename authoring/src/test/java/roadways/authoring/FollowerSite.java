package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.LoweredSlot;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.ProposedView;
import org.assemblyengine.authoring.api.SlotPoint;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.Anchor;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Path;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import roadways.RoadPlan;

/// A level capture with real road solves and an accepted AERP payload. Stale passes compare the
/// recorded peer digests and the accepted plan bytes.
final class FollowerSite {
  static final Name PLAN = new Name("valley");
  static final Name TYPE = new Name("custom");
  static final Name LINE = new Name("line");
  static final Name RADIUS = new Name("radius");
  static final Name FOLLOWS = new Name("follows");
  static final Name MOVE = new Name("move");
  static final BlockState WALL =
      new BlockState(
          "minecraft:stone_brick_wall",
          Map.of("east", "none", "west", "none", "up", "true", "waterlogged", "false"));
  static final BlockState FENCE =
      new BlockState(
          "minecraft:oak_fence", Map.of("east", "false", "west", "false", "waterlogged", "false"));
  static final BlockState PAVING = new BlockState("minecraft:stone_bricks", Map.of());
  static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  static final BlockState SOIL = new BlockState("minecraft:dirt", Map.of());
  private static final Box BOUNDS = new Box(new Position(-64, 40, -64), new Position(64, 100, 64));
  private static final RoadSettings SETTINGS = new RoadSettings(0, 6, 8, 4);
  private static final List<Name> MAIN = List.of(new Name("main_a"), new Name("main_b"));
  private static final Name PATTERN = new Name("pattern");
  private final Map<String, ByteBuffer> stores = new TreeMap<>();
  private final Map<Position, Name> owners = new TreeMap<>();
  private final Map<Position, BlockState> built = new TreeMap<>();
  private final Map<String, Road> roads = new TreeMap<>();
  private final Element type;
  private Position strandedPaving;
  private Position strandedBlock;
  private boolean strandedByWithdrawal;

  FollowerSite() {
    this(0);
  }

  FollowerSite(int use) {
    this(use, 0);
  }

  FollowerSite(int use, long up) {
    this(
        RoadMembers.type(
            RoadMembers.strip(
                Map.of(
                    "name", new Name("lane"), "use", use, "paint", new Name("brick"), "up", up))));
  }

  FollowerSite(Element section) {
    type =
        CapturedView.forward(
            Element.class,
            section,
            (method, args) -> method.equals("digest") ? digest(TYPE) : null);
  }

  final Job job =
      new Job() {
        @Override
        public void progress(long done, long total) {
          assertTrue(done <= total);
        }

        @Override
        public void progress(long done) {
          assertTrue(done >= 0);
        }

        @Override
        public boolean cancelled() {
          return false;
        }
      };
  private Element source;
  private ByteBuffer planBytes;

  /// The design digest changes exactly when the written members change.
  static final class Road {
    final Name name;
    final Map<Name, ByteBuffer> files = new TreeMap<>(java.util.Comparator.comparing(Name::text));
    List<Position> corners;
    List<Long> radii;
    Name turn;
    boolean follows = true;
    long width = 1;
    long minimum;
    BlockState paving = PAVING;
    BlockState step = PAVING;
    BlockState railing = PAVING;
    List<ByteBuffer> observed;
    ByteBuffer observedTarget;
    List<Edit> predicted = List.of();
    ByteBuffer lastPlan;
    List<ByteBuffer> lastPeers;

    Road(String name, List<Position> corners, Name turn) {
      this.name = new Name(name);
      this.corners = corners;
      this.turn = turn;
    }

    ByteBuffer digest() {
      return FollowerSite.digest(
          List.of(
              name,
              corners,
              Optional.ofNullable(radii),
              width,
              paving,
              step,
              railing,
              follows,
              Optional.ofNullable(turn)));
    }

    /// Match the worker's prediction to a fresh digest of the accepted members.
    ByteBuffer predict(List<?> changes) {
      predicted = changes.stream().map(Edit.class::cast).toList();
      var target = new Road(name.text(), corners, turn);
      target.follows = follows;
      target.width = width;
      target.paving = paving;
      target.step = step;
      target.railing = railing;
      target.apply(predicted);
      return target.digest();
    }

    void apply(List<Edit> edits) {
      assertEquals(List.of(LINE, RADIUS), edits.stream().map(Edit::member).toList());
      String line = edits.getFirst().text();
      String radius = edits.getLast().text();
      var points = new ArrayList<Position>();
      for (String triplet : line.substring(2, line.length() - 2).split("\\], \\[")) {
        String[] xyz = triplet.split(", ");
        points.add(
            new Position(Long.parseLong(xyz[0]), Long.parseLong(xyz[1]), Long.parseLong(xyz[2])));
      }
      corners = points;
      radii =
          radius.equals("[]")
              ? List.of()
              : java.util.Arrays.stream(radius.substring(1, radius.length() - 1).split(", "))
                  .map(Long::valueOf)
                  .toList();
    }
  }

  Road road(String name) {
    return roads.get(name);
  }

  Road road(String name, List<Position> line, String turn) {
    var road = new Road(name, line, turn == null ? null : new Name(turn));
    roads.put(name, road);
    return road;
  }

  /// Publish a named test plan independently of the follower.
  void interchange(RoadPlan.Line... lines) throws LoweringRefusal {
    var design = digest(MAIN);
    var bytes =
        PlanWriter.write(
            new PlanWriter.Plan(
                PLAN,
                design,
                SETTINGS,
                input(PATTERN),
                input(TYPE),
                MAIN.stream().map(FollowerSite::input).toList(),
                List.of(lines),
                List.of()));
    source =
        CapturedView.forward(
            Element.class,
            RoadMembers.element(
                PLAN.text(),
                Map.of(
                    "solved",
                    bytes,
                    "type",
                    PATTERN,
                    "roads",
                    MAIN,
                    "ramp",
                    TYPE,
                    "width",
                    (long) lines[0].width())),
            (method, args) ->
                switch (method) {
                  case "digest" -> design.duplicate();
                  case "dataFile" -> bytes.duplicate();
                  case "digestOf" ->
                      digest(
                          args.length == 1
                              ? args[0].equals(new Name("type")) ? PATTERN : TYPE
                              : MAIN.get((int) args[1]));
                  case "setting" -> setting((Name) args[0]);
                  default -> null;
                });
    planBytes = bytes.duplicate();
  }

  void route(RouteFixture fixture) {
    var outcome = fixture.solve();
    var result = assertInstanceOf(Solution.class, outcome, outcome.toString());
    source = fixture.problem().element();
    fixture.members.put("solved", result.data());
    planBytes = result.data();
  }

  private static PlanWriter.Input input(Name name) {
    return new PlanWriter.Input(name, digest(name));
  }

  private static ByteBuffer digest(Object value) {
    return ByteBuffer.wrap(
        RoadFiles.digest(ByteBuffer.wrap(value.toString().getBytes(StandardCharsets.UTF_8))));
  }

  private static Setting setting(Name name) {
    return CapturedView.forward(
        Setting.class,
        null,
        (method, args) ->
            switch (method) {
              case "choiceOrDefault" -> 0;
              case "has" -> false;
              case "integerOrDefault" ->
                  switch (name.text()) {
                    case "max_fill" -> 6L;
                    case "max_cut" -> 8L;
                    case "clear_over_road" -> 4L;
                    default -> throw new AssertionError(name);
                  };
              default -> throw new AssertionError(method);
            });
  }

  private Element element(Road road) {
    return CapturedView.forward(
        Element.class,
        null,
        (method, args) ->
            switch (method) {
              case "name" -> args == null ? road.name : road.turn;
              case "positions" -> road.corners;
              case "integers" -> road.radii;
              case "integer" -> args[0].equals(new Name("min_radius")) ? road.minimum : road.width;
              case "element" ->
                  args[0].equals(FOLLOWS) ? source == null ? PLAN : source.name() : TYPE;
              case "has" ->
                  road.files.containsKey(args[0])
                      || args[0].equals(new Name("min_radius")) && road.minimum > 0
                      || args[0].equals(FOLLOWS) && road.follows
                      || args[0].equals(MOVE) && road.turn != null
                      || args[0].equals(RADIUS) && road.radii != null;
              case "digest" -> road.digest();
              case "digestOf" ->
                  args[0].equals(FOLLOWS)
                      ? ByteBuffer.wrap(RoadFiles.digest(planBytes))
                      : digest(TYPE);
              case "dataFile" -> road.files.get(args[0]).duplicate();
              case "dataFileDigest" ->
                  args[0].equals(new Name("kit"))
                      ? digest(List.of(road.paving, road.step, road.railing))
                      : ByteBuffer.wrap(RoadFiles.digest(road.files.get(args[0])));
              case "setting" -> setting((Name) args[0]);
              case "kitOrDefault" ->
                  CapturedView.forward(
                      Kit.class,
                      null,
                      (key, values) ->
                          switch (key) {
                            case "hasRole" -> true;
                            case "role" ->
                                switch (((Name) values[0]).text()) {
                                  case "railing" -> road.railing;
                                  case "step" -> road.step;
                                  default -> road.paving;
                                };
                            default -> throw new AssertionError(key);
                          });
              default -> throw new AssertionError(method);
            });
  }

  private List<Element> peers(Road road) {
    return roads.values().stream().filter(peer -> peer != road).map(this::element).toList();
  }

  Problem problem(Road road) {
    var peers = peers(road);
    var target = element(road);
    return CapturedView.forward(
        Problem.class,
        null,
        (method, args) ->
            switch (method) {
              case "bounds" -> BOUNDS;
              case "element" -> target;
              case "named" -> {
                if (args[0].equals(TYPE)) {
                  yield type;
                }
                if (source == null) {
                  throw new IllegalArgumentException("Unknown element");
                }
                yield source;
              }
              case "setting" -> setting((Name) args[1]);
              case "digestWith" -> road.predict((List<?>) args[0]);
              case "proposed" -> proposed(road, (DesignEdit.Members) args[0]);
              case "peers" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> {
                      road.observed = peers.stream().map(Element::digest).toList();
                      yield peers;
                    }
                    case "road_type" -> List.of(type);
                    case "junction", "junction_type" -> List.of();
                    default -> throw new AssertionError(args[0]);
                  };
              case "peer" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> RoadMembers.named(peers, List.of(), args);
                    case "junction" -> Optional.empty();
                    case "route", "interchange" -> Optional.of(source);
                    default -> throw new AssertionError(args[0]);
                  };
              case "peerNames" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> peers.stream().map(Element::name).toList();
                    case "junction" -> List.of();
                    default -> throw new AssertionError(args[0]);
                  };
              case "peersNear" -> {
                if (args[0] instanceof Element) {
                  road.observedTarget = target.digest();
                }
                var nearby = RoadMembers.nearby(peers, List.of(), args);
                if (args[0].equals(new Name("road"))) {
                  road.observed = nearby.stream().map(Element::digest).toList();
                }
                yield nearby;
              }
              case "peersAtEnds" -> RoadMembers.atEnds(peers, road.name, args);
              case "incoming" -> {
                var link = (DesignLink) args[0];
                if ((link.kind().equals(urban_infrastructure.Bridge.KIND)
                        || link.kind().equals(urban_infrastructure.Tunnel.KIND))
                    && peers.stream().anyMatch(peer -> peer == link.subject())) {
                  yield List.of();
                }
                assertSame(target, link.subject());
                yield List.of();
              }
              case "world" -> world();
              case "storeFile" -> Optional.ofNullable(stores.get(((StoreName) args[0]).path()));
              case "protections", "namedBy" -> List.of();
              case "stranded" -> stranded((List<?>) args[0], (Map<?, ?>) args[1]);
              case "defaultBlockState" -> Optional.of(defaultState((String) args[0]));
              case "ownBlocks" -> own(road, (List<?>) args[0]);
              case "builders" -> builders(road, (List<?>) args[0]);
              case "lower" -> lower((List<?>) args[0]);
              default -> throw new AssertionError(method);
            });
  }

  private static BlockState defaultState(String block) {
    return switch (block) {
      case "minecraft:brick_slab" ->
          new BlockState(block, Map.of("type", "bottom", "waterlogged", "false"));
      case "minecraft:stone_brick_wall" -> WALL;
      case "minecraft:oak_fence" -> FENCE;
      default -> new BlockState(block, Map.of());
    };
  }

  private ProposedView proposed(Road road, DesignEdit.Members edit) {
    assertEquals(road.predicted, edit.edits());
    var edited = new Road(road.name.text(), road.corners, road.turn);
    edited.width = road.width;
    edited.paving = road.paving;
    edited.step = road.step;
    edited.railing = road.railing;
    edited.follows = road.follows;
    edited.apply(edit.edits());
    return CapturedView.forward(
        ProposedView.class,
        null,
        (method, args) -> {
          assertEquals("element", method);
          return element(edited);
        });
  }

  private TreeSet<Position> own(Road road, List<?> positions) {
    var result = new TreeSet<Position>();
    for (var at : positions) {
      if (road.name.equals(owners.get(at))) {
        result.add((Position) at);
      }
    }
    return result;
  }

  private Map<Position, Builder> builders(Road road, List<?> positions) {
    var result = new TreeMap<Position, Builder>();
    for (var at : positions) {
      var owner = owners.get(at);
      if (owner != null && !road.name.equals(owner)) {
        result.put((Position) at, new Builder(owner, false));
      }
    }
    return result;
  }

  BlockState at(Position at) {
    return built.getOrDefault(at, at.y() <= 64 ? SOIL : AIR);
  }

  Name owner(Position at) {
    return owners.get(at);
  }

  void removeRoad(String name) {
    roads.remove(name);
  }

  /// The old paving loses support until the query includes its withdrawal.
  void strand(Position at) {
    strandedPaving = at;
  }

  /// An existing block can lose support in the local edit or only when the paving goes.
  void strandBlock(Position at, boolean byWithdrawal) {
    strandedBlock = at;
    strandedByWithdrawal = byWithdrawal;
    replaceBlock(at, new BlockState("minecraft:gold_block", Map.of()));
  }

  private List<Position> stranded(List<?> gone, Map<?, ?> replacements) {
    if (strandedPaving == null) {
      return List.of();
    }
    var below = new Position(strandedPaving.x(), strandedPaving.y() - 1, strandedPaving.z());
    var result = new ArrayList<Position>();
    boolean withdrawn = gone.contains(strandedPaving);
    if (!withdrawn) {
      result.add(strandedPaving);
    }
    // The proposed deck hangs until its own carrier is built. The keeper cannot supply it.
    if (replacements.containsKey(below)
        || gone.contains(below)
        || replacements.containsKey(strandedPaving)) {
      result.add(below);
    }
    if (strandedBlock != null && withdrawn == strandedByWithdrawal) {
      result.add(strandedBlock);
    }
    return result;
  }

  /// Change the live index independently of the captured block.
  void owner(Position at, Name builder) {
    if (builder == null) {
      owners.remove(at);
    } else {
      owners.put(at, builder);
    }
  }

  /// Simulate a change after the accepted restoration.
  void replaceBlock(Position at, BlockState state) {
    built.put(at, state);
  }

  GroundCatalog catalog() throws LoweringRefusal {
    return GroundCatalog.read(stores.get("ground.aer"), stores.get("ground.aeground"));
  }

  private SnapshotWorld world() {
    return CapturedView.forward(
        SnapshotWorld.class,
        null,
        (method, args) ->
            switch (method) {
              case "blockState" -> at(new Position((int) args[0], (int) args[1], (int) args[2]));
              case "block" -> at(new Position((int) args[0], (int) args[1], (int) args[2])).block();
              case "hasBlockEntity" -> false;
              default -> throw new AssertionError(method);
            });
  }

  private static Lowered lower(List<?> forms) {
    var cells = new LinkedHashMap<Position, LoweredCell>();
    var slots = new LinkedHashMap<Name, LoweredSlot>();
    for (var form : forms) {
      switch (form) {
        case Form.Sweep sweep -> {
          assertTrue(sweep.profile().isEmpty());
          if (!sweep.slots().isEmpty()) {
            var corners = sweep.path().stream().map(a -> ((Anchor.At) a).position()).toList();
            var path = new Path(corners, sweep.radii(), sweep.laying());
            var points =
                path.cells(0).stream().map(c -> new SlotPoint(c.at(), c.facing())).toList();
            slots.put(sweep.slots().getFirst().name(), new LoweredSlot(false, points));
          }
        }
        case Form.Cells placed ->
            placed
                .parts()
                .forEach((at, part) ->
                    cells.put(at, new LoweredCell(part.content(), Optional.of(part))));
        case Form.Solid solid ->
            cells.put(
                solid.box().min(),
                new LoweredCell(solid.part().content(), Optional.of(solid.part())));
        case Form.Clear clear ->
            cells.put(clear.box().min(), new LoweredCell(AIR, Optional.empty()));
        default -> throw new AssertionError(form);
      }
    }
    return new Lowered(cells, slots);
  }

  RoadSolver solver() {
    return new RoadSolver();
  }

  /// Accept the complete proposal, then verify both the edited digest and the companion files.
  Solution solve(Road road) throws LoweringRefusal {
    road.predicted = List.of();
    road.observed = null;
    road.observedTarget = null;
    var result = solver().solve(problem(road), job);
    var offer = assertInstanceOf(Solution.class, result, result.toString());
    if (!offer.edits().isEmpty()) {
      var members = assertInstanceOf(DesignEdit.Members.class, offer.edits().getFirst());
      assertEquals(road.predicted, members.edits());
      road.apply(members.edits());
      assertEquals(road.observed, peers(road).stream().map(Element::digest).toList());
      if (road.observedTarget != null) {
        assertEquals(road.observedTarget, road.digest(), "The peer query recorded the old target");
      }
    } else {
      assertTrue(road.predicted.isEmpty());
    }
    road.files.put(offer.member(), offer.data());
    offer.others().forEach(file -> road.files.put(file.member(), file.data()));
    offer.storeFiles().forEach(file -> stores.put(file.name().path(), file.data()));
    var detail = RoadDetail.read(offer.data());
    detail.requireCurrent(element(road));
    RoadFiles.verify(
        detail, road.files.get(RoadDetail.SOLVED), road.files.get(RoadDetail.FORMATION));
    road.lastPlan = road.follows ? planBytes : null;
    road.lastPeers = peers(road).stream().map(Element::digest).toList();
    return offer;
  }

  /// Recreate the preceding solver revision with the same wire layout and its original bindings.
  void previousRevision(Road road) throws LoweringRefusal {
    var data = road.files.get(RoadDetail.DETAIL);
    var old = ByteBuffer.allocate(data.remaining()).put(data.duplicate()).flip();
    old.putInt(5, RoadDetail.REVISION - 1);
    var crc = new java.util.zip.CRC32();
    crc.update(old.array(), 0, old.limit() - 4);
    old.putInt(old.limit() - 4, (int) crc.getValue());
    var ground = stores.get("ground.aeground");
    var catalog = GroundCatalog.read(stores.get("ground.aer"), ground);
    var member = catalog.members.get(road.name.text());
    ground = GroundFile.read(ground, catalog.anchor).encode(old);
    stores.put("ground.aeground", ground);
    catalog.anchor = old;
    catalog.members.put(
        road.name.text(),
        new GroundCatalog.Member(
            RoadFiles.digest(old),
            member.road(),
            member.type(),
            member.removed(),
            member.footprint(),
            member.stations()));
    stores.put("ground.aer", catalog.encode(ground));
    road.files.put(RoadDetail.DETAIL, old);
  }

  /// Replace only the lower adoption to exercise the saved catalog and its detail binding.
  void adoption(Position at, GroundCatalog.Transfer transfer) throws LoweringRefusal {
    var catalog = catalog();
    var old = catalog.entries.get(at);
    catalog.entries.put(
        at,
        new GroundCatalog.Entry(old.keeper(), old.writer(), old.target(), old.holding(), transfer));
    stores.put("ground.aer", catalog.encode(stores.get("ground.aeground")));
  }

  /// Apply accepted writes to the test capture only, checking every predecessor first.
  void build(Road road) throws LoweringRefusal {
    for (var cell : RoadDetail.read(road.files.get(RoadDetail.DETAIL)).cells()) {
      assertEquals(cell.predecessor(), at(cell.at()), cell.at().toString());
      if (cell.predecessor().equals(cell.target())) {
        continue;
      }
      built.put(cell.at(), cell.target());
      if (cell.action() == 2) {
        owners.remove(cell.at());
      } else {
        owners.put(cell.at(), road.name);
      }
    }
  }

  /// Snapshot the pending set before any job moves. A later job sees earlier accepted members.
  List<Solution> stale() throws LoweringRefusal {
    var pending =
        roads.values().stream()
            .filter(road ->
                road.lastPeers == null
                    || road.files.get(RoadDetail.DETAIL).getInt(5) != RoadDetail.REVISION
                    || road.follows && !planBytes.equals(road.lastPlan)
                    || !road.lastPeers.equals(peers(road).stream().map(Element::digest).toList()))
            .toList();
    var offers = new ArrayList<Solution>();
    for (var road : pending) {
      offers.add(solve(road));
    }
    return offers;
  }
}
