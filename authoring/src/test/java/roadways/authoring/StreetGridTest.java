package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyOutcome;
import org.assemblyengine.authoring.api.SurveyProblem;
import org.assemblyengine.authoring.api.SurveyProposal;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/// A survey only sees the snapshot, site settings and names. Each test starts with its own box.
final class StreetGridTest implements SurveyProblem, Job {
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final BlockState ROCK = new BlockState("minecraft:stone", Map.of());
  private static final BlockState WATER = new BlockState("minecraft:water", Map.of());
  private final Map<String, Object> settings =
      new HashMap<>(
          Map.of(
              "spacing_x",
              2L,
              "spacing_z",
              2L,
              "type",
              new Name("minor"),
              "width",
              1L,
              "main_type",
              new Name("major"),
              "main_width",
              1L,
              "main_every",
              2L,
              "prefix",
              new Name("west")));
  private final Map<String, Long> limits = new HashMap<>(Map.of("max_cut", 8L, "max_fill", 6L));
  private Box site = box(3, 10, 3);
  private List<Box> boxes = List.of(site);
  private String taken = "";
  private boolean canceled;
  private int reads;
  private BiFunction<Integer, Integer, Integer> height = (x, z) -> 5;
  private final SnapshotWorld world =
      proxy(
          SnapshotWorld.class,
          (ignored, method, args) -> {
            reads++;
            int top = height.apply((int) args[0], (int) args[2]);
            if (top == -2) {
              throw new IllegalStateException("Unknown");
            }
            if (top == -1) {
              return WATER;
            }
            return (int) args[1] > top ? AIR : ROCK;
          });

  @Test
  void crossColumnsCountOnceAndTiesGoToTheLowerPin() {
    // Six lower approaches and six higher columns, including all four crossings.
    height = (x, z) -> (x % 2 == 1 && z % 2 == 0) || z == 1 ? 4 : 7;
    var proposal = propose();
    assertEquals(4, proposal.elements().size());
    assertEquals(
        "[[0, 5, 0], [3, 5, 0]]", proposal.elements().getFirst().members().getFirst().text());
    assertEquals(proposal, propose());
    limits.put("max_cut", 1L);
    assertEquals(
        "[[0, 6, 0], [3, 6, 0]]", propose().elements().getFirst().members().getFirst().text());
  }

  @Test
  void asymmetricSpacingAndMainWidthsStayInsideTheBox() {
    resize(12, 10, 9);
    settings.put("spacing_x", 5L);
    settings.put("spacing_z", 4L);
    settings.put("main_width", 3L);
    var roads = propose().elements();
    assertEquals(
        List.of("west_x_1", "west_x_2", "west_x_3", "west_z_1", "west_z_2", "west_z_3"),
        roads.stream().map(road -> road.name().text()).toList());
    assertEquals("[[0, 6, 4], [12, 6, 4]]", roads.get(1).members().getFirst().text());
    assertEquals("3", roads.get(1).members().get(1).text());
    assertEquals("major", roads.get(1).members().getLast().text());
    assertEquals("[[10, 6, 0], [10, 6, 9]]", roads.getLast().members().getFirst().text());
  }

  @Test
  void warnsBothStreetsAtAWetCrossing() {
    height = (x, z) -> x == 2 && z == 0 ? -1 : 5;
    var proposal = propose();
    assertEquals(2, proposal.stops().size());
    assertTrue(proposal.stops().getFirst().reason().contains("west_x_1"));
    assertTrue(proposal.stops().getLast().reason().contains("west_z_2"));
    for (var warning : proposal.stops()) {
      assertTrue(warning.reason().contains("bridge"));
      assertTrue(warning.subject().isEmpty());
      assertEquals(new Position(2, 0, 0), warning.box().min());
    }
  }

  @Test
  void namesBothConflictingColumnsAndMarksTheHighGround() {
    limits.put("max_cut", 0L);
    limits.put("max_fill", 0L);
    height = (x, z) -> x == 1 ? 8 : 5;
    Stopped steep = stopped("too steep");
    assertTrue(steep.summary().contains("low ground at (0, 5, 0)"));
    assertTrue(steep.summary().contains("high ground at (1, 8, 0)"));
    assertGroundStop(steep, new Position(1, 8, 0));
  }

  @Test
  void marksTheFirstMissingCellInTheCapture() {
    height = (x, z) -> -2;
    var missing = stopped("The capture misses ground at (0, 10, 0).");
    assertGroundStop(missing, new Position(0, 10, 0));
  }

