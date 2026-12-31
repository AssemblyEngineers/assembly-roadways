package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import earthworks.authoring.Formation;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.BiFunction;
import java.util.zip.CRC32;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.SnapshotWorld;
import org.assemblyengine.authoring.api.StoreFile;
import org.assemblyengine.authoring.api.StoreName;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.ElementKind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.Setting;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Form;
import org.assemblyengine.extension.api.lowering.Lowerer;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.lowering.Part;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import roadways.Engine;
import roadways.JunctionDetail;
import roadways.RoadDetail;
import roadways.RoadForms;
import roadways.authoring.RoadHistory.Survey;
import urban_infrastructure.HostSlots;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedCell;
import urban_infrastructure.StructureRoles;
import urban_infrastructure.authoring.SolvedWriter;

/// Accepted fixtures through Earthworks' public history and the private store protocol.
final class RoadHistoryTest {
  private static final BlockState DIRT = new BlockState("minecraft:dirt", Map.of());
  private static final BlockState STONE = new BlockState("minecraft:stone", Map.of());
  private static final BlockState AIR = new BlockState("minecraft:air", Map.of());
  private static final Position FIRST = new Position(0, 0, 0);
  private static final Position SECOND = new Position(1, 0, 0);
  private static final Position SHARED = new Position(-1, 0, 0);
  private static final Name MEETING = new Name("meeting");
  private static final Name WEST = new Name("west");
  private static final Survey DRY = new Survey(0, false);
  private static final List<Position> CELLS =
      List.of(
          new Position(0, 0, -1),
          FIRST,
          new Position(0, 0, 1),
          new Position(1, 0, -1),
          SECOND,
          new Position(1, 0, 1));

  private final Map<String, ByteBuffer> files = new HashMap<>();
  private final Map<Position, BlockState> capture = new HashMap<>();
  private final Set<Position> observed = new TreeSet<>(GroundWire.ORDER);
  private Set<Position> missing = Set.of();
  private Box bounds = new Box(new Position(0, -1, -1), new Position(6, 1, 1));
  private Name road = new Name("lane");
  private List<Name> peers = List.of();
  private List<Name> junctions = List.of();
  private boolean junction;
  private boolean withdrawnJunction;
  private byte namedType = 2;
  private byte ownType = 4;
  private byte peerDigest = 1;

  @Test
  void checksTheCompletedPlantReturnAndItsExactGroundRecord() throws Exception {
    var index = fixture("v6/ground", "ground.aer");
    var bytes = fixture("v6/ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    catalog.verify(ground);
    assertEquals(index, catalog.encode(bytes));
    assertEquals(bytes, ground.encode(catalog.anchor));
    var plant = new Position(0, 1, -1);
    var entry = catalog.entries.get(plant);
    assertEquals(GroundCatalog.RETURNED_PLANT, entry.holding());
    assertFalse(entry.claimed());
    assertEquals(new BlockState("minecraft:grass", Map.of()), ground.original(plant));
    assertEquals(new GroundFile.Write(AIR, AIR, AIR), ground.write(plant));

    catalog.entries.put(plant, new GroundCatalog.Entry(WEST, null, AIR, entry.holding()));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
    catalog.entries.put(plant, entry);
    catalog.observed.put(plant, road);
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
    catalog.observed.clear();
    catalog.entries.put(FIRST, new GroundCatalog.Entry(road, null, STONE, entry.holding()));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));

