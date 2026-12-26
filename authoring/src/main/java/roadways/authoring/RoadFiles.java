package roadways.authoring;

import earthworks.authoring.Formation;
import java.nio.ByteBuffer;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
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

  /// Verify a possibly stale set against its saved inputs, not the current design.
  static Formation.Decoded verify(RoadDetail detail, ByteBuffer solved, ByteBuffer formation)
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
    Solved host =
        Solved.read(solved.duplicate(), StructureRoles.ALL, inputs, formation.duplicate());
    if (host.revision() != 1
        || detail.removed() != (host.line() == null)
        || detail.removed() && !host.cells().isEmpty()
        || host.line() != null && host.line().stations() != detail.stations().size()) {
      throw new LoweringRefusal("The solved host does not match the road detail.");
    }
    var decoded = Formation.decode(formation.duplicate());
    verifyFormation(detail, decoded);
    return decoded;
  }

  static void check(byte[] expected, ByteBuffer bytes, String file, String owner)
      throws LoweringRefusal {
    if (!Arrays.equals(expected, digest(bytes))) {
      throw new LoweringRefusal("The " + file + " digest does not match the saved " + owner + ".");
    }
  }

  /// Check the pins, the highest occupied layers and the exact original of every claim.
  private static void verifyFormation(RoadDetail detail, Formation.Decoded formation)
      throws LoweringRefusal {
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
    verifyFormation(rows, detail.claims(), formation);
  }

  /// A standing column pins the block immediately below its base and clears through its top.
  static Formation.Row pin(Position at, long top, int clearance) {
    return new Formation.Row(
        (int) at.x(), (int) at.z(), (int) at.y() - 1, (int) (top - at.y() + 1) + clearance, 0);
  }

  /// Both participants publish exactly their own pins and the claims they keep in trust.
  static void verifyFormation(
      List<Formation.Row> rows, List<RoadDetail.Claim> claims, Formation.Decoded formation)
      throws LoweringRefusal {
    if (!formation.rows().equals(rows) || !formation.openings().isEmpty()) {
      throw new LoweringRefusal("The formation pins do not match the saved columns.");
    }
    verifyClaims(claims, formation.claims());
  }

  private static void verifyClaims(List<RoadDetail.Claim> expected, List<Formation.Claim> runs)
      throws LoweringRefusal {
    int index = 0;
    for (Formation.Claim run : runs) {
      int holding = holding(run.holding());
      for (long y = run.fromY(); y <= run.toY(); y++) {
        if (index >= expected.size()) {
          throw new LoweringRefusal("The formation has an extra claim.");
        }
        var claim = expected.get(index++);
        if (claim.holding() != holding
            || !claim.original().equals(run.original())
            || !claim.at().equals(new Position(run.x(), y, run.z()))
            || run.sealing()
            || run.spill()) {
          throw new LoweringRefusal("The formation claims do not match the saved claims.");
        }
      }
    }
    if (index != expected.size()) {
      throw new LoweringRefusal("The formation is missing claims.");
    }
  }

  static int holding(Formation.Holding holding) {
    return switch (holding) {
      case HELD -> 0;
      case GIVING_BACK -> 1;
      case OWED -> 3;
    };
  }
}
