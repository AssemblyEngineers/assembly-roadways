package roadways;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// The AERP 1 and 2 payloads. Read historical lines against their own format before using their
/// proposal history. The caller checks current inputs separately.
public final class RoadPlan {
  public static final Name MAIN = new Name("main");

  /// One line in travel order, with its inner radii and the requirements for a new road.
  public static final class Line {
    private final Name name;
    private final int width;
    private final Name type;
    private final List<Position> corners;
    private final List<Long> radii;

    public Line(Name name, int width, Name type, List<Position> corners, List<Long> radii) {
      this.name = name;
      this.width = width;
      this.type = type;
      this.corners = copy(corners);
      this.radii = copy(radii);
    }

    /// The key a follower uses.
    public Name name() {
      return name;
    }

    /// The whole deck width.
    public int width() {
      return width;
    }

    /// The type used to design the line.
    public Name type() {
      return type;
    }

    /// The written corners, including both ends.
    public List<Position> corners() {
      return copy(corners);
    }

    /// One radius per inner corner.
    public List<Long> radii() {
      return copy(radii);
    }
  }

  /// One accepted proposal. Its road may since have been renamed, removed or detached.
  public static final class Proposal {
    private final Name line;
    private final Name road;

    public Proposal(Name line, Name road) {
      this.line = line;
      this.road = road;
    }

    /// The line key at the time of the proposal.
    public Name line() {
      return line;
    }

    /// The original road name.
    public Name road() {
      return road;
    }
  }

  /// A near-side identity survives omission from the current pattern.
  public static final class Arm {
    private final Name name;
    private final int from;
    private final int depart;
    private final int source;
    private final int target;

    public Arm(Name name, int from, int depart, int source, int target) {
      this.name = name;
      this.from = from;
      this.depart = depart;
      this.source = source;
      this.target = target;
    }

    /// The turn name in the proposal history.
    public Name name() {
      return name;
    }

    /// The source road slot.
    public int from() {
      return from;
    }

    /// The declared departure arm.
    public int depart() {
      return depart;
    }

    /// The physical departure direction.
    public int source() {
      return source;
    }

    /// The physical arrival direction.
    public int target() {
      return target;
    }
  }

  private final int version;
  private final int revision;
  private final boolean route;
  private final Name owner;
  private final byte[] design;
  private final byte[] settings;
  private final int side;
  private final long fill;
  private final long cut;
  private final int clearance;
  private final @Nullable Name pattern;
  private final byte @Nullable [] patternDigest;
  private final Name type;
  private final byte[] typeDigest;
  private final List<Name> inputs = new ArrayList<Name>();
  private final List<byte[]> digests = new ArrayList<byte[]>();
  private final List<Line> lines = new ArrayList<Line>();
  private final List<Proposal> proposals = new ArrayList<Proposal>();
  private @Nullable List<Position> held;

  private final List<Arm> arms = new ArrayList<Arm>();

  private RoadPlan(RoadWire wire) throws LoweringRefusal {
    if (wire.word() != 0x41455250) {
      throw wire.invalid("magic");
    }
    version = wire.choice(2);
    revision = wire.word();
    Name kind = wire.name();
    route = kind.text().equals("route");
    if (!route && !kind.text().equals("interchange")) {
      throw wire.invalid("owner kind");
    }
    checkRevision(wire);
    owner = wire.name();
    design = wire.digest();
    settings = wire.digest();
    side = wire.word();
    fill = wire.limit();
    cut = wire.limit();
    clearance = wire.word();
    if (side < 0 || side > 1 || clearance < 0 || clearance > 64) {
      throw wire.invalid("settings");
    }
    boolean hasPattern = wire.choice(1) == 1;
    if (hasPattern == route) {
      throw wire.invalid("pattern");
    }
    pattern = hasPattern ? wire.name() : null;
    patternDigest = hasPattern ? wire.digest() : null;
    type = wire.name();
    typeDigest = wire.digest();
  }

