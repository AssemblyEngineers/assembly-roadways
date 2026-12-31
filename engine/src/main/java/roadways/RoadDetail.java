package roadways;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// The checked AERD 1 through 6 payload, shared by the lowerer and authoring worker.
public final class RoadDetail {
  /// The current solver revision. Earlier details remain readable for ground history.
  public static final int REVISION = 16;

  /// The three implicit solution members.
  public static final Name DETAIL = new Name("detail");

  public static final Name SOLVED = new Name("solved");
  public static final Name FORMATION = new Name("formation");
  private static final Name TYPE = new Name("type");
  private static final Name KIT = new Name("kit");
  public static final Name BRIDGE_TYPE = new Name("bridge_type");
  public static final Name BRIDGES = new Name("bridges");
  public static final Name BRIDGE_KIT = new Name("bridge_kit");
  public static final Name TUNNEL_TYPE = new Name("tunnel_type");
  public static final Name TUNNEL_KIT = new Name("tunnel_kit");
  private static final Name FOLLOWS = new Name("follows");
  private static final Name REMOVE = new Name("remove");

  /// One station in the accepted road.
  public static final class Station {
    private final Position at;
    private final int ground;
    private final int support;
    private final @Nullable Name carrier;

    Station(Position at, int ground, int support, @Nullable Name carrier) {
      this.at = at;
      this.ground = ground;
      this.support = support;
      this.carrier = carrier;
    }

    /// The saved at.
    public Position at() {
      return at;
    }

    /// The saved ground.
    public int ground() {
      return ground;
    }

    /// The saved support.
    public int support() {
      return support;
    }

    /// The saved carrier, or null when none was recorded.
    public @Nullable Name carrier() {
      return carrier;
    }
  }

  /// One step in the accepted road.
  public static final class Step {
    private final int lower;
    private final int higher;
    private final String role;

    Step(int lower, int higher, String role) {
      this.lower = lower;
      this.higher = higher;
      this.role = role;
    }

    /// The saved lower.
    public int lower() {
      return lower;
    }

    /// The saved higher.
    public int higher() {
      return higher;
    }

    /// The saved role.
    public String role() {
      return role;
    }
  }

  /// One column in the accepted road.
  public static final class Column {
    private final Position at;
    private final int station;
    private final int use;
    private final Name strip;
    boolean connectedWalk;
    private final Name winner;

    Column(Position at, int station, int use, Name strip, Name winner) {
      this.at = at;
      this.station = station;
      this.use = use;
      this.strip = strip;
      this.winner = winner;
    }

    /// The saved at.
    public Position at() {
      return at;
    }

    /// The saved station.
    public int station() {
      return station;
    }

    /// The saved use.
    public int use() {
      return use;
    }

    /// A winning sidewalk with a checked, open walk face.
    public boolean connectedWalk() {
      return connectedWalk;
    }

    /// The saved strip.
    public Name strip() {
      return strip;
    }

    /// The saved winner.
    public Name winner() {
      return winner;
    }
  }

  /// One cell in the accepted road.
  public static final class Cell {
    private final Position at;
    private final int action;
    private final String role;
    private final BlockState predecessor;
    private final BlockState target;

    Cell(Position at, int action, String role, BlockState predecessor, BlockState target) {
      this.at = at;
      this.action = action;
      this.role = role;
      this.predecessor = predecessor;
      this.target = target;
    }

    /// The saved at.
    public Position at() {
      return at;
    }

    /// The saved action.
    public int action() {
      return action;
    }

    /// The saved role.
    public String role() {
      return role;
    }

    /// The saved predecessor.
    public BlockState predecessor() {
      return predecessor;
    }

    /// The saved target.
    public BlockState target() {
      return target;
    }
  }

  /// One claim in the accepted road.
  public static final class Claim {
    private final Position at;
    private final int holding;
    private final BlockState original;

    Claim(Position at, int holding, BlockState original) {
      this.at = at;
      this.holding = holding;
      this.original = original;
    }

    /// The saved at.
    public Position at() {
      return at;
    }

    /// The saved holding.
    public int holding() {
      return holding;
    }

    /// The saved original.
    public BlockState original() {
      return original;
    }
  }

  /// One slot in the accepted road.
  public static final class Slot {
    private final Name name;
    private final List<Point> points;

    Slot(Name name, List<Point> points) {
      this.name = name;
      this.points = points;
    }

    /// The saved name.
    public Name name() {
      return name;
    }

    /// The saved points.
    public List<Point> points() {
      return points;
    }
  }

  /// One point in the accepted road.
  public static final class Point {
    private final int station;
    private final Position at;
    private final int facing;

    Point(int station, Position at, int facing) {
      this.station = station;
      this.at = at;
      this.facing = facing;
    }

    /// The saved station.
    public int station() {
      return station;
    }

    /// The saved at.
    public Position at() {
      return at;
    }

