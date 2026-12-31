package roadways.studio;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/// The single main line and its optional AERP 2 walk. Earlier files carry the written corners and
/// radii alone. Neither version saves alternative lines.
record RoutePlan(
    int revision,
    String type,
    int width,
    List<Point> corners,
    List<Integer> radii,
    @Nullable RouteTrace trace) {
  record Point(int x, int y, int z) {
    String coordinates() {
      return "(" + x + ", " + y + ", " + z + ")";
    }
  }

  /// Read an accepted or proposed envelope. The host checks input currency separately.
  static RoutePlan fromFile(byte[] file, String owner) {
    var data = RoadDetail.payload(file);
    RoadDetail.checkChecksum(data);
    require(data.getInt() == 0x41455250);
    int version = data.get();
    int revision = data.getInt();
    require(version == 1 && (revision == 1 || revision == 2) || version == 2 && revision == 3);
    require(RoadDetail.name(data).equals("route") && RoadDetail.name(data).equals(owner));

    data.position(data.position() + 32);
    RoadDetail.checkSettings(data);
    require(!RoadDetail.flag(data));
    String type = input(data);
    int count = data.getInt();
    require(count >= 0 && count <= 2);
    String previous = "";
    for (int i = 0; i < count; i++) {
      String name = input(data);
      require(previous.compareTo(name) < 0);
      previous = name;
    }

    require(data.getInt() == 1 && RoadDetail.name(data).equals("main"));
    int width = data.getInt();
    require(width > 0 && width % 2 == 1 && RoadDetail.name(data).equals(type));
    var corners = corners(data);
    var radii = radii(data, corners.size() - 2);
    proposals(data);
    var trace = version == 2 ? RouteTrace.read(data, corners, radii) : null;
    require(!data.hasRemaining());
    return new RoutePlan(revision, type, width, corners, radii, trace);
  }

  private static String input(ByteBuffer data) {
    String name = RoadDetail.name(data);
    data.position(data.position() + 32);
    return name;
  }

  private static List<Point> corners(ByteBuffer data) {
    int count = data.getInt();
    require(count >= 2 && count <= 1024);
    var corners = new ArrayList<Point>(count);
    int length = 0;
    for (int i = 0; i < count; i++) {
      var point = position(data);
      if (!corners.isEmpty()) {
        var prior = corners.getLast();
        int distance = Math.abs(point.x() - prior.x()) + Math.abs(point.z() - prior.z());
        require(distance > 0 && distance < 1_048_576 - length);
        length += distance;
      }
      corners.add(point);
    }
    return List.copyOf(corners);
  }

  static Point position(ByteBuffer data) {
    int x = data.getInt();
    int z = data.getInt();
    int y = data.getInt();
    require(Math.abs((long) x) <= 33_554_432 && Math.abs((long) z) <= 33_554_432);
    require(y >= -2048 && y <= 2047);
    return new Point(x, y, z);
  }

  private static List<Integer> radii(ByteBuffer data, int count) {
    require(data.getInt() == count);
    var radii = new ArrayList<Integer>(count);
    for (int i = 0; i < count; i++) {
      int radius = data.getInt();
      require(radius >= 0 && radius <= 33_554_432);
      radii.add(radius);
    }
    return List.copyOf(radii);
  }

  /// History describes prior offers. It cannot identify the current follower or preference.
  private static void proposals(ByteBuffer data) {
    int count = data.getInt();
    require(count >= 0 && count <= data.remaining() / 7);
    for (int i = 0; i < count; i++) {
      require(RoadDetail.name(data).equals("main"));
      RoadDetail.name(data);
    }
  }

  private static void require(boolean valid) {
    if (!valid)
      throw new IllegalArgumentException("The saved route plan is damaged or unsupported.");
  }
}
