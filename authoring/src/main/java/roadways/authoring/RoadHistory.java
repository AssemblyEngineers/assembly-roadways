package roadways.authoring;

import static roadways.authoring.GroundWire.column;
import static roadways.authoring.GroundWire.require;

import earthworks.authoring.Formation;
import earthworks.authoring.GroundHistory;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import roadways.authoring.RoadDeck.Refusal;

/// The accepted component store and the one road's working view. The full history answers ground
/// and guard queries. Only the selected history may retire cells or publish claims.
final class RoadHistory {
  private static final StoreName CATALOG = StoreName.parse("ground.aer");
  private static final StoreName GROUND = StoreName.parse("ground.aeground");
  private static final Name TYPE = new Name("type");

  /// The first bearing height and water observation for an occupied station column.
  record Survey(int height, boolean water) {}

  private final Problem problem;
  private final Element road;
  private final Element type;
  private final Collection<String> replaceable;
  private final GroundCatalog catalog;
  private final GroundFile ground;
  private final GroundHistory full;
  private final Set<Position> selection = new TreeSet<>(GroundWire.ORDER);
  private final Set<Position> writes = new TreeSet<>(GroundWire.ORDER);
  private final Map<Position, Integer> holdings = new TreeMap<>(GroundWire.ORDER);
  private GroundHistory selected;
  private ByteBuffer temporary;
  private GroundFile proposal;

  /// Validate the accepted chain even when today's design has made the answer stale.
  static RoadHistory open(Problem problem, Element type, Collection<String> replaceable) {
    var road = problem.element();
    try {
      return new RoadHistory(problem, type, replaceable);
    } catch (LoweringRefusal | IllegalArgumentException bad) {
      throw new IllegalArgumentException(
          "Saved road "
              + road.name().text()
              + ", ground.aer or ground.aeground: "
              + bad.getMessage(),
          bad);
    }
  }

  private RoadHistory(Problem problem, Element type, Collection<String> replaceable)
      throws LoweringRefusal {
    this.problem = problem;
    road = problem.element();
    this.type = type;
    this.replaceable = List.copyOf(replaceable);

    var index = problem.storeFile(CATALOG);
    var bytes = problem.storeFile(GROUND);
    require(
        index.isPresent() == bytes.isPresent(),
        "missing " + (index.isEmpty() ? CATALOG.path() : GROUND.path()));
    catalog = index.isEmpty() ? new GroundCatalog() : GroundCatalog.read(index.get(), bytes.get());
    ground = bytes.isEmpty() ? null : GroundFile.read(bytes.get(), catalog.anchor);
    if (ground != null) {
      catalog.verify(ground);
    }
    verifyMembers();
    checkPeers();
    full = history(catalog.anchor, bytes);
    if (ground != null) {
      ground.forEach((at, write) -> captured(at));
    }
  }

  /// The anchor may name another road. Only this target can supply its three solved files.
  private void verifyMembers() throws LoweringRefusal {
    var member = catalog.members.get(road.name().text());
    boolean saved = member != null;
    for (var name : List.of(RoadDetail.DETAIL, RoadDetail.SOLVED, RoadDetail.FORMATION)) {
      require(
          road.has(name) == saved,
          saved ? "missing " + name.text() : "saved " + name.text() + " has no ground record");
    }
    if (!saved) {
      return;
    }

    ByteBuffer payload = road.dataFile(RoadDetail.DETAIL);
    var detail = RoadDetail.read(payload);
    require(detail.name().equals(road.name()), "wrong road in detail");
    require(
        ByteBuffer.wrap(detail.solvedDigest()).equals(road.dataFileDigest(RoadDetail.SOLVED)),
        "solved digest mismatch");
    require(
        ByteBuffer.wrap(detail.formationDigest()).equals(road.dataFileDigest(RoadDetail.FORMATION)),
        "formation digest mismatch");
    RoadFiles.verify(detail, road.dataFile(RoadDetail.SOLVED), road.dataFile(RoadDetail.FORMATION));
    catalog.verifyDetail(detail, payload, ground);
    if (ByteBuffer.wrap(detail.typeDigest()).equals(road.digestOf(TYPE))) {
      require(Arrays.equals(member.type(), ownType()), "type digest mismatch");
    }
  }

  /// An active road cannot simply disappear from the design. A retired member is safe to drop once
  /// its last restoration or debt has settled, even if it supplied the previous anchor.
  private void checkPeers() {
    var present = new TreeSet<String>();
    present.add(road.name().text());
    problem.peers(new Name("road")).forEach(peer -> present.add(peer.name().text()));
    var keepers = new TreeSet<String>();
    catalog.entries.values().forEach(entry -> keepers.add(entry.keeper().text()));
    catalog
        .members
        .entrySet()
        .removeIf(row -> {
          var name = row.getKey();
          if (present.contains(name)) {
            return false;
          }
          require(
              row.getValue().removed()
                  && row.getValue().footprint().isEmpty()
                  && !keepers.contains(name),
              "Road " + name + " is missing. Restore the element and use removal first.");
          return true;
        });
  }