    /// The saved facing.
    public int facing() {
      return facing;
    }
  }

  final int revision;
  private final Name name;
  final String label;
  private final boolean removed;
  final int version;
  private final byte[] roadDigest;
  private final byte[] typeDigest;
  private final byte[] kitDigest;
  private final byte[] settingsDigest;
  private final byte @Nullable [] followsDigest;
  private final byte[] solvedDigest;
  private final byte[] formationDigest;
  private final boolean hasBridge;
  private final boolean hasTunnel;
  private final List<byte[]> adjoining = new ArrayList<byte[]>();
  private byte @Nullable [] tunnelTypeDigest;
  private byte @Nullable [] tunnelKitDigest;
  private byte @Nullable [] bridgeTypeDigest;
  private byte @Nullable [] bridgeKitDigest;
  private final int driveOn;
  private final long maxFill;
  private final long maxCut;
  private final int clearance;
  final List<Station> stations = new ArrayList<Station>();
  int[] cornerStations = new int[0];
  final List<Step> steps = new ArrayList<Step>();
  final List<Column> columns = new ArrayList<Column>();
  final List<Cell> cells = new ArrayList<Cell>();
  final List<Claim> claims = new ArrayList<Claim>();
  final List<Slot> slots = new ArrayList<Slot>();

  /// Decode the header before any count or reference is used.
  private RoadDetail(RoadWire wire) throws LoweringRefusal {
    if (wire.word() != 0x41455244) {
      throw RoadWire.broken("AERD magic");
    }
    version = wire.choice(6);
    if (version == 0) {
      throw RoadWire.broken("AERD version");
    }
    revision = wire.word();
    checkRevision();
    if (!wire.name().text().equals("road")) {
      throw RoadWire.broken("kind");
    }
    name = wire.name();
    label = wire.label(name);
    removed = wire.choice(1) == 1;
    roadDigest = wire.digest();
    typeDigest = wire.digest();
    kitDigest = wire.digest();
    settingsDigest = wire.digest();
    driveOn = wire.word();
    maxFill = wire.limit();
    maxCut = wire.limit();
    clearance = wire.word();
    if (driveOn < 0 || driveOn > 1 || clearance < 0 || clearance > 64) {
      throw RoadWire.broken("settings");
    }
    followsDigest = wire.choice(1) == 0 ? null : wire.digest();
    solvedDigest = wire.digest();
    formationDigest = wire.digest();
    hasBridge = version == 4 || version >= 5 && wire.choice(1) == 1;
    hasTunnel = version == 5 || version == 6 && wire.choice(1) == 1;
    if (version == 6) {
      readAdjoining(wire);
    }
  }

  private void readAdjoining(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(32, Solved.MAX_BYTES / 32);
    if (count == 0) {
      throw RoadWire.broken("adjoining bridge count");
    }
    for (int i = 0; i < count; i++) {
      adjoining.add(wire.digest());
    }
  }

  /// Each version starts at the revision that first wrote its fields.
  private void checkRevision() throws LoweringRefusal {
    if (revision < 1
        || revision > REVISION
        || (version >= 3) != (revision >= 11)
        || version == 4 && revision < 13
        || version == 5 && revision < 14
        || version == 6 && revision < 15) {
      throw RoadWire.broken("solver revision");
    }
  }

  /// Read and validate the complete saved answer independently of today's design.
  public static RoadDetail read(ByteBuffer bytes) throws LoweringRefusal {
    RoadWire wire = new RoadWire(bytes);
    RoadDetail detail = new RoadDetail(wire);
    new RoadRecords(wire, detail).read();
    if (detail.hasBridge) {
      detail.bridgeTypeDigest = wire.digest();
      detail.bridgeKitDigest = wire.digest();
    }
    if (detail.hasTunnel) {
      detail.tunnelTypeDigest = wire.digest();
      detail.tunnelKitDigest = wire.digest();
    }
    wire.finish();
    return detail;
  }

  /// Number of proposal input bytes after the connected walks.
  public int proposalBytes() {
    return (hasBridge ? 64 : 0) + (hasTunnel ? 64 : 0);
  }

  /// Revision 10 introduced a distinct holding code for cleared cells.
  public boolean recordsHeldClears() {
    return revision >= 10;
  }

  /// Planning requires the current solver revision.
  public boolean currentRevision() {
    return revision == REVISION;
  }

