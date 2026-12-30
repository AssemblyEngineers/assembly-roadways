package roadways.authoring;

import java.util.Collection;
import java.util.function.BooleanSupplier;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.Solved;

/// Lower bounds on an AERJ answer. The writer still checks the actual size including the header,
/// states, claims, additional edits and checksum.
record JunctionLimit(Name name, Position center, BooleanSupplier cancelled) {
  // Position, road index, shortest strip name, use, headroom, top, bearing and water flag.
  private static final int COLUMN = 12 + 4 + 2 + 1 + 1 + 4 + 4 + 1;
  // Position, action, shortest role and two states. Each state has a nonempty block token
  // and a four-byte property count.
  private static final int LAYER = 12 + 1 + 2 + 2 * (2 + 4);

  void poll() {
    if (cancelled.getAsBoolean()) {
      throw JunctionOutline.stop(name, center, "The junction solve was canceled.");
    }
  }

  static boolean tooManyColumns(int count) {
    return (long) count * (COLUMN + LAYER) > Solved.MAX_BYTES;
  }

  /// Every distinct column has at least one placement. Never count an overlap twice.
  void columns(int count) {
    require((long) count * (COLUMN + LAYER));
  }

  /// Count the actual names and every raised layer before expanding even the first strip.
  void layers(Collection<JunctionOutline.Column> columns) {
    long bytes = 0;
    for (var column : columns) {
      poll();
      var strip = column.strip();
      bytes += COLUMN + strip.name().text().length() - 1;
      if (column.rise() >= Solved.MAX_BYTES / LAYER) {
        require(Solved.MAX_BYTES + 1L);
      }
      bytes += (column.rise() + 1) * (LAYER + strip.paint().text().length() - 1);
      if (column.step().isPresent()) {
        bytes += LAYER + column.road().stepRole().text().length() - 1;
      }
      require(bytes);
    }
  }

  /// Each additional occupied fitting needs its own placement and offset record.
  void fittings(int count) {
    require((long) count * (LAYER + 39));
  }

  private void require(long bytes) {
    if (bytes > Solved.MAX_BYTES) {
      throw JunctionOutline.stop(
          name,
          center,
          "Junction "
              + name.text()
              + " exceeds the 16 MiB solution limit. "
              + "Reduce the corner radius, width or strip raises.");
    }
  }
}
