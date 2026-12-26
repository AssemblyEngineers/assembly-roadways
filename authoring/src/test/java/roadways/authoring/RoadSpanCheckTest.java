package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertThrows;

import earthworks.authoring.Formation;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.RoadDetail;
import roadways.RoadForms;

/// Hand-written forms and pins exercise the checker without invoking the solver or lowerer.
final class RoadSpanCheckTest {
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final String WATER = "stations 1 to 2";

  private final List<Form> forms = new ArrayList<>();
  private final List<Formation.Row> pins = new ArrayList<>();
  private final RoadDetail detail;

  /// Use the fixture header for its name and clearance. Construct the package-private records
  /// directly so the checker can receive deliberately inconsistent inputs.
  RoadSpanCheckTest() throws Exception {
    String hex = Files.readString(Path.of("../docs/fixtures/v1/detail.hex"));
    detail = RoadDetail.read(ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", ""))));
    detail.stations().clear();
    detail.columns().clear();
    detail.cells().clear();

    station(0, 0, 0, null);
    station(1, 0, 2, "west");
    station(2, 0, 2, "west");
    station(3, 1, 2, "east");
    station(4, 1, 3, "east");
    station(5, 1, 3, "east");
    station(6, 1, 0, null);
    block(new Position(2, 1, 0), "railing");
    block(new Position(6, 2, 0), "walk");

    pins.add(new Formation.Row(0, 0, -1, 5, 0));
    pins.add(new Formation.Row(6, 0, 0, 6, 0));
    forms.add(span(1, 2, 0, WATER));
    forms.add(span(3, 3, 1, "station 3"));
    forms.add(span(4, 4, 1, "stations 4 to 5"));
  }

  /// Station 5 belongs to a peer. It counts in the run's label but contributes no blocks.
  private void station(int index, int height, int support, String carrier) throws Exception {
    var at = new Position(index, height, 0);
    var station =
        RoadDetail.Station.class.getDeclaredConstructor(
            Position.class, int.class, int.class, Name.class);
    station.setAccessible(true);
    int ground = support == 3 ? 20 : height;
    detail
        .stations()
        .add(station.newInstance(at, ground, support, carrier == null ? null : new Name(carrier)));

    var column =
        RoadDetail.Column.class.getDeclaredConstructor(
            Position.class, int.class, int.class, Name.class, Name.class);
    column.setAccessible(true);
    Name winner = index == 5 ? new Name("peer") : detail.name();
    detail.columns().add(column.newInstance(at, index, 0, new Name("lanes"), winner));
    if (winner.equals(detail.name())) {
      block(at, "paving");
    }
  }

  private void block(Position at, String role) throws Exception {
    var cell =
        RoadDetail.Cell.class.getDeclaredConstructor(
            Position.class, int.class, String.class, BlockState.class, BlockState.class);
    cell.setAccessible(true);
    detail.cells().add(cell.newInstance(at, 0, role, AIR, STONE));
    var part = Part.of(RoadForms.role(0), role, STONE);
    forms.add(new Form.GuardedSolid(new Box(at, at), part, List.of(AIR.block())));
  }

  private static Form.Span span(int first, int last, int height, String label) {
    return new Form.Span(
        new Box(new Position(first, height, 0), new Position(last, height, 0)), label);
  }

  private void verify() throws LoweringRefusal {
    RoadSpanCheck.verify(detail, forms, new Formation.Decoded(pins, List.of()));
  }

  @Test
  void acceptsRunsAtTheirOwnHeightsAndSplitBoxesWithOneLabel() throws LoweringRefusal {
    verify();
    forms.remove(span(1, 2, 0, WATER));
    forms.add(span(1, 1, 0, WATER));
    forms.add(span(2, 2, 0, WATER));
    verify();
  }

  @Test
  void rejectsGapsAndOverlaps() {
    forms.remove(span(1, 2, 0, WATER));
    forms.add(span(1, 1, 0, WATER));
    assertThrows(LoweringRefusal.class, this::verify);
    forms.add(span(1, 2, 0, WATER));
    assertThrows(LoweringRefusal.class, this::verify);
  }

  @Test
  void rejectsLabelsCrossingAChangeOfCarrierOrSupport() {
    forms.remove(span(3, 3, 1, "station 3"));
    for (String label : List.of("stations 1 to 3", "stations 3 to 5", "stations 3 to 3")) {
      forms.add(span(3, 3, 1, label));
      assertThrows(LoweringRefusal.class, this::verify);
      forms.removeLast();
    }
  }

  @Test
  void rejectsStandingLostAndRaisedCellsAndBoxesWithHoles() {
    var base = new Position(2, 0, 0);
    var rail = new Position(2, 1, 0);
    for (var extra :
        List.of(
            span(0, 0, 0, WATER),
            span(5, 5, 1, "stations 4 to 5"),
            span(2, 2, 1, WATER),
            new Form.Span(new Box(base, rail), WATER),
            new Form.Span(new Box(base, new Position(2, 0, 1)), WATER),
            span(Integer.MIN_VALUE, Integer.MAX_VALUE, 0, WATER))) {
      forms.add(extra);
      assertThrows(LoweringRefusal.class, this::verify);
      forms.removeLast();
    }
  }

  @Test
  void rejectsMissingDuplicateAndPhantomBlocks() {
    var base = forms.remove(1);
    assertThrows(LoweringRefusal.class, this::verify);
    forms.add(base);
    forms.add(base);
    assertThrows(LoweringRefusal.class, this::verify);
    forms.removeLast();

    var lost = new Position(5, 1, 0);
    var part = ((Form.GuardedSolid) base).part();
    forms.add(new Form.GuardedSolid(new Box(lost, lost), part, List.of(AIR.block())));
    assertThrows(LoweringRefusal.class, this::verify);
  }

  @Test
  void rejectsMissingExtraAndMisplacedPins() {
    var bank = pins.removeLast();
    assertThrows(LoweringRefusal.class, this::verify);
    pins.add(bank);
    for (var extra :
        List.of(bank, new Formation.Row(1, 0, -1, 5, 0), new Formation.Row(5, 0, 0, 5, 0))) {
      pins.add(extra);
      assertThrows(LoweringRefusal.class, this::verify);
      pins.removeLast();
    }
    pins.set(1, new Formation.Row(6, 0, 0, 5, 0));
    assertThrows(LoweringRefusal.class, this::verify);
    pins.set(1, new Formation.Row(6, 0, -1, 7, 0));
    assertThrows(LoweringRefusal.class, this::verify);
  }
}