  @ParameterizedTest
  @CsvSource({"5, 10, 6, 1", "0, 5, 4, 9"})
  void namesConflictingGroundEvenWhenTheBoxHidesOneExtreme(
      int bottom, int top, int first, int second) {
    boxes = List.of(new Box(new Position(0, bottom, 0), new Position(3, top, 3)));
    limits.put("max_cut", 2L);
    limits.put("max_fill", 2L);
    // The third column has no capture. The survey must stop at the second column.
    var columns = List.of(first, second, -2, -2);
    height = (x, z) -> columns.get(x);

    var steep = stopped("too steep");
    int lowX = first < second ? 0 : 1;
    int highX = 1 - lowX;
    int lowY = Math.min(first, second);
    int highY = Math.max(first, second);
    assertTrue(steep.summary().contains("low ground at (" + lowX + ", " + lowY + ", 0)"));
    assertTrue(steep.summary().contains("high ground at (" + highX + ", " + highY + ", 0)"));
    assertGroundStop(steep, new Position(highX, highY, 0));
  }

  @Test
  void suggestsLoweringTheBoxWhenTheGroundAllowsExactlyOneLevel() {
    boxes = List.of(new Box(new Position(0, 5, 0), site.max()));
    limits.put("max_cut", 2L);
    limits.put("max_fill", 2L);
    height = (x, z) -> x == 0 ? 6 : 2;

    var stopped = stopped("Lower the bottom of the box to y 4 or below");
    assertGroundStop(stopped, new Position(1, 2, 0));
    boxes = List.of(new Box(new Position(0, 4, 0), site.max()));
    assertTrue(propose().summary().contains("at y 4."));
  }

  @Test
  void keepsTheGroundCompatibleWithTheLargestCutAndFillLimits() {
    limits.put("max_cut", Long.MAX_VALUE);
    limits.put("max_fill", Long.MAX_VALUE);
    height = (x, z) -> x == 0 ? 10 : 0;
    assertTrue(propose().summary().contains("at y 1."));
  }

  @Test
  void givesTheHighestAllowedBottomAboveFlatGround() {
    site = new Box(new Position(0, -64, 0), new Position(3, 10, 3));
    height = (x, z) -> -61;
    var top = new Position(3, -40, 3);
    boxes = List.of(new Box(new Position(0, -50, 0), top));
    var high = stopped("Lower the bottom of the box to y -55 or below");
    assertTrue(high.summary().contains("Maximum fill (max_fill)"));
    assertTrue(high.summary().contains("ground at (0, -61, 0)"));
    assertGroundStop(high, new Position(0, -61, 0));

    boxes = List.of(new Box(new Position(0, -55, 0), top));
    assertTrue(propose().summary().contains("at y -55."));
  }

  @Test
  void givesTheLowestAllowedTopBelowFlatGround() {
    limits.put("max_cut", 2L);
    boxes = List.of(box(3, 2, 3));
    var low = stopped("Raise the top of the box to y 3 or higher");
    assertTrue(low.summary().contains("Maximum cut (max_cut)"));
    assertTrue(low.summary().contains("ground at (0, 5, 0)"));
    assertGroundStop(low, new Position(0, 5, 0));

    boxes = List.of(box(3, 3, 3));
    assertTrue(propose().summary().contains("at y 3."));
  }

  @Test
  void explainsWhenThereIsNoRoomBelowTheDeckForAPin() {
    limits.put("max_fill", 0L);
    height = (x, z) -> 0;
    var stopped = stopped("room for a pin inside the assembly");
    assertTrue(stopped.summary().contains("Maximum fill (max_fill)"));
    assertGroundStop(stopped, new Position(0, 0, 0));
  }

  @Test
  void stopsWhenAllStreetsNeedBridges() {
    height = (x, z) -> -1;
    assertEquals(4, stopped("needs a bridge").stops().size());
  }

  @ParameterizedTest
  @CsvSource({"spacing_x, X", "spacing_z, Z"})
  void namesTheSpacingFieldInStudioAndScripts(String field, String axis) {
    String label = "Spacing along " + axis + " (" + field + ")";
    settings.put(field, 0L);
    stopped("Set " + label + " to at least 1.");
    settings.put(field, 4L);
    stopped("two streets at " + label);
    settings.put(field, 1L);
    settings.put("main_width", 3L);
    stopped("Increase " + label + " so parallel streets do not overlap.");
    assertEquals(0, reads);
  }

  private static void assertGroundStop(Stopped stopped, Position at) {
    assertEquals(1, stopped.stops().size());
    var stop = stopped.stops().getFirst();
    assertEquals(new Box(at, at), stop.box());
    assertEquals(stopped.summary(), stop.reason());
  }

  @Test
  void rejectsTakenNamesAndInvalidSettingsBeforeReading() {
    taken = "west_z_2";
    stopped(taken);
    taken = "";
    settings.put("type", new Name("unknown"));
    stopped("unknown");
    settings.put("type", new Name("minor"));
    for (String field : List.of("spacing_x", "spacing_z", "width", "main_width", "main_every")) {
      Object original = settings.get(field);
      settings.put(field, 0L);
      stopped(field);
      settings.put(field, -1L);
      stopped(field);
      settings.put(field, original);
    }
    settings.put("width", 2L);
    stopped("width");
    settings.put("width", 1L);
    settings.put("main_width", 5L);
    resize(9, 10, 9);
    stopped("overlap");
    settings.put("main_width", 1L);
    settings.put("prefix", new Name("a".repeat(252)));
    stopped("prefix");
    assertEquals(0, reads);
  }

