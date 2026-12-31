package roadways.studio;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.zip.CRC32;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.testkit.FakeStudioContext;
import org.assemblyengine.studio.testkit.ProfileSnapshot;
import org.junit.jupiter.api.Test;

/// Exercise the installed city files through a real selection. Each test edits only its own
/// in-memory copy. The fixture comes from the same city solver as the offline proof.
class CityCoverageTest {
  private final Path city = Path.of(System.getProperty("roadways.city"));
  private final String design = Files.readString(city.resolve("river.ae"));
  private final byte[] bridge = solved("span");
  private final byte[] tunnel = solved("ridge_bore");

  CityCoverageTest() throws Exception {}

  private byte[] solved(String name) throws Exception {
    return Files.readAllBytes(city.resolve("data/solved/" + name + ".solved"));
  }

  @Test
  void namesBothSavedRangesAndUsesTheMeasuredSurfaceAboveTheBed() throws Exception {
    try (var site = new Site(design, bridge, tunnel)) {
      var profile = site.profile();
      assertEquals(List.of("road-center", "road-hanging", "road-water"), site.context.overlayIds());
      var hanging = site.overlay("road-hanging");
      assertTrue(hanging.caption().contains("binding unchecked"));
      assertEquals(6, hanging.primitives().size());
      assertEquals("Saved span · S24 to 55", profile.markers().get(0).label());
      assertEquals("Saved ridge_bore · S111 to 152", profile.markers().get(1).label());
      var mark = profile.markers().get(2);
      assertEquals(62, mark.low());
      assertEquals(62, mark.high());
      assertEquals("Water Y62 · 2 clear, 0 asked", mark.label());
      var water = profile.bands().stream().filter(b -> b.label().equals("Water")).toList();
      assertEquals(1, water.size());
      assertEquals(List.of(new Point(23.5, 62), new Point(55.5, 62)), water.getFirst().lower());
      var overlay = site.overlay("road-water");
      assertEquals(1, overlay.primitives().size());
      var pick = (Viewport.Pickable) overlay.primitives().getFirst();
      assertEquals(4, pick.parts().size());
      var stem = (Viewport.Line) pick.parts().get(1);
      assertEquals(63, stem.from().y());
      assertEquals(65, stem.to().y());
      SwingUtilities.invokeAndWait(pick.picked());
      assertEquals(
          new Workspace.Point(51.5, 65.5, 40.5),
          edt(() -> site.context.camera().current().target()));
      site.select(Workspace.SolveState.STALE);
      assertTrue(site.overlay("road-water").caption().contains("Stale road"));
      assertTrue(site.profile().markers().get(2).label().startsWith("Stale"));
      SwingUtilities.invokeAndWait(() -> site.context.select(new Workspace.Selected(List.of())));
      assertTrue(site.context.overlayIds().isEmpty());
    }
  }

  @Test
  void splitsAnUncoveredCellFromTheSavedRunAndIgnoresEditedEndpoints() throws Exception {
    var detail = Files.readAllBytes(city.resolve("data/solved/artery.detail"));
    var payload = RoadDetail.payload(detail);
    var walk = RoadDetail.fromFile(detail, "artery").stations();
    var before = walk.get(23);
    int index =
        indexOf(
            payload,
            ByteBuffer.allocate(18)
                .putInt(before.x())
                .putInt(before.z())
                .putInt(before.y())
                .putInt(before.ground())
                .put((byte) 0)
                .put((byte) 0)
                .array());
    payload.put(index + 16, (byte) 2);
    checksum(payload);
    try (var site = new Site(design, bridge, tunnel)) {
      site.context.setBinaryFile("data/solved/artery.detail", detail);
      site.select(Workspace.SolveState.CURRENT);
      var marks = site.profile().markers();
      assertEquals("Bridge needed · Uncarried · Station 23", marks.get(0).label());
      assertEquals("Saved span · S24 to 55", marks.get(1).label());
    }
    try (var site = new Site(design.replace("from = 24", "from = 23"), bridge, tunnel)) {
      var marks = site.profile().markers();
      assertEquals("Saved span · Range changed · S24 to 55", marks.get(0).label());
      assertTrue(site.overlay("road-water").caption().contains("Range changed"));
    }
  }

