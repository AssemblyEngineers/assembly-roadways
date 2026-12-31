package roadways.authoring;

import static roadways.authoring.GroundWire.column;
import static roadways.authoring.GroundWire.require;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.JunctionDetail;
import roadways.RoadDetail;
import roadways.authoring.GroundWire.Reader;
import roadways.authoring.GroundWire.Writer;
import roadways.authoring.RoadHistory.Survey;

/// One keeper per original, one current writer per occupied elevation. An earlier member's
/// superseded decision can still be checked while its accepted detail awaits another solve.
final class GroundCatalog {
  private static final int MAGIC = 0x41455247;
  static final int DORMANT = 4;
  static final int RETURNED_PLANT = 5;
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());

  /// The footprint includes vegetation clears. A junction lists its actual columns instead of
  /// stations. Only a road carried over from v1 may have an unknown list.
  record Member(
      byte[] detail,
      byte[] road,
      byte[] type,
      boolean removed,
      List<Position> footprint,
      @Nullable List<Position> stations,
      boolean junction) {
    Member(
        byte[] detail,
        byte[] road,
        byte[] type,
        boolean removed,
        List<Position> footprint,
        @Nullable List<Position> stations) {
      this(detail, road, type, removed, footprint, stations, false);
    }

    static Member read(Reader in, int version) {
      boolean junction = version >= 4 && in.flag();
      byte[] detail = in.digest();
      byte[] road = in.digest();
      byte[] type = in.digest();
      boolean removed = in.flag();
      var footprint = new java.util.ArrayList<Position>();
      for (int left = in.count(12); left > 0; left--) {
        var at = in.position();
        require(
            footprint.isEmpty() || GroundWire.ORDER.compare(footprint.getLast(), at) < 0,
            "footprint order");
        footprint.add(at);
      }
      List<Position> stations = version >= 2 && in.flag() ? readStations(in) : null;
      require(!junction || stations != null, "missing junction columns");
      require(stations == null || removed == stations.isEmpty(), "member station count");
      return new Member(detail, road, type, removed, footprint, stations, junction);
    }

    private static List<Position> readStations(Reader in) {
      var stations = new java.util.ArrayList<Position>();
      for (int left = in.count(8); left > 0; left--) {
        var at = in.column();
        require(
            stations.isEmpty() || GroundWire.ORDER.compare(stations.getLast(), at) < 0,
            "member station order");
        stations.add(at);
      }
      return List.copyOf(stations);
    }

    void write(Writer out, int version) {
      if (version >= 4) {
        out.flag(junction);
      }
      out.bytes(detail);
      out.bytes(road);
      out.bytes(type);
      out.flag(removed);
      out.word(footprint.size());
      footprint.forEach(out::position);
      out.flag(stations != null);
      if (stations != null) {
        out.word(stations.size());
        stations.forEach(out::column);
      }
    }
  }

  /// An unchanged adoption, observed while the old builder was still available to the Engine.
  record Transfer(Name builder, Name successor, byte[] detail, BlockState state) {
    static Transfer read(Reader in) {
      var transfer = new Transfer(in.name(), in.name(), in.digest(), in.state());
      require(!transfer.builder.equals(transfer.successor), "transfer to the same road");
      return transfer;
    }

    void write(Writer out) {
      out.token(builder.text());
      out.token(successor.text());
      out.bytes(detail);
      out.state(state);
    }
  }

  /// The last writer may have withdrawn. Only a held record can still have a writer.
  record Entry(
      Name keeper,
      @Nullable Name writer,
      BlockState target,
      int holding,
      @Nullable Transfer transfer) {
    Entry(Name keeper, @Nullable Name writer, BlockState target, int holding) {
      this(keeper, writer, target, holding, null);
    }

    static Entry read(Reader in, int version) {
      Name keeper = in.name();
      Name writer = in.flag() ? in.name() : null;
      BlockState target = in.state();
      int holding = in.octet();
      require(
          holding == 0
              || holding == 1
              || holding == 3
              || holding == DORMANT
              || version == 6 && holding == RETURNED_PLANT,
          "invalid holding");
      require(
          holding == 0 ? writer != null : writer == null, "invalid writer for " + keeper.text());
      require(version >= 3 || writer == null || keeper.equals(writer), "unexpected handover");
      return new Entry(keeper, writer, target, holding);
    }

    /// A pending withdrawal can still have its former builder's exact placement standing.
    boolean pendingCover(
        Name owner, BlockState standing, BlockState original, GroundFile.Write saved) {
      return holding == 1
          && writer == null
          && transfer != null
          && keeper.equals(transfer.successor())
          && transfer.builder().equals(owner)
          && transfer.state().equals(standing)
          && target.equals(original)
          && saved.applied() == null
          && saved.witness().equals(standing);
    }

    boolean claimed() {
      return holding != DORMANT && holding != RETURNED_PLANT;
    }

    void write(Writer out) {
      out.token(keeper.text());
      out.flag(writer != null);
      if (writer != null) {
        out.token(writer.text());
      }
      out.state(target);
      out.octet(holding);
    }
  }

  /// The claim or write visible in one member's accepted detail before another road superseded it.
  record Prior(Entry entry, BlockState original) {}

  ByteBuffer anchor = ByteBuffer.allocate(0);
  final Map<String, Member> members = new TreeMap<>();
  final Map<Position, Survey> surveys = new TreeMap<>(GroundWire.ORDER);
  final Map<Position, Entry> entries = new TreeMap<>(GroundWire.ORDER);
  final Map<Position, Name> observed = new TreeMap<>(GroundWire.ORDER);
  private final Map<String, ByteBuffer> junctionEvidence = new TreeMap<>();
  private final Map<String, Map<Position, Prior>> pending = new TreeMap<>();

  static GroundCatalog read(ByteBuffer bytes, ByteBuffer ground) {
    var in = new Reader(bytes, MAGIC);
    int version = in.octet();
    require(version >= 1 && version <= 6, "unsupported AERG version");
    var catalog = new GroundCatalog();
    catalog.anchor = in.blob();
    require(
        Arrays.equals(in.digest(), RoadFiles.digest(ground)), "ground.aeground digest mismatch");

    String previous = "";
    for (int left = in.count(103); left > 0; left--) {
      String name = in.name().text();
      require(previous.compareTo(name) < 0, "member order");
      catalog.members.put(name, Member.read(in, version));
      if (version >= 3) {
        catalog.readPending(in, name);
      }
      previous = name;
    }
    catalog.readPositions(in, version);
    if (version >= 5) {
      catalog.readEvidence(in, version);
    }
    in.end();
    require(catalog.version() == Math.max(2, version), "inconsistent AERG version");
    return catalog;
  }

  /// A copied solution must be the exact accepted payload. Its digest is already bound to the
  /// member's primary file, so a second copy cannot independently change the participant's history.
  private void readEvidence(Reader in, int version) {
    String previous = "";
    for (int left = in.count(6); left > 0; left--) {
      String name = in.name().text();
      var member = members.get(name);
      if (member == null) {
        throw new IllegalArgumentException("junction evidence member");
      }
      require(
          previous.compareTo(name) < 0 && member.junction() && !member.removed(),
          "junction evidence member");
      var bytes = in.blob();
      require(Arrays.equals(member.detail(), RoadFiles.digest(bytes)), "junction evidence digest");
      junctionEvidence.put(name, bytes);
      previous = name;
    }
    require(version == 6 || !junctionEvidence.isEmpty(), "missing junction evidence");
  }

  private void readPending(Reader in, String name) {
    var rows = new TreeMap<Position, Prior>(GroundWire.ORDER);
    for (int left = in.count(25); left > 0; left--) {
      Position at = in.position();
      require(
          rows.isEmpty() || GroundWire.ORDER.compare(rows.lastKey(), at) < 0, "supersession order");
      rows.put(at, new Prior(Entry.read(in, 3), in.state()));
    }
    if (!rows.isEmpty()) {
      pending.put(name, rows);
    }
  }

  private void readPositions(Reader in, int version) {
    Position previous = null;
    for (int left = in.count(13); left > 0; left--) {
      Position at = in.column();
      require(previous == null || GroundWire.ORDER.compare(previous, at) < 0, "survey order");
      surveys.put(at, new Survey(in.word(), in.flag()));
      previous = at;
    }
    previous = null;
    for (int left = in.count(23); left > 0; left--) {
      Position at = in.position();
      require(previous == null || GroundWire.ORDER.compare(previous, at) < 0, "record order");
      var entry = Entry.read(in, version);
      if (in.flag()) {
        require(version >= 3, "unexpected transfer evidence");
        entry =
            new Entry(entry.keeper, entry.writer, entry.target, entry.holding, Transfer.read(in));
      }
      entries.put(at, entry);
      if (version >= 3 && in.flag()) {
        observed.put(at, in.name());
      }
      previous = at;
    }
  }

  ByteBuffer encode(ByteBuffer ground) {
    int version = version();
    var out = new Writer(MAGIC, version);
    out.blob(anchor);
    out.bytes(RoadFiles.digest(ground));
    out.word(members.size());
    members.forEach((name, member) -> {
      out.token(name);
      member.write(out, version);
      if (version >= 3) {
        var rows = pending.getOrDefault(name, Map.of());
        out.word(rows.size());
        rows.forEach((at, prior) -> {
          out.position(at);
          prior.entry.write(out);
          out.state(prior.original);
        });
      }
    });
    out.word(surveys.size());
    surveys.forEach((at, survey) -> {
      out.column(at);
      out.word(survey.height());
      out.flag(survey.water());
    });
    out.word(entries.size());
    entries.forEach((at, entry) -> {
      out.position(at);
      entry.write(out);
      out.flag(entry.transfer != null);
      if (entry.transfer != null) {
        entry.transfer.write(out);
      }
      if (version >= 3) {
        var builder = observed.get(at);
        out.flag(builder != null);
        if (builder != null) {
          out.token(builder.text());
        }
      }
    });
    if (version >= 5) {
      out.word(junctionEvidence.size());
      junctionEvidence.forEach((name, evidence) -> {
        out.token(name);
        out.blob(evidence);
      });
    }
    return out.finish();
  }

  private int version() {
    if (entries.values().stream().anyMatch(entry -> entry.holding == RETURNED_PLANT)) {
      return 6;
    }
    if (!junctionEvidence.isEmpty()) {
      return 5;
    }
    if (members.values().stream().anyMatch(Member::junction)) {
      return 4;
    }
    if (!pending.isEmpty() || !observed.isEmpty()) {
      return 3;
    }
    for (var item : entries.entrySet()) {
      var entry = item.getValue();
      if (entry.transfer != null
          || entry.writer != null
              && (!entry.writer.equals(entry.keeper) || !lists(entry.writer, item.getKey()))) {
        return 3;
      }
    }
    return 2;
  }

  boolean lists(Name name, Position at) {
    var member = members.get(name.text());
    return member != null && Collections.binarySearch(member.footprint, at, GroundWire.ORDER) >= 0;
  }

  /// An outstanding member decision can still name a different writer at this elevation.
  boolean hasPending(Position at) {
    return pending.values().stream().anyMatch(rows -> rows.containsKey(at));
  }

  /// The only permitted superseded row is the keeper's own unchanged placement.
  boolean permitsRimTransfer(Position at, Name keeper, BlockState before) {
    var original = pending.getOrDefault(keeper.text(), Map.of()).get(at);
    if (original == null) {
      return !hasPending(at);
    }
    var prior = original.entry();
    return prior.holding() == 0
        && keeper.equals(prior.keeper())
        && keeper.equals(prior.writer())
        && prior.transfer() == null
        && (prior.target().equals(before) || HandoverCheck.connectedWall(prior.target(), before))
        && AIR.equals(original.original())
        && lists(keeper, at)
        && pending.entrySet().stream()
            .noneMatch(
                row -> !row.getKey().equals(keeper.text()) && row.getValue().containsKey(at));
  }

  /// A withdrawal can leave this participant named only in an earlier claim or builder record.
  boolean involves(Name name, Position at, Entry entry) {
    var transfer = entry.transfer();
    return name.equals(entry.keeper())
        || name.equals(entry.writer())
        || transfer != null
            && (name.equals(transfer.builder()) || name.equals(transfer.successor()))
        || name.equals(observed.get(at))
        || pending.getOrDefault(name.text(), Map.of()).containsKey(at);
  }

  /// The other half of a cleared plant and the support of a former rail can belong to a different
  /// writer. Keep just the indexed layers beside each original obligation.
  Set<Position> formerCells(Name name) {
    var positions = new TreeSet<Position>(GroundWire.ORDER);
    var saved = members.get(name.text());
    if (saved != null) {
      positions.addAll(saved.footprint());
    }
    entries.forEach((at, entry) -> {
      if (involves(name, at, entry)) {
        positions.add(at);
      }
    });
    for (var at : List.copyOf(positions)) {
      for (long offset : List.of(-1L, 1L)) {
        var beside = new Position(at.x(), at.y() + offset, at.z());
        if (entries.containsKey(beside)) {
          positions.add(beside);
        }
      }
    }
    return positions;
  }

  /// Cross-check the index in both directions before opening the accepted or proposed history.
  void verify(GroundFile ground) throws LoweringRefusal {
    var clears = new TreeSet<Position>(GroundWire.ORDER);
    members.forEach((name, member) -> {
      for (var at : member.footprint) {
        var entry = visible(name, at);
        if (entry == null) {
          require(clears.add(at), "overlapping clears at " + at);
        } else {
          require(
              !member.removed && entry.writer != null && name.equals(entry.writer.text()),
              "footprint mismatch at " + at);
        }
      }
    });
    require(usedStations().containsAll(surveys.keySet()), "survey outside accepted stations");
    ground.forEach((at, write) -> {
      var entry = entries.get(at);
      require(
          entry != null && entry.target.equals(write.target()), "ground record mismatch at " + at);
    });
    entries.forEach((at, entry) -> {
      var keeper = members.get(entry.keeper.text());
      if (keeper == null) {
        throw new IllegalArgumentException("unknown keeper at " + at);
      }
      require(ground.write(at) != null, "missing ground.aeground write at " + at);
      require(
          entry.writer == null || members.containsKey(entry.writer.text()),
          "unknown writer at " + at);
      require(entry.holding != 0 || !keeper.removed, "retired keeper at " + at);
      checkTarget(ground, at, entry);
      if (entry.holding == RETURNED_PLANT) {
        verifyReturnedPlant(ground, at, entry, keeper);
      }
      verifyEvidence(ground, at, entry);
    });
    var detail = SavedParticipant.anchor(anchor);
    require(!pending.containsKey(detail.name().text()), "superseded anchor");
    pending.forEach(
        (name, rows) -> rows.forEach((at, prior) -> verifyPrior(name, at, prior, ground)));
    verifyDetail(detail, anchor, ground);
    for (var evidence : junctionEvidence.entrySet()) {
      var bytes = evidence.getValue();
      var saved = SavedParticipant.of(JunctionDetail.read(bytes));
      require(
          saved.name().text().equals(evidence.getKey()) && !saved.removed() && saved.hasFittings(),
          "junction evidence owner");
      verifyDetail(saved, bytes, ground);
    }
  }

  /// A completed return cannot be a live debt or a superseded claim. Its keeper and the exact
  /// original and air states must still agree with the accepted files.
  private void verifyReturnedPlant(GroundFile ground, Position at, Entry entry, Member keeper) {
    var write = ground.requiredWrite(at);
    require(
        !keeper.removed
            && !keeper.junction
            && entry.writer == null
            && entry.transfer == null
            && !observed.containsKey(at)
            && pending.values().stream().noneMatch(rows -> rows.containsKey(at))
            && RoadMaterials.growsOnSoil(ground.original(at))
            && AIR.equals(write.target())
            && AIR.equals(write.witness())
            && AIR.equals(write.applied()),
        "invalid completed plant return at " + at);
  }

  /// Only an exact accepted solution can distinguish a former fitting from a raised strip.
  @Nullable JunctionDetail previousJunction(Name name) {
    var bytes = junctionEvidence.get(name.text());
    var member = members.get(name.text());
    if (bytes == null
        && member != null
        && member.junction()
        && Arrays.equals(member.detail(), RoadFiles.digest(anchor))) {
      bytes = anchor;
    }
    if (bytes == null) {
      return null;
    }
    try {
      return JunctionDetail.read(bytes);
    } catch (LoweringRefusal damaged) {
      throw new IllegalArgumentException("Damaged evidence for junction " + name.text(), damaged);
    }
  }

  /// A prior record can explain only the named member's old claim or placement. The original must
  /// agree with the one that the current writer preserves.
  private void verifyPrior(String name, Position at, Prior prior, GroundFile ground) {
    var current = entries.get(at);
    var old = prior.entry;
    if (current == null || !prior.original.equals(ground.original(at))) {
      throw new IllegalArgumentException("superseded original at " + at);
    }
    require(affected(name, at, old, current), "unexpected supersession at " + at);
    if (old.holding == 3) {
      require(AIR.equals(old.target), "invalid earlier debt at " + at);
    } else {
      checkTarget(ground, at, old);
    }
  }

  private void verifyEvidence(GroundFile ground, Position at, Entry entry) {
    var write = ground.requiredWrite(at);
    var builder = observed.get(at);
    if (builder != null) {
      require(members.containsKey(builder.text()), "unknown observed builder at " + at);
    }
    var transfer = entry.transfer;
    if (transfer == null) {
      return;
    }
    var successor = members.get(transfer.successor.text());
    if (successor == null) {
      throw new IllegalArgumentException("unknown transfer successor at " + at);
    }
    require(
        transfer.state.equals(write.witness()) || transfer.state.equals(write.target()),
        "transfer state mismatch at " + at);
    if (lists(transfer.successor, at)) {
      require(
          Arrays.equals(transfer.detail, successor.detail), "transfer digest mismatch at " + at);
    }
  }

  private @Nullable Entry visible(String name, Position at) {
    var old = pending.getOrDefault(name, Map.of()).get(at);
    return old == null ? entries.get(at) : old.entry;
  }

  private void checkTarget(GroundFile ground, Position at, Entry entry) {
    if (entry.holding == 1) {
      require(
          ground.original(at).equals(entry.target)
              || AIR.equals(entry.target)
              || coveredReturn(ground, at, entry),
          "invalid restoration at " + at);
    }
    if (entry.holding == 3) {
      require(
          AIR.equals(entry.target) && AIR.equals(ground.requiredWrite(at).applied()),
          "missing debt at " + at);
    }
  }

  /// A deferred return can outlive the peer's placement. Its exact dirt witness proves the keeper
  /// already saw the target, while the detail readers still require cover for a write.
  private boolean coveredReturn(GroundFile ground, Position at, Entry entry) {
    if (!CoveredGround.temporary(ground.original(at), entry.target)) {
      return false;
    }
    var saved = ground.requiredWrite(at);
    if (saved.witness().equals(entry.target) && saved.applied() == null) {
      return true;
    }
    var above = entries.get(CoveredGround.above(at));
    return above != null
        && above.holding == 0
        && above.writer != null
        && !RoadCheck.air(above.target);
  }

  /// Verify the anchor and the actual target separately. Either kind can supply the anchor.
  void verifyDetail(SavedParticipant detail, ByteBuffer payload, GroundFile ground) {
    Name name = detail.name();
    var member = members.get(name.text());
    if (member == null) {
      throw new IllegalArgumentException("member mismatch for " + name.text());
    }
    require(
        Arrays.equals(member.detail, RoadFiles.digest(payload))
            && member.junction == detail.junction()
            && Arrays.equals(member.road, detail.own())
            && member.removed == detail.removed()
            && member.footprint.equals(footprint(detail)),
        "member mismatch for " + name.text());

    var stations = stationColumns(detail);
    if (member.stations == null) {
      var footprint = new TreeSet<Position>(GroundWire.ORDER);
      member.footprint.forEach(at -> footprint.add(column(at)));
      require(
          footprint.containsAll(stations), "station outside legacy footprint for " + name.text());
    } else {
      require(member.stations.equals(stations), "station mismatch for " + name.text());
    }
    for (var station : detail.bearings()) {
      var survey = surveys.get(column(station.at()));
      require(detail.matches(station, survey), "survey mismatch at " + station.at());
    }
    detail.cells().forEach(cell -> verifyCell(name, cell));
    verifyClaims(detail, ground);
  }

  private void verifyCell(Name name, RoadDetail.Cell cell) {
    var entry = visible(name.text(), cell.at());
    // Earthworks' noteRemoval leaves no write for vegetation that must stay gone.
    if (entry == null && cell.action() == 1) {
      return;
    }
    require(
        entry != null
            && entry.target.equals(cell.target())
            && (cell.action() == 2
                ? entry.keeper.equals(name) && (entry.holding == 1 || entry.holding == 3)
                : name.equals(entry.writer)),
        "saved cell mismatch at " + cell.at());
  }

  private void verifyClaims(SavedParticipant detail, GroundFile ground) {
    var claims = detail.claims().iterator();
    for (var item : entries.entrySet()) {
      var entry = Objects.requireNonNull(visible(detail.name().text(), item.getKey()));
      if (!entry.keeper.equals(detail.name()) || !entry.claimed()) {
        continue;
      }
      var at = item.getKey();
      require(claims.hasNext(), "missing claim at " + at);
      var claim = claims.next();
      require(
          claim.at().equals(at)
              && claim.holding() == entry.holding
              && claim.original().equals(ground.original(at)),
          "claim mismatch at " + at);
    }
    require(!claims.hasNext(), "unexpected saved claim");
  }

  private static List<Position> footprint(SavedParticipant detail) {
    return detail.cells().stream()
        .filter(cell -> cell.action() != 2)
        .map(RoadDetail.Cell::at)
        .toList();
  }

  /// Preserve the accepted station evidence even when a peer has moved or lost all its columns. A
  /// legacy footprint can include more than the station columns, so keep its surveys until that
  /// member solves again.
  private Set<Position> usedStations() {
    var used = new TreeSet<Position>(GroundWire.ORDER);
    for (var member : members.values()) {
      if (member.stations == null) {
        member.footprint.forEach(at -> used.add(column(at)));
      } else {
        require(surveys.keySet().containsAll(member.stations), "missing station survey");
        used.addAll(member.stations);
      }
    }
    return used;
  }

  private static List<Position> stationColumns(SavedParticipant detail) {
    var stations = new TreeSet<Position>(GroundWire.ORDER);
    detail.bearings().forEach(station -> stations.add(column(station.at())));
    return List.copyOf(stations);
  }

  /// Replace only this member, retaining every other accepted survey list.
  void replace(
      ByteBuffer bytes, SavedParticipant detail, byte[] type, Map<Position, Survey> stations) {
    anchor = bytes.asReadOnlyBuffer();
    var member =
        new Member(
            RoadFiles.digest(bytes),
            detail.own(),
            type,
            detail.removed(),
            footprint(detail),
            stationColumns(detail),
            detail.junction());
    members.put(detail.name().text(), member);
    if (detail.junction() && !detail.removed() && detail.hasFittings()) {
      junctionEvidence.put(detail.name().text(), bytes.asReadOnlyBuffer());
    } else {
      junctionEvidence.remove(detail.name().text());
    }
    pending.remove(detail.name().text());

    var current = new TreeSet<Position>(GroundWire.ORDER);
    for (var station : detail.bearings()) {
      Position at = station.at();
      var survey = stations.get(at);
      require(detail.matches(station, survey), "missing survey at " + at);
      var prior = surveys.putIfAbsent(column(at), survey);
      require(prior == null || prior.equals(survey), "changed first survey at " + at);
      current.add(at);
    }
    require(current.equals(stations.keySet()), "unexpected station survey");
    surveys.keySet().retainAll(usedStations());
  }

  /// A previous claim becomes stale only if its holding or keeper changes. A previous writer needs
  /// another solve if a different road now writes that cell or the target has changed.
  private boolean affected(String name, Position at, Entry old, Entry current) {
    boolean claimed = old.keeper.text().equals(name) && old.claimed();
    boolean written = old.writer != null && old.writer.text().equals(name) && lists(old.writer, at);
    boolean gained =
        current.keeper.text().equals(name)
            && current.claimed()
            && (!old.keeper.equals(current.keeper) || !old.claimed());
    return gained
        || claimed && (!old.keeper.equals(current.keeper) || old.holding != current.holding)
        || written
            && (!Objects.equals(old.writer, current.writer) || !old.target.equals(current.target));
  }

  /// Preserve the first superseded answer for each other member. A later solve can put that answer
  /// back in agreement, but cannot supply another road's accepted detail.
  void change(Name road, Position at, Entry next, BlockState original) {
    var previous = entries.put(at, next);
    if (previous == null) {
      return;
    }
    recordPrior(road, at, previous.keeper, previous, next, original);
    if (previous.writer != null && !previous.writer.equals(previous.keeper)) {
      recordPrior(road, at, previous.writer, previous, next, original);
    }
    if (!previous.keeper.equals(next.keeper)) {
      recordPrior(road, at, next.keeper, previous, next, original);
    }
    pending
        .entrySet()
        .removeIf(row -> {
          var prior = row.getValue().get(at);
          if (prior != null && !affected(row.getKey(), at, prior.entry, next)) {
            row.getValue().remove(at);
          }
          return row.getValue().isEmpty();
        });
  }

  private void recordPrior(
      Name road, Position at, Name other, Entry previous, Entry next, BlockState original) {
    if (!other.equals(road) && affected(other.text(), at, previous, next)) {
      if (previous.holding == RETURNED_PLANT) {
        previous = new Entry(previous.keeper, null, previous.target, DORMANT);
      }
      pending
          .computeIfAbsent(other.text(), _ -> new TreeMap<>(GroundWire.ORDER))
          .putIfAbsent(at, new Prior(previous, original));
    }
  }

  /// A withdrawn writer can still list its proposed cell, even if the original is already visible.
  /// A superseded footprint also needs its original until the corresponding member solves again.
  boolean neededByOther(Position at, Name road) {
    var entry = Objects.requireNonNull(entries.get(at));
    if (entry.writer != null && !road.equals(entry.writer) && lists(entry.writer, at)) {
      return true;
    }
    return pending.entrySet().stream()
        .anyMatch(row -> !row.getKey().equals(road.text()) && row.getValue().containsKey(at));
  }

  void release(Position at, Name road, RoadDetail.@Nullable Cell clear, GroundFile previous) {
    var entry = Objects.requireNonNull(entries.get(at));
    if (entry.writer != null && lists(entry.writer, at)) {
      require(
          road.equals(entry.writer)
              && road.equals(entry.keeper)
              && entry.holding == 0
              && entry.transfer == null
              && !observed.containsKey(at)
              && clear != null
              && AIR.equals(entry.target)
              && AIR.equals(clear.target())
              && RoadMaterials.simplePlant(clear.predecessor())
              && clear.predecessor().equals(previous.original(at))
              && clear.predecessor().equals(previous.requiredWrite(at).witness())
              && previous.requiredWrite(at).applied() == null,
          "writer still lists " + at);
    }
    require(
        pending.values().stream().noneMatch(rows -> rows.containsKey(at)),
        "A road still lists "
            + RoadDeck.Refusal.coordinates(at)
            + ". Solve the former writer before releasing it.");
    entries.remove(at);
    observed.remove(at);
  }
}
