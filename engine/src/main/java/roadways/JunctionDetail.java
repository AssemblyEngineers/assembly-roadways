package roadways;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail.Cell;
import roadways.RoadDetail.Claim;
import urban_infrastructure.Solved;

/// The checked AERJ payload. The outline owns its columns directly, without a host line.
public final class JunctionDetail {
  public static final Name SOLVED = new Name("solved");
  public static final int VERSION = 3;
  public static final int REVISION = 4;
  public static final Name FORMATION = new Name("formation");
  private static final Name ROADS = new Name("roads");
  private static final Name TYPE = new Name("type");
  private static final Name KIT = new Name("kit");
  private static final Name REMOVE = new Name("remove");

  /// A fitting placement with its original kit offset and clockwise turn from east.
  public static final class Fitting {
    private final Name name;
    private final Position origin;
    private final int turn;
    private final Position offset;
    private final Name role;

    /// Associate a turned cell with its kit part and paint.
    public Fitting(Name name, Position origin, int turn, Position offset, Name role) {
      this.name = name;
      this.origin = origin;
      this.turn = turn;
      this.offset = offset;
      this.role = role;
    }

    /// Position after turning the original offset around the origin.
    public Position at() {
      return JunctionTurn.position(this);
    }

    /// The kit part name.
    public Name name() {
      return name;
    }

    /// The first block above the finished support.
    public Position origin() {
      return origin;
    }

    /// Clockwise quarter turns from east.
    public int turn() {
      return turn;
    }

    /// The unturned kit offset.
    public Position offset() {
      return offset;
    }

    /// The paint used by this offset.
    public Name role() {
      return role;
    }
  }

  /// The strip that supplies a column, its highest layer and the original standing survey.
  public static final class Column {
    private final Position at;
    private final Name road;
    private final Name strip;
    private final int use;
    private final int headroom;
    private final int top;
    int formationTop;
    private final int ground;
    private final boolean water;

    Column(
        Position at,
        Name road,
        Name strip,
        int use,
        int headroom,
        int top,
        int ground,
        boolean water) {
      this.at = at;
      this.road = road;
      this.strip = strip;
      this.use = use;
      this.headroom = headroom;
      this.top = top;
      formationTop = top;
      this.ground = ground;
      this.water = water;
    }

    /// The base of the deck.
    public Position at() {
      return at;
    }

    /// The road supplying the strip, including around a corner.
    public Name road() {
      return road;
    }

    /// The source strip.
    public Name strip() {
      return strip;
    }

    /// Drive, edge or walk, in declaration order.
    public int use() {
      return use;
    }

    /// Ordinary border (0), travel (1), opened border (2), or unrecorded (-1) in old history.
    public int headroom() {
      return headroom;
    }

    /// The highest occupied layer.
    public long top() {
      return top;
    }

    /// Highest occupied layer, including any fitting over this deck.
    public long formationTop() {
      return formationTop;
    }

    /// The original bearing height.
    public int ground() {
      return ground;
    }

    /// Whether the survey found water.
    public boolean water() {
      return water;
    }
  }

  final int version;
  private final int revision;
  private final Name name;
  final String label;
  private final boolean removed;
  private final byte[] junctionDigest;
  private final byte[] typeDigest;
  private final byte[] kitDigest;
  private final byte[] settingsDigest;
  private final int driveOn;
  private final long maxFill;
  private final long maxCut;
  private final int clearance;
  private final List<Name> roads = new ArrayList<Name>();
  private final List<byte[]> roadDigests = new ArrayList<byte[]>();
  private final byte[] formationDigest;
  private final @Nullable Position center;
  private final int radius;
  final List<Column> columns = new ArrayList<Column>();
  final List<Cell> cells = new ArrayList<Cell>();
  final TreeMap<Position, List<String>> properties = new TreeMap<Position, List<String>>();
  final TreeMap<Position, Fitting> fittings = new TreeMap<Position, Fitting>();
  final List<Claim> claims = new ArrayList<Claim>();

