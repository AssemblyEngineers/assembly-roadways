package roadways.authoring;

import java.util.List;
import java.util.OptionalLong;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.Tunnel;
import urban_infrastructure.authoring.StructureType;
import urban_infrastructure.authoring.check.CheckBore;

/// The space a tunnel must keep clear above the road's finished layers. The road can check this
/// before it knows whether the stretch has enough stations for a structure.
record TunnelRoom(Name road, List<RoadDeck.Column> columns, long height) {
  private static final Member HEIGHT =
      Member.optional(new Name("clear_height"), Member.Type.INTEGER);

  /// A written tunnel's clear_width takes precedence over the type. The deck supplies the width
  /// when both are absent. StructureType has already validated the type's own members.
  static TunnelRoom check(
      RoadDeck deck,
      List<RoadDeck.Column> columns,
      RoadPlacement placement,
      int clearance,
      Element type,
      OptionalLong override,
      int first) {
    var member = Tunnel.CLEAR_WIDTH.name();
    long width = override.orElseGet(() -> type.has(member) ? type.integer(member) : deck.width());
    var subject = new StopSubject(deck.name(), TunnelReview.TYPE);
    var from = deck.stations().get(first);
    if (deck.width() > 65) {
      throw new RoadDeck.Refusal(
          subject, from, "A tunnel carries at most 65 blocks. Narrow the road or move the line.");
    }
    if (width < deck.width()) {
      throw new RoadDeck.Refusal(
          subject,
          from,
          "Tunnel "
              + type.name().text()
              + " has clear_width "
              + width
              + " but the road is "
              + deck.width()
              + " blocks wide. Widen the tunnel or choose another type.");
    }

    long height = type.integerOrDefault(HEIGHT);
    for (var column : columns) {
      Position base = column.at();
      long top = placement.formationTop(column);
      var next = new Position(base.x(), top + 1, base.z());
      if (placement.parts().containsKey(next)) {
        top++;
      }
      long needed = top - base.y() + clearance;
      if (height < needed) {
        throw new RoadDeck.Refusal(
            subject,
            base,
            "Tunnel "
                + type.name().text()
                + " has clear_height "
                + height
                + " but the road needs "
                + needed
                + " blocks at "
                + RoadDeck.Refusal.coordinates(base)
                + " including clear_over_road. Raise clear_height or choose another type.");
      }
    }
    return new TunnelRoom(deck.name(), columns, height);
  }

  /// Even if every solid block above the first possible lining counted, a bored tunnel needs
  /// min_cover of them. This upper bound deliberately counts disconnected runs together. It cannot
  /// identify a roof, certify cover or decide a covered stretch's backfill.
  void checkCover(StructureType type, RoadHistory history) {
    if (!type.method().equals("bored")) {
      return;
    }
    for (var column : columns) {
      var base = column.at();
      long count = 0;
      for (long y = base.y() + height + 2; y <= history.top() && count < type.minCover(); y++) {
        var at = new Position(base.x(), y, base.z());
        if (CheckBore.covers(history.captured(at))) {
          count++;
        }
      }
      if (count < type.minCover()) {
        throw new RoadDeck.Refusal(
            new StopSubject(road, TunnelReview.TYPE),
            base,
            "Bored tunnel "
                + type.name().text()
                + " needs min_cover "
                + type.minCover()
                + " but at most "
                + count
                + (count == 1 ? " block" : " blocks")
                + " could cover the lining at "
                + RoadDeck.Refusal.coordinates(base)
                + ". Allow a deeper cut or choose another line.");
      }
    }
  }
}
