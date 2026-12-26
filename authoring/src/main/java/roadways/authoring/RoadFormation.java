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
    var builder = Formation.builder();
    for (var column : columns) {
      var pin = RoadFiles.pin(column.at(), column.top(), clearance);
      builder.column(pin.x(), pin.z(), pin.topY(), pin.clearAbove());
    }
    for (var claim : claims) {
      switch (claim.holding()) {
        case HELD ->
            builder.hold(claim.x(), claim.z(), claim.fromY(), claim.toY(), claim.original());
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
