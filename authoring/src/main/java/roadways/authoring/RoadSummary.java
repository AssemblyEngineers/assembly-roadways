package roadways.authoring;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.StringJoiner;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.SolvedSlotPoint;

/// Measurements of the declared runs and the original ground beneath the standing deck.
final class RoadSummary {
  private RoadSummary() {}

  private static void height(
      StringBuilder summary, String label, Rational requested, Rational actual) {
    if (!requested.equals(actual)) {
      summary
          .append(" ")
          .append(label)
          .append(" asks for ")
          .append(SurfaceHeight.text(requested))
          .append(" blocks above the deck. Built ")
          .append(SurfaceHeight.text(actual))
          .append(" blocks.");
    }
  }

  static String junction(
      Name name, @Nullable JunctionOutline outline, RoadGround ground, RoadCheck.Result check) {
    if (outline == null) {
      return "Remove junction " + name.text() + " and give back the ground it held.";
    }
    var summary =
        new StringBuilder("Junction ")
            .append(name.text())
            .append(". Meeting at ")
            .append(RoadDeck.Refusal.coordinates(outline.center()))
            .append(". Core radius ")
            .append(blocks(outline.radius()))
            .append(". Arms ")
            .append(outline.arms().size())
            .append(". Standing columns ")
            .append(outline.columns().size())
            .append(".");
    for (var mark : outline.style().marks()) {
      height(summary, "Mark " + mark.name().text(), mark.requested(), mark.actual());
    }
    var ring = outline.style().ring();
    if (ring != null) {
      if (ring.walk() > 0) {
        height(summary, "Ring sidewalk", ring.requested(), ring.actual());
      }
      for (var strip : ring.island()) {
        height(summary, "Island " + strip.paint().text(), strip.requested(), strip.actual());
      }
    }
    ground(summary, ground, check, "junction");
    return summary.toString();
  }

  static String of(
      Name name,
      @Nullable RoadDeck deck,
      RoadGround ground,
      Map<Name, List<SolvedSlotPoint>> slots,
      RoadCheck.Result check,
      BridgeReview bridges,
      TunnelReview tunnels,
      RoadPlacement placement) {
    if (deck == null) {
      return "Remove road " + name.text() + " and give back the ground it held.";
    }
    var summary =
        new StringBuilder("Road ")
            .append(name.text())
            .append(". Length ")
            .append(deck.stations().size() - 1)
            .append(" blocks.")
            .append(" Tightest curve ")
            .append(curve(deck))
            .append(".")
            .append(" Steepest climb ")
            .append(grade(deck))
            .append(".");
    for (var strip : deck.strips()) {
      height(summary, "Strip " + strip.name().text(), strip.requested(), strip.actual());
    }
    summary.append(ground.spans(bridges, tunnels));
    ground(summary, ground, check, "road");
    if (!check.pendingApproaches().isEmpty()) {
      summary
          .append(" Missing or impassable junction approach layers on ")
          .append(String.join(", ", check.pendingApproaches()))
          .append(". Solve those roads again before planning.");
    }

    for (var warning : check.warnings()) {
      summary.append("\nWarning. ").append(warning.reason());
    }

    RoadRailings.warnAboutWidth(summary, deck, placement.parts(), ground.railed());

    var surviving = new HashSet<Name>();
    for (var column : deck.ownedColumns()) {
      surviving.add(column.strip().name());
    }
    var empty = new StringJoiner(", ");
    for (var entry : slots.entrySet()) {
      var slot = entry.getKey();
      if (entry.getValue().isEmpty()) {
        empty.add(surviving.contains(slot) ? slot.text() : slot.text() + " (no strip remains)");
      }
    }
    if (empty.length() > 0) {
      summary
          .append(" Empty fixture slots on ")
          .append(name.text())
          .append(" include ")
          .append(empty)
          .append(". Give fixtures another slot or their own path.");
    }
    return summary.toString();
  }

  /// Report earthwork needs and hidden cavities from the first ground beneath the occupied layers.
  private static void ground(
      StringBuilder summary, RoadGround ground, RoadCheck.Result check, String kind) {
    summary
        .append(" Fill ")
        .append(blocks(ground.fill()))
        .append(".")
        .append(" Cut ")
        .append(blocks(ground.cut()));
    if (ground.cut() > 0) {
      summary.append(", ");
      if (ground.cut() == ground.replaced()) {
        summary.append("all");
      } else {
        summary.append("including ").append(ground.replaced());
      }
      summary.append(" replaced by the deck");
    }
    summary.append(".");
    var unsupported = ground.unsupportedPin();
    boolean grading = ground.fill() > 0 || ground.cut() > ground.replaced();
    if (grading || check.requiresCut()) {
      earthwork(summary, ground, check, kind);
    } else if (unsupported.isEmpty()) {
      summary.append(" No earthwork needed.");
    }
    unsupported.ifPresent(pin ->
        summary
            .append(" Check support below the deck at (")
            .append(pin.x())
            .append(", ")
            .append(pin.y())
            .append(", ")
            .append(pin.z())
            .append("). Fill any gap there or move the ")
            .append(kind)
            .append("."));
  }

  /// A fit alone says nothing about which columns the earthwork will grade.
  private static void earthwork(
      StringBuilder summary, RoadGround ground, RoadCheck.Result check, String kind) {
    summary.append(" Needs an earthwork.");
    if (ground.firstHighGround() != null) {
      summary
          .append(" The original survey found ground above the deck at ")
          .append(RoadDeck.Refusal.coordinates(ground.firstHighGround()))
          .append(".");
    } else if (check.requiresCut()) {
      summary
          .append(" Ground above the deck must be cut at ")
          .append(RoadDeck.Refusal.coordinates(Objects.requireNonNull(check.firstCut())))
          .append(".");
    }
    if (!check.hasFit()) {
      summary.append(" No element lists this ").append(kind).append(" in fits.");
      return;
    }
    summary
        .append(" At least one element lists this ")
        .append(kind)
        .append(" in fits.")
        .append(" Check that the earthwork areas cover every cut, including near the ends,")
        .append(" and any required fill. Check the plan for blocks left above the deck.");
  }

  static String blocks(long count) {
    return count + (count == 1 ? " block" : " blocks");
  }

  private static String curve(RoadDeck deck) {
    long minimum = Long.MAX_VALUE;
    for (int i = 1; i < deck.corners().size() - 1; i++) {
      if (RoadLine.turn(deck.corners(), i)) {
        minimum = Math.min(minimum, deck.radii().get(i));
      }
    }
    return minimum == Long.MAX_VALUE ? "none" : minimum + " blocks";
  }

  /// Use the exact grade of each run before rounding its steps.
  private static String grade(RoadDeck deck) {
    long rise = 0;
    long run = 1;
    for (int i = 1; i < deck.corners().size(); i++) {
      long nextRise = Math.abs(deck.corners().get(i).y() - deck.corners().get(i - 1).y());
      long nextRun = deck.cornerStations().get(i) - deck.cornerStations().get(i - 1);
      if (nextRise * run > rise * nextRun) {
        rise = nextRise;
        run = nextRun;
      }
    }
    return rise + "/" + run;
  }
}