  @Test
  void checksTheRoadHostDigestAndEveryCornerEvenWithoutADrawing() throws Exception {
    var data = RoadDetail.payload(tunnel);
    int line =
        indexOf(
            data,
            ByteBuffer.allocate(36)
                .putInt(65)
                .putInt(2)
                .putInt(12)
                .putInt(40)
                .putInt(0)
                .putInt(187)
                .putInt(40)
                .putInt(0)
                .putInt(176)
                .array());
    data.putInt(line + 20, 188);
    checksum(data);
    try (var site = new Site(design, bridge, tunnel)) {
      assertTrue(site.profile().markers().get(1).label().contains("Mismatched"));
      site.context.setBinaryFile("data/solved/artery.solved", solved("cross"));
      site.select(Workspace.SolveState.CURRENT);
      assertTrue(site.profile().markers().get(0).label().contains("Road host · Mismatched"));
      assertFalse(site.context.overlayIds().contains("road-water"));
    }
  }

  @Test
  void keepsAValidTunnelWhenTheBridgeIsMissingOrDamaged() throws Exception {
    check(design, null, "Missing solve");
    bridge[bridge.length - 1] ^= 1;
    check(design, bridge, "Damaged");
  }

  @Test
  void checksKindAndTheEntireWalkEvenWithARepairedChecksum() throws Exception {
    check(design, tunnel, "Mismatched");
    var data = RoadDetail.payload(bridge);
    int drawing = data.limit() - 8 - data.getInt(data.limit() - 8);
    data.position(drawing);
    int strings = data.getInt();
    for (int i = 0; i < strings; i++) {
      int size = Byte.toUnsignedInt(data.get());
      data.position(data.position() + size);
    }
    int secondColumn = data.position() + 16;
    data.putInt(secondColumn, data.getInt(secondColumn) + 1);
    checksum(data);
    check(design, bridge, "Mismatched");
  }

