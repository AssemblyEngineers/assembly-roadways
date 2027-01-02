package roadways.authoring;

import earthworks.authoring.Refusal;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.TreeMap;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.authoring.StructureType;

/// Read written tunnels from the captured design and review uncovered stretches on the finished
/// road. A written range keeps its owner's choice of tunnel, including when proposals are disabled.
final class TunnelReview {
  static final Name TYPE = roadways.RoadDetail.TUNNEL_TYPE;
  private static final Name STRUCTURES = new Name("structures");
  private final List<DesignEdit.NewElement> edits = new ArrayList<>();
  private final BitSet occupied = new BitSet();
  private final BitSet owned = new BitSet();
  private final StringBuilder summary = new StringBuilder();
  private final Problem problem;
  private final Element target;
  private final @Nullable RoadDeck deck;
  private final RoadPlacement placement;
  private final int clearance;
  private final List<RoadCrossings> crossings;
  private final TreeMap<Integer, List<RoadDeck.Column>> columns = new TreeMap<>();

  private TunnelReview(
      Problem problem,
      Element target,
      @Nullable RoadDeck deck,
      RoadPlacement placement,
      List<RoadCrossings> crossings,
      int clearance) {
    this.problem = problem;
    this.target = target;
    this.deck = deck;
    this.placement = placement;
    this.clearance = clearance;
    this.crossings = crossings;
  }

  /// Existing carriers can take standing stations too. Inspect them before deciding which high
  /// ground needs a new tunnel, even if the road has no tunnel_type.
  static TunnelReview read(
      Problem captured,
      Element target,
      @Nullable RoadDeck deck,
      RoadPlacement placement,
      List<RoadCrossings> crossings,
      RoadGround ground,
      RoadHistory history,
      int clearance) {
    var review = new TunnelReview(captured, target, deck, placement, crossings, clearance);
    if (deck == null) {
      return review;
    }
    for (var column : deck.ownedColumns()) {
      int station = column.station();
      review.columns.computeIfAbsent(station, _ -> new ArrayList<>()).add(column);
      if (ground.support(station) == 3) {
        review.owned.set(station);
      }
    }
    review.existing(captured.element(), target);
    for (var crossing : crossings) {
      var lower = crossing.lower();
      if (!lower.name().equals(target.name())) {
        review.existing(lower, lower);
      }
    }
    if (target.has(TYPE) && (!target.has(STRUCTURES) || target.choice(STRUCTURES) == 0)) {
      review.propose(ground, history);
    }
    return review;
  }

  List<DesignEdit.NewElement> edits() {
    return List.copyOf(edits);
  }

  String notice() {
    return summary.toString();
  }

  /// A losing station never demands its own carrier.
  String need(int first, int end) {
    int station = owned.nextSetBit(first);
    if (station < 0 || station >= end) {
      return ". This road holds no columns here.";
    }
    while (station >= 0 && station < end) {
      if (!occupied.get(station)) {
        if (!target.has(TYPE) && (!target.has(STRUCTURES) || target.choice(STRUCTURES) == 0)) {
          return ". Needs a tunnel. Set tunnel_type or write the tunnel by hand.";
        }
        return ". Needs a tunnel.";
      }
      station = owned.nextSetBit(station + 1);
    }
    return ". Covered by an existing tunnel.";
  }

