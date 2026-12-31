package roadways.studio;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import org.assemblyengine.studio.api.Controls.Coordinate;

/// AERP interchange lines and the complete proposal history. A line can disappear without losing
/// its history. A later request can add a second proposal to the same turn.
record InterchangePlan(
    String pattern, String ramp, List<String> roads, List<Line> lines, List<Proposal> history) {
  record Proposal(String turn, String road) {}

  record Line(String name, int width, List<Coordinate> corners, List<Integer> radii) {
    String curve() {
      int tightest = Integer.MAX_VALUE;
      for (int i = 1; i < corners.size() - 1; i++) {
        var a = corners.get(i - 1);
        var b = corners.get(i);
        var c = corners.get(i + 1);
        if ((b.x() - a.x()) * (c.z() - b.z()) != (b.z() - a.z()) * (c.x() - b.x())) {
          tightest = Math.min(tightest, radii.get(i - 1));
        }
      }
      return tightest == Integer.MAX_VALUE ? "Straight" : "Tightest curve " + tightest + " blocks";
    }

    /// Both versions record the heights but not the stations at rounded corners. The largest change
    /// between written corners is exact even when a measured grade is unavailable.
    String rise() {
      long height = 0;
      for (int i = 1; i < corners.size(); i++) {
        height = Math.max(height, Math.abs(corners.get(i).y() - corners.get(i - 1).y()));
      }
      return height == 0 ? "Level" : "Largest height change " + height + " blocks";
    }
  }

  static InterchangePlan fromFile(byte[] file, String owner) {
    var data = RoadDetail.payload(file);
    RoadDetail.checkChecksum(data);
    require(data.getInt() == 0x41455250);
    int version = data.get();
    require((version == 1 || version == 2) && data.getInt() == version);
    require(RoadDetail.name(data).equals("interchange") && RoadDetail.name(data).equals(owner));
    data.position(data.position() + 32);
    RoadDetail.checkSettings(data);
    require(RoadDetail.flag(data));
    String pattern = input(data);
    String ramp = input(data);
    var roads = inputs(data);
    var lines = lines(data, ramp);
    int count = data.getInt();
    require(count >= 0 && count <= data.remaining() / 4);
    var history = new ArrayList<Proposal>();
    for (int i = 0; i < count; i++) {
      history.add(new Proposal(RoadDetail.name(data), RoadDetail.name(data)));
    }
    if (version == 2) readArms(data, history);
    require(!data.hasRemaining());
    return new InterchangePlan(pattern, ramp, roads, lines, List.copyOf(history));
  }

  private static List<String> inputs(ByteBuffer data) {
    int count = data.getInt();
    require(count >= 2 && count <= 4);
    var roads = new ArrayList<String>();
    for (int i = 0; i < count; i++) {
      String name = input(data);
      require(!roads.contains(name));
      roads.add(name);
    }
    return List.copyOf(roads);
  }

  private static List<Line> lines(ByteBuffer data, String ramp) {
    int count = data.getInt();
    require(count >= 1 && count <= 8);
    var lines = new ArrayList<Line>();
    String previous = "";
    for (int i = 0; i < count; i++) {
      String name = RoadDetail.name(data);
      require(previous.compareTo(name) < 0);
      previous = name;
      int width = data.getInt();
      require(width > 0 && width % 2 == 1 && RoadDetail.name(data).equals(ramp));
      var corners = corners(data);
      var radii = radii(data, corners.size() - 2);
      lines.add(new Line(name, width, corners, radii));
    }
    return List.copyOf(lines);
  }

  /// Version 2 adds the near-side identities. A retired turn can retain an arm and a proposal
  /// without a current line. The Engine owns these identities and Studio never rewrites them.
  private static void readArms(ByteBuffer data, List<Proposal> history) {
    int count = data.getInt();
    require(count > 0 && count <= history.size() && count <= data.remaining() / 6);
    var turns = new TreeSet<String>();
    for (var proposal : history) turns.add(proposal.turn());
    String previous = "";
    for (int i = 0; i < count; i++) {
      String name = RoadDetail.name(data);
      require(previous.compareTo(name) < 0 && turns.contains(name));
      previous = name;
      for (int field = 0; field < 4; field++) RoadDetail.flag(data);
    }
  }

  private static String input(ByteBuffer data) {
    String name = RoadDetail.name(data);
    data.position(data.position() + 32);
    return name;
  }

  private static List<Coordinate> corners(ByteBuffer data) {
    int count = data.getInt();
    require(count >= 2 && count <= 1024);
    var corners = new ArrayList<Coordinate>(count);
    long length = 0;
    for (int i = 0; i < count; i++) {
      var point = position(data);
      if (!corners.isEmpty()) {
        var prior = corners.getLast();
        long distance = Math.abs(point.x() - prior.x()) + Math.abs(point.z() - prior.z());
        require(distance > 0 && distance < 1_048_576 - length);
        length += distance;
      }
      corners.add(point);
    }
    return List.copyOf(corners);
  }

  private static Coordinate position(ByteBuffer data) {
    int x = data.getInt();
    int z = data.getInt();
    int y = data.getInt();
    require(Math.abs(x) <= 33_554_432 && Math.abs(z) <= 33_554_432);
    require(y >= -2048 && y <= 2047);
    return new Coordinate(x, y, z);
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

  private static void require(boolean valid) {
    if (!valid)
      throw new IllegalArgumentException("The saved interchange plan is damaged or unsupported.");
  }
}