  @Test
  void refusesBadBoxesAndOversizedWalksBeforeReading() {
    boxes = List.of();
    stopped("one box");
    boxes = List.of(site, site);
    stopped("one box");
    boxes = List.of(box(4, 10, 3));
    stopped("inside the assembly");
    boxes = List.of(box(1, 10, 3));
    stopped("spacing_x");
    boxes = List.of(box(3, 0, 3));
    stopped("pin");
    resize(3, 10, 3);
    settings.put("spacing_x", Long.MAX_VALUE);
    stopped("spacing_x");
    resize(1_048_576, 10, 3);
    settings.put("spacing_x", 1_048_576L);
    stopped("host limit");
    resize(3, 10, 3);
    settings.put("spacing_x", 2L);
    limits.put("max_fill", -1L);
    stopped("max_fill");
    assertEquals(0, reads);
  }

  @ParameterizedTest
  @CsvSource({"9, 9, 241", "10, 9, 240", "9, 10, 240", "2, 100, 239"})
  void fitsTheLongestSolvedFilenameInEitherDirection(int alongX, int alongZ, int length) {
    resize(2L * (alongZ - 1), 10, 2L * (alongX - 1));
    settings.put("prefix", new Name("a".repeat(length + 1)));
    stopped("Shorten the prefix");
    assertEquals(0, reads);

    settings.put("prefix", new Name("a".repeat(length)));
    var roads = propose().elements();
    assertEquals(alongX + alongZ, roads.size());
    assertEquals(
        255,
        roads.stream()
            .mapToInt(road -> (road.name().text() + ".formation").length())
            .max()
            .orElseThrow());
  }

  @Test
  void acceptsTheExactProposalLimitAndRefusesOneMoreStreet() {
    resize(511, 10, 511);
    settings.put("spacing_x", 1L);
    settings.put("spacing_z", 1L);
    height = (x, z) -> 10;
    assertEquals(1024, propose().elements().size());
    reads = 0;
    resize(512, 10, 511);
    stopped("1,024");
    assertEquals(0, reads);
  }

  @Test
  void boundsTheTotalStreetFootprintBeforeReading() {
    resize(1023, 10, 1023);
    settings.put("spacing_x", 4L);
    settings.put("spacing_z", 4L);
    settings.put("width", 3L);
    settings.put("main_width", 3L);
    stopped("1,048,576");
    assertEquals(0, reads);
  }

  @Test
  void cancellationStopsBeforeTheNextColumn() {
    canceled = true;
    stopped("canceled");
    assertEquals(0, reads);
  }

  private SurveyProposal propose() {
    return assertInstanceOf(SurveyProposal.class, survey());
  }

  private Stopped stopped(String expected) {
    var stopped = assertInstanceOf(Stopped.class, survey());
    assertTrue(stopped.summary().contains(expected), stopped.summary());
    return stopped;
  }

  private SurveyOutcome survey() {
    return StreetGrid.declaration().surveyor().survey(this, this);
  }

  private static Box box(long x, long y, long z) {
    return new Box(new Position(0, 0, 0), new Position(x, y, z));
  }

  private void resize(long x, long y, long z) {
    site = box(x, y, z);
    boxes = List.of(site);
  }

  @Override
  public List<Box> boxes() {
    return boxes;
  }

  @Override
  public Box bounds() {
    return site;
  }

  @Override
  public RecordValue settings() {
    return RoadMembers.strip(settings);
  }

  @Override
  public Setting setting(Name group, Name field) {
    return proxy(
        Setting.class,
        (ignored, method, args) ->
            switch (method.getName()) {
              case "has" -> false;
              case "integerOrDefault" -> limits.get(field.text());
              default -> throw new AssertionError(method);
            });
  }

  @Override
  public SnapshotWorld world() {
    return world;
  }

  @Override
  public boolean hasElement(Name name) {
    return name.text().equals(taken) || name.text().equals("major") || name.text().equals("minor");
  }

  @Override
  public List<Box> protections() {
    return List.of();
  }

  @Override
  public Optional<BlockState> defaultBlockState(String block) {
    throw new AssertionError(block);
  }

  @Override
  public boolean kitTakes(BlockState state) {
    throw new AssertionError(state);
  }

  @Override
  public boolean hasDataFile(String path) {
    throw new AssertionError(path);
  }

  @Override
  public boolean cancelled() {
    return canceled;
  }

  @Override
  public void progress(long done, long total) {}

  @Override
  public void progress(long done) {}

  private static <T> T proxy(Class<T> type, InvocationHandler handler) {
    return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
  }
}