    index.put(1417, (byte) GroundCatalog.DORMANT);
    repairChecksum(index);
    assertThrows(IllegalArgumentException.class, () -> GroundCatalog.read(index, bytes));
  }

  @Test
  void aRimTransferNeedsTheKeepersExactPendingPlacementAndNoOtherPendingWriter() {
    var catalog = new GroundCatalog();
    var successor = new Name("successor");
    var member =
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], false, List.of(FIRST), null);
    catalog.members.put(WEST.text(), member);
    catalog.members.put(successor.text(), member);
    var transfer = new GroundCatalog.Transfer(WEST, successor, member.detail(), STONE);
    var adopted = new GroundCatalog.Entry(WEST, successor, STONE, 0, transfer);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(WEST, WEST, STONE, 0));
    catalog.change(successor, FIRST, adopted, AIR);
    assertTrue(catalog.hasPending(FIRST));
    assertTrue(catalog.permitsRimTransfer(FIRST, WEST, STONE));
    assertFalse(catalog.permitsRimTransfer(FIRST, WEST, DIRT));
    assertFalse(catalog.permitsRimTransfer(FIRST, successor, STONE));

    catalog.change(road, FIRST, new GroundCatalog.Entry(WEST, road, STONE, 0), AIR);
    assertFalse(catalog.permitsRimTransfer(FIRST, WEST, STONE));
  }

  @Test
  void aFormerClaimReadsTheSupportAndBothTransferPartiesButNotAnUnrelatedLayer() {
    var catalog = new GroundCatalog();
    var support = new Position(0, -1, 0);
    var upper = new Position(0, 1, 0);
    var unrelated = new Position(0, 8, 0);
    var builder = new Name("builder");
    var successor = new Name("successor");
    var writer = new Name("writer");
    var observer = new Name("observer");
    var transfer = new GroundCatalog.Transfer(builder, successor, new byte[32], STONE);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(road, road, AIR, 0));
    catalog.entries.put(support, new GroundCatalog.Entry(WEST, writer, STONE, 0, transfer));
    catalog.entries.put(upper, new GroundCatalog.Entry(WEST, writer, AIR, 0));
    catalog.entries.put(unrelated, new GroundCatalog.Entry(new Name("remote"), null, AIR, 1));
    catalog.observed.put(upper, observer);
    var named = new TreeSet<String>();
    var problem =
        view(
            Problem.class,
            (method, args) ->
                switch (method) {
                  case "element" -> element();
                  case "bounds" -> bounds;
                  case "peersNear", "peers" -> List.of();
                  case "peer" -> {
                    if (args[0].equals(new Name("road"))) {
                      named.add(((Name) args[1]).text());
                    }
                    yield Optional.empty();
                  }
                  default -> throw new AssertionError(method);
                });

    RoadHistory.Participants.read(problem, false, catalog, null, null);
    assertEquals(Set.of(support, FIRST, upper), catalog.formerCells(road));
    assertEquals(Set.of("west", "writer", "builder", "successor", "observer"), named);
  }

  @Test
  void checksExactFittingEvidenceAgainstItsMemberAndHistory() throws Exception {
    var index = fixture("v5/junction-ground", "ground.aer");
    var history = fixture("v5/junction-ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, history);
    var ground = GroundFile.read(history, catalog.anchor);
    catalog.verify(ground);
    assertEquals(index, catalog.encode(history));
    assertEquals(history, ground.encode(catalog.anchor));
    var prior = catalog.previousJunction(MEETING);
    assertEquals(new Name("signal"), prior.part(new Position(2, 7, 0)).name());
    assertNull(prior.part(new Position(2, 1, 0)));
    assertNull(prior.part(new Position(2, 0, 0)));

    for (int at : List.of(7236, 7241, 7248, 7252)) {
      var damaged = fixture("v5/junction-ground", "ground.aer");
      damaged.put(at, (byte) (damaged.get(at) ^ 1));
      var crc = new CRC32();
      crc.update(damaged.array(), 0, damaged.limit() - 4);
      damaged.putInt(damaged.limit() - 4, (int) crc.getValue());
      assertThrows(IllegalArgumentException.class, () -> GroundCatalog.read(damaged, history));
    }
  }

  @Test
  void aWalkSeamBesideAJunctionIsNotAGradeStepInPeerEvidence() {
    bounds = new Box(new Position(-10, -1, -10), new Position(10, 8, 10));
    var walk = RoadMembers.type(RoadMembers.remainder("walk", 2));
    var low =
        RoadDeck.lay(
            RoadMembers.element(
                "low", Map.of("line", List.of(new Position(-4, 0, 0), FIRST), "width", 1L)),
            walk);
    var high =
        RoadDeck.lay(
            RoadMembers.element(
                "high",
                Map.of("line", List.of(new Position(1, 1, 0), new Position(4, 1, 0)), "width", 1L)),
            walk);
    var joined = RoadMeetings.join(null, List.of(low, high), 4);
    var stepped = joined.others().getFirst();
    assertEquals(
        List.of(new Position(0, 1, 0)), stepped.columns().getLast().step().stream().toList());
    var outline =
        JunctionOutline.lay(
            MEETING, new Position(-2, 0, 0), List.of(low.name()), 0, joined.others(), bounds, 4);
    var meetings = new RoadMeetings(null, joined.others(), Map.of(MEETING, outline));
    var history = open();
    var types = List.of(walk);
    var handover = history.meetings(meetings, types, 4);
    var evidence =
        RoadEvidence.meeting(List.of(), List.of(), meetings, history, types, handover, false);
    assertEquals(List.of(), evidence.decks().steps().get(low.name()));
  }

  @Test
  void onlyAVerifiedForeignFittingCanRetireWithItsSupport() throws Exception {
    files.put("ground.aer", fixture("v5/junction-ground", "ground.aer"));
    files.put("ground.aeground", fixture("v5/junction-ground", "ground.aeground"));
    bounds = new Box(new Position(-4, -1, -4), new Position(4, 8, 4));
    junctions = List.of(MEETING);
    withdrawnJunction = true;
    var deck =
        RoadDeck.lay(
            RoadMembers.element(
                "lane",
                Map.of(
                    "line", List.of(new Position(-3, 0, 0), new Position(3, 0, 0)), "width", 3L)),
            RoadMembers.type(RoadMembers.remainder("lane", 0)));
    var handover = open().meetings(new RoadMeetings(deck, List.of()), List.of(type()), 4);
    var head = new Position(2, 7, 0);
    var target = handover.witnesses().get(head).target();
    assertFalse(handover.retiringFitting(head, target));
    assertTrue(handover.verifies(head, MEETING, target));
    assertFalse(handover.retiringFitting(head, STONE));
    assertTrue(handover.retiringFitting(head, target));
    assertFalse(handover.retiringFitting(new Position(2, 1, 0), AIR));
    assertFalse(handover.retiringFitting(new Position(2, 0, 0), STONE));
  }

  @Test
  void cancelWhileInspectingAnActivePeersFittingRequests() throws Exception {
    files.put("ground.aer", fixture("v5/junction-ground", "ground.aer"));
    files.put("ground.aeground", fixture("v5/junction-ground", "ground.aeground"));
    bounds = new Box(new Position(-4, -1, -4), new Position(4, 8, 4));
    junctions = List.of(MEETING);
    var deck =
        RoadDeck.lay(
            RoadMembers.element(
                "lane",
                Map.of(
                    "line", List.of(new Position(-3, 0, 0), new Position(3, 0, 0)), "width", 3L)),
            RoadMembers.type(
                RoadMembers.strip("left", 1, 1),
                RoadMembers.remainder("lane", 0),
                RoadMembers.strip("right", 1, 1)));
    var style =
        new JunctionStyle(
            List.of(), List.of(new JunctionStyle.Fitting(new Name("signal"), 1, 0)), 0);
    var outline =
        JunctionOutline.lay(
            MEETING, FIRST, List.of(deck.name()), 0, List.of(deck), bounds, 4, style, () -> false);
    var meetings = new RoadMeetings(deck, List.of(), Map.of(MEETING, outline));
    var history = open();
    var refusal =
        assertThrows(
            RoadDeck.Refusal.class,
            () -> history.meetings(meetings, List.of(type()), 4, Set.of(), () -> true));
    assertTrue(refusal.getMessage().contains("canceled"));
  }

  @Test
  void onlyJunctionReviewSeesPriorLayersAtTheSidesAndNeverTheDiagonal() throws Exception {
    load();
    var lane = road;
    var deck =
        RoadDeck.lay(
            RoadMembers.element(
                "lane",
                Map.of(
                    "line", List.of(new Position(-4, 0, 0), new Position(3, 0, 0)), "width", 1L)),
            RoadMembers.type(RoadMembers.remainder("lane", 0)));
    bounds = new Box(new Position(-5, -1, -1), new Position(6, 1, 1));
    var outline = JunctionOutline.lay(MEETING, SHARED, List.of(lane), 1, List.of(deck), bounds, 4);
    var meetings = new RoadMeetings(null, List.of(deck), Map.of(MEETING, outline));
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    peers = List.of(lane);
    road = MEETING;
    junction = true;
    var history = open();
    var handover = history.meetings(meetings, List.of(type()), 4);

    assertEquals(Set.of(FIRST), handover.witnesses().keySet());
    var review = handover.reviewWitnesses();
    assertEquals(Set.of(CELLS.get(0), FIRST, CELLS.get(2), SECOND), review.keySet());
    assertEquals(lane, review.get(SECOND).writer());
    assertEquals(STONE, review.get(SECOND).target());
    assertFalse(review.get(SECOND).retired());
    assertFalse(handover.covered(SECOND));
    assertThrows(IllegalArgumentException.class, () -> history.select(List.of(SECOND)));

    junction = false;
    road = new Name("east");
    var other = open().meetings(new RoadMeetings(null, List.of(deck)), List.of(type()), 4);
    assertTrue(other.reviewWitnesses().isEmpty());
  }

  @Test
  void namesTheKeeperAndTheMovingKindOnBothSidesOfAConflict() throws Exception {
    loadJunction();
    var fromJunction =
        assertThrows(IllegalArgumentException.class, () -> open().select(List.of(SHARED)));
    assertTrue(fromJunction.getMessage().contains("recorded by road west. Move junction meeting"));

    junction = false;
    road = new Name("east");
    junctions = List.of(MEETING);
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    var fromRoad =
        assertThrows(IllegalArgumentException.class, () -> open().select(List.of(FIRST)));
    assertTrue(
        fromRoad.getMessage().contains("recorded by junction meeting. Move or narrow road east"));
  }

  @Test
  void verifiedReturnToTheOriginalBuilderAllowsDeletionAndARoadOnlyCatalog() throws Exception {
    loadSettledWithdrawal();
    var history = open();
    var handover = westHandover(history);
    assertTrue(handover.verifies(FIRST, WEST, history.captured(FIRST)));
    saveWest(history);
    var catalog = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertNull(catalog.entries.get(FIRST).transfer());
    assertEquals(DIRT, history.firstBlock(FIRST));

    junctions = List.of();
    saveWest(open());
    assertEquals(2, files.get("ground.aer").get(4));
    var roads = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(Set.of("west"), roads.members.keySet());
    assertEquals(DIRT, open().original(FIRST));
  }

  @Test
  void onlyTheStandingTransferredPredecessorCanProveCoverAfterWithdrawal() {
    var transfer = new GroundCatalog.Transfer(WEST, MEETING, new byte[32], STONE);
    var pending = new GroundCatalog.Entry(MEETING, null, AIR, 1, transfer);
    var saved = new GroundFile.Write(AIR, STONE, null);

    assertTrue(pending.pendingCover(WEST, STONE, AIR, saved));
    assertFalse(pending.pendingCover(new Name("east"), STONE, AIR, saved));
    assertFalse(pending.pendingCover(WEST, AIR, AIR, saved));
    assertFalse(pending.pendingCover(WEST, STONE, DIRT, saved));
    assertFalse(pending.pendingCover(WEST, STONE, AIR, new GroundFile.Write(AIR, DIRT, null)));
    assertFalse(pending.pendingCover(WEST, STONE, AIR, new GroundFile.Write(AIR, STONE, AIR)));
    var dormant = new GroundCatalog.Entry(MEETING, null, AIR, GroundCatalog.DORMANT, transfer);
    assertFalse(dormant.pendingCover(WEST, STONE, AIR, saved));
    var wrongKeeper = new GroundCatalog.Entry(road, null, AIR, 1, transfer);
    assertFalse(wrongKeeper.pendingCover(WEST, STONE, AIR, saved));
  }

  @Test
  void wrongBuilderOrStateCannotReleaseTheWithdrawnSuccessor() throws Exception {
    loadSettledWithdrawal();
    var history = open();
    var handover = westHandover(history);
    assertFalse(handover.verifies(FIRST, new Name("east"), STONE));
    assertFalse(handover.verifies(FIRST, WEST, DIRT));
    saveWest(history);
    var catalog = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(MEETING, catalog.entries.get(FIRST).transfer().successor());
    junctions = List.of();
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void keeperOnlyChangePreservesOnlyTheExactObservedBuilder() throws Exception {
    loadSettledWithdrawal();
    var bytes = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    var participants = new RoadHistory.Participants(WEST, false, List.of(), List.of(), List.of());
    var handover =
        new RoadHandover(
            participants,
            catalog,
            ground,
            open(),
            new RoadMeetings(westDeck(), List.of()),
            List.of(type()),
            4,
            Set.of(),
            () -> false,
            null);
    var next = new GroundCatalog.Entry(MEETING, MEETING, STONE, 0);
    handover.preserveBuilder(SECOND, next);
    assertNull(catalog.observed.get(SECOND));
    assertFalse(handover.verifies(SECOND, WEST, DIRT));
    assertFalse(handover.verifies(SECOND, new Name("east"), STONE));
    handover.preserveBuilder(SECOND, next);
    assertNull(catalog.observed.get(SECOND));
    assertTrue(handover.verifies(SECOND, WEST, STONE));
    handover.preserveBuilder(SECOND, next);
    assertEquals(WEST, catalog.observed.get(SECOND));
    handover.preserveBuilder(SECOND, catalog.entries.get(SECOND));
    assertNull(catalog.observed.get(SECOND));
  }

  @Test
  void aChangedUnappliedTargetPreservesTheOriginalBuildersTransfer() throws Exception {
    loadSettledWithdrawal();
    var handover = westHandover(open());
    assertTrue(handover.verifies(FIRST, WEST, STONE));
    var catalog = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    var prior = catalog.entries.get(FIRST);
    var bricks = new BlockState("minecraft:bricks", Map.of());
    var next = new GroundCatalog.Entry(WEST, WEST, bricks, 0, prior.transfer());
    var write = new GroundFile.Write(bricks, STONE, null);
    assertEquals(prior.transfer(), handover.evidence(FIRST, next, write, new byte[32]).transfer());
  }

  /// Use west's complete accepted files after the other cells have settled. The previous unchanged
  /// adoption is the only reference left to the withdrawn junction.
  private void loadSettledWithdrawal() throws IOException {
    load();
    road = WEST;
    junctions = List.of(MEETING);
    withdrawnJunction = true;
    files.put("detail", fixture("v3/ground", "detail"));
    var bytes = fixture("v3/ground", "ground.aeground");
    var accepted = GroundCatalog.read(fixture("v3/ground", "ground.aer"), bytes);
    var catalog = new GroundCatalog();
    catalog.anchor = accepted.anchor;
    catalog.members.put("west", accepted.members.get("west"));
    catalog.members.put(
        "meeting",
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], true, List.of(), List.of(), true));
    catalog.surveys.putAll(accepted.surveys);
    var adopted = RoadFiles.digest(fixture("v1/junction", "solved"));
    var transfer = new GroundCatalog.Transfer(WEST, MEETING, adopted, STONE);
    for (var at : CELLS) {
      var entry = new GroundCatalog.Entry(WEST, WEST, STONE, 0, at.equals(FIRST) ? transfer : null);
      catalog.entries.put(at, entry);
      capture.put(at, STONE);
    }
    files.put("ground.aer", catalog.encode(bytes));
    files.put("ground.aeground", bytes);
  }

  private RoadHandover westHandover(RoadHistory history) {
    var west =
        RoadDeck.lay(
            RoadMembers.element("west", Map.of("line", List.of(FIRST, SECOND), "width", 3L)),
            RoadMembers.type(RoadMembers.remainder("lanes", 0)));
    return history.meetings(new RoadMeetings(west, List.of()), List.of(type()), 4);
  }

  private void saveWest(RoadHistory history) {
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    assertTrue(selected.finish().restorations().isEmpty());
    assertEquals(6, history.claims().size());
    history
        .save(files.get("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));
  }

  @Test
  void validatesAndReproducesTheMixedCatalogAndGround() throws Exception {
    loadJunction();
    var index = files.get("ground.aer");
    var bytes = files.get("ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    catalog.verify(ground);
    assertEquals(files.get("solved"), catalog.anchor);
    assertEquals(index, catalog.encode(bytes));
    assertEquals(bytes, ground.encode(catalog.anchor));
    assertTrue(catalog.members.get("meeting").junction());
    assertEquals(9, catalog.members.get("meeting").stations().size());
    assertEquals(13, catalog.members.get("meeting").footprint().size());
    assertNull(ground.write(new Position(0, 2, -1)));
    assertEquals(WEST, catalog.entries.get(SHARED).keeper());
    assertEquals(MEETING, catalog.entries.get(SHARED).writer());
    assertEquals(DIRT, ground.original(SHARED));
    assertEquals(STONE, ground.write(SHARED).witness());
    assertEquals(1, catalog.entries.get(new Position(3, 0, 0)).holding());
    assertEquals(Optional.of(DRY), open().survey(new Position(1, 1, -1)));
  }

  @Test
  void checksBothJunctionMembersAndTheNamedTypeEvenAfterTheDesignMoves() throws Exception {
    loadJunction();
    var solved = files.remove("solved");
    assertThrows(IllegalArgumentException.class, this::open);
    files.put("solved", solved);
    var formation = files.remove("formation");
    assertThrows(IllegalArgumentException.class, this::open);
    files.put("formation", fixture("v1/junction", "removed.formation"));
    assertThrows(IllegalArgumentException.class, this::open);
    files.put("formation", formation);
    ownType++;
    assertThrows(IllegalArgumentException.class, this::open);
    namedType++;
    assertEquals(Optional.of(DRY), open().survey(SHARED));
    peers = List.of();
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void refusesIncorrectKindAndColumnEvidenceEvenWithValidChecksums() throws Exception {
    loadJunction();
    var bytes = files.get("ground.aeground");
    var index = files.get("ground.aer");
    // Header, anchor blob, ground digest, member count and the token "meeting".
    int kind = 5 + 4 + files.get("solved").remaining() + 32 + 4 + 8;
    index.put(kind, (byte) 2);
    repairChecksum(index);
    assertThrows(IllegalArgumentException.class, () -> GroundCatalog.read(index, bytes));

    // Swap the two tags while keeping one junction in the file. This must fail on the
    // anchor mismatch, even though revision 4 is still the canonical layout.
    int westKind = 2189;
    index.put(kind, (byte) 0);
    index.put(westKind, (byte) 1);
    repairChecksum(index);
    var mismatch = assertThrows(IllegalArgumentException.class, this::open);
    assertTrue(mismatch.getMessage().contains("member mismatch for meeting"));

    loadJunction();
    var unknown = files.get("ground.aer");
    // The station flag follows the three digests, removal flag and thirteen positions.
    unknown.put(kind + 1 + 96 + 1 + 4 + 13 * 12, (byte) 0);
    repairChecksum(unknown);
    var refusal = assertThrows(IllegalArgumentException.class, this::open);
    assertTrue(refusal.getMessage().contains("missing junction columns"));

    loadJunction();
    var catalog = GroundCatalog.read(files.get("ground.aer"), bytes);
    for (var wrong : List.of(new Survey(0, true), new Survey(1, false))) {
      catalog.surveys.put(SHARED, wrong);
      files.put("ground.aer", catalog.encode(bytes));
      assertThrows(IllegalArgumentException.class, this::open);
    }
  }

  @Test
  void aMovedRoadCannotMakeAnOldJunctionSurfaceLookCurrent() throws Exception {
    loadJunction();
    junction = false;
    road = new Name("east");
    junctions = List.of(MEETING);
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    // West has moved. The meeting's own digest and type still match the saved junction.
    peerDigest++;
    var history = open();
    assertTrue(history.surfaces(Set.of(MEETING), List.of()).isEmpty());
    assertEquals(DIRT, history.original(SHARED));
    var east =
        RoadDeck.lay(
            RoadMembers.element("east", Map.of("line", List.of(FIRST, SECOND), "width", 1L)),
            RoadMembers.type(RoadMembers.remainder("lane", 0)));
    var west = westDeck();
    var outline = outline(west);
    var meetings = new RoadMeetings(east, List.of(west), Map.of(MEETING, outline));
    var handover = history.meetings(meetings, List.of(type()), 4);
    assertEquals(MEETING, handover.witnesses().get(FIRST).writer());
    assertEquals(STONE, handover.witnesses().get(FIRST).target());
    junctions = List.of();
    peers = List.of(WEST, MEETING);
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void savesAJunctionWithTheRoadsOriginalAndNoDuplicateClaim() throws Exception {
    loadJunction();
    var history = open();
    var detail = JunctionDetail.read(files.get("solved"));
    var west = westDeck();
    var outline = outline(west);
    var meetings = new RoadMeetings(null, List.of(west), Map.of(MEETING, outline));
    var handover = history.meetings(meetings, List.of(type()), 4);
    assertTrue(handover.verifies(SHARED, WEST, STONE));
    assertFalse(handover.verifies(SHARED, new Name("other"), STONE));
    var placement = detail.cells().stream().filter(cell -> cell.action() == 0).toList();
    var selected = history.select(placement.stream().map(RoadDetail.Cell::at).toList());
    placement.forEach(cell -> selected.write(cell.at(), cell.target()));
    selected.noteRemoval(new Position(0, 2, -1));
    assertEquals(1, selected.finish().restorations().size());
    var claims = history.claims();
    assertEquals(Formation.decode(files.get("formation")).claims(), claims);
    var surveys = new HashMap<Position, Survey>();
    detail.columns().forEach(column -> surveys.put(column.at(), DRY));
    for (var file : history.save(files.get("solved"), surveys)) {
      assertEquals(files.get(file.name().path()), file.data());
    }
  }

  private static RoadDeck westDeck() {
    return RoadDeck.lay(
        RoadMembers.element(
            "west",
            Map.of("line", List.of(new Position(-2, 0, 0), new Position(2, 0, 0)), "width", 3L)),
        RoadMembers.type(RoadMembers.remainder("road", 0)));
  }

  private static JunctionOutline outline(RoadDeck west) {
    return JunctionOutline.lay(
        MEETING,
        FIRST,
        List.of(WEST),
        0,
        List.of(west),
        new Box(new Position(-4, -1, -4), new Position(4, 2, 4)),
        4);
  }

  @Test
  void aJunctionSurveysTheRoadEdgeBeforeFillAndAnUntouchedCornerFromCapture() throws Exception {
    var underEdge = new Position(0, -1, -1);
    var corner = new Position(2, -1, -1);
    capture.put(underEdge, AIR);
    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    selected.finish();
    history.claims();
    history
        .save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));

    // The fitted earthwork has since filled the air under the edge. Its own pin is outside
    // the road's tracked writes, and this edge lies outside the road's station list.
    CELLS.forEach(at -> capture.put(at, STONE));
    capture.put(underEdge, DIRT);
    peers = List.of(road);
    road = MEETING;
    assertEquals(DIRT, open().original(underEdge));
    junction = true;
    var meeting = open();
    assertTrue(meeting.survey(underEdge).isEmpty());
    assertEquals(AIR, meeting.original(underEdge));
    assertEquals(DIRT, meeting.original(corner));
  }

  @Test
  void distinguishesClearedAndPavedCellsWithTheSameOriginal() {
    var history = open();
    var selected = history.select(List.of(FIRST, SECOND));
    selected.write(FIRST, AIR);
    selected.write(SECOND, STONE);
    selected.finish();

    var claims = history.claims();
    assertEquals(2, claims.size());
    assertTrue(claims.getFirst().cleared());
    assertFalse(claims.getLast().cleared());
    for (var claim : claims) {
      assertEquals(Formation.Holding.HELD, claim.holding());
      assertEquals(DIRT, claim.original());
    }
    var formation = RoadFormation.write(List.of(), claims, 4);
    assertEquals(4, formation.get(4));
    assertEquals(claims, Formation.decode(formation).claims());
    assertEquals(3, RoadFormation.write(List.of(), List.of(claims.getLast()), 4).get(4));

    var paved = new Formation.Claim(0, 0, 0, 0, DIRT, Formation.Holding.HELD);
    var cleared =
        new Formation.Claim(1, 0, 0, 0, DIRT, Formation.Holding.HELD, false, false, false, true);
    var wrongClear = new Formation.Decoded(List.of(), List.of(), List.of(paved, claims.getLast()));
    var wrongPaving =
        new Formation.Decoded(List.of(), List.of(), List.of(claims.getFirst(), cleared));
    assertThrows(LoweringRefusal.class, () -> history.verifyClaims(wrongClear));
    assertThrows(LoweringRefusal.class, () -> history.verifyClaims(wrongPaving));
  }

  @Test
  void rejectsBothWrongFlagsOnSavedWrites() throws Exception {
    load();
    var detail = RoadDetail.read(files.get("detail"));
    var formation = Formation.decode(files.get("formation"));
    var first = formation.claims().getFirst();
    var cleared =
        new Formation.Claim(
            first.x(),
            first.z(),
            first.fromY(),
            first.toY(),
            first.original(),
            Formation.Holding.HELD,
            false,
            false,
            false,
            true);
    var claims = new ArrayList<>(formation.claims());
    claims.set(0, cleared);
    var wrong = new Formation.Decoded(formation.rows(), List.of(), claims);
    assertThrows(
        LoweringRefusal.class,
        () -> RoadFiles.verifyFormation(formation.rows(), detail.claims(), detail.cells(), wrong));

    var clear = new Position(0, 1, 0);
    var writes = Map.of(clear, new RoadWriter.Write(1, "clear", DIRT, AIR));
    var paved = new Formation.Claim(0, 0, 1, 1, DIRT, Formation.Holding.HELD);
    var bytes = pavedRoad(writes, List.of(paved));
    var saved = RoadDetail.read(bytes);
    assertThrows(
        LoweringRefusal.class,
        () -> RoadFiles.verify(saved, files.get("solved"), files.get("formation")));
    assertThrows(
        LoweringRefusal.class,
        () -> RoadFiles.verifyHistory(saved, files.get("solved"), files.get("formation")));
    var revisionTen = RoadDetail.read(earlierDetail(bytes, 10));
    assertThrows(
        LoweringRefusal.class,
        () -> RoadFiles.verifyHistory(revisionTen, files.get("solved"), files.get("formation")));
    var revisionNine = RoadDetail.read(earlierDetail(bytes, 9));
    RoadFiles.verifyHistory(revisionNine, files.get("solved"), files.get("formation"));
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void reproducesBothStoresAndReopensThem(boolean checked) throws IOException, LoweringRefusal {
    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    assertTrue(selected.finish().restorations().isEmpty());
    assertEquals(6, history.claims().size());
    var bytes = fixture("detail");
    var stations = Map.of(FIRST, DRY, SECOND, DRY);
    var saved =
        checked
            ? history.save(new RoadWriter.Detail(bytes).withConnections(Set.of()), stations)
            : history.save(bytes, stations);
    assertEquals(2, saved.size());
    for (StoreFile file : saved) {
      var expected =
          file.name().path().equals("ground.aer")
              ? fixture("v2/ground", "ground.aer")
              : fixture(file.name().path());
      assertEquals(expected, file.data());
    }

    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    var built = open();
    assertEquals(Optional.of(DRY), built.survey(new Position(0, 1, 0)));
    for (var at : CELLS) {
      assertEquals(DIRT.block(), built.full().originalBlock(at));
    }
    var moved = built.select(List.of());
    assertEquals(6, moved.finish().restorations().size());
    for (var claim : built.claims()) {
      assertEquals(Formation.Holding.GIVING_BACK, claim.holding());
      assertEquals(DIRT, claim.original());
    }
  }

  @Test
  void reusesOnlyTheDetailCheckedForTheFinishedConnections() throws Exception {
    var expected = fixture("v3/road", "detail");
    // Replace the count and two indices with the provisional empty list.
    var bytes = ByteBuffer.allocate(expected.limit() - 2 * Integer.BYTES);
    bytes.put(expected.duplicate().limit(expected.limit() - 4 * Integer.BYTES));
    bytes.putInt(0).rewind();
    repairChecksum(bytes);
    var provisional = new RoadWriter.Detail(bytes);
    assertSame(provisional, provisional.withConnections(Set.of()));
    assertThrows(LoweringRefusal.class, () -> provisional.withConnections(Set.of(FIRST)));

    var walks = Set.of(CELLS.get(0), CELLS.get(3));
    var finished = provisional.withConnections(walks);
    assertEquals(expected, finished.bytes());
    assertEquals(
        List.of(CELLS.get(0), CELLS.get(3)),
        finished.accepted().columns().stream()
            .filter(RoadDetail.Column::connectedWalk)
            .map(RoadDetail.Column::at)
            .toList());
    var original = provisional.accepted().columns();
    assertTrue(original.stream().noneMatch(RoadDetail.Column::connectedWalk));
  }

  @Test
  void validatesBothMembersOfAnUnchangedHandover() throws Exception {
    var index = fixture("v3/ground", "ground.aer");
    var bytes = fixture("v3/ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    catalog.verify(ground);
    assertEquals(index, catalog.encode(bytes));
    assertEquals(fixture("v3/ground", "detail"), catalog.anchor);
    var lane = fixture("detail");
    catalog.verifyDetail(SavedParticipant.of(RoadDetail.read(lane)), lane, ground);
    var west = new Name("west");
    for (var at : CELLS) {
      var entry = catalog.entries.get(at);
      assertEquals(west, entry.keeper());
      assertEquals(west, entry.writer());
      assertEquals(road, entry.transfer().builder());
      assertEquals(west, entry.transfer().successor());
      assertEquals(road, catalog.observed.get(at));
      assertEquals(STONE, entry.transfer().state());
      assertEquals(STONE, ground.write(at).witness());
      assertEquals(DIRT, ground.original(at));
    }
  }

  @Test
  void refusesAReorderedSupersessionAndAChangedOriginalWithARepairedChecksum() throws Exception {
    var bytes = fixture("v3/ground", "ground.aeground");
    var index = fixture("v3/ground", "ground.aer");
    // The first supersession starts at 1306. Its signed z is -1, followed by z = 0.
    index.putInt(1310, 0);
    repairChecksum(index);
    assertThrows(IllegalArgumentException.class, () -> GroundCatalog.read(index, bytes));

    var changed = fixture("v3/ground", "ground.aer");
    // The first superseded original is minecraft:dirt. Change the last letter of dirt.
    changed.put(1364, (byte) 'x');
    repairChecksum(changed);
    var catalog = GroundCatalog.read(changed, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
  }

  /// These fixtures have no connected walks. Drop the empty list for the historical layout.
  private static ByteBuffer earlierDetail(ByteBuffer current, int revision) {
    var earlier = ByteBuffer.wrap(current.array().clone());
    if (revision <= 10) {
      earlier.limit(earlier.limit() - 4);
      earlier.put(4, (byte) 2);
    }
    earlier.putInt(5, revision);
    repairChecksum(earlier);
    return earlier;
  }

  private static void repairChecksum(ByteBuffer bytes) {
    var crc = new CRC32();
    crc.update(bytes.duplicate().limit(bytes.limit() - 4));
    bytes.putInt(bytes.limit() - 4, (int) crc.getValue());
  }

  @Test
  void refusesAnAdoptionWithABrokenDigestOrState() throws Exception {
    var index = fixture("v3/ground", "ground.aer");
    var bytes = fixture("v3/ground", "ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var ground = GroundFile.read(bytes, catalog.anchor);
    var entry = catalog.entries.get(FIRST);
    var west = new Name("west");
    var wrongDigest = new GroundCatalog.Transfer(road, west, new byte[32], STONE);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(west, west, STONE, 0, wrongDigest));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));

    var wrongState = new GroundCatalog.Transfer(road, west, RoadFiles.digest(catalog.anchor), AIR);
    catalog.entries.put(FIRST, new GroundCatalog.Entry(west, west, STONE, 0, wrongState));
    assertThrows(IllegalArgumentException.class, () -> catalog.verify(ground));
  }

  @Test
  void upgradesACatalogWithoutInventingStationsForLegacyMembers() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var legacy = GroundCatalog.read(files.get("ground.aer"), ground);
    assertNull(legacy.members.get("lane").stations());
    files.put("ground.aer", legacy.encode(ground));
    var upgraded = GroundCatalog.read(files.get("ground.aer"), ground);
    assertNull(upgraded.members.get("lane").stations());
    assertEquals(legacy.surveys, upgraded.surveys);

    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    selected.finish();
    history.claims();
    history
        .save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));
    assertEquals(fixture("v2/ground", "ground.aer"), files.get("ground.aer"));
    assertEquals(Optional.of(DRY), open().survey(FIRST));
  }

  @Test
  void refusesMissingOrInconsistentStationEvidence() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(fixture("v2/ground", "ground.aer"), ground);
    var member = catalog.members.get("lane");
    assertEquals(List.of(FIRST, SECOND), member.stations());

    catalog.surveys.remove(FIRST);
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);

    catalog.surveys.put(FIRST, DRY);
    var wrong = new Position(0, 0, 1);
    catalog.surveys.put(wrong, DRY);
    catalog.members.put(
        "lane",
        new GroundCatalog.Member(
            member.detail(),
            member.road(),
            member.type(),
            false,
            CELLS,
            List.of(FIRST, wrong, SECOND)));
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void anUnappliedSolveDoesNotRestoreOrClaimItsOriginalTwice() throws IOException {
    load();
    var history = open();
    var selected = history.select(List.of());
    assertTrue(selected.finish().restorations().isEmpty());
    assertTrue(history.claims().isEmpty());
    assertEquals(DIRT.block(), open().select(CELLS).originalBlock(FIRST));
  }

  /// Encode the three companion payloads with their ordinary input digests and checksums.
  private ByteBuffer writeWithdrawal(
      Map<Position, RoadWriter.Write> writes, List<Formation.Claim> claims) {
    var pins = RoadFormation.write(List.of(), claims, 4);
    var host = SolvedWriter.write(1, RoadForms.inputs(element()), pins, null, List.of());
    var detail =
        RoadWriter.write(
            element(),
            null,
            RoadFiles.settings(0, 6, 8, 4),
            host,
            pins,
            null,
            writes,
            claims,
            Map.of());
    files.put("detail", detail);
    files.put("formation", pins);
    files.put("solved", host);
    return detail;
  }

  @Test
  void opensTheWholeStoreWithoutObservingADisjointMembersCells() throws IOException {
    load();
    peers = List.of(road);
    road = WEST;
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    missing = Set.copyOf(CELLS);

    var history = open();
    assertTrue(observed.isEmpty());
    assertEquals(DIRT.block(), history.full().originalBlock(FIRST));
    assertTrue(observed.isEmpty());
    assertThrows(RoadDeck.Refusal.class, () -> history.original(FIRST));
    assertEquals(Set.of(FIRST), observed);
  }

  @Test
  void stillRequiresTheCellsOfAPendingRestorationAfterWithdrawal() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    observed.clear();
    open();
    assertEquals(Set.copyOf(CELLS), observed);
    missing = Set.of(SECOND);
    var stopped = assertThrows(earthworks.authoring.Refusal.class, this::open);
    assertTrue(stopped.getMessage().contains("missing captured state"));
    assertTrue(observed.contains(SECOND));
  }

  @Test
  void onlyTheOutstandingTransferStillNeedsTheWithdrawnSuccessorsCapture() throws Exception {
    loadSettledWithdrawal();
    var bytes = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), bytes);
    road = MEETING;
    peers = List.of(WEST);
    junctions = List.of();
    var detail = writeWithdrawal(Map.of(), List.of());
    var removed = SavedParticipant.of(RoadDetail.read(detail));
    catalog.replace(detail, removed, digest(ownType).array(), Map.of());
    var ground = GroundFile.read(bytes, fixture("v3/ground", "detail"));
    bytes = ground.encode(detail);
    files.put("ground.aer", catalog.encode(bytes));
    files.put("ground.aeground", bytes);
    open();
    assertEquals(Set.of(FIRST), observed);
    missing = Set.of(FIRST);
    assertThrows(RoadDeck.Refusal.class, this::open);
  }

  @Test
  void refusesAMovedRestorationEvenWithARepairedChecksum() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    var detail = files.get("detail");
    var lowerer = roadLowerer();
    var removed = element(true);
    var accepted = RoadDetail.read(detail);
    var forms = lowerer.lower(removed);
    assertEquals(RoadForms.forms(accepted), forms);
    assertEquals(CELLS.size(), forms.size());
    assertEquals(CELLS.getFirst(), accepted.claims().getFirst().at());

    // The first restore follows the lane header, four empty geometry lists and the cell count.
    // Move its z from -1 to -2, keeping the cell order and all six claims intact.
    int firstRestoreZ = 261;
    assertEquals(-1, detail.getInt(firstRestoreZ));
    for (int revision = 1; revision < RoadDetail.REVISION; revision++) {
      var earlier = earlierDetail(detail, revision);
      assertEquals(forms, RoadForms.forms(RoadDetail.read(earlier)));
      earlier.putInt(firstRestoreZ, -2);
      repairChecksum(earlier);
      assertThrows(LoweringRefusal.class, () -> RoadDetail.read(earlier));
    }

    detail.putInt(firstRestoreZ, -2);
    repairChecksum(detail);
    assertAll(
        () -> assertThrows(LoweringRefusal.class, () -> RoadDetail.read(detail)),
        () -> assertThrows(LoweringRefusal.class, () -> lowerer.lower(removed)));
  }

  /// Use the registered lowerer with the same detail, host and formation as the reader.
  private static Lowerer roadLowerer() {
    var kinds = new HashMap<Name, ElementKind>();
    new Engine()
        .register(
            view(
                Registry.class,
                (method, args) -> {
                  if (method.equals("elementKind")) {
                    var kind = (ElementKind) args[0];
                    kinds.put(kind.name(), kind);
                  }
                  return null;
                }));
    return kinds.get(new Name("road")).lowerer();
  }

  @Test
  void rejectsRestorationsWithMissingOrInconsistentEvidence() {
    var original = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    var changed = new BlockState("minecraft:grass_block", Map.of("snowy", "true"));
    var returning = new Formation.Claim(0, 0, 0, 0, original, Formation.Holding.GIVING_BACK);
    var owed = new Formation.Claim(0, 0, 0, 0, original, Formation.Holding.OWED);
    var restore = new RoadWriter.Write(2, "restore", STONE, original);
    var wrong = new RoadWriter.Write(2, "restore", STONE, changed);
    var air = new RoadWriter.Write(2, "restore", STONE, AIR);
    var invalidAir = new BlockState("minecraft:air", Map.of("snowy", "false"));

    rejectWithdrawal(Map.of(FIRST, restore), List.of());
    rejectWithdrawal(Map.of(new Position(0, 1, 0), restore), List.of(returning));
    rejectWithdrawal(Map.of(FIRST, wrong), List.of(returning));
    rejectWithdrawal(Map.of(FIRST, air), List.of(returning));
    rejectWithdrawal(Map.of(FIRST, restore), List.of(owed));
    rejectWithdrawal(
        Map.of(FIRST, new RoadWriter.Write(2, "restore", STONE, invalidAir)), List.of(owed));
  }

  private void rejectWithdrawal(
      Map<Position, RoadWriter.Write> writes, List<Formation.Claim> claims) {
    var detail = writeWithdrawal(writes, claims);
    assertThrows(LoweringRefusal.class, () -> RoadDetail.read(detail));
  }

  @Test
  void lowersOwedAirAndVegetationClearsWhileOtherClaimsWait() throws LoweringRefusal {
    var leaf = new BlockState("minecraft:oak_leaves", Map.of("distance", "7"));
    var claims =
        List.of(
            new Formation.Claim(0, 0, 0, 0, leaf, Formation.Holding.OWED),
            new Formation.Claim(0, 0, 1, 1, leaf, Formation.Holding.OWED),
            new Formation.Claim(1, 0, 0, 0, DIRT, Formation.Holding.GIVING_BACK));
    var writes = new TreeMap<Position, RoadWriter.Write>(GroundWire.ORDER);
    writes.put(FIRST, new RoadWriter.Write(2, "restore", STONE, AIR));
    writes.put(new Position(1, 1, 0), new RoadWriter.Write(1, "clear", leaf, AIR));
    var detail = RoadDetail.read(writeWithdrawal(writes, claims));
    RoadFiles.verify(detail, files.get("solved"), files.get("formation"));
    assertEquals(3, detail.claims().size());
    var forms = roadLowerer().lower(element(true));
    assertEquals(RoadForms.forms(detail), forms);
    assertEquals(2, forms.size());
    assertEquals(List.of("minecraft:stone"), ((Form.Removal) forms.getFirst()).blocks());
    assertEquals(List.of("minecraft:oak_leaves"), ((Form.Removal) forms.getLast()).blocks());
  }

  @Test
  void aHandoverCanPlaceWithoutOwningTheClaim() throws Exception {
    load();
    var claims =
        Formation.decode(files.get("formation")).claims().stream()
            .filter(claim -> claim.x() != 0 || claim.z() != 0)
            .toList();
    var detail = RoadDetail.read(pavedRoad(Map.of(), claims));
    RoadFiles.verify(detail, files.get("solved"), files.get("formation"));
    assertEquals(5, detail.claims().size());
    assertEquals(6, RoadForms.forms(detail).size());
    assertTrue(detail.claims().stream().noneMatch(claim -> claim.at().equals(FIRST)));
    assertEquals(FIRST, detail.cells().get(1).at());
    assertEquals(0, detail.cells().get(1).action());
  }

  /// Bind a standing deck to its own claims and any additional guarded clears.
  private ByteBuffer pavedRoad(Map<Position, RoadWriter.Write> extra, List<Formation.Claim> claims)
      throws Exception {
    var lane = RoadDetail.read(files.get("detail"));
    var deck =
        RoadDeck.lay(
            RoadMembers.element("lane", Map.of("line", List.of(FIRST, SECOND), "width", 3L)),
            RoadMembers.type(RoadMembers.strip("curb", 1, 1), RoadMembers.remainder("lanes", 0)));
    var writes = new TreeMap<Position, RoadWriter.Write>(GroundWire.ORDER);
    for (var cell : lane.cells()) {
      var predecessor = cell.at().equals(FIRST) ? STONE : cell.predecessor();
      writes.put(cell.at(), new RoadWriter.Write(0, cell.role(), predecessor, cell.target()));
    }
    writes.putAll(extra);
    var pins = RoadFormation.write(deck.ownedColumns(), claims, 4);
    var inputs = RoadForms.inputs(element());
    var host =
        Solved.read(
            fixture("v5/road", "solved"), StructureRoles.ALL, inputs, files.get("formation"));
    var cells = new ArrayList<>(host.cells());
    extra.forEach((at, write) -> cells.add(new SolvedCell(at, write.predecessor(), null)));
    cells.sort((a, b) -> GroundWire.ORDER.compare(a.at(), b.at()));
    var solved = SolvedWriter.write(1, inputs, pins, host.line(), cells);
    var ground = open().peerGround();
    var job = view(Job.class, (method, args) -> method.equals("cancelled") ? false : null);
    ground.survey(deck, job);
    files.put("solved", solved);
    files.put("formation", pins);
    return RoadWriter.write(
        element(),
        deck,
        RoadFiles.settings(0, 6, 8, 4),
        solved,
        pins,
        ground,
        writes,
        claims,
        Map.of(new Name("curb"), List.of()));
  }

  @Test
  void pendingRestorationsSurviveUntilTheCaptureShowsTheRestoredGround() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    assertTrue(open().survey(FIRST).isEmpty());
    var pending = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(6, pending.entries.size());
    assertEquals(1, pending.entries.get(FIRST).holding());
    assertEquals(6, open().select(List.of()).finish().restorations().size());

    capture.clear();
    withdraw();
    var released = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertTrue(released.entries.isEmpty());
    assertTrue(open().select(List.of()).finish().restorations().isEmpty());
  }

  @Test
  void aSlantedBridgeColumnCanMeetTheCliffBeforeTheCenterDoes() {
    bounds = new Box(new Position(-4, -1, -4), new Position(24, 13, 94));
    var from = new Position(0, 1, 0);
    var to = new Position(20, 1, 90);
    var blocked = new Position(13, 1, 66);
    for (int x = 0; x <= 20; x++) {
      for (int z = 66; z <= 90; z++) {
        capture.put(new Position(x, 12, z), STONE);
      }
    }

    var type = RoadMembers.type(RoadMembers.remainder("lane", 0));
    var job = view(Job.class, (method, args) -> method.equals("cancelled") ? false : null);
    for (var line : List.of(List.of(from, to), List.of(to, from))) {
      var road = RoadMembers.element("lane", Map.of("line", line, "width", 7L));
      var deck = RoadDeck.lay(road, type);
      var ground = new RoadGround(problem(type), open(), 0, 8);
      ground.survey(deck, job);

      assertEquals(1, ground.bases(deck).hanging().get(blocked));
      assertTrue(ground.slantedCliff(deck, blocked));
      assertFalse(ground.slantedCliff(deck, new Position(14, 1, 65)));
    }

    var straight = List.of(new Position(13, 1, 0), new Position(13, 1, 90));
    var road = RoadMembers.element("lane", Map.of("line", straight, "width", 7L));
    var deck = RoadDeck.lay(road, type);
    var ground = new RoadGround(problem(type), open(), 0, 8);
    ground.survey(deck, job);
    assertEquals(3, ground.bases(deck).hanging().get(blocked));
    assertFalse(ground.slantedCliff(deck, blocked));
  }

  @Test
  void onlyTheBoundHostDistinguishesARailingAboveARaisedSidewalk() throws Exception {
    // Keep the two-station lane's sweep and turn its outer strip into a raised sidewalk.
    var line = HostSlots.read(fixture("v5/road", "solved")).line();
    var strip = line.slots().getFirst().name();
    var sidewalk = new Name("sidewalk");
    var railing = new Name("lattice");
    var walk =
        RoadMembers.strip(
            Map.of("name", strip, "use", 2, "width", 1L, "up", 1L, "paint", sidewalk));
    var type =
        RoadMembers.type(
            Map.of("strips", List.of(walk, RoadMembers.remainder("lanes", 0)), "railing", railing));
    var deck =
        RoadDeck.lay(
            RoadMembers.element("lane", Map.of("line", List.of(FIRST, SECOND), "width", 3L)), type);
    bounds = new Box(new Position(0, -1, -1), new Position(1, 3, 1));
    capture.put(FIRST, AIR);
    capture.put(SECOND, AIR);
    var problem = problem(type);
    var ground = new RoadGround(problem, RoadHistory.open(problem, type, List.of()), 0, 8);
    ground.survey(
        deck, view(Job.class, (method, args) -> method.equals("cancelled") ? false : null));

    var cells = new ArrayList<SolvedCell>();
    for (var column : deck.columns()) {
      var at = column.at();
      if (column.strip().use() == RoadDeck.Use.WALK) {
        var edge = Part.of(StructureRoles.EDGE, column.strip().paint().text(), STONE);
        cells.add(new SolvedCell(at, null, edge));
        cells.add(new SolvedCell(new Position(at.x(), 1, at.z()), null, edge));
        cells.add(
            new SolvedCell(
                new Position(at.x(), 2, at.z()),
                null,
                Part.of(StructureRoles.BODY, type.name(new Name("railing")).text(), STONE)));
      } else {
        cells.add(new SolvedCell(at, null, Part.of(StructureRoles.SURFACE, "paving", STONE)));
      }
    }
    var writes = new TreeMap<Position, RoadWriter.Write>(GroundWire.ORDER);
    for (var cell : cells) {
      var part = cell.part();
      writes.put(cell.at(), new RoadWriter.Write(0, part.tag(), AIR, part.content()));
    }
    var formation = RoadFormation.write(List.of(), List.of(), 4);
    var inputs = RoadForms.inputs(element());
    var solved = SolvedWriter.write(1, inputs, formation, line, cells);
    var detail =
        RoadDetail.read(
            RoadWriter.write(
                element(),
                deck,
                RoadFiles.settings(0, 0, 8, 4),
                solved,
                formation,
                ground,
                writes,
                List.of(),
                Map.of(strip, List.of())));
    RoadFiles.verify(detail, solved, formation);
    var host = Solved.read(solved, StructureRoles.ALL, inputs, formation);
    var fixtureForms = RoadForms.forms(detail);
    var boundForms = RoadForms.forms(detail, host);
    var raised = new Position(0, 1, -1);
    var rail = new Position(0, 2, -1);
    var over = List.of(AIR.block());
    var edge = Part.of(RoadForms.role(1), sidewalk.text(), STONE);
    var raisedForm = new Form.GuardedSolid(new Box(raised, raised), edge, over);
    assertEquals(SpatialClass.EDGE, edge.role().spatialClass());
    assertEquals(raisedForm, boundForms.get(1));
    assertEquals(raisedForm, fixtureForms.get(1));
    assertEquals(SpatialClass.BODY, host.cells().get(2).part().role().spatialClass());
    var body = Part.of(RoadForms.role(3), railing.text(), STONE);
    assertEquals(SpatialClass.BODY, body.role().spatialClass());
    var fixtureEdge = Part.of(RoadForms.role(1), railing.text(), STONE);
    assertEquals(new Form.GuardedSolid(new Box(rail, rail), body, over), boundForms.get(2));
    assertEquals(
        new Form.GuardedSolid(new Box(rail, rail), fixtureEdge, over), fixtureForms.get(2));
  }

  @Test
  void solvesThePlacingParticipantBeforeRepeatingTheKeepersRestoration() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    peers = List.of(road);
    var west = westDeck();
    road = WEST;
    var roadMeetings = new RoadMeetings(west, List.of());
    var fromRoad =
        assertThrows(
            RoadDeck.Refusal.class,
            () -> open().meetings(roadMeetings, List.of(type()), 4, Set.of(FIRST), () -> false));
    assertEquals(
        "lane already proposes a restoration here. Restore the matching files from before "
            + "that proposal, solve road west first, then solve lane again.",
        fromRoad.getMessage());

    road = MEETING;
    junction = true;
    var junctionMeetings = new RoadMeetings(null, List.of(west), Map.of(MEETING, outline(west)));
    var fromJunction =
        assertThrows(
            RoadDeck.Refusal.class,
            () ->
                open().meetings(junctionMeetings, List.of(type()), 4, Set.of(FIRST), () -> false));
    assertEquals(
        "lane already proposes a restoration here. Restore the matching files from before "
            + "that proposal, solve junction meeting first, then solve lane again.",
        fromJunction.getMessage());
  }

  @Test
  void renewsReleasedGroundButKeepsPendingOriginals() throws Exception {
    load();
    CELLS.forEach(at -> capture.put(at, STONE));
    withdraw();
    capture.put(FIRST, new BlockState("minecraft:oak_planks", Map.of()));
    withdraw();
    var dormant = GroundCatalog.read(files.get("ground.aer"), files.get("ground.aeground"));
    assertEquals(4, dormant.entries.get(FIRST).holding());
    var grass = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    capture.put(FIRST, grass);
    var history = open();
    var selected = history.select(CELLS);
    CELLS.forEach(at -> selected.write(at, STONE));
    selected.finish();

    var claims = history.claims();
    assertEquals(grass, claims.get(1).original());
    assertEquals(DIRT, claims.get(4).original());
  }

  /// Use the actual detail and host writers, then stage the entire answer for the next solve.
  private void withdraw() throws Exception {
    var history = open();
    var changes = history.select(List.of()).finish();
    var writes = new TreeMap<Position, RoadWriter.Write>(GroundWire.ORDER);
    changes
        .restorations()
        .forEach(change ->
            writes.put(
                change.cell(),
                new RoadWriter.Write(2, "restore", change.predecessor(), change.original())));
    var detail = writeWithdrawal(writes, history.claims());
    assertEquals(3, detail.get(4));
    var removed = RoadDetail.read(detail);
    assertTrue(removed.removed());
    assertTrue(removed.stations().isEmpty());
    assertEquals(0, removed.cornerStations().length);
    history.save(detail, Map.of()).forEach(file -> files.put(file.name().path(), file.data()));
  }

  @Test
  void readsAcceptedLayersOnlyForCurrentPeerDesigns() throws IOException {
    load();
    var lane = road;
    road = new Name("west");
    peers = List.of(lane);
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    var type =
        view(
            Element.class,
            (method, args) ->
                switch (method) {
                  case "name" -> new Name("street");
                  case "digest" -> digest(ownType);
                  default -> throw new AssertionError(method);
                });

    var history = open();
    var surfaces = history.surfaces(Set.of(lane), List.of(type));
    assertEquals(6, surfaces.get(lane).size());
    assertEquals(STONE, surfaces.get(lane).get(FIRST));
    assertTrue(history.surfaces(Set.of(), List.of(type)).isEmpty());
    assertTrue(history.surfaces(Set.of(lane), List.of()).isEmpty());
    ownType++;
    assertTrue(history.surfaces(Set.of(lane), List.of(type)).isEmpty());
    ownType--;
    peerDigest++;
    assertTrue(history.surfaces(Set.of(lane), List.of(type)).isEmpty());
  }

  @Test
  void aDifferentRoadCannotRetireOrTakeLane() throws IOException {
    load();
    road = new Name("west");
    peers = List.of(new Name("lane"));
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    CELLS.forEach(at -> capture.put(at, STONE));
    var history = open();
    assertEquals(DIRT.block(), history.full().originalBlock(FIRST));
    var refused =
        assertThrows(
            IllegalArgumentException.class, () -> history.select(List.of(CELLS.getFirst())));
    assertEquals(
        "The block at (0, 0, -1) is recorded by road lane. "
            + "Move or narrow road west to leave the block in place.",
        refused.getMessage());

    var separate = new Position(5, 0, 0);
    var selected = open().select(List.of(separate));
    selected.write(separate, STONE);
    assertTrue(selected.finish().restorations().isEmpty());
    var ground = GroundFile.read(selected.encode(fixture("detail")).data(), fixture("detail"));
    assertEquals(STONE, ground.write(separate).target());
    assertNull(ground.write(FIRST));
  }

  @Test
  void acceptsStaleNamedTypesButChecksTheMatchingOwnDigest() throws IOException {
    load();
    ownType = 9;
    assertThrows(IllegalArgumentException.class, this::open);
    namedType = 8;
    assertEquals(Optional.of(DRY), open().survey(FIRST));
  }

  @Test
  void refusesAnActiveRoadThatDisappearedFromTheDesign() throws IOException {
    load();
    road = new Name("west");
    files.keySet().removeIf(name -> !name.startsWith("ground."));
    var refusal = assertThrows(IllegalArgumentException.class, this::open);
    assertTrue(refusal.getMessage().contains("lane is missing"));
  }

  @Test
  void replacingTheAnchorPreservesAnUnrelatedRoadAndItsExactEvidence() throws IOException {
    load();
    var index = files.get("ground.aer");
    var bytes = files.get("ground.aeground");
    var catalog = GroundCatalog.read(index, bytes);
    var accepted = GroundFile.read(bytes, catalog.anchor);
    var other = new Name("west");
    peers = List.of(other);
    var at = new Position(5, 0, 0);
    var bricks = new BlockState("minecraft:bricks", Map.of());
    var original = new BlockState("minecraft:grass_block", Map.of("snowy", "false"));
    capture.put(at, original);
    var west = open().select(List.of(at));
    west.write(at, bricks);
    west.finish();
    var added = GroundFile.read(west.encode(catalog.anchor).data(), catalog.anchor);
    var merged = accepted.merge(Set.of(at), added).encode(catalog.anchor);
    var member =
        new GroundCatalog.Member(
            new byte[32], new byte[32], new byte[32], false, List.of(at), null);
    catalog.members.put(other.text(), member);
    catalog.entries.put(at, new GroundCatalog.Entry(other, other, bricks, 0));
    catalog.surveys.put(at, new Survey(0, true));
    files.put("ground.aer", catalog.encode(merged));
    files.put("ground.aeground", merged);

    capture.put(at, bricks);
    CELLS.forEach(cell -> capture.put(cell, STONE));
    var lane = open();
    var selected = lane.select(CELLS);
    CELLS.forEach(cell -> selected.write(cell, STONE));
    assertTrue(selected.finish().restorations().isEmpty());
    assertEquals(6, lane.claims().size());
    lane.save(fixture("detail"), Map.of(FIRST, DRY, SECOND, DRY))
        .forEach(file -> files.put(file.name().path(), file.data()));
    var reopened = open();
    assertEquals(Optional.of(new Survey(0, true)), reopened.survey(at));
    assertEquals(original.block(), reopened.full().originalBlock(at));
    var saved = GroundFile.read(files.get("ground.aeground"), catalog.anchor);
    assertEquals(added.write(at), saved.write(at));
    assertEquals(original, saved.original(at));
    assertEquals(5, files.get("ground.aeground").get(4));
  }

  @ParameterizedTest
  @ValueSource(strings = {"detail", "solved", "formation", "ground.aer", "ground.aeground"})
  void refusesEveryMissingTruncatedOrDamagedFile(String name) throws IOException {
    load();
    var good = files.remove(name);
    assertThrows(IllegalArgumentException.class, this::open);
    files.put(name, good.duplicate().limit(good.limit() - 1));
    assertThrows(IllegalArgumentException.class, this::open);
    good.put(good.limit() - 1, (byte) (good.get(good.limit() - 1) ^ 1));
    files.put(name, good);
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void refusesSwappedCompanionsAndABrokenRecordIndex() throws IOException {
    load();
    files.put("solved", fixture("formation"));
    files.put("formation", fixture("solved"));
    assertThrows(IllegalArgumentException.class, this::open);

    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), ground);
    catalog.entries.remove(FIRST);
    files.put("ground.aer", catalog.encode(ground));
    assertThrows(IllegalArgumentException.class, this::open);
  }

  @Test
  void refusesReorderedColumnsEvenWithValidChecksumsAndBinding() throws IOException {
    load();
    var ground = files.get("ground.aeground");
    var catalog = GroundCatalog.read(files.get("ground.aer"), ground);
    // The first two AEGS 4 columns in the fixture start at 94 and 146, each 52 bytes.
    int first = 94;
    int length = 52;
    var copy = ground.slice(first, length);
    var saved = new byte[length];
    copy.get(saved);
    ground.put(first, ground.slice(first + length, length), 0, length);
    ground.put(first + length, saved);
    repairChecksum(ground);
    files.put("ground.aer", catalog.encode(ground));
    assertTrue(
        assertThrows(IllegalArgumentException.class, this::open)
            .getMessage()
            .contains("column order"));
  }

  private void load() throws IOException {
    for (var name : List.of("detail", "solved", "formation", "ground.aer", "ground.aeground")) {
      files.put(name, fixture(name));
    }
  }

  private void loadJunction() throws IOException {
    junction = true;
    bounds = new Box(new Position(-1, -1, -1), new Position(6, 2, 1));
    road = MEETING;
    peers = List.of(WEST);
    ownType = 6;
    peerDigest = 4;
    for (var name : List.of("ground.aer", "ground.aeground")) {
      files.put(name, fixture("v1/junction-ground", name));
    }
    for (var name : List.of("solved", "formation")) {
      files.put(name, fixture("v1/junction", name));
    }
    capture.put(SHARED, STONE);
    capture.put(new Position(3, 0, 0), STONE);
    capture.put(
        new Position(0, 2, -1), new BlockState("minecraft:oak_leaves", Map.of("distance", "1")));
  }

  private static ByteBuffer fixture(String name) throws IOException {
    return fixture("v1", name);
  }

  private static ByteBuffer fixture(String version, String name) throws IOException {
    var path = Path.of("..", "docs", "fixtures", version, name + ".hex");
    return ByteBuffer.wrap(HexFormat.of().parseHex(Files.readString(path).replaceAll("\\s", "")));
  }

  private Element type() {
    return view(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> new Name("street");
              case "digest" -> digest(ownType);
              case "count" -> 2;
              case "record" ->
                  (int) args[1] == 0
                      ? RoadMembers.strip("curb", 1, 1)
                      : RoadMembers.remainder("lanes", 0);
              case "has" -> false;
              default -> throw new AssertionError(method);
            });
  }

  private RoadHistory open() {
    var type = type();
    var problem = problem(type);
    return junction
        ? RoadHistory.openJunction(problem, type, List.of())
        : RoadHistory.open(problem, type, List.of());
  }

  private Problem problem(Element type) {
    var element = element();
    return view(
        Problem.class,
        (method, args) ->
            switch (method) {
              case "element" -> element;
              case "named" -> type;
              case "peersAtEnds" ->
                  RoadMembers.atEnds(peers.stream().map(this::peer).toList(), element.name(), args);
              case "peersNear" ->
                  RoadMembers.nearby(
                      peers.stream().map(this::peer).toList(),
                      junctions.stream().map(this::peer).toList(),
                      args);
              case "peer" ->
                  RoadMembers.named(
                      peers.stream().map(this::peer).toList(),
                      junctions.stream().map(this::peer).toList(),
                      args);
              case "peerNames" -> args[0].equals(new Name("road")) ? peers : junctions;
              case "peers" ->
                  switch (((Name) args[0]).text()) {
                    case "road" -> peers.stream().map(this::peer).toList();
                    case "junction" -> junctions.stream().map(this::peer).toList();
                    case "road_type" -> List.of();
                    case "junction_type" -> List.of(type);
                    default -> throw new AssertionError(args[0]);
                  };
              case "bounds" -> bounds;
              case "protections", "incoming" -> List.of();
              case "world" -> view(SnapshotWorld.class, this::world);
              case "setting" ->
                  view(Setting.class, (key, values) -> key.equals("integerOrDefault") ? 4L : false);
              case "defaultBlockState" -> Optional.of(new BlockState((String) args[0], Map.of()));
              case "storeFile" -> Optional.ofNullable(files.get(((StoreName) args[0]).path()));
              default -> throw new AssertionError(method);
            });
  }

  private Element peer(Name name) {
    return view(
        Element.class,
        (key, values) ->
            switch (key) {
              case "name" -> name;
              case "positions" -> List.of();
              case "count" -> 0;
              case "has" -> withdrawnJunction && name.equals(MEETING);
              case "choice" -> 1;
              case "element" -> new Name("street");
              case "digest" -> digest(name.equals(MEETING) ? (byte) 1 : peerDigest);
              default -> throw new AssertionError(key);
            });
  }

  private Element element() {
    return element(false);
  }

  private Element element(boolean removed) {
    return view(
        Element.class,
        (method, args) ->
            switch (method) {
              case "name" -> road;
              case "positions" -> CELLS;
              case "integers" -> List.of(0L, 0L, 0L);
              case "count" -> 0;
              case "has" ->
                  files.containsKey(((Name) args[0]).text())
                      || removed && args[0].equals(new Name("remove"));
              case "choice" -> removed ? 1 : 0;
              case "setting" ->
                  view(
                      Setting.class,
                      (key, values) ->
                          switch (((Name) args[0]).text()) {
                            case "drive_on" -> 0;
                            case "max_fill" -> 6L;
                            case "max_cut" -> 8L;
                            default -> throw new AssertionError(args[0]);
                          });
              case "dataFile" -> files.get(((Name) args[0]).text()).duplicate();
              case "digest" -> digest((byte) 1);
              case "digestOf" -> {
                assertEquals(new Name("type"), args[0]);
                yield digest(namedType);
              }
              case "dataFileDigest" -> {
                String name = ((Name) args[0]).text();
                yield name.equals("kit")
                    ? digest((byte) 3)
                    : ByteBuffer.wrap(RoadFiles.digest(files.get(name)));
              }
              case "element" -> {
                assertEquals(new Name("type"), args[0]);
                yield new Name("street");
              }
              default -> throw new AssertionError(method);
            });
  }

  private Object world(String method, Object[] args) {
    var at = new Position((int) args[0], (int) args[1], (int) args[2]);
    observed.add(at);
    if (missing.contains(at)) {
      throw new IllegalStateException("outside capture");
    }
    var block = capture.getOrDefault(at, at.y() <= 0 ? DIRT : AIR);
    return switch (method) {
      case "blockState" -> block;
      case "block" -> block.block();
      case "hasBlockEntity" -> false;
      default -> throw new AssertionError(method);
    };
  }

  private static ByteBuffer digest(byte value) {
    var bytes = new byte[32];
    Arrays.fill(bytes, value);
    return ByteBuffer.wrap(bytes);
  }

  private static <T> T view(Class<T> api, BiFunction<String, Object[], Object> read) {
    return api.cast(
        Proxy.newProxyInstance(
            api.getClassLoader(),
            new Class<?>[] {api},
            (proxy, method, args) -> read.apply(method.getName(), args)));
  }
}
