package roadways.studio;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.SiteFiles;
import org.jspecify.annotations.Nullable;

/// Recover the roads' outgoing arms from the AERJ core and the AERD walks. The Engine checks the
/// complete solutions. Use this prefix only for display, never to decide whether a meeting fits.
record JunctionArms(Coordinate center, long radius) {
  static @Nullable JunctionArms core(
      byte[] bytes, String name, List<String> roads, boolean removed) {
    var data = RoadDetail.payload(bytes);
    RoadDetail.checkChecksum(data);
    int magic = data.getInt();
    int version = data.get();
    int revision = data.getInt();
    if (magic != 0x4145524a
        || version < 1
        || version > 3
        || revision != version && !(version == 3 && revision == 4)
        || !RoadDetail.name(data).equals("junction")
        || !RoadDetail.name(data).equals(name)
        || RoadDetail.flag(data) != removed) {
      throw new IllegalArgumentException("Check the junction solution.");
    }
    // Junction, type, kit and settings digests, then the settings.
    data.position(data.position() + 4 * 32 + 24);
    if (data.getInt() != roads.size() || roads.isEmpty()) {
      throw new IllegalArgumentException("Check the junction roads.");
    }
    for (String road : roads) {
      if (!RoadDetail.name(data).equals(road)) {
        throw new IllegalArgumentException("Check the junction roads.");
      }
      data.position(data.position() + 32);
    }
    data.position(data.position() + 32);
    if (removed) return null;
    return center(data);
  }

  private static JunctionArms center(ByteBuffer data) {
    int x = data.getInt();
    int z = data.getInt();
    int y = data.getInt();
    int radius = data.getInt();
    if (Math.abs((long) x) > RoadLine.LIMIT
        || Math.abs((long) z) > RoadLine.LIMIT
        || y < -2048
        || y > 2047
        || radius < 0
        || radius > RoadLine.LIMIT) {
      throw new IllegalArgumentException("Check the junction core.");
    }
    return new JunctionArms(new Coordinate(x, y, z), radius);
  }

  /// If a road has no corresponding walk yet, retain the written preview for the entire junction.
  List<String> arms(SiteFiles files, RoadTypes types, String type, List<String> roads)
      throws InterruptedException {
    var style = types.junctionType(type);
    if (style == null) return List.of();
    var ring = style.block().fields().get("ring");
    boolean square =
        ring != null
            && !ring.items().isEmpty()
            && Design.scalar(ring.items().getFirst().fields(), "shape", "round").equals("square");
    var arms = new ArrayList<String>();
    for (String road : roads) {
      if (Thread.interrupted()) throw new InterruptedException();
      var line = types.line(road);
      if (line == null) return List.of();
      try {
        var bytes = files.readBytes("data/solved/" + road + ".detail", RoadDetail.MAX_FILE);
        var detail = RoadDetail.fromFile(bytes, road);
        if (!matchesWalk(line, detail) || !addArms(arms, line, detail.stations(), square)) {
          return List.of();
        }
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception unavailable) {
        return List.of();
      }
    }
    return List.copyOf(arms);
  }

  /// There is one contiguous interval of stations in a solved core. The first outside station
  /// identifies the outgoing direction, including at a slant or a bend.
  private boolean addArms(
      List<String> arms, RoadLine line, List<RoadDetail.Station> stations, boolean square) {
    int first = -1;
    int last = -1;
    for (int i = 0; i < stations.size(); i++) {
      var station = stations.get(i);
      if (!inside(station, square)) continue;
      if (station.y() != center.y() || last >= 0 && i != last + 1) return false;
      if (first < 0) first = i;
      last = i;
    }
    if (first < 0 || first == 0 && last == stations.size() - 1) return false;
    if (first > 0) arms.add(describe(line.name(), stations.get(first - 1)));
    if (last + 1 < stations.size()) arms.add(describe(line.name(), stations.get(last + 1)));
    return true;
  }

  private boolean inside(RoadDetail.Station station, boolean square) {
    long x = station.x() - center.x();
    long z = station.z() - center.z();
    long distance = square ? Math.max(x * x, z * z) : x * x + z * z;
    return distance <= radius * radius;
  }

  /// A junction solve can leave an older walk at the same endpoints. Verify all written corners in
  /// order. Use the preview when the walk lacks corner indices or a rounded corner can miss the
  /// written point.
  static boolean matchesWalk(RoadLine line, RoadDetail detail) {
    var points = line.points();
    var stations = detail.stations();
    var indices = detail.cornerStations();
    if (line.rounded() || stations.size() < 2) return false;
    if (indices.size() != points.size()) return false;
    for (int i = 0; i < points.size(); i++) {
      if (!matches(points.get(i), stations.get(indices.get(i)))) return false;
    }
    return true;
  }

  private static boolean matches(Coordinate point, RoadDetail.Station station) {
    return point.x() == station.x() && point.y() == station.y() && point.z() == station.z();
  }

  private String describe(String road, RoadDetail.Station station) {
    return road + " · " + direction(station.x() - center.x(), station.z() - center.z());
  }

  /// For an unsolved proposal show the sides of the written line at the chosen place. The core can
  /// absorb an end or pick a different center, so the Inspector identifies this as a preview.
  static List<String> preview(RoadTypes types, List<String> roads, Coordinate at) {
    var arms = new ArrayList<String>();
    for (String road : roads) {
      var line = types.line(road);
      if (line == null) {
        arms.add(road + " · Check this road");
        continue;
      }
      var points = line.points();
      int segment = nearest(points, at);
      int start = segment - 1;
      int end = segment;
      if (points.get(start).equals(at) && start > 0) start--;
      if (points.get(end).equals(at) && end + 1 < points.size()) end++;
      for (var point : List.of(points.get(start), points.get(end))) {
        if (point.x() == at.x() && point.z() == at.z()) continue;
        arms.add(road + " · " + direction(point.x() - at.x(), point.z() - at.z()));
      }
    }
    return List.copyOf(arms);
  }

  private static int nearest(List<Coordinate> points, Coordinate at) {
    int nearest = 1;
    double minimum = Double.POSITIVE_INFINITY;
    for (int i = 1; i < points.size(); i++) {
      var a = points.get(i - 1);
      var b = points.get(i);
      double x = b.x() - a.x();
      double z = b.z() - a.z();
      double dx = at.x() - a.x();
      double dz = at.z() - a.z();
      double along = Math.clamp((dx * x + dz * z) / (x * x + z * z), 0, 1);
      double distance = Math.hypot(dx - along * x, dz - along * z);
      if (distance < minimum) {
        minimum = distance;
        nearest = i;
      }
    }
    return nearest;
  }

  private static String direction(long x, long z) {
    String[] compass = {
      "north", "northeast", "east", "southeast", "south", "southwest", "west", "northwest"
    };
    int index = (int) Math.round(Math.atan2(x, -z) * 4 / Math.PI);
    return compass[Math.floorMod(index, compass.length)];
  }
}
