package roadways.authoring;

import earthworks.authoring.Formation;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.RoadForms;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedInputs;
import urban_infrastructure.StructureRoles;

/// Bind all three saved payloads before reusing an old solution or accepting a new one.
final class RoadFiles {
  private RoadFiles() {}

  static byte[] digest(ByteBuffer data) {
    try {
      var sha = MessageDigest.getInstance("SHA-256");
      sha.update(data.duplicate());
      return sha.digest();
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  static ByteBuffer settings(int side, long fill, long cut, int clearance) {
    return ByteBuffer.allocate(24).putInt(side).putLong(fill).putLong(cut).putInt(clearance).flip();
  }

  /// Require a current host for a new solution. Only a history read can use an earlier host.
  static Formation.Decoded verify(RoadDetail detail, ByteBuffer solved, ByteBuffer formation)
      throws LoweringRefusal {
    return verify(detail, solved, formation, false).formation();
  }

  /// A route needs the host's spatial classes to distinguish a railing from a raised surface.
  static Solved verifyHost(RoadDetail detail, ByteBuffer solved, ByteBuffer formation)
      throws LoweringRefusal {
    return Objects.requireNonNull(verify(detail, solved, formation, false).host());
  }

  private record Verified(Formation.Decoded formation, @Nullable Solved host) {}

  /// Reopen a saved set against its own inputs, even after a design or component change.
  static void verifyHistory(RoadDetail detail, ByteBuffer solved, ByteBuffer formation)
      throws LoweringRefusal {
    try {
      verify(detail, solved, formation, true);
    } catch (LoweringRefusal invalid) {
      if ("stale_solution".equals(invalid.getMessage())) {
        throw new LoweringRefusal(
            "The saved host is unsupported or damaged. Restore the matching solution and ground files.");
      }
      throw invalid;
    }
  }

  private static Verified verify(
      RoadDetail detail, ByteBuffer solved, ByteBuffer formation, boolean history)
      throws LoweringRefusal {
    ByteBuffer settings =
        settings(detail.driveOn(), detail.maxFill(), detail.maxCut(), detail.clearance());
    check(detail.settingsDigest(), settings, "detail settings", "road");
    check(detail.solvedDigest(), solved, "solved", "road");
    check(detail.formationDigest(), formation, "formation", "road");

    var inputs =
        new SolvedInputs(new Name("road"), ByteBuffer.wrap(detail.roadDigest()))
            .with(new Name("type"), ByteBuffer.wrap(detail.typeDigest()))
            .with(new Name("kit"), ByteBuffer.wrap(detail.kitDigest()));
    if (detail.followsDigest() != null) {
      inputs.with(new Name("follows"), ByteBuffer.wrap(detail.followsDigest()));
    }
    Solved host = null;
    if (history && solved.remaining() > 4 && solved.get(solved.position() + 4) == 4) {
      verifyLegacy(solved, inputs, formation);
    } else {
      host = Solved.read(solved.duplicate(), StructureRoles.ALL, inputs, formation.duplicate());
      RoadForms.requireHost(detail, host);
      verifyLanes(detail, host);
    }
    var decoded = Formation.decode(formation.duplicate());
    boolean legacyClaims =
        history && !detail.recordsHeldClears() && formation.get(formation.position() + 4) == 3;
    verifyFormation(detail, decoded, legacyClaims);
    return new Verified(decoded, host);
  }

  /// Match the runs to the highest guarded placement in each winning drive column. The rows are
  /// ordered bottom to top, so the last placement gives the finished height, including steps.
  private static void verifyLanes(RoadDetail detail, Solved host) throws LoweringRefusal {
    if (host.line() == null) {
      return;
    }
    var runs =
        host.line()
            .lanes()
            .orElseThrow(() -> new LoweringRefusal("The road host has no lane declaration."));
    var tops = new LinkedHashMap<Position, Position>();
    for (var cell : detail.cells()) {
      if (cell.action() == 0) {
        tops.put(GroundWire.column(cell.at()), cell.at());
      }
    }
    var lanes = new LinkedHashMap<Position, Position>();
    for (var column : detail.columns()) {
      if (column.use() == 0 && column.winner().equals(detail.name())) {
        var key = GroundWire.column(column.at());
        lanes.put(key, tops.get(key));
      }
    }

    for (var run : runs) {
      var from = run.min();
      for (long x = from.x(); x <= run.max().x(); x++) {
        var at = new Position(x, from.y(), from.z());
        if (!at.equals(lanes.remove(GroundWire.column(at)))) {
          throw new LoweringRefusal("The host lane differs from the road at " + at + ".");
        }
      }
    }
    if (!lanes.isEmpty()) {
      throw new LoweringRefusal(
          "The host is missing a lane at " + lanes.firstEntry().getValue() + ".");
    }
  }

  /// AEUI 4 is stale for lowering. Its bound bytes are evidence of a past solve only. Check the
  /// original header and checksum without interpreting its sections as current forms.
  private static void verifyLegacy(ByteBuffer solved, SolvedInputs inputs, ByteBuffer formation)
      throws LoweringRefusal {
    String recovery = "Cannot verify the saved AEUI 4 host. Restore the matching road files.";
    try {
      GroundWire.require(solved.remaining() <= Solved.MAX_BYTES, "host size");
      var wire = new GroundWire.Reader(solved, Solved.MAGIC);
      GroundWire.require(
          wire.octet() == 4
              && wire.word() == 1
              && wire.name().equals(inputs.kind())
              && ByteBuffer.wrap(wire.digest()).equals(inputs.own())
              && wire.word() == inputs.size(),
          "host header");
      for (int i = 0; i < inputs.size(); i++) {
        GroundWire.require(
            wire.name().equals(inputs.member(i))
                && wire.word() == inputs.index(i)
                && ByteBuffer.wrap(wire.digest()).equals(inputs.digest(i)),
            "host inputs");
      }

      var crc = new CRC32();
      crc.update(formation.duplicate());
      GroundWire.require(
          wire.flag()
              && wire.word() == formation.remaining()
              && wire.word() == (int) crc.getValue(),
          "formation binding");
      // An empty host still has three tables, a line flag, cells, carried boxes and a drawing
      // length.
      GroundWire.require(wire.remaining() >= 25, "truncated host");
    } catch (IllegalArgumentException invalid) {
      throw new LoweringRefusal(recovery + " " + invalid.getMessage());
    }
  }

  static void check(byte[] expected, ByteBuffer bytes, String file, String owner)
      throws LoweringRefusal {
    if (!Arrays.equals(expected, digest(bytes))) {
      throw new LoweringRefusal("The " + file + " digest does not match the saved " + owner + ".");
    }
  }

  /// Check the pins, the highest occupied layers and the exact original of every claim.
  private static void verifyFormation(
      RoadDetail detail, Formation.Decoded formation, boolean legacyClaims) throws LoweringRefusal {
    var rows = new ArrayList<Formation.Row>();
    int cell = 0;
    for (RoadDetail.Column column : detail.columns()) {
      if (!column.winner().equals(detail.name())
          || detail.stations().get(column.station()).support() != 0) {
        continue;
      }
      Position at = column.at();
      long top = at.y();
      while (cell < detail.cells().size()) {
        var next = detail.cells().get(cell);
        if (next.at().x() > at.x() || next.at().x() == at.x() && next.at().z() > at.z()) {
          break;
        }
        if (next.at().x() == at.x() && next.at().z() == at.z() && next.action() == 0) {
          top = next.at().y();
        }
        cell++;
      }
      rows.add(pin(at, top, detail.clearance()));
    }
    verifyFormation(rows, detail.claims(), legacyClaims ? List.of() : detail.cells(), formation);
  }

  /// A standing column pins the block immediately below its base and clears through its top.
  static Formation.Row pin(Position at, long top, int clearance) {
    return new Formation.Row(
        (int) at.x(), (int) at.z(), (int) at.y() - 1, (int) (top - at.y() + 1) + clearance, 0);
  }

  /// Both participants publish exactly their own pins and the claims they keep in trust.
  static void verifyFormation(
      List<Formation.Row> rows,
      List<RoadDetail.Claim> claims,
      List<RoadDetail.Cell> cells,
      Formation.Decoded formation)
      throws LoweringRefusal {
    if (!formation.rows().equals(rows) || !formation.openings().isEmpty()) {
      throw new LoweringRefusal("The formation pins do not match the saved columns.");
    }
    verifyClaims(claims, cells, formation.claims());
  }

  /// Compare held flags to local writes in the same signed x, z, y order as the claim runs.
  private static void verifyClaims(
      List<RoadDetail.Claim> expected, List<RoadDetail.Cell> cells, List<Formation.Claim> runs)
      throws LoweringRefusal {
    int index = 0;
    int cell = 0;
    for (Formation.Claim run : runs) {
      int holding = holding(run.holding());
      for (long y = run.fromY(); y <= run.toY(); y++) {
        if (index >= expected.size()) {
          throw new LoweringRefusal("The formation has an extra claim.");
        }
        var claim = expected.get(index++);
        cell = verifyWrite(run, claim.at(), cells, cell);
        if (claim.holding() != holding
            || !claim.original().equals(run.original())
            || !claim.at().equals(new Position(run.x(), y, run.z()))
            || run.sealing()
            || run.keptOpen()
            || run.spill()) {
          throw new LoweringRefusal("The formation claims do not match the saved claims.");
        }
      }
    }
    if (index != expected.size()) {
      throw new LoweringRefusal("The formation is missing claims.");
    }
  }

  /// Advance through the local writes once. A retained claim may have no local write.
  private static int verifyWrite(
      Formation.Claim run, Position at, List<RoadDetail.Cell> cells, int index)
      throws LoweringRefusal {
    while (index < cells.size() && GroundWire.ORDER.compare(cells.get(index).at(), at) < 0) {
      index++;
    }
    if (run.holding() == Formation.Holding.HELD
        && index < cells.size()
        && cells.get(index).at().equals(at)
        && run.cleared() != RoadCheck.air(cells.get(index).target())) {
      throw new LoweringRefusal(
          "The formation clear does not match the saved write at " + at + ".");
    }
    return index;
  }

  static int holding(Formation.Holding holding) {
    return switch (holding) {
      case HELD -> 0;
      case GIVING_BACK -> 1;
      case OWED -> 3;
    };
  }
}