  /// Read the bindings and standing limits before interpreting the outline.
  private JunctionDetail(RoadWire wire) throws LoweringRefusal {
    if (wire.word() != 0x4145524a) {
      throw wire.invalid("AERJ magic");
    }
    version = wire.choice(VERSION);
    revision = wire.word();
    if (version == 0 || revision != version && !(version == VERSION && revision == REVISION)) {
      throw wire.invalid("AERJ version or solver revision");
    }
    if (!wire.name().text().equals("junction")) {
      throw wire.invalid("kind");
    }
    name = wire.name();
    label = wire.label(name);
    removed = wire.choice(1) == 1;
    junctionDigest = wire.digest();
    typeDigest = wire.digest();
    kitDigest = wire.digest();
    settingsDigest = wire.digest();
    driveOn = wire.word();
    maxFill = wire.limit();
    maxCut = wire.limit();
    clearance = wire.word();
    if (driveOn < 0 || driveOn > 1 || clearance < 0 || clearance > 64) {
      throw wire.invalid("settings");
    }
    readRoads(wire);
    formationDigest = wire.digest();
    center = removed ? null : wire.position();
    radius = removed ? 0 : wire.word();
    if (radius < 0 || radius > Solved.MAX_COORDINATE) {
      throw wire.invalid("core radius");
    }
  }

  /// The design order binds each indexed digest. The same road can have two arms.
  private void readRoads(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(34, Solved.MAX_BYTES / 34);
    if (count == 0) {
      throw wire.invalid("road count");
    }
    var seen = new TreeMap<String, Name>();
    for (int i = 0; i < count; i++) {
      Name road = wire.name();
      if (road.equals(name) || seen.put(road.text(), road) != null) {
        throw wire.invalid("road names");
      }
      roads.add(road);
      roadDigests.add(wire.digest());
    }
  }

  /// Validate the entire position-zero payload independently of today's design.
  public static JunctionDetail read(ByteBuffer bytes) throws LoweringRefusal {
    var wire = new RoadWire(bytes, "junction solution");
    var detail = new JunctionDetail(wire);
    new JunctionRecords(wire, detail).read();
    wire.finish();
    return detail;
  }

  /// Check the current inputs and the companion before any forms are made.
  public void requireCurrent(Element junction) throws LoweringRefusal {
    if (revision != REVISION) {
      throw new LoweringRefusal("stale_solution");
    }
    requireInputs(junction);
    if (!RoadDetail.same(formationDigest, junction.dataFileDigest(FORMATION))) {
      throw new LoweringRefusal("stale_solution");
    }
  }

  /// A proposed answer can check its inputs before its formation is installed.
  public void requireInputs(Element junction) throws LoweringRefusal {
    if (!name.equals(junction.name())
        || removed != (junction.has(REMOVE) && junction.choice(REMOVE) == 1)
        || !RoadDetail.same(junctionDigest, junction.digest())
        || !RoadDetail.same(typeDigest, junction.digestOf(TYPE))
        || !RoadDetail.same(kitDigest, junction.dataFileDigest(KIT))
        || driveOn != junction.setting(new Name("drive_on")).choiceOrDefault()
        || maxFill != junction.setting(new Name("max_fill")).integerOrDefault()
        || maxCut != junction.setting(new Name("max_cut")).integerOrDefault()
        || roads.size() != junction.count(ROADS)) {
      throw new LoweringRefusal("stale_solution");
    }
    for (int i = 0; i < roads.size(); i++) {
      if (!roads.get(i).equals(junction.element(ROADS, i))
          || !RoadDetail.same(roadDigests.get(i), junction.digestOf(ROADS, i))) {
        throw new LoweringRefusal("stale_solution");
      }
    }
    if (!removed) {
      requireSurface(junction);
    }
  }

  /// The meeting can shift horizontally from at, but its deck must have the written height.
  private void requireSurface(Element junction) throws LoweringRefusal {
    var at = junction.integers(new Name("at"));
    if (center == null
        || at.size() != 3
        || at.get(1) != center.y()
        || !within(at.get(0))
        || !within(at.get(2))) {
      throw new LoweringRefusal("The saved junction does not match its meeting point.");
    }
    requireKit(junction.kitOrDefault(Junction.KIT));
  }

  /// Bind placements to this kit for this lowering only. The decoded detail carries no kit cache.
  TreeMap<Position, BlockState> requireKit(Kit kit) throws LoweringRefusal {
    var verified = new JunctionKit(this, kit).verify();
    int index = 0;
    for (Cell cell : cells) {
      if (cell.action() == 0 && part(cell.at()) == null) {
        boolean top = cell.at().y() == columns.get(index).top();
        var variant = variant(kit, cell, top);
        if (variant != null) {
          verified.put(cell.at(), variant);
        }
        if (top) {
          index++;
        }
      }
    }
    return verified;
  }

