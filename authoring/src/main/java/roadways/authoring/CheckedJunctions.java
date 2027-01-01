package roadways.authoring;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.jspecify.annotations.Nullable;
import urban_infrastructure.Solved;

/// Rebuild the shared outline from the design. No proposed winner, accepted surface or peer file
/// can add or remove a column. Keep withdrawn participants for checking historical transfers.
final class CheckedJunctions {
  private static final Name TYPE = new Name("type");
  private static final Name REMOVE = new Name("remove");
  private final Map<Name, RoadDeck> roads = new LinkedHashMap<>();
  private final Map<Name, RoadDeck.Refusal> failures = new LinkedHashMap<>();
  private final Map<Name, JunctionOutline> outlines = new LinkedHashMap<>();
  private final List<Element> peers;
  private final boolean target;

  CheckedJunctions(Problem problem, boolean target) {
    this(problem, target, () -> false, RoadPeers.nearby(problem, target));
  }

  CheckedJunctions(
      Problem problem,
      boolean target,
      BooleanSupplier cancelled,
      RoadPeers.Neighborhood neighbors) {
    this.target = target;
    peers = neighbors.junctions();
    var members = new ArrayList<>(peers);
    if (target) {
      members.add(problem.element());
    }
    members.removeIf(JunctionSpec::removed);
    if (members.isEmpty()) {
      return;
    }

    var types = problem.peers(new Name("junction_type"));
    var site = problem.bounds();
    int clearance = Math.toIntExact(RoadCheck.clearance(problem));
    readRoads(problem, site, neighbors);
    var decks = List.copyOf(roads.values());
    for (var member : members) {
      var spec =
          JunctionSpec.read(
              member,
              types,
              site,
              () -> problem.element().setting(new Name("drive_on")).choiceOrDefault(),
              member.name().equals(problem.element().name()) ? member : null);
      var outline = JunctionOutline.design(spec, decks, failures, site, cancelled);
      outlines.put(spec.name(), outline);
    }
    JunctionOutline.validate(
        problem.element().name(), null, decks, outlines, neighbors.faces(), clearance, cancelled);
  }

  /// The outline needs station intervals and tapered sections. The independently walked RoadBand
  /// still checks the election's strip uses. A broken unrelated road has no deck to contribute.
  private void readRoads(Problem problem, Box site, RoadPeers.Neighborhood neighbors) {
    var types = new LinkedHashMap<Name, Element>();
    for (var type : problem.peers(new Name("road_type"))) {
      types.put(type.name(), type);
    }
    var members = new ArrayList<>(neighbors.inputs());
    if (!target) {
      members.add(problem.element());
    }
    var bare = new ArrayList<RoadDeck>();
    var owner = problem.element();
    var arms = target && !JunctionSpec.removed(owner) ? JunctionSpec.roads(owner) : List.<Name>of();
    for (var member : members) {
      boolean local = owner.name().equals(member.name()) || arms.contains(member.name());
      var deck = deck(member, types, site, local ? owner : null);
      if (deck != null) {
        bare.add(deck);
      }
    }
    var tapers = new RoadTapers(null, bare);
    var ends = new java.util.HashSet<Name>();
    neighbors.ends().forEach(peer -> ends.add(peer.name()));
    for (var road : bare) {
      if (ends.contains(road.name())) {
        continue;
      }
      try {
        roads.put(road.name(), tapers.apply(road));
      } catch (RoadDeck.Refusal invalid) {
        failures.put(road.name(), invalid);
      }
    }
  }

  private @Nullable RoadDeck deck(
      Element member, Map<Name, Element> types, Box site, @Nullable Element owner) {
    try {
      if (member.has(REMOVE) && member.choice(REMOVE) == 1) {
        return null;
      }
      var type = types.get(member.element(TYPE));
      if (type == null) {
        return null;
      }
      long span = Math.max(site.max().x() - site.min().x(), site.max().z() - site.min().z());
      long width = member.integer(new Name("width"));
      if (width > span + 1) {
        return null;
      }
      var deck = RoadDeck.lay(member, type, span + 1, owner);
      CheckedStrips.read(type, width, member, owner);
      deck.requireWithin(site);
      return fitsHost(deck, site) ? deck : null;
    } catch (RoadDeck.Refusal invalid) {
      failures.put(member.name(), invalid);
      return null;
    } catch (IllegalArgumentException | IllegalStateException | ArithmeticException invalid) {
      return null;
    }
  }

  /// Check every layer before allowing the road to participate in the independent election.
  private static boolean fitsHost(RoadDeck deck, Box site) {
    long layers = 0;
    for (var column : deck.columns()) {
      var at = column.at();
      layers += column.top() - at.y() + 1;
      if (at.y() <= site.min().y()
          || at.y() < Solved.MIN_HEIGHT
          || column.top() > Solved.MAX_HEIGHT
          || Math.abs(at.x()) > Solved.MAX_COORDINATE
          || Math.abs(at.z()) > Solved.MAX_COORDINATE
          || layers > RoadBand.MAX_HOST_LAYERS) {
        return false;
      }
    }
    return true;
  }

  boolean target() {
    return target;
  }

  boolean active() {
    return !outlines.isEmpty();
  }

  List<Element> peers() {
    return peers;
  }

  @Nullable JunctionOutline outline(Name name) {
    return outlines.get(name);
  }

  List<JunctionOutline> outlines() {
    return List.copyOf(outlines.values());
  }

  Iterable<RoadDeck> roads() {
    return roads.values();
  }

  @Nullable RoadDeck road(Name name) {
    return roads.get(name);
  }
}