  /// Compare the inputs available to the lowerer. The authoring worker also verifies the settings
  /// digest and the foreign clearance, which is tracked as a solver setting read.
  public void requireCurrent(Element road) throws LoweringRefusal {
    if (!currentRevision()) {
      throw new LoweringRefusal("stale_solution");
    }
    if (!name.equals(road.name())
        || removed != (road.has(REMOVE) && road.choice(REMOVE) == 1)
        || !same(roadDigest, road.digest())
        || !same(typeDigest, road.digestOf(TYPE))
        || !same(kitDigest, road.dataFileDigest(KIT))
        || !same(solvedDigest, road.dataFileDigest(SOLVED))
        || !same(formationDigest, road.dataFileDigest(FORMATION))) {
      throw new LoweringRefusal("stale_solution");
    }
    requireCarrier(road, BRIDGE_TYPE, bridgeTypeDigest, BRIDGE_KIT, bridgeKitDigest);
    requireCarrier(road, TUNNEL_TYPE, tunnelTypeDigest, TUNNEL_KIT, tunnelKitDigest);
    requireAdjoining(road);
    requireCornerCount(road);
    requireSettings(road);
  }

  /// A member edit can name a bridge after this capture. Its first solve must read the new list.
  private void requireAdjoining(Element road) throws LoweringRefusal {
    int count = road.has(BRIDGES) ? road.count(BRIDGES) : 0;
    if (count != adjoining.size()) {
      throw new LoweringRefusal("stale_solution");
    }
    for (int i = 0; i < count; i++) {
      if (!same(adjoining.get(i), road.digestOf(BRIDGES, i))) {
        throw new LoweringRefusal("stale_solution");
      }
    }
  }

  private void requireSettings(Element road) throws LoweringRefusal {
    if (road.has(FOLLOWS) != (followsDigest != null)
        || followsDigest != null && !same(followsDigest, road.digestOf(FOLLOWS))) {
      throw new LoweringRefusal("stale_solution");
    }
    if (driveOn != road.setting(new Name("drive_on")).choiceOrDefault()
        || maxFill != road.setting(new Name("max_fill")).integerOrDefault()
        || maxCut != road.setting(new Name("max_cut")).integerOrDefault()) {
      throw new LoweringRefusal("stale_solution");
    }
  }

  private void requireCornerCount(Element road) throws LoweringRefusal {
    if (version >= 2
        && !removed
        && road.positions(new Name("line")).size() != cornerStations.length) {
      throw RoadWire.broken("corner count");
    }
  }

  /// Check the selected type and the exact kit used in its trial, even for a refused proposal.
  private static void requireCarrier(
      Element road, Name type, byte @Nullable [] typeDigest, Name kit, byte @Nullable [] kitDigest)
      throws LoweringRefusal {
    if (road.has(type) != (typeDigest != null)
        || typeDigest != null
            && (!same(typeDigest, road.digestOf(type))
                || kitDigest == null
                || !same(kitDigest, road.dataFileDigest(kit)))) {
      throw new LoweringRefusal("stale_solution");
    }
  }

  static boolean same(byte[] digest, ByteBuffer actual) {
    if (actual.remaining() != digest.length) {
      return false;
    }
    for (int i = 0; i < digest.length; i++) {
      if (digest[i] != actual.get(i)) {
        return false;
      }
    }
    return true;
  }

  static byte[] copy(byte[] value) {
    byte[] result = new byte[value.length];
    for (int i = 0; i < result.length; i++) {
      result[i] = value[i];
    }
    return result;
  }

  /// The saved road name.
  public Name name() {
    return name;
  }

  /// Whether the road was taken out.
  public boolean removed() {
    return removed;
  }

  /// The saved road digest.
  public byte[] roadDigest() {
    return copy(roadDigest);
  }

  /// The saved type digest.
  public byte[] typeDigest() {
    return copy(typeDigest);
  }

  /// The saved kit digest.
  public byte[] kitDigest() {
    return copy(kitDigest);
  }

  /// The saved settings digest.
  public byte[] settingsDigest() {
    return copy(settingsDigest);
  }

  /// The saved follows digest, or null for a road drawn by hand.
  public byte @Nullable [] followsDigest() {
    return followsDigest == null ? null : copy(followsDigest);
  }

  /// The saved solved digest.
  public byte[] solvedDigest() {
    return copy(solvedDigest);
  }

  /// The saved formation digest.
  public byte[] formationDigest() {
    return copy(formationDigest);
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

  /// The clearance above the road.
  public int clearance() {
    return clearance;
  }

  /// The saved stations in file order.
  public List<Station> stations() {
    return stations;
  }

  /// The indices assigned to the written corners. Empty for version 1 or a removal.
  public int[] cornerStations() {
    int[] copy = new int[cornerStations.length];
    for (int index = 0; index < copy.length; index++) {
      copy[index] = cornerStations[index];
    }
    return copy;
  }

  /// The saved steps in file order.
  public List<Step> steps() {
    return steps;
  }

  /// The saved columns in file order.
  public List<Column> columns() {
    return columns;
  }

  /// The saved cells in file order.
  public List<Cell> cells() {
    return cells;
  }

  /// The saved claims in file order.
  public List<Claim> claims() {
    return claims;
  }

  /// The saved slots in file order.
  public List<Slot> slots() {
    return slots;
  }
}
