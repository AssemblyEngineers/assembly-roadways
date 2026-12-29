package roadways.authoring;

import static roadways.authoring.GroundWire.require;

import java.nio.ByteBuffer;
import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.JunctionDetail;
import roadways.RoadDetail;

/// The fields a catalog can check against either primary payload, even after a design edit.
record SavedParticipant(
    Name name,
    boolean junction,
    byte[] own,
    byte[] namedType,
    boolean removed,
    boolean hasFittings,
    List<RoadDetail.Cell> cells,
    List<RoadDetail.Claim> claims,
    List<Bearing> bearings) {
  /// A road records the height at each station. A junction also records water at each column.
  record Bearing(Position at, int height, boolean water) {}

  /// Only an anchor can have either header. The target's declared kind selects its own reader.
  static SavedParticipant anchor(ByteBuffer payload) throws LoweringRefusal {
    require(payload.remaining() >= Integer.BYTES, "truncated ground anchor");
    return switch (payload.getInt(payload.position())) {
      case 0x41455244 -> of(RoadDetail.read(payload));
      case 0x4145524a -> of(JunctionDetail.read(payload));
      default -> throw new IllegalArgumentException("unknown ground anchor");
    };
  }

  static SavedParticipant of(RoadDetail detail) {
    return new SavedParticipant(
        detail.name(),
        false,
        detail.roadDigest(),
        detail.typeDigest(),
        detail.removed(),
        false,
        detail.cells(),
        detail.claims(),
        detail.stations().stream()
            .map(station -> new Bearing(station.at(), station.ground(), station.support() == 2))
            .toList());
  }

  static SavedParticipant of(JunctionDetail detail) {
    return new SavedParticipant(
        detail.name(),
        true,
        detail.junctionDigest(),
        detail.typeDigest(),
        detail.removed(),
        detail.cells().stream().anyMatch(cell -> detail.part(cell.at()) != null),
        detail.cells(),
        detail.claims(),
        detail.columns().stream()
            .map(column -> new Bearing(column.at(), column.ground(), column.water()))
            .toList());
  }

  /// A road records water as its support code, while a junction records it directly.
  boolean matches(Bearing bearing, RoadHistory.@Nullable Survey survey) {
    return survey != null
        && survey.height() == bearing.height()
        && survey.water() == bearing.water();
  }
}