  @Test
  void rejectsMissingCarriesAndUnboundedCounts() throws Exception {
    var data = RoadDetail.payload(bridge);
    int carries = indexOf(data, "carries".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    data.put(carries, (byte) 'x');
    checksum(data);
    check(design, bridge, "Mismatched");
    data.put(carries, (byte) 'c');
    data.putInt(9 + 1 + "bridge".length() + 32, Integer.MAX_VALUE);
    checksum(data);
    check(design, bridge, "Damaged");
  }

  @Test
  void distinguishesAmbiguousNamesAndUncarriedSpans() throws Exception {
    check(design + "\nbridge span { carries = artery }", bridge, "Ambiguous");
    try (var site = new Site(design.substring(0, design.indexOf("bridge span")), bridge, tunnel)) {
      var marks = site.profile().markers();
      assertTrue(marks.get(0).label().contains("Uncarried"));
      assertTrue(marks.get(1).label().contains("Uncarried"));
      assertFalse(site.context.overlayIds().contains("road-water"));
    }
  }

  @Test
  void comparesCurrentClearanceAndTreatsMissingEndpointsAsDefaults() throws Exception {
    try (var site =
        new Site(design.replace("clear_over_water = 0", "clear_over_water = 5"), bridge, tunnel)) {
      var mark = site.profile().markers().get(2);
      assertEquals(MarkerState.WARNING, mark.state());
      assertTrue(mark.label().contains("2 clear, 5 asked · Short 3 · Saved request 0"));
    }
    for (String field : List.of("from = 24", "to = 55", "from = 24\n  to = 55")) {
      try (var site = new Site(design.replace(field, ""), bridge, tunnel)) {
        assertTrue(site.profile().markers().get(0).label().contains("Range changed"));
      }
    }
  }

  @Test
  void checksTheActualCarriedBoxAndKnownDrawingBodies() throws Exception {
    var data = RoadDetail.payload(bridge);
    int box =
        indexOf(
            data,
            ByteBuffer.allocate(28)
                .putInt(1)
                .putInt(36)
                .putInt(37)
                .putInt(65)
                .putInt(67)
                .putInt(43)
                .putInt(65)
                .array());
    data.putInt(box + 20, 42);
    checksum(data);
    check(design, bridge, "Mismatched");
    data.putInt(box + 20, 36);
    checksum(data);
    check(design, bridge, "Damaged");
    data.putInt(box + 20, 43);
    int face = data.limit() - 8 - 28;
    data.putInt(face, 1);
    checksum(data);
    check(design, bridge, "Damaged");
  }

  @Test
  void showsTheSavedShortfallOnBothSurfaces() throws Exception {
    var data = RoadDetail.payload(bridge);
    int band =
        indexOf(
            data,
            ByteBuffer.allocate(24)
                .putInt(-1)
                .putInt(24)
                .putInt(55)
                .putInt(62)
                .putInt(0)
                .putInt(2)
                .array());
    data.putInt(band + 16, 5);
    checksum(data);
    try (var site = new Site(design.replace("clear_over_water = 0", ""), bridge, tunnel)) {
      var profile = site.profile();
      var mark = profile.markers().get(2);
      assertEquals(MarkerState.WARNING, mark.state());
      assertTrue(mark.label().contains("2 clear, 5 asked · Short 3"));
      assertTrue(profile.bands().stream().anyMatch(b -> b.colorToken().equals("cad-conflict")));
      var pick = (Viewport.Pickable) site.overlay("road-water").primitives().getFirst();
      var line = (Viewport.Line) pick.parts().getFirst();
      assertEquals("cad-conflict", line.colorToken());
    }
  }

  private void check(String text, byte[] file, String message) throws Exception {
    try (var site = new Site(text, file, tunnel)) {
      var profile = site.profile();
      assertTrue(profile.markers().get(0).label().contains(message));
      assertTrue(profile.markers().get(1).label().contains("Saved ridge_bore"));
      assertFalse(site.context.overlayIds().contains("road-water"));
    }
  }

  private static void checksum(ByteBuffer data) {
    var crc = new CRC32();
    int end = data.limit() - 4;
    crc.update(data.duplicate().position(0).limit(end));
    data.putInt(end, (int) crc.getValue());
  }

  private static int indexOf(ByteBuffer data, byte[] sequence) {
    for (int i = 0; i <= data.limit() - sequence.length; i++) {
      if (data.slice(i, sequence.length).equals(ByteBuffer.wrap(sequence))) return i;
    }
    throw new AssertionError("Missing fixture bytes");
  }

  private static <T> T edt(Callable<T> call) throws Exception {
    var task = new FutureTask<>(call);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  private final class Site implements AutoCloseable {
    private final FakeStudioContext context;
    private final RoadwaysStudio module = new RoadwaysStudio();

    Site(String text, byte[] span, byte[] bore) throws Exception {
      context = new FakeStudioContext("dark", Map.of("river.ae", text));
      context.setBinaryFile(
          "data/solved/artery.detail",
          Files.readAllBytes(city.resolve("data/solved/artery.detail")));
      context.setBinaryFile("data/solved/artery.solved", solved("artery"));
      if (span != null) context.setBinaryFile("data/solved/span.solved", span);
      context.setBinaryFile("data/solved/ridge_bore.solved", bore);
      SwingUtilities.invokeAndWait(() -> module.start(context));
      context.runBackgroundTasks();
      select(Workspace.SolveState.CURRENT);
    }

    ProfileSnapshot profile() throws Exception {
      return edt(() -> context.readProfile("road-section"));
    }

    Viewport.Overlay overlay(String id) throws Exception {
      return edt(() -> context.readOverlay(id));
    }

    void select(Workspace.SolveState state) throws Exception {
      var road = new Workspace.Element("artery", Optional.of("river.ae"), Map.of("detail", state));
      SwingUtilities.invokeAndWait(() -> context.select(new Workspace.Selected(List.of(road))));
      context.runBackgroundTasks();
    }

    @Override
    public void close() {
      try {
        SwingUtilities.invokeAndWait(() -> {
          module.close();
          context.close();
        });
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
        throw new AssertionError(interrupted);
      } catch (java.lang.reflect.InvocationTargetException failure) {
        throw new AssertionError(failure);
      }
    }
  }
}
