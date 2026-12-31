package roadways.studio;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/// A bounded projection of Urban Infrastructure's AEUI 5, as specified in its docs/formats.md.
/// Check the envelope, tables and line, walk the lengths of the intervening records and read the
/// drawing independently. The Engine owns the interpretation of parts and the currency of inputs.
final class CarrierFile {
  private static final int ENTRIES = 65_536;
  private static final int COORDINATE = 33_554_432;
  private static final int STATIONS = 1_048_576;
  private static final int HEIGHT = 2047;
  private static final int MIN_HEIGHT = -2048;

  record Band(int first, int last, int surface, int asked, int found) {}

  record Crossing(String name, Band band) {}

  private record Bands(List<Band> water, List<Crossing> roads) {}

  record Span(int first, int last, String carries, List<Band> water, List<Crossing> roads) {}

  static final class Mismatch extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
  }

  static final class Limited extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
  }

  private final ByteBuffer data;
  private final ByteBuffer drawing;
  private final RoadDetail road;
  private int first;
  private int last;

  private CarrierFile(byte[] file, RoadDetail road) {
    this.road = road;
    data = RoadDetail.payload(file);
    RoadDetail.checkChecksum(data);
    require(data.getInt() == 0x41455549 && data.get() == 5);
    word(1, Integer.MAX_VALUE);

    int end = data.limit() - Integer.BYTES;
    int length = data.getInt(end);
    require(length >= 0 && length <= end - data.position());
    drawing = data.slice(end - length, length);
    data.limit(end - length);
  }

  /// The digest in AERD ties this exact line, including radii and the reference height, to the
  /// saved station walk. A tunnel with no drawing still carries that complete line.
  static ByteBuffer host(byte[] file, RoadDetail road) {
    var payload = RoadDetail.payload(file);
    match(RoadSelection.fingerprint(payload).equals(road.hostDigest()));
    var reader = new CarrierFile(file, road);
    reader.header("road");
    var line = reader.line();
    match(reader.first == 0 && reader.last == road.stations().size() - 1);
    return line;
  }

  static Span read(byte[] file, String kind, RoadDetail road, ByteBuffer host)
      throws InterruptedException {
    var reader = new CarrierFile(file, road);
    String carries = reader.header(kind);
    match(reader.line().equals(host));
    reader.body();
    var bands = reader.drawing();
    return new Span(reader.first, reader.last, carries, bands.water(), bands.roads());
  }

  /// The carries input is a named digest, not the road's own digest. Keep it for comparison between
  /// candidates. Studio cannot recompute the named digest from an editor buffer.
  private String header(String kind) {
    match(RoadDetail.name(data).equals(kind));
    skip(32);
    String carries = "";
    int inputs = count(38, ENTRIES);
    for (int i = 0; i < inputs; i++) {
      String member = RoadDetail.name(data);
      int index = word(0, Integer.MAX_VALUE);
      if (member.equals("carries")) {
        match(index == 0 && carries.isEmpty());
        var digest = new byte[32];
        data.get(digest);
        carries = HexFormat.of().formatHex(digest);
      } else {
        skip(32);
      }
    }
    match(kind.equals("road") == carries.isEmpty());
    if (RoadDetail.flag(data)) {
      word(0, Integer.MAX_VALUE);
      skip(4);
    }
    tables();
    require(RoadDetail.flag(data));
    return carries;
  }

  private void tables() {
    int names = count(2, ENTRIES);
    for (int i = 0; i < names; i++) RoadDetail.name(data);
    int states = count(6, ENTRIES);
    for (int i = 0; i < states; i++) {
      token(data);
      int properties = count(4, 64);
      for (int j = 0; j < properties; j++) {
        token(data);
        token(data);
      }
    }
    int parts = count(7, ENTRIES);
    for (int i = 0; i < parts; i++) {
      choice(5);
      token(data);
      word(0, states - 1);
    }
  }

  private ByteBuffer line() {
    int start = data.position();
    match(height() == road.stations().getFirst().y());
    int corners = count(12, 1024);
    require(corners >= 2);
    var indices = road.cornerStations();
    match(indices.isEmpty() || indices.size() == corners);
    for (int i = 0; i < corners; i++) {
      int x = coordinate();
      int z = coordinate();
      boolean end = i == 0 || i == corners - 1;
      int radius = word(0, end ? 0 : COORDINATE);
      if (radius == 0 && (end || !indices.isEmpty())) {
        int index = end ? (i == 0 ? 0 : road.stations().size() - 1) : indices.get(i);
        var station = road.stations().get(index);
        match(x == station.x() && z == station.z());
      }
    }
    int stations = word(1, STATIONS);
    match(stations == road.stations().size());
    var line = data.slice(start, data.position() - start);
    first = word(0, stations - 1);
    last = word(first, stations - 1);
    return line;
  }

  /// Even when drawing is absent, require the entire line and the lists that follow it to end
  /// exactly at the drawing boundary. Skip fixed-width records without allocating them.
  private void body() throws InterruptedException {
    keys();
    int slots = count(24, ENTRIES);
    for (int i = 0; i < slots; i++) {
      skip(20);
      records(17);
    }
    int braces = count(53, ENTRIES);
    for (int i = 0; i < braces; i++) {
      skip(52);
      if (RoadDetail.flag(data)) skip(16);
    }
    int supports = count(14, ENTRIES);
    for (int i = 0; i < supports; i++) {
      skip(12);
      choice(2);
      int outcome = choice(2);
      if (outcome != 0) token(data);
      if (outcome != 2) skip(24);
    }
    if (RoadDetail.flag(data)) records(16);
    records(20);
    carried();
    require(!data.hasRemaining());
  }

  private void keys() {
    int keys = count(8, road.stations().size());
    require(keys > 0);
    int station = -1;
    int sections = 0;
    for (int i = 0; i < keys; i++) {
      station = word(station + 1, road.stations().size() - 1);
      sections = records(20);
      require(sections == 0 || station >= first && station <= last);
      if (i == 0 && first > 0) require(station == 0 && sections == 0);
    }
    if (last < road.stations().size() - 1) require(station == last + 1 && sections == 0);
  }

  private record Box(int x, int z, int y, int endX, int endZ, int endY) {
    private static final Comparator<Box> ORDER =
        Comparator.comparingInt(Box::x)
            .thenComparingInt(Box::z)
            .thenComparingInt(Box::y)
            .thenComparingInt(Box::endX)
            .thenComparingInt(Box::endZ)
            .thenComparingInt(Box::endY);

    boolean holds(int columnX, int columnZ, int height) {
      return columnX >= x
          && columnX <= endX
          && columnZ >= z
          && columnZ <= endZ
          && height >= y
          && height <= endY;
    }
  }

  /// A saved line alone describes an interval, not the supporting cells. Check every deck column,
  /// including losses, in that interval against the actual carried boxes.
  private void carried() throws InterruptedException {
    int count = count(24, Integer.MAX_VALUE);
    match(count > 0);
    var boxes = new ArrayList<Box>(count);
    for (int i = 0; i < count; i++) {
      int x = coordinate();
      int z = coordinate();
      int y = height();
      var box = new Box(x, z, y, word(x, COORDINATE), word(z, COORDINATE), word(y, HEIGHT));
      if (!boxes.isEmpty()) require(Box.ORDER.compare(boxes.getLast(), box) < 0);
      boxes.add(box);
    }
    checkDeck(boxes);
  }

  /// Sweep the sorted columns and boxes along x. Bound the comparisons even for a file with many
  /// long boxes overlapping the same row.
  private void checkDeck(List<Box> boxes) throws InterruptedException {
    var records = road.records().duplicate();
    int steps = count(records, 10, road.stations().size());
    for (int i = 0; i < steps; i++) {
      records.position(records.position() + 8);
      skipToken(records);
    }
    int columns = count(records, 21, Integer.MAX_VALUE);
    var active = new ArrayList<Box>();
    var covered = new boolean[last - first + 1];
    int next = 0;
    int budget = 4_194_304;
    for (int i = 0; i < columns; i++) {
      if (Thread.interrupted()) throw new InterruptedException();
      int x = bounded(records, -COORDINATE, COORDINATE);
      int z = bounded(records, -COORDINATE, COORDINATE);
      int station = bounded(records, 0, road.stations().size() - 1);
      int y = records.getInt();
      require(y == road.stations().get(station).y());
      int use = records.get();
      require(use >= 0 && use <= 2);
      skipToken(records);
      skipToken(records);
      if (station < first || station > last) continue;

      while (next < boxes.size() && boxes.get(next).x() <= x) active.add(boxes.get(next++));
      budget -= active.size();
      if (budget < 0) throw new Limited();
      active.removeIf(box -> box.endX() < x);
      match(holds(active, x, z, y));
      var center = road.stations().get(station);
      if (x == center.x() && z == center.z()) covered[station - first] = true;
    }
    for (boolean present : covered) match(present);
  }

  private static boolean holds(List<Box> boxes, int x, int z, int y) {
    for (var box : boxes) if (box.holds(x, z, y)) return true;
    return false;
  }

  private static void skipToken(ByteBuffer records) {
    int size = Byte.toUnsignedInt(records.get());
    require(size > 0);
    records.position(records.position() + size);
  }

  private Bands drawing() throws InterruptedException {
    if (!drawing.hasRemaining()) return new Bands(List.of(), List.of());
    var strings = new ArrayList<String>();
    var seen = new HashSet<String>();
    int count = count(drawing, 2, ENTRIES);
    for (int i = 0; i < count; i++) {
      String text = token(drawing);
      require(seen.add(text));
      strings.add(text);
    }
    match(drawing.getInt() == first);
    int stations = count(drawing, 8, STATIONS);
    match(stations == last - first + 1);
    for (int i = first; i <= last; i++) {
      if (Thread.interrupted()) throw new InterruptedException();
      var at = road.stations().get(i);
      match(drawing.getInt() == at.x() && drawing.getInt() == at.z());
    }
    tracks(strings, stations);
    marks(strings);
    var bands = bands(strings);
    lines(strings);
    require(!drawing.hasRemaining());
    return bands;
  }

  private void tracks(List<String> strings, int trackLength) {
    Set<String> tracks = new HashSet<>();
    int count = count(drawing, 8, 16);
    for (int i = 0; i < count; i++) {
      String kind = strings.get(drawing.getInt());
      var body = entry();
      require(tracks.add(kind) && body.remaining() == trackLength * 4);
      while (body.hasRemaining()) {
        int value = body.getInt();
        require(value == Integer.MIN_VALUE || value >= MIN_HEIGHT && value <= HEIGHT);
      }
    }
  }

  private void marks(List<String> strings) {
    int count = count(drawing, 8, ENTRIES);
    for (int i = 0; i < count; i++) {
      String kind = strings.get(drawing.getInt());
      var body = entry();
      if (!kind.equals("support")) continue;
      bounded(body, first, last);
      bounded(body, first, last);
      bounded(body, -COORDINATE, COORDINATE);
      bounded(body, -COORDINATE, COORDINATE);
      int side = body.get();
      require(side >= 0 && side <= 2);
      int outcome = body.get();
      require(outcome >= 0 && outcome <= 2);
      int reason = bounded(body, -1, strings.size() - 1);
      require((reason == -1) == (outcome == 0));
      if (outcome != 2) bounded(body, bounded(body, MIN_HEIGHT, HEIGHT), HEIGHT);
      require(!body.hasRemaining());
    }
  }

  private void lines(List<String> strings) {
    int count = count(drawing, 8, 4096);
    for (int i = 0; i < count; i++) {
      String kind = strings.get(drawing.getInt());
      var body = entry();
      if (!kind.equals("face")) continue;
      int positions = count(body, 12, 4096);
      require(positions >= 2);
      for (int j = 0; j < positions; j++) {
        bounded(body, -COORDINATE, COORDINATE + 1);
        bounded(body, -COORDINATE, COORDINATE + 1);
        bounded(body, MIN_HEIGHT, HEIGHT + 1);
      }
      require(!body.hasRemaining());
    }
  }

  private Bands bands(List<String> strings) {
    var water = new ArrayList<Band>();
    var roads = new ArrayList<Crossing>();
    int count = count(drawing, 8, 4096);
    for (int i = 0; i < count; i++) {
      String kind = strings.get(drawing.getInt());
      var body = entry();
      if (!kind.equals("water") && !kind.equals("road")) continue;
      require(body.remaining() == 24);
      int name = body.getInt();
      int start = body.getInt();
      int end = body.getInt();
      int surface = body.getInt();
      int asked = body.getInt();
      int found = body.getInt();
      require(start >= first && start <= end && end <= last);
      require(surface >= MIN_HEIGHT && surface <= HEIGHT);
      require(asked >= 0 && asked <= 4095 && found >= 0 && found <= 4095);
      var band = new Band(start, end, surface, asked, found);
      if (kind.equals("water")) {
        require(name == -1);
        water.add(band);
      } else {
        require(name >= 0 && name < strings.size());
        require(surface + found < HEIGHT);
        roads.add(new Crossing(strings.get(name), band));
      }
    }
    return new Bands(List.copyOf(water), List.copyOf(roads));
  }

  private ByteBuffer entry() {
    int length = count(drawing, 1, Integer.MAX_VALUE);
    var body = drawing.slice(drawing.position(), length);
    drawing.position(drawing.position() + length);
    return body;
  }

  private int records(int size) {
    int count = count(size, Integer.MAX_VALUE);
    skip(count * size);
    return count;
  }

  private int count(int size, int maximum) {
    return count(data, size, maximum);
  }

  private static int count(ByteBuffer buffer, int size, int maximum) {
    int value = buffer.getInt();
    require(value >= 0 && value <= maximum && value <= buffer.remaining() / size);
    return value;
  }

  private void skip(int bytes) {
    require(bytes <= data.remaining());
    data.position(data.position() + bytes);
  }

  private int word(int low, int high) {
    return bounded(data, low, high);
  }

  private static int bounded(ByteBuffer buffer, int low, int high) {
    int value = buffer.getInt();
    require(value >= low && value <= high);
    return value;
  }

  private int choice(int high) {
    int value = data.get();
    require(value >= 0 && value <= high);
    return value;
  }

  private int height() {
    return word(MIN_HEIGHT, HEIGHT);
  }

  private int coordinate() {
    return word(-COORDINATE, COORDINATE);
  }

  private static String token(ByteBuffer buffer) {
    var bytes = new byte[Byte.toUnsignedInt(buffer.get())];
    buffer.get(bytes);
    String text = new String(bytes, StandardCharsets.US_ASCII);
    require(text.matches("[a-z0-9_:./-]+"));
    return text;
  }

  private static void match(boolean matches) {
    if (!matches) throw new Mismatch();
  }

  private static void require(boolean valid) {
    if (!valid) throw new IllegalArgumentException("Damaged AEUI file.");
  }
}