  /// Accept only the exact states recorded for current peer designs. A kit edit alone is invisible
  /// through peers. The edited road checks its new states against the other accepted surfaces.
  Map<Name, Map<Position, BlockState>> surfaces(Set<Name> peers, List<Element> types) {
    var byName = new TreeMap<String, Element>();
    types.forEach(element -> byName.put(element.name().text(), element));
    var result = new java.util.LinkedHashMap<Name, Map<Position, BlockState>>();
    for (var peer : problem.peers(new Name("road"))) {
      if (!peers.contains(peer.name())) {
        continue;
      }
      var member = catalog.members.get(peer.name().text());
      var peerType = byName.get(peer.element(TYPE).text());
      if (member != null
          && !member.removed()
          && peerType != null
          && Arrays.equals(member.road(), digest(peer))
          && Arrays.equals(member.type(), digest(peerType))) {
        result.put(peer.name(), new TreeMap<>(GroundWire.ORDER));
      }
    }
    catalog.entries.forEach((at, entry) -> {
      if (entry.writer() != null
          && result.containsKey(entry.writer())
          && !entry.target().block().equals("minecraft:air")) {
        result.get(entry.writer()).put(at, entry.target());
      }
    });
    return result;
  }

  private byte[] ownType() {
    return digest(type);
  }

  private static byte[] digest(Element element) {
    var digest = element.digest().duplicate();
    require(digest.remaining() == 32, "invalid type digest");
    var bytes = new byte[32];
    digest.get(bytes);
    return bytes;
  }

  /// SnapshotWorld reports a missing cell by throwing on this read alone.
  BlockState captured(Position at) {
    try {
      return problem
          .world()
          .blockState(Math.toIntExact(at.x()), Math.toIntExact(at.y()), Math.toIntExact(at.z()));
    } catch (IllegalStateException missing) {
      throw new Refusal(
          new StopSubject(road.name(), new Name("line")),
          at,
          "The capture misses " + at + " for road " + road.name().text() + ".");
    }
  }

  /// Resolve the full state behind the public history's original ID. An old deck can have different
  /// waterlogging from the block it covered, even with the very same ID.
  BlockState original(Position at) {
    BlockState current = captured(at);
    String block = full.originalBlock(at);
    var entry = catalog.entries.get(at);
    if (entry != null && ground.original(at).block().equals(block)) {
      return ground.original(at);
    }
    if (current.block().equals(block)) {
      return current;
    }
    require(block.equals("minecraft:air"), "Missing original state at " + at);
    return new BlockState(block, Map.of());
  }

  /// A pending restoration may still show our old deck before its plan runs. Include these
  /// positions when querying ownership, even though the new footprint has withdrawn them.
  List<Position> previousPositions() {
    var positions = new TreeSet<>(GroundWire.ORDER);
    var member = catalog.members.get(road.name().text());
    if (member != null) {
      positions.addAll(member.footprint());
    }
    positions.addAll(keptPositions());
    return List.copyOf(positions);
  }

  private Set<Position> keptPositions() {
    var kept = new TreeSet<>(GroundWire.ORDER);
    catalog.entries.forEach((at, entry) -> {
      if (entry.keeper().equals(road.name())) {
        kept.add(at);
      }
    });
    return kept;
  }

  GroundHistory full() {
    return full;
  }

  Optional<Survey> survey(Position station) {
    return Optional.ofNullable(catalog.surveys.get(column(station)));
  }

  /// The review reads the proposed column only after saving the finished history. This does not
  /// authorize writes or change the station survey.
  BlockState firstBlock(Position at) {
    return proposal.original(at);
  }

  /// Include prior withdrawals and debts even when this road has moved away from the column.
  GroundHistory select(List<Position> positions) {
    require(selected == null, "history already selected");
    for (var at : positions) {
      var entry = catalog.entries.get(at);
      require(
          entry == null || entry.keeper().equals(road.name()),
          "road "
              + road.name().text()
              + " would take "
              + at
              + " from "
              + (entry == null ? "" : entry.keeper().text()));
      writes.add(at);
    }
    selection.addAll(writes);
    selection.addAll(keptPositions());

    var bytes =
        ground == null
            ? Optional.<ByteBuffer>empty()
            : Optional.of(ground.subset(selection, true).encode(catalog.anchor));
    selected = history(catalog.anchor, bytes);
    return selected;
  }

  /// Discard a finished attempt before clearing additional stranded vegetation. Reopen the accepted
  /// pair for the larger edit, without carrying forward any tentative writes.
  void retrySelection() {
    require(selected != null && temporary == null, "cannot retry a claimed selection");
    selected = null;
    selection.clear();
    writes.clear();
  }

