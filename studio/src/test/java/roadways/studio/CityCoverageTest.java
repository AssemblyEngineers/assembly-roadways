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
  private final Path city = Path.of(System.getProperty("roadways.city"), "roads");
  private final String design = Files.readString(city.resolve("river.ae"));
  private final byte[] bridge = solved("span");
  private final byte[] tunnel = solved("ridge_bore");

  CityCoverageTest() throws Exception {}

  private byte[] solved(String name) throws Exception {
    return Files.readAllBytes(city.resolve("data/solved/" + name + ".solved"));
  }

  @Test
  void readsTheSameCheckedBeamFromEitherRoadWithAnEditedRequest() throws Exception {
    String text =
        design.replace("clear_over_water = 0", "clear_over_road = 5")
            + "\nroad ground { line = [[40, 58, 40], [41, 58, 40]] width = 1 type = std_lane }"
            + "\nroad shared { line = [[40, 64, 40], [41, 64, 40]] width = 1 type = std_lane }";
    var context = new FakeStudioContext("dark", Map.of("river.ae", text));
    byte[] upper = Files.readAllBytes(city.resolve("data/solved/artery.detail"));
    byte[] lower = road("ground", 58, "ground");
    byte[] shared = road("shared", 64, "artery");
    context.setBinaryFile("data/solved/shared.detail", shared);
    context.setBinaryFile("data/solved/artery.detail", upper);
    context.setBinaryFile("data/solved/ground.detail", lower);
    context.setBinaryFile("data/solved/artery.solved", solved("artery"));
    context.setBinaryFile("data/solved/span.solved", beam());
    context.setBinaryFile("data/solved/ridge_bore.solved", tunnel);
    try {
      var manifest =
          new StrictSite(
              Map.of(
                  "",
                  List.of("river.ae", "data"),
                  "data/solved",
                  List.of(
                      "data/solved/ground.detail",
                      "data/solved/artery.detail",
                      "data/solved/shared.detail")),
              Map.of());
      SwingUtilities.invokeAndWait(() -> {
        var files = manifest.wrap(context.siteFiles());
        context
            .background()
            .submit(
                () -> {
                  checkBeam(files, upper, lower, shared);
                  return true;
                },
                unused -> {},
                failure -> {
                  throw new AssertionError(failure);
                });
      });
      context.runBackgroundTasks();
    } finally {
      SwingUtilities.invokeAndWait(context::close);
    }
  }

  private static void checkBeam(
      org.assemblyengine.studio.api.SiteFiles files, byte[] upper, byte[] lower, byte[] shared)
      throws Exception {
    var types = RoadTypes.read(files);
    assertEquals(5, types.roadClearance());
    var roads = Map.of("ground", lower, "artery", upper, "shared", shared);
    for (String name : List.of("shared", "ground", "artery", "ground")) {
      var detail = RoadDetail.fromFile(roads.get(name), name);
      var columns = RoadColumns.read(name, detail);
      var stretches = RoadSelection.stretches(detail.stations(), columns);
      var coverage = RoadCoverage.read(files, types, name, detail, stretches);
      var meetings =
          types
              .network()
              .read(files, types, name, detail, columns, coverage, Workspace.SolveState.CURRENT);
      var group =
          meetings.groups().stream()
              .filter(g -> g.contact().crossing() != null)
              .findFirst()
              .orElseThrow();
      assertEquals(4, group.mark().room());
      assertEquals(63, group.mark().clearTo());
      assertEquals(65, group.mark().high());
      assertEquals(5, group.contact().asked());
      assertEquals(4, group.contact().saved());
      assertTrue(group.contact().shortfall());
      assertEquals("span", group.contact().crossing().carrier());
      assertEquals(name.equals("artery") ? 28 : 0, group.mark().column().station());
    }
  }

  @Test
  void evictsAnUnavailablePeerBeforeReturningToTheFirstRoad() throws Exception {
    String text =
        design + "\nroad ground { line = [[40, 58, 40], [41, 58, 40]] width = 1 type = std_lane }";
    String path = "data/solved/ground.detail";
    var failures = new java.util.HashMap<String, Exception>();
    var files = new StrictSite(Map.of("", List.of("river.ae")), failures);
    try (var site = new Site(text, bridge, tunnel, files)) {
      var current = Workspace.SolveState.CURRENT;
      var ground = road("ground", 58, "ground");
      int attempt = 0;
      for (var state :
          List.of(
              Workspace.SolveState.ABSENT,
              Workspace.SolveState.INVALID,
              current,
              current,
              current)) {
        failures.clear();
        site.context.setBinaryFile(path, ground);
        site.select("ground", current);
        site.select(current);
        assertTrue(
            site.profile().markers().stream().anyMatch(m -> m.label().contains("ground below")));
        if (state == current) {
          switch (attempt++) {
            case 0 -> failures.put(path, new java.io.IOException("Unreadable detail"));
            case 1 -> site.context.setBinaryFile(path, new byte[] {1});
            default -> site.context.setBinaryFile(path, withdrawn(ground));
          }
        }
        site.select("ground", state);
        assertTrue(site.context.profileIds().isEmpty());
        site.select(current);
        assertFalse(
            site.profile().markers().stream().anyMatch(m -> m.label().contains("ground below")));
      }
    }
  }

  private static byte[] withdrawn(byte[] ground) {
    var saved = RoadDetail.payload(ground);
    int header = 9 + 5 + 7;
    int end = header + 1 + 96 + 32 + 24;
    end += saved.get(end) == 0 ? 65 : 97;
    var empty = ByteBuffer.allocate(end + 8 * Integer.BYTES);
    empty.put(saved.slice(0, end)).put(header, (byte) 1);
    checksum(empty);
    return RoadwaysStudioTest.envelope(empty.array());
  }

  /// Give the city bridge a named road band in place of its water band. Keep the original deck and
  /// host line and update the drawing length and checksum after changing the kind token.
  private byte[] beam() {
    var data = RoadDetail.payload(bridge);
    int start = data.limit() - 8 - data.getInt(data.limit() - 8);
    int at = indexOf(data, new byte[] {5, 'w', 'a', 't', 'e', 'r'});
    var changed = ByteBuffer.allocate(data.limit() - 1);
    changed.put(data.slice(0, at)).put(new byte[] {4, 'r', 'o', 'a', 'd'});
    changed.put(data.slice(at + 6, data.limit() - at - 6));
    changed.putInt(changed.limit() - 8, changed.limit() - 8 - start);
    int band =
        indexOf(
            changed,
            ByteBuffer.allocate(24)
                .putInt(-1)
                .putInt(24)
                .putInt(55)
                .putInt(62)
                .putInt(0)
                .putInt(1)
                .array());
    changed.putInt(band, 1);
    changed.putInt(band + 12, 58);
    changed.putInt(band + 16, 4);
    changed.putInt(band + 20, 4);
    checksum(changed);
    return RoadwaysStudioTest.envelope(changed.array());
  }

  /// Two pavement cells under or alongside the bridge, with the artery's saved settings.
  private byte[] road(String road, int y, String winner) throws Exception {
    var data = ByteBuffer.allocate(512);
    var saved = RoadDetail.payload(Files.readAllBytes(city.resolve("data/solved/artery.detail")));
    int name = indexOf(saved, new byte[] {6, 'a', 'r', 't', 'e', 'r', 'y'});
    // These synthetic peers have no elected carrier inputs. Use AERD 3 with the city's
    // settings and revision, ending the header at the formation digest.
    data.put(saved.slice(0, name))
        .put((byte) 6)
        .put(road.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    data.put(4, (byte) 3);
    int prefix = 1 + 96 + 32 + 24;
    int member = name + 7;
    int digests = saved.get(member + prefix) == 0 ? 64 : 96;
    data.put(saved.slice(member, prefix + 1 + digests));
    data.putInt(2);
    for (int x = 40; x <= 41; x++) {
      data.putInt(x).putInt(40).putInt(y).putInt(y - 1).put((byte) 0).put((byte) 0);
    }
    data.putInt(2).putInt(0).putInt(1);
    data.putInt(0).putInt(2);
    for (int x = 40; x <= 41; x++) {
      data.putInt(x).putInt(40).putInt(x - 40).putInt(y).put((byte) 0);
      data.put(new byte[] {4, 'l', 'a', 'n', 'e', 6});
      data.put(winner.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
    }
    int count = winner.equals(road) ? 2 : 0;
    data.putInt(count);
    for (int x = 40; x < 40 + count; x++) {
      data.putInt(x).putInt(40).putInt(y).put((byte) 0);
      data.put(new byte[] {4, 'l', 'a', 'n', 'e', 3, 'a', 'i', 'r'}).putInt(0);
      data.put(new byte[] {5, 's', 't', 'o', 'n', 'e'}).putInt(0);
    }
    data.putInt(0).putInt(0).putInt(0).putInt(0);
    data.flip();
    checksum(data);
    var bytes = new byte[data.remaining()];
    data.get(bytes);
    return RoadwaysStudioTest.envelope(bytes);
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
      assertEquals("Water Y62 · 1 clear, 0 asked", mark.label());
      var water = profile.bands().stream().filter(b -> b.label().equals("Water")).toList();
      assertEquals(1, water.size());
      assertEquals(List.of(new Point(23.5, 62), new Point(55.5, 62)), water.getFirst().lower());
      var overlay = site.overlay("road-water");
      assertEquals(1, overlay.primitives().size());
      var pick = (Viewport.Pickable) overlay.primitives().getFirst();
      assertEquals(4, pick.parts().size());
      var clearance = (Viewport.Label) pick.parts().get(2);
      assertEquals(mark.label(), clearance.text());
      var carrier = (Viewport.Label) hanging.primitives().get(2);
      assertTrue(carrier.text().contains("Saved span"));
      assertTrue(carrier.at().y() > clearance.at().y());
      var stem = (Viewport.Line) pick.parts().get(3);
      assertEquals(63, stem.from().y());
      assertEquals(64, stem.to().y());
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
  void comparesStationAndPlaceEndsAgainstTheSameSavedWalk() throws Exception {
    String from = "from_at = [36, 65, 40]";
    String to = "to_at = [67, 65, 40]";
    for (String text :
        List.of(
            design.replace("from = 24", from),
            design.replace("to = 55", to),
            design.replace("from = 24", from).replace("to = 55", to))) {
      try (var site = new Site(text, bridge, tunnel)) {
        assertEquals("Saved span · S24 to 55", site.profile().markers().getFirst().label());
        assertFalse(site.overlay("road-water").caption().contains("Range changed"));
      }
    }
    for (String end :
        List.of("from_at = [37, 65, 40]", "from_at = [36, 66, 40]", from + " from = 24")) {
      try (var site = new Site(design.replace("from = 24", end), bridge, tunnel)) {
        String note = end.contains("37") ? "Range changed" : "Range unchecked";
        assertTrue(site.profile().markers().getFirst().label().contains(note));
        assertTrue(site.overlay("road-water").caption().contains(note));
      }
    }
  }

  @Test
  void comparesCurrentClearanceAndTreatsMissingEndpointsAsDefaults() throws Exception {
    try (var site =
        new Site(design.replace("clear_over_water = 0", "clear_over_water = 5"), bridge, tunnel)) {
      var mark = site.profile().markers().get(2);
      assertEquals(MarkerState.WARNING, mark.state());
      assertTrue(mark.label().contains("1 clear, 5 asked · Short 4 · Saved request 0"));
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
                .putInt(1)
                .array());
    data.putInt(band + 16, 5);
    checksum(data);
    try (var site = new Site(design.replace("clear_over_water = 0", ""), bridge, tunnel)) {
      var profile = site.profile();
      var mark = profile.markers().get(2);
      assertEquals(MarkerState.WARNING, mark.state());
      assertTrue(mark.label().contains("1 clear, 5 asked · Short 4"));
      assertTrue(profile.bands().stream().anyMatch(b -> b.colorToken().equals("cad-conflict")));
      var pick = (Viewport.Pickable) site.overlay("road-water").primitives().getFirst();
      var line = (Viewport.Line) pick.parts().getFirst();
      assertEquals("cad-conflict", line.colorToken());
      var top = (Viewport.Line) pick.parts().get(1);
      assertEquals(65.5, top.from().y());
      assertEquals(65.5, top.to().y());
      assertEquals("cad-conflict", top.colorToken());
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
      this(text, span, bore, null);
    }

    Site(String text, byte[] span, byte[] bore, StrictSite files) throws Exception {
      context = new FakeStudioContext("dark", Map.of("river.ae", text));
      context.setBinaryFile(
          "data/solved/artery.detail",
          Files.readAllBytes(city.resolve("data/solved/artery.detail")));
      context.setBinaryFile("data/solved/artery.solved", solved("artery"));
      if (span != null) context.setBinaryFile("data/solved/span.solved", span);
      context.setBinaryFile("data/solved/ridge_bore.solved", bore);
      SwingUtilities.invokeAndWait(
          () -> module.start(files == null ? context : files.wrap(context)));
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
      select("artery", state);
    }

    void select(String name, Workspace.SolveState state) throws Exception {
      var road = new Workspace.Element(name, Optional.of("river.ae"), Map.of("detail", state));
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
