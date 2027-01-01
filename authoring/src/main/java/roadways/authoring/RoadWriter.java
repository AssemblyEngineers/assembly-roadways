package roadways.authoring;

import earthworks.authoring.Formation;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.zip.CRC32;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import roadways.RoadForms;
import urban_infrastructure.Solved;
import urban_infrastructure.SolvedSlotPoint;

/// The one ordered encoding of a road's accepted answer. The writer uses the reader before
/// proposing anything, including after a removal.
final class RoadWriter {
  /// The actual final write at one position, in the order of the detail's cell list.
  record Write(int action, String role, BlockState predecessor, BlockState target) {}

  private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
  final DataOutputStream out = new DataOutputStream(bytes);
  private final String subject;

  RoadWriter(String subject) {
    this.subject = subject;
  }

  /// All maps arrive in signed x, z, y order. The station survey is looked up in travel order.
  static ByteBuffer write(
      Element road,
      @Nullable RoadDeck deck,
      ByteBuffer settings,
      ByteBuffer solved,
      ByteBuffer formation,
      RoadGround survey,
      Map<Position, Write> cells,
      List<Formation.Claim> claims,
      Map<Name, List<SolvedSlotPoint>> slots) {
    var writer = new RoadWriter("Road detail");
    try {
      writer.header(road, deck == null, settings, solved, formation);
      writer.geometry(deck, survey);
      writer.cells(cells);
      writer.claims(claims);
      writer.slots(slots);
      writer.out.writeInt(0);
      if (road.has(RoadDetail.BRIDGE_TYPE)) {
        writer.digest(road.digestOf(RoadDetail.BRIDGE_TYPE));
        writer.digest(road.dataFileDigest(RoadDetail.BRIDGE_KIT));
      }
      if (road.has(RoadDetail.TUNNEL_TYPE)) {
        writer.digest(road.digestOf(RoadDetail.TUNNEL_TYPE));
        writer.digest(road.dataFileDigest(RoadDetail.TUNNEL_KIT));
      }
      return writer.finish();
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
  }

  /// Keep each provisional or finished encoding together with the reader's validation of it.
  static final class Detail {
    private final ByteBuffer bytes;
    private final RoadDetail accepted;

    Detail(ByteBuffer bytes) throws LoweringRefusal {
      this.bytes = bytes;
      accepted = RoadDetail.read(bytes);
    }

    ByteBuffer bytes() {
      return bytes.asReadOnlyBuffer();
    }

    RoadDetail accepted() {
      return accepted;
    }

    /// The seam check needs the lowered deck. Replace the provisional empty list and checksum with
    /// the checked sidewalk indices, in saved column order.
    Detail withConnections(Set<Position> connected) throws LoweringRefusal {
      if (connected.isEmpty()) {
        return this;
      }
      var writer = new RoadWriter("Road detail");
      try {
        int inputs = bytes.limit() - 4 - accepted.proposalBytes();
        writer.out.write(bytes.array(), 0, inputs - 4);
        writer.out.writeInt(connected.size());
        int index = 0;
        for (var column : accepted.columns()) {
          if (connected.contains(column.at())) {
            writer.out.writeInt(index);
          }
          index++;
        }
        writer.out.write(bytes.array(), inputs, accepted.proposalBytes());
        return new Detail(writer.finish());
      } catch (IOException impossible) {
        throw new UncheckedIOException(impossible);
      }
    }
  }

  private void header(
      Element road, boolean removed, ByteBuffer settings, ByteBuffer solved, ByteBuffer formation)
      throws IOException {
    out.writeInt(0x41455244);
    int bridges = road.has(RoadDetail.BRIDGES) ? road.count(RoadDetail.BRIDGES) : 0;
    int version = road.has(RoadDetail.BRIDGE_TYPE) ? 4 : 3;
    if (road.has(RoadDetail.TUNNEL_TYPE)) {
      version = 5;
    }
    out.writeByte(bridges > 0 ? 6 : version);
    out.writeInt(RoadDetail.REVISION);
    token("road");
    token(road.name().text());
    out.writeBoolean(removed);

    var inputs = RoadForms.inputs(road);
    digest(inputs.own());
    digest(inputs.digest(0));
    digest(inputs.digest(1));
    out.write(RoadFiles.digest(settings));
    out.write(settings.array(), settings.arrayOffset() + settings.position(), settings.remaining());
    out.writeBoolean(inputs.size() == 3);
    if (inputs.size() == 3) {
      digest(inputs.digest(2));
    }
    out.write(RoadFiles.digest(solved));
    out.write(RoadFiles.digest(formation));
    if (version == 5 || bridges > 0) {
      out.writeBoolean(road.has(RoadDetail.BRIDGE_TYPE));
    }
    if (bridges > 0) {
      out.writeBoolean(road.has(RoadDetail.TUNNEL_TYPE));
      out.writeInt(bridges);
      for (int i = 0; i < bridges; i++) {
        digest(road.digestOf(RoadDetail.BRIDGES, i));
      }
    }
  }

  void digest(ByteBuffer source) throws IOException {
    if (source.remaining() != 32) {
      throw new IllegalArgumentException("Expected a 32-byte input digest.");
    }
    byte[] digest = new byte[32];
    source.duplicate().get(digest);
    out.write(digest);
  }

  private void geometry(@Nullable RoadDeck deck, RoadGround survey) throws IOException {
    if (deck == null) {
      out.writeInt(0);
      out.writeInt(0);
      out.writeInt(0);
      out.writeInt(0);
      return;
    }

    out.writeInt(deck.stations().size());
    for (int i = 0; i < deck.stations().size(); i++) {
      Position at = deck.stations().get(i);
      position(at);
      out.writeInt(Objects.requireNonNull(survey.stations().get(at)).height());
      out.writeByte(survey.support(i));
      out.writeBoolean(false);
    }
    out.writeInt(deck.cornerStations().size());
    for (int station : deck.cornerStations()) {
      out.writeInt(station);
    }
    steps(deck);
    columns(deck);
  }

  private void steps(RoadDeck deck) throws IOException {
    var stations = deck.stations();
    int count = 0;
    for (int i = 1; i < stations.size(); i++) {
      if (stations.get(i - 1).y() != stations.get(i).y()) {
        count++;
      }
    }
    out.writeInt(count);
    for (int i = 1; i < stations.size(); i++) {
      long before = stations.get(i - 1).y();
      long after = stations.get(i).y();
      if (before != after) {
        out.writeInt(before < after ? i - 1 : i);
        out.writeInt(before < after ? i : i - 1);
        token(deck.stepRole().text());
      }
    }
  }

  private void columns(RoadDeck deck) throws IOException {
    out.writeInt(deck.columns().size());
    for (var column :
        deck.columns().stream()
            .sorted((a, b) -> RoadSolver.ORDER.compare(a.at(), b.at()))
            .toList()) {
      out.writeInt(Math.toIntExact(column.at().x()));
      out.writeInt(Math.toIntExact(column.at().z()));
      out.writeInt(column.station());
      out.writeInt(Math.toIntExact(column.at().y()));
      out.writeByte(column.strip().use().ordinal());
      token(column.strip().name().text());
      token(deck.winner(column).text());
      checkSize();
    }
  }

  void cells(Map<Position, Write> cells) throws IOException {
    out.writeInt(cells.size());
    for (var entry : cells.entrySet()) {
      var write = entry.getValue();
      position(entry.getKey());
      out.writeByte(write.action());
      token(write.role());
      state(write.predecessor());
      state(write.target());
      checkSize();
    }
  }

  void claims(List<Formation.Claim> claims) throws IOException {
    long count = 0;
    for (var claim : claims) {
      count += (long) claim.toY() - claim.fromY() + 1;
    }
    out.writeInt(Math.toIntExact(count));
    for (var claim : claims) {
      for (long y = claim.fromY(); y <= claim.toY(); y++) {
        position(new Position(claim.x(), y, claim.z()));
        out.writeByte(RoadFiles.holding(claim.holding()));
        state(claim.original());
        checkSize();
      }
    }
  }

  /// Keep every declared strip in the same order as the host, including those with no places.
  private void slots(Map<Name, List<SolvedSlotPoint>> slots) throws IOException {
    out.writeInt(slots.size());
    for (var entry : slots.entrySet()) {
      token(entry.getKey().text());
      out.writeInt(entry.getValue().size());
      for (var point : entry.getValue()) {
        out.writeInt(point.station());
        position(point.at());
        out.writeByte(
            switch (point.facing()) {
              case NORTH -> 0;
              case EAST -> 1;
              case SOUTH -> 2;
              case WEST -> 3;
              default ->
                  throw new IllegalArgumentException("A road slot must face along the line.");
            });
        checkSize();
      }
    }
  }

  void position(Position at) throws IOException {
    out.writeInt(Math.toIntExact(at.x()));
    out.writeInt(Math.toIntExact(at.z()));
    out.writeInt(Math.toIntExact(at.y()));
  }

  private void state(BlockState state) throws IOException {
    token(state.block());
    out.writeInt(state.properties().size());
    for (var property : state.properties().entrySet()) {
      token(property.getKey());
      token(property.getValue());
    }
  }

  void token(String text) throws IOException {
    if (!text.matches("[a-z0-9_:./-]{1,255}")) {
      throw new IllegalArgumentException("A road token must be 1 to 255 ASCII bytes. Got " + text);
    }
    out.writeByte(text.length());
    out.writeBytes(text);
  }

  void checkSize() {
    if (bytes.size() > Solved.MAX_BYTES - 4) {
      throw new IllegalArgumentException(subject + " exceeds 16 MiB. Split the road or assembly.");
    }
  }

  ByteBuffer finish() throws IOException {
    checkSize();
    var crc = new CRC32();
    crc.update(bytes.toByteArray());
    out.writeInt((int) crc.getValue());
    return ByteBuffer.wrap(bytes.toByteArray());
  }
}
