package roadways.authoring;

import earthworks.authoring.Refusal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.extension.api.Name;
import urban_infrastructure.StructureMembers;

/// Match a following road's uncovered stations to existing bridges without editing their files.
final class BridgeAdvice {
  /// The inclusive ends that a new trial would use, including any available banks.
  record Span(int first, int last) {
    boolean needsBridge(BitSet owned, BitSet occupied) {
      int station = owned.nextSetBit(first);
      while (station >= 0 && station <= last) {
        if (!occupied.get(station)) {
          return true;
        }
        station = owned.nextSetBit(station + 1);
      }
      return false;
    }
  }

  /// A refused station range can still identify a stretch after the road shortens. A refused place
  /// has no reliable station on the new line.
  private record Carrier(
      Name name, long first, long last, List<String> places, boolean repairable) {
    boolean overlaps(Span span) {
      return first <= span.last() && last >= span.first();
    }
  }

  private final List<Carrier> carriers = new ArrayList<>();

  /// Only remove the place members that the builder wrote. Either end may use a station.
  private static List<String> places(DesignRow row) {
    var places = new ArrayList<String>();
    for (var member : List.of(StructureMembers.FROM_AT.name(), StructureMembers.TO_AT.name())) {
      if (row.written().containsKey(member)) {
        places.add(member.text());
      }
    }
    return places;
  }

  void resolved(BridgeCover bridge, DesignRow row) {
    carriers.add(
        new Carrier(bridge.name(), bridge.line().first(), bridge.line().last(), places(row), true));
  }

  /// A grade or other line refusal still blocks a duplicate offer. Only a stop on an end justifies
  /// setting new stations in response to a refused bridge.
  void refused(DesignRow row, int last, Refusal refusal) {
    var written = row.written();
    var places = places(row);
    boolean repairable =
        refusal
            .stopped()
            .stops()
            .getFirst()
            .subject()
            .map(subject ->
                List.of(
                        StructureMembers.FROM.name(),
                        StructureMembers.TO.name(),
                        StructureMembers.FROM_AT.name(),
                        StructureMembers.TO_AT.name())
                    .contains(subject.member()))
            .orElse(false);
    long from =
        written.get(StructureMembers.FROM.name()) instanceof DesignValue.IntegerValue value
            ? value.value()
            : 0;
    long to =
        written.get(StructureMembers.TO.name()) instanceof DesignValue.IntegerValue value
            ? value.value()
            : last;
    carriers.add(
        new Carrier(
            row.name(),
            places.isEmpty() ? from : -1,
            places.isEmpty() ? to : -1,
            places,
            repairable));
  }

  /// A gap in an existing stretch needs a repair, not a second bridge. Reserve only the affected
  /// span, leaving unrelated stretches available for their own trials.
  void check(
      List<Span> spans, BitSet owned, BitSet occupied, BitSet reserved, StringBuilder summary) {
    if (carriers.isEmpty()) {
      return;
    }
    var unmatched =
        carriers.stream().filter(carrier -> spans.stream().noneMatch(carrier::overlaps)).toList();
    var gaps = spans.stream().filter(span -> span.needsBridge(owned, occupied)).toList();
    for (var span : gaps) {
      var matches = carriers.stream().filter(carrier -> carrier.overlaps(span)).toList();
      if (matches.isEmpty()) {
        matches = unmatched;
      } else if (gaps.size() == 1 && !unmatched.isEmpty()) {
        var competing = new ArrayList<>(matches);
        competing.addAll(unmatched);
        matches = competing;
      }
      if (matches.isEmpty()) {
        continue;
      }
      reserved.set(span.first(), span.last() + 1);
      if (matches.size() == 1 && unique(matches.getFirst(), span, spans, gaps)) {
        var carrier = matches.getFirst();
        if (carrier.repairable()) {
          advise(carrier, span, summary);
        }
      } else {
        summary.append(" Check the ends of bridge");
        if (matches.size() > 1) {
          summary.append("s");
        }
        summary
            .append(" ")
            .append(String.join(", ", matches.stream().map(c -> c.name().text()).toList()))
            .append(" for stations ")
            .append(span.first())
            .append(" to ")
            .append(span.last())
            .append(
                ". The replacement is ambiguous. Choose which bridge should carry this stretch.");
      }
    }
  }

  /// A bridge spanning more than one stretch may have been intended to carry both. A detached
  /// bridge can only be matched by elimination when just one uncovered stretch remains.
  private static boolean unique(Carrier carrier, Span span, List<Span> spans, List<Span> gaps) {
    if (span.first() == span.last()) {
      return false;
    }
    if (carrier.overlaps(span)) {
      return spans.stream().filter(carrier::overlaps).count() == 1;
    }
    return gaps.size() == 1;
  }

  private static void advise(Carrier carrier, Span span, StringBuilder summary) {
    summary
        .append(" Bridge ")
        .append(carrier.name().text())
        .append(" no longer carries the whole hanging stretch. ");
    if (!carrier.places().isEmpty()) {
      summary.append("Remove ").append(String.join(" and ", carrier.places())).append(". ");
    }
    summary
        .append("Write from = ")
        .append(span.first())
        .append(" to = ")
        .append(span.last())
        .append(" on bridge ")
        .append(carrier.name().text())
        .append(".");
  }
}
