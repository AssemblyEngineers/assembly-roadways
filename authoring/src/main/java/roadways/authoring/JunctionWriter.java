package roadways.authoring;

import earthworks.authoring.Formation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.JunctionDetail;
import roadways.authoring.RoadHistory.Survey;
import roadways.authoring.RoadWriter.Write;

/// Freeze the actual junction outline and the writes it owns. A withdrawal has no outline.
final class JunctionWriter {
  private static final Name ROADS = new Name("roads");
  private final RoadWriter wire = new RoadWriter("Junction solution");
  private final Map<Name, Integer> roads = new HashMap<>();

  /// The survey uses deck positions. Claims are the canonical runs from the shared history.
  static ByteBuffer write(
      Element junction,
      @Nullable JunctionOutline outline,
      ByteBuffer settings,
      ByteBuffer formation,
      Map<Position, Survey> surveys,
      Map<Position, Write> cells,
      List<Formation.Claim> claims)
      throws LoweringRefusal {
    return write(junction, outline, settings, formation, surveys, cells, claims, Map.of());
  }

  /// Save only occupied fitting positions, with their unturned kit offsets.
  static ByteBuffer write(
      Element junction,
      @Nullable JunctionOutline outline,
      ByteBuffer settings,
      ByteBuffer formation,
      Map<Position, Survey> surveys,
      Map<Position, Write> cells,
      List<Formation.Claim> claims,
      Map<Position, JunctionDetail.Fitting> fittings)
      throws LoweringRefusal {
    var writer = new JunctionWriter();
    try {
      writer.header(junction, outline == null, settings, formation);
      writer.geometry(junction, outline, surveys);
      var sorted = new TreeMap<Position, Write>(RoadSolver.ORDER);
      sorted.putAll(cells);
      writer.wire.cells(sorted);
      writer.wire.claims(claims);
      writer.fittings(fittings);

      var result = writer.wire.finish();
      var saved = JunctionDetail.read(result);
      saved.requireInputs(junction);
      JunctionFiles.verify(saved, formation);
      return result;
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
  }

  private void fittings(Map<Position, JunctionDetail.Fitting> records) throws IOException {
    var ordered = new TreeMap<Position, JunctionDetail.Fitting>(RoadSolver.ORDER);
    ordered.putAll(records);
    wire.out.writeInt(ordered.size());
    for (var entry : ordered.entrySet()) {
      var fitting = entry.getValue();
      wire.position(entry.getKey());
      wire.token(fitting.name().text());
      wire.position(fitting.origin());
      wire.out.writeByte(fitting.turn());
      wire.position(fitting.offset());
      wire.checkSize();
    }
  }

  /// Read only the junction's own kit and the named digests declared through its two references.
  private void header(Element junction, boolean removed, ByteBuffer settings, ByteBuffer formation)
      throws IOException {
    if (settings.remaining() != 24) {
      throw new IllegalArgumentException("Expected 24 bytes of junction settings.");
    }
    wire.out.writeInt(0x4145524a);
    wire.out.writeByte(JunctionDetail.REVISION);
    wire.out.writeInt(JunctionDetail.REVISION);
    wire.token("junction");
    wire.token(junction.name().text());
    wire.out.writeBoolean(removed);
    wire.digest(junction.digest());
    wire.digest(junction.digestOf(new Name("type")));
    wire.digest(junction.dataFileDigest(new Name("kit")));
    wire.out.write(RoadFiles.digest(settings));
    var values = new byte[24];
    settings.duplicate().get(values);
    wire.out.write(values);

    int count = junction.count(ROADS);
    wire.out.writeInt(count);
    for (int i = 0; i < count; i++) {
      Name road = junction.element(ROADS, i);
      roads.put(road, i);
      wire.token(road.text());
      wire.digest(junction.digestOf(ROADS, i));
      wire.checkSize();
    }
    wire.out.write(RoadFiles.digest(formation));
  }

  /// A walk beside a lane is a border until a crossing opens it. A path has its own travel surface.
  private static int headroom(JunctionOutline.Column column) {
    if (column.opened()) {
      return 2;
    }
    var use = column.strip().use();
    boolean travel =
        use == RoadDeck.Use.DRIVE
            || use == RoadDeck.Use.WALK
                && column.road().strips().stream()
                    .noneMatch(strip -> strip.use() == RoadDeck.Use.DRIVE);
    return travel ? 1 : 0;
  }

  /// The outline's plan order is z, x. The saved answer uses the same x, z, y order as its edits.
  private void geometry(
      Element junction, @Nullable JunctionOutline outline, Map<Position, Survey> surveys)
      throws IOException {
    if (outline == null) {
      wire.out.writeInt(0);
      return;
    }
    if (!outline.name().equals(junction.name())) {
      throw new IllegalArgumentException("The outline belongs to a different junction.");
    }
    wire.position(outline.center());
    wire.out.writeInt(Math.toIntExact(outline.radius()));

    var columns = new ArrayList<>(outline.columns());
    columns.sort(Comparator.comparing(JunctionOutline.Column::at, RoadSolver.ORDER));
    wire.out.writeInt(columns.size());
    for (var column : columns) {
      var at = column.at();
      var index = roads.get(column.road().name());
      var survey = surveys.get(at);
      if (index == null || survey == null) {
        throw new IllegalArgumentException("Missing junction road or survey at " + at + ".");
      }
      wire.position(at);
      wire.out.writeInt(index);
      wire.token(column.strip().name().text());
      wire.out.writeByte(column.strip().use().ordinal());
      wire.out.writeByte(headroom(column));
      wire.out.writeInt(Math.toIntExact(column.top()));
      wire.out.writeInt(survey.height());
      wire.out.writeBoolean(survey.water());
      wire.checkSize();
    }
  }
}
