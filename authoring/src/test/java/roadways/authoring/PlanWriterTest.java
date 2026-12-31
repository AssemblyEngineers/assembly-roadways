package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.junit.jupiter.api.Test;
import roadways.RoadPlan;

/// A reader and writer must preserve both kinds' historical proposals exactly.
class PlanWriterTest {
  private static ByteBuffer fixture(String kind) throws IOException {
    var text = Files.readString(Path.of("../docs/fixtures/v1", kind + ".plan.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }

  @Test
  void writesTheSelectedWalkInThePublishedOrder() throws Exception {
    var hex = Files.readString(Path.of("../docs/fixtures/v2/route/trace.plan.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(hex.replaceAll("\\s", "")));
    var plan = PlanWriter.read(bytes);
    var line = plan.lines().getFirst();
    var known = new RouteSurface.Column(64, RouteSurface.NONE);
    var absent = new RouteSurface.Column(RouteSurface.NONE, RouteSurface.NONE);
    var trace = new RouteTrace(line.corners(), List.of(known, absent, known), List.of(0, 1, 2));
    var input = new PlanWriter.Input(plan.type(), ByteBuffer.wrap(plan.typeDigest()));
    var written =
        new PlanWriter.Plan(
            plan.owner(),
            ByteBuffer.wrap(plan.design()),
            new RoadSettings(0, 6, 8, 4),
            null,
            input,
            List.of(),
            plan.lines(),
            plan.proposals());
    assertEquals(bytes, PlanWriter.write(written, trace));
  }

  @Test
  void bothOwnersRoundTrip() throws Exception {
    for (String kind : List.of("route-editable", "interchange")) {
      var bytes = fixture(kind);
      var plan = PlanWriter.read(bytes);
      var pattern =
          plan.route()
              ? null
              : new PlanWriter.Input(plan.pattern(), ByteBuffer.wrap(plan.patternDigest()));
      var type = new PlanWriter.Input(plan.type(), ByteBuffer.wrap(plan.typeDigest()));
      var inputs = new java.util.ArrayList<PlanWriter.Input>();
      for (int i = 0; i < plan.inputs().size(); i++) {
        inputs.add(
            new PlanWriter.Input(plan.inputs().get(i), ByteBuffer.wrap(plan.inputDigest(i))));
      }
      var settings = new RoadSettings(plan.side(), plan.fill(), plan.cut(), plan.clearance());
      var written =
          new PlanWriter.Plan(
              plan.owner(),
              ByteBuffer.wrap(plan.design()),
              settings,
              pattern,
              type,
              inputs,
              plan.lines(),
              plan.proposals());

      assertEquals(bytes, PlanWriter.write(written));
    }
  }

  @Test
  void historyRequiresTheOriginalOwnerAndKindEvenWhenTheOldInputsHaveChanged() throws Exception {
    var same = RoadMembers.element("valley", Map.of("solved", fixture("interchange")));
    var renamed = RoadMembers.element("hill", Map.of("solved", fixture("interchange")));
    assertEquals(4, PlanOffer.history(same, false).size());
    assertThrows(IllegalArgumentException.class, () -> PlanOffer.history(renamed, false));
    assertThrows(IllegalArgumentException.class, () -> PlanOffer.history(same, true));
  }

  @Test
  void aValidChecksumCannotHideAChangedSetting() throws Exception {
    var bytes = fixture("route").put(96, (byte) 5);
    var checksum = new CRC32();
    checksum.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) checksum.getValue());

    assertThrows(LoweringRefusal.class, () -> PlanWriter.read(bytes));
  }

  @Test
  void arbitraryHistoryCannotIntroduceAnUnknownRouteLine() throws Exception {
    var bytes = fixture("route");
    var plan = PlanWriter.read(bytes);
    var type = new PlanWriter.Input(plan.type(), ByteBuffer.wrap(plan.typeDigest()));
    var proposal = new RoadPlan.Proposal(new Name("side"), new Name("lane"));
    var changed =
        new PlanWriter.Plan(
            plan.owner(),
            ByteBuffer.wrap(plan.design()),
            new RoadSettings(0, 6, 8, 4),
            null,
            type,
            List.of(),
            plan.lines(),
            List.of(proposal));

    assertThrows(LoweringRefusal.class, () -> PlanWriter.write(changed));
  }
}
