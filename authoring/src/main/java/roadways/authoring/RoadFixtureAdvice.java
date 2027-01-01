package roadways.authoring;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.CoveredGround;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.RoadWriter.Write;
import urban_infrastructure.Fixtures;
import urban_infrastructure.SolvedSlotPoint;
import urban_infrastructure.StructureMembers;

/// Explain a possible missing footing where a fixture asks to stand on a partial sidewalk.
final class RoadFixtureAdvice {
  private RoadFixtureAdvice() {}

  /// Only a partial walk warrants an incoming fixture read. The fixture solver decides whether the
  /// actual part can stand and whether its path reaches each station.
  static String notice(
      Problem problem,
      @Nullable RoadDeck deck,
      Map<Name, List<SolvedSlotPoint>> slots,
      Map<Position, Write> writes) {
    if (deck == null
        || deck.strips().stream()
            .noneMatch(strip -> strip.use() == Use.WALK && strip.actual().denominator() != 1)) {
      return "";
    }
    var fixtures =
        problem.incoming(
            new DesignLink(
                problem.element(),
                "urban_infrastructure",
                Fixtures.KIND,
                StructureMembers.CARRIES.name(),
                List.of(
                    Fixtures.SLOT.name(),
                    Fixtures.SIDE.name(),
                    Fixtures.OFFSET.name(),
                    Fixtures.EVERY.name(),
                    StructureMembers.FROM.name(),
                    StructureMembers.TO.name(),
                    StructureMembers.REMOVE.name())));
    if (fixtures.isEmpty()) {
      return "";
    }

    var offsets = new HashMap<Long, Set<Integer>>();
    var places = new HashMap<Name, Set<Integer>>();
    for (var column : deck.ownedColumns()) {
      if (column.strip().use() == Use.WALK && !deck.crossed(column)) {
        var at = column.at();
        var top = new Position(at.x(), column.top(), at.z());
        if (partial(writes.get(top)) && !writes.containsKey(CoveredGround.above(top))) {
          offsets.computeIfAbsent(column.offset(), _ -> new TreeSet<>()).add(column.station());
        }
      }
    }
    for (var entry : slots.entrySet()) {
      for (var point : entry.getValue()) {
        var at = point.at();
        var top = new Position(at.x(), at.y() - 1, at.z());
        if (partial(writes.get(top))) {
          places.computeIfAbsent(entry.getKey(), _ -> new TreeSet<>()).add(point.station());
        }
      }
    }
    var summary = new StringBuilder();
    for (var fixture : fixtures) {
      if (targetsWalk(fixture, slots, places, offsets)) {
        summary
            .append("\nWarning. On road ")
            .append(deck.name().text())
            .append(", fixtures ")
            .append(fixture.name().text())
            .append(" may have nowhere to stand on the half-step sidewalk. In road type ")
            .append(deck.typeName().text())
            .append(
                ", give the sidewalk a fixture row next to the curb with use = edge, fixtures = yes,")
            .append(
                " width = 1 and a full block for paint. Set slot to that strip's name instead of using side and offset.");
        standardAlternative(deck, summary);
      }
    }
    return summary.toString();
  }

  /// These two library types add one row on each side without moving the drive or the curbs.
  private static void standardAlternative(RoadDeck deck, StringBuilder summary) {
    if (deck.typeName().text().equals("std_street") && deck.width() == 13) {
      summary.append(" For the standard street, use type = std_fixture_street and width = 15.");
    } else if (deck.typeName().text().equals("std_bridge_street") && deck.width() == 15) {
      summary.append(" For the standard bridge street, use type = std_fixture_bridge_street and width = 17.");
    } else {
      return;
    }
    summary.append(" Use slot = fixtures_left or slot = fixtures_right for the side you want.");
  }

  private static boolean partial(@Nullable Write write) {
    return write != null && write.action() == 0 && RoadMaterials.walkingHeight(write.target()) < 16;
  }

  /// Exact slot names take precedence over the paired left and right names.
  private static boolean targetsWalk(
      DesignRow fixture,
      Map<Name, List<SolvedSlotPoint>> slots,
      Map<Name, Set<Integer>> places,
      Map<Long, Set<Integer>> offsets) {
    var fields = fixture.written();
    if (fields.get(StructureMembers.REMOVE.name()) instanceof DesignValue.Word remove
        && remove.value().text().equals("yes")) {
      return false;
    }
    if (fields.get(Fixtures.SLOT.name()) instanceof DesignValue.Word slot) {
      var name = slot.value();
      if (slots.containsKey(name)) {
        return used(fields, places.get(name));
      }
      return used(fields, places.get(new Name(name.text() + "_left")))
          || used(fields, places.get(new Name(name.text() + "_right")));
    }
    if (!(fields.get(Fixtures.SIDE.name()) instanceof DesignValue.Word side)
        || !(fields.get(Fixtures.OFFSET.name()) instanceof DesignValue.IntegerValue offset)
        || offset.value() <= 0) {
      return false;
    }
    return switch (side.value().text()) {
      case "left" -> used(fields, offsets.get(-offset.value()));
      case "right" -> used(fields, offsets.get(offset.value()));
      case "both" ->
          used(fields, offsets.get(-offset.value())) || used(fields, offsets.get(offset.value()));
      default -> false;
    };
  }

  /// A slot uses every place by default. On a line the default spacing is 24 stations.
  private static boolean used(Map<Name, DesignValue> fields, @Nullable Set<Integer> stations) {
    if (stations == null) {
      return false;
    }
    long first = number(fields, StructureMembers.FROM.name(), 0);
    long last = number(fields, StructureMembers.TO.name(), Long.MAX_VALUE);
    long every =
        number(
            fields,
            Fixtures.EVERY.name(),
            fields.containsKey(Fixtures.SLOT.name()) ? 1 : Fixtures.DEFAULT_EVERY);
    return every > 0
        && stations.stream()
            .anyMatch(station -> station >= first && station <= last && station % every == 0);
  }

  private static long number(Map<Name, DesignValue> fields, Name field, long fallback) {
    return fields.get(field) instanceof DesignValue.IntegerValue number ? number.value() : fallback;
  }
}