  /// Only a column's last layer may use one of the declared partial states.
  private @Nullable BlockState variant(Kit kit, Cell cell, boolean top) throws LoweringRefusal {
    var role = new Name(cell.role());
    if (kit.hasRole(role)) {
      var full = kit.role(role);
      if (matches(cell, full)) {
        return null;
      }
      if (top && hasSurface(kit, role)) {
        var variants = kit.surface(role).variants();
        for (int i = 0; i < variants.size(); i++) {
          var state = variants.get(i).block();
          if (matches(cell, state)) {
            return state;
          }
        }
      }
    }
    throw new LoweringRefusal("The saved junction placement does not match its kit.");
  }

  private static boolean hasSurface(Kit kit, Name role) {
    var roles = kit.surfaces();
    for (int i = 0; i < roles.size(); i++) {
      if (roles.get(i).equals(role)) {
        return true;
      }
    }
    return false;
  }

  /// A saved state includes registry defaults. Compare every explicit kit property, even when the
  /// saved state omits one. The loader permits property lookup by name, so use the ordered names
  /// read from the payload and compare the resulting explicit state with the entire kit role.
  boolean matches(Cell cell, BlockState role) {
    BlockState target = cell.target();
    if (role.equals(target)) {
      return true;
    }
    List<String> keys = properties.get(cell.at());
    if (keys == null || !role.block().equals(target.block())) {
      return false;
    }
    var explicit = new TreeMap<String, String>();
    for (String key : keys) {
      if (!role.property(key, "").equals("")) {
        explicit.put(key, target.property(key, ""));
      }
    }
    return role.equals(new BlockState(target.block(), explicit));
  }

  private static boolean within(long coordinate) {
    return coordinate >= -Solved.MAX_COORDINATE && coordinate <= Solved.MAX_COORDINATE;
  }

  /// The saved junction name.
  public Name name() {
    return name;
  }

  /// Whether the junction was withdrawn.
  public boolean removed() {
    return removed;
  }

  /// The junction's own digest.
  public byte[] junctionDigest() {
    return RoadDetail.copy(junctionDigest);
  }

  /// The named type digest.
  public byte[] typeDigest() {
    return RoadDetail.copy(typeDigest);
  }

  /// The junction kit digest.
  public byte[] kitDigest() {
    return RoadDetail.copy(kitDigest);
  }

  /// The digest of the saved settings.
  public byte[] settingsDigest() {
    return RoadDetail.copy(settingsDigest);
  }

  /// The named roads in design order.
  public List<Name> roads() {
    return roads;
  }

  /// The named digest of the road at this index.
  public byte[] roadDigest(int index) {
    return RoadDetail.copy(roadDigests.get(index));
  }

  /// The digest of the entire formation.
  public byte[] formationDigest() {
    return RoadDetail.copy(formationDigest);
  }

  /// The traffic side, zero for right and one for left.
  public int driveOn() {
    return driveOn;
  }

  /// The fill limit in blocks.
  public long maxFill() {
    return maxFill;
  }

  /// The cut limit in blocks.
  public long maxCut() {
    return maxCut;
  }

  /// The required space above the highest layer.
  public int clearance() {
    return clearance;
  }

  /// The selected meeting center, or null on withdrawal.
  public @Nullable Position center() {
    return center;
  }

  /// The deck height used by the record reader, or zero on withdrawal.
  long deckHeight() {
    return center == null ? 0 : center.y();
  }

  /// The fitted core radius, or zero on withdrawal.
  public long radius() {
    return radius;
  }

  /// The standing outline in signed x, z order.
  public List<Column> columns() {
    return columns;
  }

  /// All guarded writes in signed x, z, y order.
  public List<Cell> cells() {
    return cells;
  }

  /// The fitting at this placement, or null for an ordinary deck layer.
  public @Nullable Fitting part(Position at) {
    return fittings.get(at);
  }

  /// The keeper claims in signed x, z, y order.
  public List<Claim> claims() {
    return claims;
  }
}