  /// Only interchanges carry arm history. Version 2 routes instead carry a measured walk.
  private void checkRevision(RoadWire wire) throws LoweringRefusal {
    if (!route && version != 0 && revision == version) return;
    if (route && version == 1 && (revision == 1 || revision == 2)) return;
    if (route && version == 2 && revision == 3) return;
    throw wire.invalid("solver revision");
  }

  /// Check the full payload including the checksum, ordering, counts and geometry limits.
  public static RoadPlan read(ByteBuffer bytes) throws LoweringRefusal {
    var wire = new RoadWire(bytes, "road plan");
    var plan = new RoadPlan(wire);
    plan.readInputs(wire);
    plan.readLines(wire);
    plan.readProposals(wire);
    if (plan.revision == 3) {
      plan.held = RouteTrace.read(wire, plan.lines.get(0));
    } else if (plan.version == 2) {
      plan.readArms(wire);
    }
    wire.finish();
    return plan;
  }

  /// Check the owner's declared inputs before selecting a line. Only the host can replay the solved
  /// envelope, including foreign settings, terrain and ownership observations.
  public void requireCurrent(Element source) throws LoweringRefusal {
    Name roadType = new Name(route ? "type" : "ramp");
    if (route && revision == 1
        || !owner.equals(source.name())
        || !RoadDetail.same(design, source.digest())
        || !type.equals(source.element(roadType))
        || !RoadDetail.same(typeDigest, source.digestOf(roadType))
        || side != source.setting(new Name("drive_on")).choiceOrDefault()
        || fill != source.setting(new Name("max_fill")).integerOrDefault()
        || cut != source.setting(new Name("max_cut")).integerOrDefault()) {
      throw new LoweringRefusal("stale_solution");
    }
    if (route) {
      Route.checkInputs(source, this);
      Route.checkLine(source, lines.get(0), held);
    } else {
      checkInterchange(source);
    }
  }

  /// The order of the main roads is significant even when two roads have identical geometry.
  private void checkInterchange(Element source) throws LoweringRefusal {
    Name kind = new Name("type");
    Name roads = new Name("roads");
    if (pattern == null
        || !pattern.equals(source.element(kind))
        || patternDigest == null
        || !RoadDetail.same(patternDigest, source.digestOf(kind))
        || source.count(roads) != inputs.size()) {
      throw new LoweringRefusal("stale_solution");
    }
    for (int i = 0; i < inputs.size(); i++) {
      if (!inputs.get(i).equals(source.element(roads, i))
          || !RoadDetail.same(digests.get(i), source.digestOf(roads, i))) {
        throw new LoweringRefusal("stale_solution");
      }
    }
    Name width = new Name("width");
    long expected = source.has(width) ? source.integer(width) : 7;
    for (Line line : lines) {
      if (line.width() != expected) {
        throw new LoweringRefusal("stale_solution");
      }
    }
  }

  private void readInputs(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(34, route ? 2 : 4);
    if (!route && count < 2) {
      throw wire.invalid("main roads");
    }
    int previous = -1;
    for (int i = 0; i < count; i++) {
      if (route) {
        previous = wire.ordered(previous);
      }
      Name name = wire.name();
      for (Name prior : inputs) {
        if (prior.equals(name)) {
          throw wire.invalid("input names");
        }
      }
      inputs.add(name);
      digests.add(wire.digest());
    }
  }

  private void readLines(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(40, route ? 1 : 8);
    if (count == 0) {
      throw wire.invalid("line count");
    }
    int previous = -1;
    for (int i = 0; i < count; i++) {
      previous = wire.ordered(previous);
      Name name = wire.name();
      int width = wire.word();
      if (route && !MAIN.equals(name) || width < 1 || width % 2 == 0 || !type.equals(wire.name())) {
        throw wire.invalid("line name, width or type");
      }
      var corners = corners(wire);
      var radii = radii(wire, corners.size() - 2);
      lines.add(new Line(name, width, type, corners, radii));
    }
  }

