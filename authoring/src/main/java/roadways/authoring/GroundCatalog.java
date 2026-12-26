package roadways.authoring;

import static roadways.authoring.GroundWire.column;
import static roadways.authoring.GroundWire.require;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import roadways.authoring.GroundWire.Reader;
import roadways.authoring.GroundWire.Writer;
import roadways.authoring.RoadHistory.Survey;

/// AERG 2 keeps station surveys separately from the footprint. Each saved elevation still has one
/// keeper and one writer until the handover rules take effect.
final class GroundCatalog {
  private static final int MAGIC = 0x41455247;
  static final int DORMANT = 4;
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());

  /// The footprint includes vegetation clears. Null stations mark a member carried over from v1.
  record Member(
      byte[] detail,
      byte[] road,
      byte[] type,
      boolean removed,
      List<Position> footprint,
      List<Position> stations) {
    static Member read(Reader in, int version) {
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
      List<Position> stations = version == 2 && in.flag() ? readStations(in) : null;
      require(stations == null || removed == stations.isEmpty(), "member station count");
      return new Member(detail, road, type, removed, footprint, stations);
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

    void write(Writer out) {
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

  /// The keeper survives a withdrawal until Earthworks settles the record.
  record Entry(Name keeper, Name writer, BlockState target, int holding) {
    static Entry read(Reader in) {
      Name keeper = in.name();
      Name writer = in.flag() ? in.name() : null;
      BlockState target = in.state();
      int holding = in.octet();
      require(!in.flag(), "transfer evidence requires a road meeting");
      require(
          holding == 0 || holding == 1 || holding == 3 || holding == DORMANT, "invalid holding");
      require(
          holding == 0 ? keeper.equals(writer) : writer == null,
          "invalid writer for " + keeper.text());
      return new Entry(keeper, writer, target, holding);
    }

    void write(Writer out) {
      out.token(keeper.text());
      out.flag(writer != null);
      if (writer != null) {
        out.token(writer.text());
      }
      out.state(target);
      out.octet(holding);
      out.flag(false);
    }
  }

  ByteBuffer anchor = ByteBuffer.allocate(0);
  final Map<String, Member> members = new TreeMap<>();
  final Map<Position, Survey> surveys = new TreeMap<>(GroundWire.ORDER);
  final Map<Position, Entry> entries = new TreeMap<>(GroundWire.ORDER);

  static GroundCatalog read(ByteBuffer bytes, ByteBuffer ground) {
    var in = new Reader(bytes, MAGIC);
    int version = in.octet();
    require(version == 1 || version == 2, "unsupported AERG version");
    var catalog = new GroundCatalog();
    catalog.anchor = in.blob();
    require(
        Arrays.equals(in.digest(), RoadFiles.digest(ground)), "ground.aeground digest mismatch");

    String previous = "";
    for (int left = in.count(103); left > 0; left--) {
      String name = in.name().text();
      require(previous.compareTo(name) < 0, "member order");
      catalog.members.put(name, Member.read(in, version));
      previous = name;
    }
    catalog.readPositions(in);
    in.end();
    return catalog;
  }

  private void readPositions(Reader in) {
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
      entries.put(at, Entry.read(in));
      previous = at;
    }
  }

  ByteBuffer encode(ByteBuffer ground) {
    var out = new Writer(MAGIC, 2);
    out.blob(anchor);
    out.bytes(RoadFiles.digest(ground));
    out.word(members.size());
    members.forEach((name, member) -> {
      out.token(name);
      member.write(out);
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
    });
    return out.finish();
  }

  /// Cross-check the index in both directions before opening the accepted or proposed history.
  void verify(GroundFile ground) throws LoweringRefusal {
    var footprints = new TreeMap<Position, String>(GroundWire.ORDER);
    members.forEach((name, member) -> {
      for (var at : member.footprint) {
        require(!member.removed || !entries.containsKey(at), "removed road still holds " + at);
        require(footprints.put(at, name) == null, "overlapping footprints at " + at);
      }
    });
    require(usedStations().containsAll(surveys.keySet()), "survey outside accepted stations");
    ground.forEach((at, write) -> {
      var entry = entries.get(at);
      require(
          entry != null && entry.target.equals(write.target()), "ground record mismatch at " + at);
    });
    entries.forEach((at, entry) -> {
      require(members.containsKey(entry.keeper.text()), "unknown keeper at " + at);
      require(ground.write(at) != null, "missing ground.aeground write at " + at);
      String owner = footprints.get(at);
      require(
          entry.writer == null ? owner == null : entry.writer.text().equals(owner),
          "footprint and writer disagree at " + at);
      checkTarget(ground, at, entry);
    });
    verifyDetail(RoadDetail.read(anchor), anchor, ground);
  }

  private static void checkTarget(GroundFile ground, Position at, Entry entry) {
    if (entry.holding == 1) {
      require(
          ground.original(at).equals(entry.target) || AIR.equals(entry.target),
          "invalid restoration at " + at);
    }
    if (entry.holding == 3) {
      require(
          AIR.equals(entry.target) && AIR.equals(ground.write(at).applied()),
          "missing debt at " + at);
    }
  }

  /// Verify the anchor and the actual target separately. A different road can be the anchor.
  void verifyDetail(RoadDetail detail, ByteBuffer payload, GroundFile ground) {
    Name name = detail.name();
    var member = members.get(name.text());
    require(
        member != null
            && Arrays.equals(member.detail, RoadFiles.digest(payload))
            && Arrays.equals(member.road, detail.roadDigest())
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
    for (var station : detail.stations()) {
      var survey = surveys.get(column(station.at()));
      require(
          survey != null && survey.height() == station.ground(),
          "survey mismatch at " + station.at());
    }
    for (var cell : detail.cells()) {
      var entry = entries.get(cell.at());
      // Earthworks' noteRemoval leaves no write for vegetation that must stay gone.
      if (entry == null && cell.action() == 1) {
        continue;
      }
      require(
          entry != null && entry.keeper.equals(name) && entry.target.equals(cell.target()),
          "saved cell mismatch at " + cell.at());
    }
    verifyClaims(detail, ground);
  }

  private void verifyClaims(RoadDetail detail, GroundFile ground) {
    var claims = detail.claims().iterator();
    for (var item : entries.entrySet()) {
      var entry = item.getValue();
      if (!entry.keeper.equals(detail.name()) || entry.holding == DORMANT) {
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

  static List<Position> footprint(RoadDetail detail) {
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

  private static List<Position> stationColumns(RoadDetail detail) {
    var stations = new TreeSet<Position>(GroundWire.ORDER);
    detail.stations().forEach(station -> stations.add(column(station.at())));
    return List.copyOf(stations);
  }

  /// Replace only this road, retaining every other member's accepted station list.
  void replace(ByteBuffer bytes, RoadDetail detail, byte[] type, Map<Position, Survey> stations) {
    anchor = bytes.asReadOnlyBuffer();
    var member =
        new Member(
            RoadFiles.digest(bytes),
            detail.roadDigest(),
            type,
            detail.removed(),
            footprint(detail),
            stationColumns(detail));
    members.put(detail.name().text(), member);

    var current = new TreeSet<Position>(GroundWire.ORDER);
    for (var station : detail.stations()) {
      Position at = station.at();
      var survey = stations.get(at);
      require(survey != null && survey.height() == station.ground(), "missing survey at " + at);
      var prior = surveys.putIfAbsent(column(at), survey);
      require(prior == null || prior.equals(survey), "changed first survey at " + at);
      current.add(at);
    }
    require(current.equals(stations.keySet()), "unexpected station survey");
    surveys.keySet().retainAll(usedStations());
  }

  /// Replace the claims of this road, including dormant entries saved without a formation claim.
  void update(
      Name road, Set<Position> selection, GroundFile fresh, Map<Position, Integer> holdings) {
    selection.forEach(entries::remove);
    fresh.forEach((at, write) -> {
      int holding = holdings.getOrDefault(at, DORMANT);
      entries.put(at, new Entry(road, holding == 0 ? road : null, write.target(), holding));
    });
  }
}
