package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import org.junit.jupiter.api.Test;
import roadways.studio.RoadDetail.Station;

/// A minimal AEUI 5 line with no drawing, and the AERD columns it must carry. Keep this regression
/// in the regular Studio suite, which has no Engine installer.
class CarrierFileTest {
  private final byte[] host = file("road");
  private final RoadDetail road =
      new RoadDetail(
          List.of(new Station(1, 7, 3, 1, 3, ""), new Station(2, 7, 3, 1, 3, "")),
          List.of(0, 1),
          RoadSelection.fingerprint(RoadDetail.payload(host)),
          columns());
  private final ByteBuffer line = CarrierFile.host(host, road);

  @Test
  void requiresTheDeckEvenWhereTheCentersAndTheLineAgree() throws Exception {
    var span = CarrierFile.read(file("tunnel", 4), "tunnel", road, line);
    assertEquals(0, span.first());
    assertEquals(1, span.last());
    assertTrue(span.water().isEmpty());
    assertThrows(
        CarrierFile.Mismatch.class, () -> CarrierFile.read(file("tunnel"), "tunnel", road, line));
    assertThrows(
        CarrierFile.Mismatch.class,
        () -> CarrierFile.read(file("tunnel", 3), "tunnel", road, line));
    assertThrows(
        IllegalArgumentException.class,
        () -> CarrierFile.read(file("tunnel", 2), "tunnel", road, line));
  }

  @Test
  void requiresStrictBoxOrderEvenWhenTheLowestCellsAgree() throws Exception {
    CarrierFile.read(file("tunnel", 3, 4), "tunnel", road, line);
    assertThrows(
        IllegalArgumentException.class,
        () -> CarrierFile.read(file("tunnel", 4, 4), "tunnel", road, line));
    assertThrows(
        IllegalArgumentException.class,
        () -> CarrierFile.read(file("tunnel", 4, 3), "tunnel", road, line));
  }

  private static ByteBuffer columns() {
    var data = ByteBuffer.allocate(128);
    data.putInt(0).putInt(4);
    for (int x = 1; x <= 2; x++) {
      for (int z = 3; z <= 4; z++) {
        data.putInt(x).putInt(z).putInt(x - 1).putInt(7).put((byte) 0);
        name(data, "lane");
        name(data, "road");
      }
    }
    return data.flip();
  }

  private static byte[] file(String kind, int... endColumns) {
    var data = ByteBuffer.allocate(512);
    data.putInt(0x41455549).put((byte) 5).putInt(1);
    name(data, kind);
    data.put(new byte[32]);
    boolean carries = kind.equals("tunnel");
    data.putInt(carries ? 3 : 2);
    for (String member : carries ? List.of("type", "carries", "kit") : List.of("type", "kit")) {
      name(data, member);
      data.putInt(0).put(new byte[32]);
    }
    data.put((byte) 0);
    data.putInt(0).putInt(0).putInt(0);
    data.put((byte) 1).putInt(7).putInt(2);
    data.putInt(1).putInt(3).putInt(0);
    data.putInt(2).putInt(3).putInt(0);
    data.putInt(2).putInt(0).putInt(1);
    data.putInt(1).putInt(0).putInt(0);
    data.putInt(0).putInt(0).putInt(0).put((byte) 0).putInt(0);
    data.putInt(endColumns.length);
    for (int endZ : endColumns) {
      data.putInt(1).putInt(3).putInt(7);
      data.putInt(2).putInt(endZ).putInt(7);
    }
    data.putInt(0);
    var crc = new CRC32();
    crc.update(data.duplicate().flip());
    data.putInt((int) crc.getValue());
    var payload = new byte[data.position()];
    data.flip().get(payload);
    return RoadwaysStudioTest.envelope(payload);
  }

  private static void name(ByteBuffer data, String text) {
    data.put((byte) text.length()).put(text.getBytes(StandardCharsets.US_ASCII));
  }
}
