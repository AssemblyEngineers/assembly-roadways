package roadways.authoring;

import java.util.HashSet;
import java.util.List;
import java.util.StringJoiner;
import org.assemblyengine.extension.api.Name;

/// Measurements of the declared runs and the original ground beneath the standing deck.
final class RoadSummary {
  private RoadSummary() {}

  static String junction(
      Name name, JunctionOutline outline, RoadGround ground, boolean requiresCut) {
    if (outline == null) {
      return "Remove junction " + name.text() + " and give back the ground it held.";
    }
    var summary =
        new StringBuilder("Junction ")
            .append(name.text())
            .append(". Meeting at ")
            .append(outline.center())
            .append(". Core radius ")
            .append(blocks(outline.radius()))
            .append(". Arms ")
            .append(outline.arms().size())
            .append(". Standing columns ")
            .append(outline.columns().size())
            .append(".");
    ground(summary, ground, requiresCut, "junction");
    return summary.toString();
  }

  static String of(
      Name name, RoadDeck deck, RoadGround ground, List<Name> slots, boolean requiresCut) {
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
    summary.append(ground.spans());
    ground(summary, ground, requiresCut, "road");

    var surviving = new HashSet<Name>();
    for (var column : deck.ownedColumns()) {
      surviving.add(column.strip().name());
    }
    if (!slots.isEmpty()) {
      var names = new StringJoiner(", ");
      for (var slot : slots) {
        names.add(surviving.contains(slot) ? slot.text() : slot.text() + " (no strip remains)");
      }
      summary
          .append(" Empty fixture slots on ")
          .append(name.text())
          .append(" include ")
          .append(names)
          .append(". Fixtures can't use these slots yet. Give the fixtures their own path.");
    }
    return summary.toString();
  }

  /// Report earthwork needs and hidden cavities from the first ground beneath the occupied layers.
  private static void ground(
      StringBuilder summary, RoadGround ground, boolean requiresCut, String kind) {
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
    if (grading || requiresCut) {
      summary.append(" Needs an earthwork.");
      if (requiresCut && !grading) {
        summary.append(" Ground above the deck must be cut.");
      }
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

  private static String blocks(long count) {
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
