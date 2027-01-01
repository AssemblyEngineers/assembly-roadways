package roadways.authoring;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.kit.Kit;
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
      Map<Position, Write> writes,
      List<Element> types) {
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
    var partialTops = new HashSet<Position>();
    for (var column : deck.ownedColumns()) {
      if (column.strip().use() == Use.WALK && !deck.crossed(column)) {
        var at = column.at();
        var top = new Position(at.x(), column.top(), at.z());
        if (partialTop(column, top, writes)) {
          partialTops.add(top);
          offsets.computeIfAbsent(column.offset(), _ -> new TreeSet<>()).add(column.station());
        }
      }
    }
    for (var entry : slots.entrySet()) {
      for (var point : entry.getValue()) {
        var at = point.at();
        var top = new Position(at.x(), at.y() - 1, at.z());
        if (partialTops.contains(top)) {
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
        alternative(deck, types, problem.element().kitOrDefault(RoadSurface.KIT), summary);
      }
    }
    return summary.toString();
  }

  /// Offer a matching type only if its two extra rows leave every existing strip intact.
  private static void alternative(
      RoadDeck deck, List<Element> types, Kit kit, StringBuilder summary) {
    for (var type : types) {
      if (type.count(new Name("strips")) != deck.strips().size() + 2) {
        continue;
      }
      var rows = match(deck, type, kit);
      if (rows.size() == 2) {
        summary
            .append(" To keep the walks and drive, use type = ")
            .append(type.name().text())
            .append(" and width = ")
            .append(deck.width() + 2)
            .append(". Use slot = ")
            .append(rows.getFirst().text())
            .append(" or slot = ")
            .append(rows.getLast().text())
            .append(" for the side you want.");
        return;
      }
    }
  }

  static List<Name> match(RoadDeck deck, Element type, Kit kit) {
    List<RoadDeck.Strip> strips;
    try {
      strips = RoadStrips.read(deck.name(), deck.width() + 2, type, deck.corners().getFirst());
    } catch (RoadDeck.Refusal unsuitable) {
      return List.of();
    }
    if (strips.size() != deck.strips().size() + 2) {
      return List.of();
    }
    var rows = new ArrayList<Name>();
    var original = deck.strips().iterator();
    for (int i = 0; i < strips.size(); i++) {
      var strip = strips.get(i);
      if (strip.fixtureRow()) {
        if (!fitsRow(strips, i, kit, rows.isEmpty())) {
          return List.of();
        }
        rows.add(strip.name());
      } else if (!original.hasNext() || !sameStrip(original.next(), strip)) {
        return List.of();
      }
    }
    return !original.hasNext() && rows.size() == 2 ? rows : List.of();
  }

  /// Keep a full footing between the walk and its edge, one on each side of the centerline.
  private static boolean fitsRow(List<RoadDeck.Strip> strips, int i, Kit kit, boolean left) {
    var strip = strips.get(i);
    return strip.width() == 1
        && i > 0
        && i < strips.size() - 1
        && (left ? strip.offset() < 0 : strip.offset() > 0)
        && RoadSurface.supportsFixture(kit, strip.paint())
        && betweenWalkAndEdge(strips.get(i - 1), strips.get(i + 1));
  }

  private static boolean betweenWalkAndEdge(RoadDeck.Strip a, RoadDeck.Strip b) {
    return a.use() == Use.WALK && b.use() == Use.EDGE || b.use() == Use.WALK && a.use() == Use.EDGE;
  }

  private static boolean sameStrip(RoadDeck.Strip first, RoadDeck.Strip second) {
    return first.name().equals(second.name())
        && first.use() == second.use()
        && (first.use() != Use.DRIVE || first.offset() == second.offset())
        && first.width() == second.width()
        && first.requested().equals(second.requested())
        && first.paint().equals(second.paint());
  }

  /// The partial layer must be the actual top, with no railing or replacement above it.
  private static boolean partialTop(
      RoadDeck.Column column, Position top, Map<Position, Write> writes) {
    return column.strip().actual().denominator() != 1
        && column.step().isEmpty()
        && placed(writes.get(top))
        && !placed(writes.get(CoveredGround.above(top)));
  }

  private static boolean placed(@Nullable Write write) {
    return write != null && write.action() == 0;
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
