package roadways.studio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.studio.api.Workspace;

/// The saved station observations in AERD 1 through 6. The Engine validates the complete solution
/// and reports its currency. The Inspector reads the checked station prefix, never a fresh walk.
record RoadDetail(
    List<Station> stations,
    List<Integer> cornerStations,
    String hostDigest,
    ByteBuffer records,
    int clearance,
    boolean hasConnectedWalks) {
  RoadDetail(List<Station> stations, List<Integer> cornerStations) {
    this(stations, cornerStations, "", ByteBuffer.allocate(0), 0, false);
  }

  RoadDetail(
      List<Station> stations, List<Integer> cornerStations, String hostDigest, ByteBuffer records) {
    this(stations, cornerStations, hostDigest, records, 0, false);
  }

  RoadDetail(
      List<Station> stations,
      List<Integer> cornerStations,
      String hostDigest,
      ByteBuffer records,
      int clearance) {
    this(stations, cornerStations, hostDigest, records, clearance, false);
  }

  static final int MAX_FILE = 64 * 1024 * 1024;
  private static final int MAX_PAYLOAD = 16_777_216;
  private static final int MAX_STATIONS = 1_048_576;
  private static final int DIGEST = 32;
  private static final byte[] ENVELOPE = "AEJOBDAT".getBytes(StandardCharsets.US_ASCII);

  record Station(int x, int y, int z, int ground, int support, String carrier) {
    Workspace.Point center() {
      return new Workspace.Point(x + 0.5, y + 0.5, z + 0.5);
    }

    String reason() {
      String reason =
          switch (support) {
            case 0 -> "Stands on ground within the fill and cut limits";
            case 1 -> "Hangs over low ground";
            case 2 -> "Hangs over water";
            case 3 -> "Hangs through high ground";
            default -> throw damaged();
          };
      return carrier.isEmpty() ? reason : reason + " with " + carrier;
    }
  }

  /// Read an Engine envelope, whose context is private to the Engine.
  static RoadDetail fromFile(byte[] file, String road) throws InterruptedException {
    return read(payload(file), road);
  }

  /// Strip the common envelope and check the payload checksum before inspecting either kind.
  static ByteBuffer payload(byte[] file) {
    var data = ByteBuffer.wrap(file);
    for (byte expected : ENVELOPE) {
      if (data.get() != expected) throw damaged();
    }
    if (data.get() != 1) throw damaged();
    int context = data.getInt();
    if (context < 0 || context > data.remaining()) throw damaged();
    data.position(data.position() + context);
    return data.slice();
  }

  static RoadDetail read(ByteBuffer data, String road) throws InterruptedException {
    checkChecksum(data);
    int version = version(data, road);
    boolean removed = flag(data);
    data.position(data.position() + 3 * DIGEST);
    int clearance = checkSettings(data);
    if (flag(data)) data.position(data.position() + DIGEST);
    var host = new byte[DIGEST];
    data.get(host);
    data.position(data.position() + DIGEST);
    if (version >= 4) {
      skipCarrierInputs(data, version);
    }
    int count = data.getInt();
    if (count > MAX_STATIONS
        || count > data.remaining() / 18
        || (removed ? count != 0 : count < 2)) {
      throw damaged();
    }
    var stations = new ArrayList<Station>(count);
    for (int index = 0; index < count; index++) {
      if (Thread.interrupted()) throw new InterruptedException();
      var station = station(data);
      if (!stations.isEmpty()) checkStep(stations.getLast(), station);
      stations.add(station);
    }
    var corners = version >= 2 ? cornerStations(data, count) : List.<Integer>of();
    if (data.remaining() < 5 * Integer.BYTES) throw damaged();
    return new RoadDetail(
        List.copyOf(stations),
        corners,
        HexFormat.of().formatHex(host),
        data.slice().asReadOnlyBuffer(),
        clearance,
        version >= 3);
  }

  /// Skip the adjoining inputs and exclude the selected type and kit pairs from the station view.
  private static void skipCarrierInputs(ByteBuffer data, int version) {
    boolean bridge = version == 4 || flag(data);
    boolean tunnel = version == 5 || version == 6 && flag(data);
    if (version == 6) {
      int count = data.getInt();
      if (count <= 0 || count > data.remaining() / DIGEST) throw damaged();
      data.position(data.position() + count * DIGEST);
    }
    int pairs = (bridge ? 1 : 0) + (tunnel ? 1 : 0);
    int length = pairs * 2 * DIGEST;
    if (data.remaining() < length) throw damaged();
    data.limit(data.limit() - length);
  }

  private static int version(ByteBuffer data, String road) {
    if (data.getInt() != 0x41455244) throw damaged();
    int version = data.get();
    int revision = data.getInt();
    if ((version < 1 || version > 6)
        || (revision < 1
            || revision > 16
            || (version >= 3) != (revision >= 11)
            || version == 4 && revision < 13
            || version == 5 && revision < 14
            || version == 6 && revision < 15)
        || !name(data).equals("road")
        || !name(data).equals(road)) throw damaged();
    return version;
  }

  /// The corner list covers both ends, in strictly increasing station order. Removal has no walk.
  private static List<Integer> cornerStations(ByteBuffer data, int stations) {
    if (data.remaining() < Integer.BYTES) throw damaged();
    int count = data.getInt();
    if (count < 0
        || count > 1024
        || count > stations
        || count > data.remaining() / Integer.BYTES
        || (stations > 0 && count < 2)) throw damaged();
    var indices = new ArrayList<Integer>(count);
    int previous = -1;
    for (int index = 0; index < count; index++) {
      int station = data.getInt();
      if (station <= previous || station >= stations || (index == 0 && station != 0))
        throw damaged();
      indices.add(station);
      previous = station;
    }
    if (previous != stations - 1) throw damaged();
    return List.copyOf(indices);
  }

  static void checkChecksum(ByteBuffer data) {
    int end = data.remaining() - Integer.BYTES;
    if (end < 0 || data.remaining() > MAX_PAYLOAD) throw damaged();
    var checksum = new CRC32();
    checksum.update(data.duplicate().limit(end));
    if ((int) checksum.getValue() != data.getInt(end)) throw damaged();
    data.limit(end);
  }

  /// The settings digest covers the exact 24 bytes that follow it.
  static int checkSettings(ByteBuffer data) {
    var digest = new byte[DIGEST];
    data.get(digest);
    var bytes = new byte[24];
    data.get(bytes);
    try {
      if (!MessageDigest.isEqual(digest, MessageDigest.getInstance("SHA-256").digest(bytes))) {
        throw damaged();
      }
    } catch (NoSuchAlgorithmException unavailable) {
      throw new IllegalStateException(unavailable);
    }
    var settings = ByteBuffer.wrap(bytes);
    int side = settings.getInt();
    if (side < 0 || side > 1 || settings.getLong() < 0 || settings.getLong() < 0) throw damaged();
    int clearance = settings.getInt();
    if (clearance < 0 || clearance > 64) throw damaged();
    return clearance;
  }

  private static Station station(ByteBuffer data) {
    int x = data.getInt();
    int z = data.getInt();
    int y = data.getInt();
    int ground = data.getInt();
    int support = data.get();
    String carrier = flag(data) ? name(data) : "";
    if (Math.abs((long) x) > 33_554_432
        || Math.abs((long) z) > 33_554_432
        || y < -2048
        || y > 2047
        || support < 0
        || support > 3
        || (support == 0 && (!carrier.isEmpty() || ground == Integer.MIN_VALUE))
        || (ground != Integer.MIN_VALUE && (ground < -2048 || ground > 2047))) {
      throw damaged();
    }
    return new Station(x, y, z, ground, support, carrier);
  }

  private static void checkStep(Station previous, Station current) {
    int distance = Math.abs(current.x() - previous.x()) + Math.abs(current.z() - previous.z());
    if (distance != 1 || Math.abs(current.y() - previous.y()) > 1) throw damaged();
  }

  static boolean flag(ByteBuffer data) {
    int value = data.get();
    if (value != 0 && value != 1) throw damaged();
    return value == 1;
  }

  static String name(ByteBuffer data) {
    byte[] bytes = new byte[Byte.toUnsignedInt(data.get())];
    data.get(bytes);
    String name = new String(bytes, StandardCharsets.US_ASCII);
    if (!name.matches("[a-z][a-z0-9_]*")) throw damaged();
    return name;
  }

  private static IllegalArgumentException damaged() {
    return new IllegalArgumentException("The saved road detail is damaged or unsupported.");
  }
}
