package roadways.authoring;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.DesignLink;
import org.assemblyengine.authoring.api.DesignRow;
import org.assemblyengine.authoring.api.DesignValue;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;
import roadways.RoadDetail;
import urban_infrastructure.Bridge;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.authoring.Supports;

/// A bridge can be visible through a carrier query without being a named input. Prove the
/// dependency from the written design before offering to make it one.
final class BridgeReferences {
  private static final Name ROAD = new Name("road");
  private static final Name FOLLOWS = new Name("follows");
  private static final Name ROADS = new Name("roads");
  private static final Name ROUTE = new Name("route");
  private static final Name INTERCHANGE = new Name("interchange");
  private static final Name START = new Name("start_road");
  private static final Name END = new Name("end_road");

  private final Problem problem;
  private final Name road;
  private final List<Name> written;
  private final Set<Name> additions = new LinkedHashSet<>();
  private final Map<Name, DesignRow> carriers = new HashMap<>();
  private boolean searched;

  BridgeReferences(Problem problem) {
    this.problem = problem;
    var subject = problem.element();
    road = subject.name();
    written = names(subject, RoadDetail.BRIDGES);
  }

  /// Keep the crossing and beside members in the same guarded answer as the span.
  List<DesignRow> carriers(Element host) {
    var link =
        CarrierLine.link(
            host,
            Bridge.KIND,
            List.of(StructureMembers.REMOVE.name(), Bridge.CROSSES.name(), Bridge.BESIDE.name()));
    var rows = problem.incoming(link);
    for (var row : rows) {
      carriers.put(row.name(), row);
    }
    return rows;
  }

  /// A missing neighbor prevents this trial. Keep the complete hand-written instructions even when
  /// the builder can also accept a separate road edit.
  boolean readable(BridgeProposal candidate, StringBuilder summary) {
    var missing = candidate.beside().stream().filter(name -> !written.contains(name)).toList();
    if (missing.isEmpty()) {
      return true;
    }
    candidate.explainUnknown(
        summary,
        " stations " + candidate.line().first() + " to " + candidate.line().last(),
        new Supports.Answer.Unknown(missing.getFirst(), Optional.empty()));
    for (var bridge : missing) {
      if (!safe(bridge)) {
        summary
            .append(" Cannot safely add ")
            .append(bridge.text())
            .append(" to bridges. It may depend on ")
            .append(road.text())
            .append(".");
        return false;
      }
    }
    additions.addAll(missing);
    return false;
  }

  boolean needsEdit() {
    return !additions.isEmpty();
  }

  /// Preserve the author's order, including choices that no longer touch the proposed stretch.
  Optional<DesignEdit.Members> edit(boolean available, StringBuilder summary) {
    if (additions.isEmpty() || !available) {
      if (!written.isEmpty()) {
        checkNames(written, problem.outgoing(link(problem.element())));
      }
      if (!additions.isEmpty()) {
        summary.append(" Solve the road again after accepting its new line to review bridges.");
      }
      return Optional.empty();
    }
    var names = new ArrayList<>(written);
    names.addAll(additions);
    var member = Edit.words(RoadDetail.BRIDGES, names);
    var edit = new DesignEdit.Members(List.of(member));
    var proposed = problem.proposed(edit);
    checkNames(names, proposed.outgoing(link(proposed.element())));
    summary
        .append(" Proposes road member ")
        .append(member.member().text())
        .append(" = ")
        .append(member.text())
        .append(" on ")
        .append(road.text())
        .append(". Solve the named bridges, then solve this road again to check their supports.");
    return Optional.of(edit);
  }

  private static DesignLink link(Element subject) {
    return new DesignLink(
        subject, "urban_infrastructure", Bridge.KIND, RoadDetail.BRIDGES, List.of());
  }

  /// Check the entire list in the same view as the edit, without reading any newly named files.
  private void checkNames(List<Name> expected, List<DesignRow> rows) {
    if (!expected.equals(rows.stream().map(DesignRow::name).toList())) {
      throw new IllegalArgumentException("List only bridges in bridges on " + road.text() + ".");
    }
  }

  /// Walk the actual digest reads. A reference with an unknown kind or an untraceable carrier
  /// cannot establish that the road is independent of this bridge.
  private boolean safe(Name bridge) {
    var pending = new ArrayDeque<Name>();
    var seen = new HashSet<Name>();
    pending.add(bridge);
    while (!pending.isEmpty()) {
      var name = pending.removeFirst();
      if (name.equals(road)) {
        return false;
      }
      if (!seen.add(name)) {
        continue;
      }
      var row = carrier(name);
      if (row != null) {
        if (BridgeCover.removed(row)) {
          return false;
        }
        pending.addAll(row.referenced());
        pending.addAll(words(row, Bridge.CROSSES.name()));
        pending.addAll(words(row, Bridge.BESIDE.name()));
      } else if (!roadInputs(name, pending)) {
        return false;
      }
    }
    return true;
  }

  /// A beside link can reach a bridge outside the contacting decks. Only a road returned by this
  /// worker can be the subject of another carrier question.
  private @Nullable DesignRow carrier(Name name) {
    if (!carriers.containsKey(name) && !searched && problem.peer(ROAD, name).isEmpty()) {
      searched = true;
      for (var host : problem.peers(ROAD)) {
        carriers(host);
      }
    }
    return carriers.get(name);
  }

  /// A host can itself follow a route or an interchange. Both read their named roads.
  private boolean roadInputs(Name name, ArrayDeque<Name> pending) {
    var host = problem.peer(ROAD, name);
    if (host.isEmpty()) {
      return false;
    }
    var element = host.orElseThrow();
    pending.addAll(names(element, RoadDetail.BRIDGES));
    if (!element.has(FOLLOWS)) {
      return true;
    }
    var plan = element.element(FOLLOWS);
    var interchange = problem.peer(INTERCHANGE, plan);
    if (interchange.isPresent()) {
      pending.addAll(names(interchange.orElseThrow(), ROADS));
      return true;
    }
    var route = problem.peer(ROUTE, plan);
    if (route.isEmpty()) {
      return false;
    }
    for (var end : List.of(START, END)) {
      if (route.orElseThrow().has(end)) {
        pending.add(route.orElseThrow().element(end));
      }
    }
    return true;
  }

  private static List<Name> names(Element element, Name member) {
    var names = new ArrayList<Name>();
    if (element.has(member)) {
      for (int i = 0; i < element.count(member); i++) {
        names.add(element.element(member, i));
      }
    }
    return names;
  }

  private static List<Name> words(DesignRow row, Name member) {
    return row.written().get(member) instanceof DesignValue.Words words
        ? words.values()
        : List.of();
  }
}
