package roadways;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// The two published AERP fixtures exercise both owners and historical proposals.
class RoadPlanTest {
  static ByteBuffer fixture(String kind) throws IOException {
    var text = Files.readString(Path.of("../docs/fixtures/v1", kind + ".plan.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }

  private static ByteBuffer trace() throws IOException {
    var text = Files.readString(Path.of("../docs/fixtures/v2/route/trace.plan.hex"));
    return ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
  }

  @Test
  void validatesTheRouteWalkAndExactHeldPoints() throws Exception {
    var points = List.of(new Position(0, 65, 0), new Position(1, 65, 0), new Position(2, 65, 0));
    var lowerer = Route.declaration().lowerer();
    assertEquals(List.of(), lowerer.lower(route(trace(), points)));
    assertThrows(
        LoweringRefusal.class,
        () -> lowerer.lower(route(trace(), List.of(points.getFirst(), points.getLast()))));

    reject(trace().putInt(245, 8193));
    reject(trace().putInt(249, -1));
    reject(trace().putInt(269, 9));
    reject(trace().putInt(277, 67));
    reject(trace().putInt(281, 2048));
    reject(trace().putInt(285, 64));
    reject(trace().putInt(309, 65));
    reject(trace().putInt(317, 0));
    reject(trace().putInt(321, 1));
  }

  @Test
  void readsTheSingleLineAndTheInterchangeHistory() throws Exception {
    var route = RoadPlan.read(fixture("route"));
    var line = route.lines().getFirst();

    assertTrue(route.route());
    assertEquals(new Name("ridge"), route.owner());
    assertEquals(RoadPlan.MAIN, line.name());
    assertEquals(7, line.width());
    assertEquals(List.of(16L, 16L), line.radii());
    assertEquals(new Position(-64, 64, -80), line.corners().getFirst());
    assertEquals(new Name("ridge_road"), route.proposals().getFirst().road());

    var interchange = RoadPlan.read(fixture("interchange"));
    assertEquals(List.of(new Name("route_3"), new Name("mill_road")), interchange.inputs());
    assertEquals(2, interchange.lines().size());
    assertEquals(4, interchange.proposals().size());
    assertEquals(new Name("second_right"), interchange.proposals().get(2).line());
    assertEquals(new Name("orchard_exit"), interchange.proposals().getLast().road());
  }

  @Test
  void versionTwoRetainsOmittedArmsAndRejectsInvalidRecords() throws Exception {
    var text = Files.readString(Path.of("../docs/fixtures/v2/interchange/interchange.plan.hex"));
    var bytes = ByteBuffer.wrap(HexFormat.of().parseHex(text.replaceAll("\\s", "")));
    var plan = RoadPlan.read(bytes);
    assertEquals(3, plan.arms().size());
    assertEquals(new Name("second_right"), plan.arms().getLast().name());
    assertEquals(1, plan.arms().getLast().source());
    assertEquals(2, plan.lines().size());
    reject(bytes.duplicate().put(bytes.limit() - 5, (byte) 2));
    reject(bytes.duplicate().putInt(5, 1));
  }

  @Test
  void refusesDamagedOrInconsistentPayloads() throws Exception {
    reject(fixture("route").put(4, (byte) 2));
    reject(fixture("route").putInt(5, 3));
    reject(fixture("interchange").putInt(5, 2));
    reject(fixture("route").putInt(155, 2));
    reject(fixture("route").putInt(164, 8));
    reject(fixture("route").putInt(231, 3));
    reject(fixture("route").putInt(235, -1));
    reject(fixture("route").putInt(243, Integer.MAX_VALUE));
    assertThrows(LoweringRefusal.class, () -> RoadPlan.read(fixture("route").limit(200)));
    assertThrows(LoweringRefusal.class, () -> RoadPlan.read(fixture("route").put(15, (byte) 'x')));
  }

  private static void reject(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.array(), 0, bytes.limit() - 4);
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
    assertThrows(LoweringRefusal.class, () -> RoadPlan.read(bytes));
  }

  @Test
  void aCurrentRouteOwnsNoBlocksAndRejectsAnOutdatedPlan() throws Exception {
    var lowerer = Route.declaration().lowerer();
    assertEquals(List.of(), lowerer.lower(route(fixture("route-editable"))));
    assertEquals(
        "stale_solution",
        assertThrows(LoweringRefusal.class, () -> lowerer.lower(route(fixture("route"))))
            .getMessage());

    var prior = fixture("route-editable").put(22, (byte) 5);
    var crc = new CRC32();
    crc.update(prior.array(), 0, prior.limit() - 4);
    prior.putInt(prior.limit() - 4, (int) crc.getValue());
    assertEquals(
        "stale_solution",
        assertThrows(LoweringRefusal.class, () -> lowerer.lower(route(prior))).getMessage());
  }

  @Test
  void theInterchangeChecksTheAcceptedDesignAndNamedInputsAndOwnsNoBlocks() throws Exception {
    var lowerer = Interchange.declaration().lowerer();
    var bytes = fixture("interchange");
    assertEquals(List.of(), lowerer.lower(interchange(bytes, 5)));
    assertEquals(
        "stale_solution",
        assertThrows(LoweringRefusal.class, () -> lowerer.lower(interchange(bytes, 4)))
            .getMessage());
    assertThrows(LoweringRefusal.class, () -> lowerer.lower(interchange(fixture("route"), 5)));
    assertThrows(
        LoweringRefusal.class, () -> lowerer.lower(interchange(bytes.put(22, (byte) 9), 5)));
  }

  private static Element interchange(ByteBuffer bytes, int secondDigest) {
    return (Element)
        Proxy.newProxyInstance(
            Element.class.getClassLoader(),
            new Class<?>[] {Element.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "name" -> new Name("valley");
                  case "has" -> args[0].equals(new Name("solved"));
                  case "dataFile" -> bytes;
                  case "digest" -> digest(1);
                  case "digestOf" ->
                      switch (((Name) args[0]).text()) {
                        case "type" -> digest(2);
                        case "ramp" -> digest(3);
                        default -> digest((int) args[1] == 0 ? 4 : secondDigest);
                      };
                  case "element" ->
                      switch (((Name) args[0]).text()) {
                        case "type" -> new Name("std_half_diamond");
                        case "ramp" -> new Name("std_ramp");
                        default -> new Name((int) args[1] == 0 ? "route_3" : "mill_road");
                      };
                  case "count" -> 2;
                  case "setting" -> setting((Name) args[0]);
                  default -> throw new AssertionError(method);
                });
  }

  static Element route(ByteBuffer bytes) {
    return route(bytes, List.of(new Position(-64, 64, -80), new Position(72, 70, 0)));
  }

  private static Element route(ByteBuffer bytes, List<Position> points) {
    return (Element)
        Proxy.newProxyInstance(
            Element.class.getClassLoader(),
            new Class<?>[] {Element.class},
            (_, method, args) ->
                switch (method.getName()) {
                  case "name" -> new Name("ridge");
                  case "has" -> args[0].equals(new Name("solved")) && bytes != null;
                  case "dataFile" -> bytes;
                  case "digest" -> digest(6);
                  case "digestOf" -> digest(7);
                  case "element" -> new Name("std_lane");
                  case "setting" -> setting((Name) args[0]);
                  case "integer" -> 7L;
                  case "positions" -> points;
                  default -> throw new AssertionError(method);
                });
  }

  private static ByteBuffer digest(int value) {
    var bytes = new byte[32];
    java.util.Arrays.fill(bytes, (byte) value);
    return ByteBuffer.wrap(bytes);
  }

  private static Setting setting(Name name) {
    return (Setting)
        Proxy.newProxyInstance(
            Setting.class.getClassLoader(),
            new Class<?>[] {Setting.class},
            (_, method, _) ->
                switch (method.getName()) {
                  case "choiceOrDefault" -> 0;
                  case "integerOrDefault" -> name.text().equals("max_fill") ? 6L : 8L;
                  default -> throw new AssertionError(method);
                });
  }
}