  private static List<Position> corners(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(12, 1024);
    if (count < 2) {
      throw wire.invalid("corner count");
    }
    var corners = new ArrayList<Position>();
    long length = 0;
    for (int i = 0; i < count; i++) {
      Position point = wire.position();
      if (i > 0) {
        Position prior = corners.get(i - 1);
        long distance =
            StrictMath.abs(point.x() - prior.x()) + StrictMath.abs(point.z() - prior.z());
        length += distance;
        if (distance == 0 || length >= Solved.MAX_STATIONS) {
          throw wire.invalid("horizontal length");
        }
      }
      corners.add(point);
    }
    return corners;
  }

  private static List<Long> radii(RoadWire wire, int expected) throws LoweringRefusal {
    if (wire.count(4, 1022) != expected) {
      throw wire.invalid("radius count");
    }
    var radii = new ArrayList<Long>();
    for (int i = 0; i < expected; i++) {
      int radius = wire.word();
      if (radius < 0 || radius > Declarations.MAX_RADIUS) {
        throw wire.invalid("radius");
      }
      radii.add((long) radius);
    }
    return radii;
  }

  private void readProposals(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(4, Solved.MAX_BYTES / 4);
    for (int i = 0; i < count; i++) {
      Name line = wire.name();
      if (route && !MAIN.equals(line)) {
        throw wire.invalid("route proposal");
      }
      proposals.add(new Proposal(line, wire.name()));
    }
  }

  private void readArms(RoadWire wire) throws LoweringRefusal {
    int count = wire.count(6, proposals.size());
    if (count == 0) {
      throw wire.invalid("arm count");
    }
    var proposed = new TreeMap<String, Name>();
    for (Proposal proposal : proposals) {
      proposed.put(proposal.line().text(), proposal.line());
    }
    int previous = -1;
    for (int i = 0; i < count; i++) {
      previous = wire.ordered(previous);
      Name name = wire.name();
      if (!proposed.containsKey(name.text())) {
        throw wire.invalid("arm without proposal");
      }
      arms.add(new Arm(name, wire.choice(1), wire.choice(1), wire.choice(1), wire.choice(1)));
    }
  }

  /// The saved near-side identities, including omitted turns.
  public List<Arm> arms() {
    return copy(arms);
  }

  /// The extension API permits ordered list additions, but no collection copy factories.
  private static <T> List<T> copy(List<T> values) {
    List<T> result = new ArrayList<T>();
    for (T value : values) {
      result.add(value);
    }
    return result;
  }

  /// Whether this plan belongs to a route.
  public boolean route() {
    return route;
  }

  /// The name of the plan element.
  public Name owner() {
    return owner;
  }

  /// The digest of the accepted design.
  public byte[] design() {
    return RoadDetail.copy(design);
  }

  /// The digest of the setting bytes.
  public byte[] settings() {
    return RoadDetail.copy(settings);
  }

  /// The traffic side, zero for right and one for left.
  public int side() {
    return side;
  }

  /// The standing fill limit.
  public long fill() {
    return fill;
  }

  /// The standing cut limit.
  public long cut() {
    return cut;
  }

  /// The clearance above the deck.
  public int clearance() {
    return clearance;
  }

  /// The interchange type, absent for a route.
  public @Nullable Name pattern() {
    return pattern;
  }

  /// The interchange type digest, absent for a route.
  public byte @Nullable [] patternDigest() {
    return patternDigest == null ? null : RoadDetail.copy(patternDigest);
  }

  /// The type used to design the lines.
  public Name type() {
    return type;
  }

  /// The named road type's digest.
  public byte[] typeDigest() {
    return RoadDetail.copy(typeDigest);
  }

  /// The roads in plan order.
  public List<Name> inputs() {
    return copy(inputs);
  }

  /// The named road's digest at this index.
  public byte[] inputDigest(int index) {
    return RoadDetail.copy(digests.get(index));
  }

  /// The lines in ascending key order.
  public List<Line> lines() {
    return copy(lines);
  }

  /// All proposals in acceptance order, including deleted roads.
  public List<Proposal> proposals() {
    return copy(proposals);
  }
}
