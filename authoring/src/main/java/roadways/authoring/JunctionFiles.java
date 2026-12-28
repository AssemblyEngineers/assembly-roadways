package roadways.authoring;

import earthworks.authoring.Formation;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import roadways.JunctionDetail;

/// Verify the pair before using it as history, even when its design inputs have changed.
final class JunctionFiles {
  private JunctionFiles() {}

  /// Match the actual formation to the saved outline, including its exact keeper claims.
  static Formation.Decoded verify(JunctionDetail detail, ByteBuffer formation)
      throws LoweringRefusal {
    return verify(detail, formation, false);
  }

  /// Version 3 did not distinguish air from paving in its held runs.
  static void verifyHistory(JunctionDetail detail, ByteBuffer formation) throws LoweringRefusal {
    verify(detail, formation, true);
  }

  private static Formation.Decoded verify(
      JunctionDetail detail, ByteBuffer formation, boolean history) throws LoweringRefusal {
    ByteBuffer settings =
        RoadFiles.settings(detail.driveOn(), detail.maxFill(), detail.maxCut(), detail.clearance());
    RoadFiles.check(detail.settingsDigest(), settings, "settings", "junction");
    RoadFiles.check(detail.formationDigest(), formation, "formation", "junction");

    var rows = new ArrayList<Formation.Row>();
    for (var column : detail.columns()) {
      rows.add(RoadFiles.pin(column.at(), column.formationTop(), detail.clearance()));
    }
    var decoded = decode(formation);
    boolean legacyClaims = history && formation.get(formation.position() + 4) == 3;
    RoadFiles.verifyFormation(
        rows, detail.claims(), legacyClaims ? List.of() : detail.cells(), decoded);
    return decoded;
  }

  private static Formation.Decoded decode(ByteBuffer formation) throws LoweringRefusal {
    try {
      return Formation.decode(formation.duplicate());
    } catch (IllegalArgumentException damaged) {
      throw new LoweringRefusal("The saved junction formation is damaged.");
    }
  }
}