  /// The guarded query must use the captured subject. Resolve the ends against the road that will
  /// actually be offered, including a follower's revised line and radius.
  private void existing(Element subject, Element host) {
    for (var row : problem.incoming(CarrierLine.tunnelLink(subject))) {
      try {
        var tunnel = TunnelCover.read(problem, host, row);
        var line = tunnel.line();
        if (host.name().equals(target.name())) {
          Objects.requireNonNull(deck).requireCarrierRoom(line.first(), line.last());
          checkExisting(tunnel);
          occupied.set(line.first(), line.last() + 1);
        }
        for (var crossing : crossings) {
          if (!crossing.lower().name().equals(host.name())) {
            continue;
          }
          int station = crossing.lowerStations().nextSetBit(line.first());
          var upper = crossing.upper().name();
          if (station >= 0 && station <= line.last() && !tunnel.crosses().contains(upper)) {
            summary
                .append(" Add ")
                .append(upper.text())
                .append(" to crosses of tunnel ")
                .append(tunnel.name().text())
                .append(".");
          }
        }
      } catch (Refusal refused) {
        summary
            .append(" Check tunnel ")
            .append(row.name().text())
            .append(". ")
            .append(refused.getMessage());
      }
    }
  }

  /// A carrier's type is accessible only when the road names it directly. A written tunnel may
  /// override its width, and an omitted type uses the tunnel kind's registered default.
  private void checkExisting(TunnelCover tunnel) {
    var line = tunnel.line();
    var carried = stretch(line.first(), line.last());
    if (target.has(TYPE) && target.element(TYPE).equals(tunnel.type())) {
      StructureType.read(problem, tunnel.type(), StructureType.Kind.TUNNEL);
      TunnelRoom.check(
          Objects.requireNonNull(deck),
          carried,
          placement,
          clearance,
          problem.named(tunnel.type()),
          tunnel.width(),
          line.first());
    }
  }

  /// Keep losing stations inside each run with an owned column. Split at every existing carrier.
  private void propose(RoadGround ground, RoadHistory history) {
    var active = Objects.requireNonNull(deck);
    var needed = new BitSet();
    for (int station = 0; station < active.stations().size(); station++) {
      if (ground.support(station) == 3 && !occupied.get(station)) {
        needed.set(station);
      }
    }
    if (!needed.intersects(owned)) {
      return;
    }

    var name = target.element(TYPE);
    try {
      var type = StructureType.read(problem, name, StructureType.Kind.TUNNEL);
      var element = problem.named(name);
      var held = placement.parts().keySet();
      for (int first = needed.nextSetBit(0); first >= 0; first = needed.nextSetBit(first + 1)) {
        int last = needed.nextClearBit(first) - 1;
        int winner = owned.nextSetBit(first);
        if (winner >= 0 && winner <= last) {
          var room =
              TunnelRoom.check(
                  active,
                  stretch(first, last),
                  placement,
                  clearance,
                  element,
                  OptionalLong.empty(),
                  first);
          requireNoOverhead(first, last);
          if (first == last) {
            room.checkCover(type, history);
            summary
                .append(" A tunnel at station ")
                .append(first)
                .append(" needs at least two stations. Allow a deeper cut or choose another line.");
          } else {
            var line = TunnelProposal.stretch(problem, target, active, first, last);
            var grade = BridgeProposal.exactGrade(active, first, last);
            var candidate = new TunnelProposal(type, line, grade);
            candidate.check(problem, target, held);
            edits.add(candidate.offer(problem, target, summary));
          }
        }
        first = last;
      }
    } catch (Refusal refused) {
      throw refused.at(new StopSubject(target.name(), TYPE));
    }
  }

  private List<RoadDeck.Column> stretch(int first, int last) {
    return columns.subMap(first, true, last, true).values().stream().flatMap(List::stream).toList();
  }

  /// The written deck alone cannot tell the tunnel where the upper road's formation reaches.
  private void requireNoOverhead(int first, int last) {
    for (var crossing : crossings) {
      if (!crossing.lower().name().equals(target.name())) {
        continue;
      }
      int station = crossing.lowerStations().nextSetBit(first);
      if (station >= 0 && station <= last) {
        throw new RoadDeck.Refusal(
            new StopSubject(target.name(), TYPE),
            Objects.requireNonNull(deck).stations().get(station),
            "The tunnel needs the formation of "
                + crossing.upper().name().text()
                + " to check the ground under the crossing. Add the tunnel by hand with"
                + " crosses and solve it before building.");
      }
    }
  }
}
