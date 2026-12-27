package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import roadways.authoring.RoadDeck.Refusal;

/// Count work at the solver's cancellation points, including the search inside each corner.
final class JunctionCornerWorkTest {
  private static final Position CENTER = new Position(0, 64, 0);
  private static final Box SITE =
      new Box(new Position(-2000, -64, -2000), new Position(2000, 200, 2000));

  private record Sample(
      int radius, int northColumns, int slantColumns, int northLimit, int slantLimit) {}

  private static RoadDeck road(String name, int x, int z) {
    var line = List.of(new Position(-x, 64, -z), new Position(x, 64, z));
    return RoadDeck.lay(
        RoadMembers.element(name, Map.of("width", 7L, "line", line)),
        RoadMembers.type(
            RoadMembers.strip("left", 1, 1),
            RoadMembers.remainder("lanes", 0),
            RoadMembers.strip("right", 1, 1)));
  }

  @Test
  void aSlantedCrossingReusesTheSameClearCentersAcrossColumns() {
    var east = road("east", 200, 0);
    var north = road("north", 0, 200);
    var slant = road("diagonal", 200, 200);
    // The original diagonal search took 24,769,409 polls at radius 12 alone.
    var samples =
        List.of(
            new Sample(4, 173, 430, 100_000, 225_000),
            new Sample(8, 265, 802, 100_000, 500_000),
            new Sample(12, 457, 1254, 105_000, 1_050_000),
            new Sample(16, 653, 1780, 115_000, 1_850_000),
            new Sample(32, 1757, 4744, 165_000, 12_000_000));
    for (var sample : samples) {
      check(east, north, sample.radius, sample.northColumns, sample.northLimit);
      check(east, slant, sample.radius, sample.slantColumns, sample.slantLimit);
    }
  }

  /// Stop a regression at its work budget even if the old search would eventually finish.
  private static void check(RoadDeck east, RoadDeck other, int radius, int columns, int budget) {
    var polls = new AtomicLong();
    var outline =
        JunctionOutline.lay(
            new Name("crossing"),
            CENTER,
            List.of(east.name(), other.name()),
            radius,
            List.of(east, other),
            SITE,
            4,
            () -> polls.incrementAndGet() > budget);
    String caseName = other.name().text() + " at radius " + radius;
    assertEquals(columns, outline.columns().size(), caseName);
    assertTrue(polls.get() <= budget, caseName + " used " + polls + " polls");
  }

  @Test
  void distantArmsDoNotExpandTheCacheWithTheSizeOfTheSite() {
    var cells = new LinkedHashSet<Position>();
    for (int i = 0; i < 20; i++) {
      int x = 1000 * i;
      for (int j = -12; j <= 12; j++) {
        cells.add(new Position(x + j, 64, 0));
        cells.add(new Position(x, 64, j));
      }
    }
    var polls = new AtomicLong();
    var disk = new JunctionCornerDisk(cells, 4, polls::incrementAndGet);
    var first = new Position(2, 64, 2);
    polls.set(0);
    assertFalse(disk.adds(first));
    long cold = polls.getAndSet(0);
    assertFalse(disk.adds(first));
    assertTrue(polls.get() < cold);
    for (int i = 1; i < 20; i++) {
      assertFalse(disk.adds(new Position(1000 * i + 2, 64, 2)));
    }
    polls.set(0);
    assertFalse(disk.adds(first));
    assertEquals(cold, polls.get());
  }

  @Test
  void cancellationInterruptsBothConstructionAndReuse() {
    var cells = new LinkedHashSet<Position>();
    for (int i = -30; i <= 30; i++) {
      cells.add(new Position(i, 64, i));
      cells.add(new Position(i, 64, 0));
    }
    var polls = new AtomicLong();
    var stop = new AtomicLong(Long.MAX_VALUE);
    var limit =
        new JunctionLimit(
            new Name("crossing"), CENTER, () -> polls.incrementAndGet() == stop.get());
    var disk = new JunctionCornerDisk(cells, 8, limit::poll);
    var point = new Position(7, 64, 2);
    polls.set(0);
    boolean added = disk.adds(point);
    long cold = polls.getAndSet(0);
    assertEquals(added, disk.adds(point));
    long warm = polls.getAndSet(0);
    assertTrue(cold > 2 * warm);
    stop.set(warm);
    assertThrows(Refusal.class, () -> disk.adds(point));
    assertEquals(warm, polls.get());

    stop.set(Long.MAX_VALUE);
    var interrupted = new JunctionCornerDisk(cells, 8, limit::poll);
    polls.set(0);
    stop.set(cold / 2);
    assertThrows(Refusal.class, () -> interrupted.adds(point));
    assertEquals(cold / 2, polls.get());
    stop.set(Long.MAX_VALUE);
    assertEquals(added, interrupted.adds(point));
  }
}