  /// Read the public claim runs and check them against the temporary encoding. An encoded write
  /// without a claim must be an existing waiting original, never a new placement.
  List<Formation.Claim> claims() {
    require(selected != null && temporary == null, "expected one finished selection");
    var builder = Formation.builder();
    selected.addClaimsTo(builder);
    var claims = decode(builder);
    temporary = selected.encode(catalog.anchor).data();
    var proposed = GroundFile.read(temporary, catalog.anchor);
    for (var claim : claims) {
      for (long y = claim.fromY(); y <= claim.toY(); y++) {
        var at = new Position(claim.x(), y, claim.z());
        require(
            proposed.write(at) != null && proposed.original(at).equals(claim.original()),
            "ground claim mismatch at " + at);
        require(
            holdings.put(at, RoadFiles.holding(claim.holding())) == null,
            "duplicate claim at " + at);
      }
    }
    proposed.forEach((at, write) -> {
      require(selection.contains(at), "unexpected ground write at " + at);
      var prior = catalog.entries.get(at);
      require(holdings.containsKey(at) || prior != null, "unclaimed new write at " + at);
      if (prior != null) {
        checkOriginal(at, prior, proposed.original(at));
      }
    });
    for (var at : writes) {
      require(Integer.valueOf(0).equals(holdings.get(at)), "missing held claim at " + at);
    }
    return claims;
  }

  /// A giving-back record can be released by Earthworks when the capture instead shows ordinary new
  /// ground. Only an exact new original for a fresh write may replace it.
  private void checkOriginal(Position at, GroundCatalog.Entry prior, BlockState original) {
    if (ground.original(at).equals(original)) {
      return;
    }
    // A house can hide a pending restoration for one solve. In that case AERG marks it
    // dormant, but AEGS still records the original as target and the old deck as witness.
    var record = ground.write(at);
    var saved = ground.original(at);
    boolean pending =
        (prior.holding() == 1 || prior.holding() == GroundCatalog.DORMANT)
            && record.target().equals(saved)
            && !record.witness().equals(saved)
            && record.applied() == null;
    require(
        pending
            && writes.contains(at)
            && full.cutAllows(original.block())
            && original.equals(captured(at))
            && full.originalBlock(at).equals(original.block())
            && !record.witness().equals(original),
        "lost original at " + at);
  }

  private static List<Formation.Claim> decode(Formation.Builder builder) {
    var bytes = new ByteArrayOutputStream();
    try {
      builder.writeTo(bytes);
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    return Formation.decode(ByteBuffer.wrap(bytes.toByteArray())).claims();
  }

  /// Rebind the same finished selection and merge it into the untouched history. Read back both
  /// files and reopen the exact pair with Earthworks before submitting the upserts.
  List<StoreFile> save(ByteBuffer detail, Map<Position, Survey> stations) {
    require(temporary != null, "claim the finished selection first");
    try {
      var accepted = RoadDetail.read(detail);
      require(accepted.name().equals(road.name()), "wrong road in new detail");
      var encoded = selected.encode(detail).data();
      var fresh = GroundFile.read(encoded, detail);
      // Only the 32-byte anchor digest and the checksum change between the two encodings.
      require(body(temporary).equals(body(encoded)), "selection changed after claiming it");

      proposal = ground == null ? fresh : ground.merge(selection, fresh);
      var bytes = ground == null ? encoded : proposal.encode(detail);
      catalog.replace(detail, accepted, ownType(), stations);
      catalog.update(road.name(), selection, fresh, holdings);
      var index = catalog.encode(bytes);

      var checked = GroundCatalog.read(index, bytes);
      checked.verify(GroundFile.read(bytes, checked.anchor));
      history(checked.anchor, Optional.of(bytes));
      return List.of(new StoreFile(CATALOG, index), new StoreFile(GROUND, bytes));
    } catch (LoweringRefusal | IllegalArgumentException bad) {
      throw new IllegalArgumentException(
          "Cannot save ground for " + road.name().text() + ". " + bad.getMessage(), bad);
    }
  }

  private static ByteBuffer body(ByteBuffer file) {
    int offset = 5 + 32;
    return file.slice(offset, file.limit() - offset - Integer.BYTES);
  }

  /// Supply the anchor only to Earthworks. Forward all other methods to the actual solve, including
  /// default methods whose implementation can be specific to the Engine worker.
  private GroundHistory history(ByteBuffer anchor, Optional<ByteBuffer> bytes) {
    var element =
        forward(
            Element.class,
            road,
            (method, args) -> {
              if (args != null && RoadDetail.DETAIL.equals(args[0])) {
                if (method.equals("has")) {
                  return bytes.isPresent();
                }
                if (method.equals("dataFile") && bytes.isPresent()) {
                  return anchor.asReadOnlyBuffer();
                }
              }
              return null;
            });
    var view =
        forward(
            Problem.class,
            problem,
            (method, args) -> {
              if (method.equals("element")) {
                return element;
              }
              if (method.equals("storeFile") && GROUND.equals(args[0])) {
                return bytes.map(ByteBuffer::asReadOnlyBuffer);
              }
              return null;
            });
    return GroundHistory.open(view, RoadDetail.DETAIL, GROUND, replaceable);
  }

  /// A null substitution means the call must reach the real problem or element unchanged.
  private static <T> T forward(
      Class<T> api, T original, BiFunction<String, Object[], Object> substitution) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (proxy, method, args) -> {
              Object value = substitution.apply(method.getName(), args);
              if (value != null) {
                return value;
              }
              try {
                return method.invoke(original, args);
              } catch (InvocationTargetException failure) {
                throw failure.getCause();
              }
            }));
  }
}
