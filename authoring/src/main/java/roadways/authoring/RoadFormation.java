package roadways.authoring;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/// Every winning column stands one block above its pin. A keeper can claim an earlier layer even
/// where the pin has passed to a different road or junction.
final class RoadFormation {
  private RoadFormation() {}

  static ByteBuffer write(
      List<? extends StandingColumn> columns, List<Formation.Claim> claims, int clearance) {
    return write(new RoadPlacement(columns, java.util.Map.of()), claims, clearance);
  }

  /// Retain one pin per column, through the highest occupied fitting cell.
  static ByteBuffer write(RoadPlacement placement, List<Formation.Claim> claims, int clearance) {
    var builder = Formation.builder();
    for (var column : placement.columns()) {
      var pin = RoadFiles.pin(column.at(), placement.formationTop(column), clearance);
      builder.column(pin.x(), pin.z(), pin.topY(), pin.clearAbove());
    }
    for (var claim : claims) {
      switch (claim.holding()) {
        case HELD -> {
          if (claim.cleared()) {
            builder.clear(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
          } else {
            builder.hold(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
          }
        }
        case GIVING_BACK ->
            builder.giveBack(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
        case OWED ->
            builder.owe(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
      }
    }

    var bytes = new ByteArrayOutputStream();
    try {
      builder.writeTo(bytes);
    } catch (IOException impossible) {
      throw new IllegalStateException(impossible);
    }
    return ByteBuffer.wrap(bytes.toByteArray());
  }
}
