package roadways.authoring;

import earthworks.authoring.Formation;
import earthworks.authoring.VanillaTraits;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import org.assemblyengine.authoring.api.Builder;
import org.assemblyengine.authoring.api.LoweredCell;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.StopSubject;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.Firmness;
import org.assemblyengine.extension.api.space.BlockState;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// Cross-check one road's finished blocks against verified history and the current election.
/// History identifies the old participants. Only the Engine can identify a live builder.
final class HandoverCheck {
  private final Problem problem;
  private final Name road;
  private final MeetingCheck meeting;
  private final Map<Position, RoadMeeting.Witness> witnesses;
  private final Map<Position, LoweredCell> cells;
  private final Function<Position, Formation.Claim> claims;

  HandoverCheck(
      Problem problem,
      MeetingCheck meeting,
      RoadMeeting evidence,
      Map<Position, LoweredCell> cells,
      Function<Position, Formation.Claim> claims) {
    this.problem = problem;
    this.road = problem.element().name();
    this.meeting = meeting;
    this.witnesses = evidence.witnesses();
    this.cells = cells;
    this.claims = claims;
  }

  /// A keeper keeps the original when a different road wins. Only a departing keeper may pass that
  /// claim to the new winner. A retired layer must be outside every current winning deck.
  Stop custody() {
    var remove = new Name("remove");
    boolean departing = problem.element().has(remove) && problem.element().choice(remove) == 1;
    for (var entry : new TreeMap<>(witnesses).entrySet()) {
      var at = entry.getKey();
      var witness = entry.getValue();
      var claim = claims.apply(at);
      boolean covered = meeting.covers(at);
      if (witness.retired() && covered) {
        return stop(
            at,
            "The ground record would give back a covered cell. Solve the winning road "
                + "again before restoring this layer.");
      }
      if (claim != null && !claim.original().equals(witness.original())) {
        return stop(
            at,
            "The ground record has a different original block here. Restore its "
                + "matching saved history and solve again.");
      }
      if (!road.equals(witness.keeper())) {
        var failure = foreignCustody(at, witness, claim);
        if (failure != null) {
          return failure;
        }
        continue;
      }
      if (covered && !departing && claim == null) {
        return stop(
            at,
            "The road has lost its claim under a covered cell. Restore the ground "
                + "record and solve the keeper again.");
      }
      if (witness.retired() && !validRetirement(at, witness, claim)) {
        return stop(
            at,
            "The road must give back the recorded original here. Check the ground "
                + "record and solve the keeper again.");
      }
    }
    return null;
  }

  private boolean validRetirement(Position at, RoadMeeting.Witness witness, Formation.Claim claim) {
    var cell = cells.get(at);
    return cell == null || restores(at, cell) || continuesPlantClear(at, witness, claim);
  }

  /// A repeated solve can still need the upper clear while the lower half is under the deck. Keep
  /// this exception separate from restoration so it never authorizes a foreign replacement.
  private boolean continuesPlantClear(
      Position at, RoadMeeting.Witness witness, Formation.Claim claim) {
    var cell = cells.get(at);
    var original = witness.original();
    if (claim == null
        || claim.holding() != Formation.Holding.HELD
        || !road.equals(witness.writer())
        || !cell.state().equals(witness.target())
        || !RoadCheck.air(cell.state())
        || cell.part().isPresent()
        || !"upper".equals(original.properties().get("half"))
        || !meeting.guardedVegetation(at, original)) {
      return false;
    }

    return replacesLowerHalf(new Position(at.x(), at.y() - 1, at.z()), original);
  }

  /// A keeper owes the upper half while this road's solid deck occupies the matching lower half.
  /// The lower ground record can predate the captured deck, so use its verified original.
  boolean owedUpperHalf(Position at, BlockState upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var placement = cells.get(below);
    var lower = witnesses.get(below);
    return lower != null
        && !lower.retired()
        && meeting.roadExists(lower.keeper())
        && plantPair(upper, lower.original())
        && meeting.writesDeck(below)
        && placement != null
        && placement.part().isPresent()
        && RoadLanes.bearing(placement.state());
  }

  private static boolean plantPair(BlockState upper, BlockState lower) {
    return VanillaTraits.foliage().contains(upper.block())
        && RoadCheck.waterLevel(upper) == null
        && "upper".equals(upper.properties().get("half"))
        && lower.block().equals(upper.block())
        && "lower".equals(lower.properties().get("half"))
        && RoadCheck.waterLevel(lower) == null;
  }

  /// The lower block must still be part of this road's winning deck. Its ground record can belong
  /// to a different keeper when the lower block passed between roads.
  private boolean replacesLowerHalf(Position below, BlockState upper) {
    var placement = cells.get(below);
    var lower = lowerOriginal(below);
    return meeting.writesDeck(below)
        && placement != null
        && placement.part().isPresent()
        && !RoadCheck.air(placement.state())
        && lower != null
        && lower.block().equals(upper.block())
        && "lower".equals(lower.properties().get("half"))
        && meeting.guardedVegetation(below, lower);
  }

  private BlockState lowerOriginal(Position below) {
    var claim = claims.apply(below);
    if (claim != null) {
      return claim.holding() == Formation.Holding.HELD ? claim.original() : null;
    }
    var witness = witnesses.get(below);
    return witness != null
            && !witness.retired()
            && !road.equals(witness.keeper())
            && meeting.roadExists(witness.keeper())
        ? witness.original()
        : null;
  }

  /// A new writer can take a departing keeper's claim, but never its retired restoration.
  private Stop foreignCustody(Position at, RoadMeeting.Witness witness, Formation.Claim claim) {
    if (witness.retired() && cells.containsKey(at)) {
      return stop(
          at,
          "Only " + witness.keeper().text() + " can restore this layer. Solve the keeper again.");
    }
    if (claim != null
        && !(meeting.departing(witness.keeper())
            && meeting.writesDeck(at)
            && claim.holding() == Formation.Holding.HELD)) {
      return stop(
          at,
          "The ground record belongs to "
              + witness.keeper().text()
              + ". Let that road keep its claim and solve both roads again.");
    }
    return null;
  }

  /// A clear can be a restoration of air or an owed plant. A placement needs the restore tag,
  /// yielding earth and the exact original.
  boolean restores(Position at, LoweredCell cell) {
    var witness = witnesses.get(at);
    if (witness == null
        || !witness.retired()
        || !road.equals(witness.keeper())
        || meeting.covers(at)) {
      return false;
    }
    var claim = claims.apply(at);
    if (claim == null || !claim.original().equals(witness.original())) {
      return false;
    }
    if (RoadCheck.air(cell.state())) {
      return claim.holding() == Formation.Holding.OWED
          || claim.holding() == Formation.Holding.GIVING_BACK && RoadCheck.air(witness.original());
    }
    return claim.holding() == Formation.Holding.GIVING_BACK
        && cell.state().equals(witness.original())
        && cell.part()
            .filter(part ->
                part.tag().equals("restore")
                    && part.role().spatialClass() == SpatialClass.EARTH
                    && part.firmness().orElse(null) == Firmness.YIELDING
                    && part.payload().isEmpty())
            .isPresent();
  }

  /// An accepted write is not proof of ownership. Without a live answer or transfer, only the
  /// unchanged original may go through the normal natural-ground test.
  boolean conflicts(Position at, BlockState before, boolean own) {
    var witness = witnesses.get(at);
    if (witness == null) {
      return false;
    }
    if (own) {
      return !matches(witness, before) && !settled(witness, before, road);
    }
    return !before.equals(witness.original());
  }

  /// A changed foreign block needs the exact accepted state and an applicable live builder.
  boolean permits(Position at, BlockState before, Builder builder) {
    var witness = witnesses.get(at);
    if (witness == null) {
      return false;
    }
    if (meeting.writesDeck(at)) {
      return provesBuilder(at, before, witness, builder);
    }
    return restores(at, cells.get(at))
        && (provesBuilder(at, before, witness, builder)
            || builder == null && priorClear(at, witness, before));
  }

  /// An indexed clear can leave no builder on air. Only its keeper may restore the original over
  /// the exact cleared state. A pending debt may have no current writer.
  private boolean priorClear(Position at, RoadMeeting.Witness witness, BlockState before) {
    return RoadCheck.air(before)
        && before.equals(witness.target())
        && (witness.writer() == null || road.equals(witness.writer()) || pairedClear(at, witness));
  }

  /// The last writer cleared the upper half when it covered the lower one. Only the keeper
  /// returning both originals together can use that writer's clear without a live air builder.
  private boolean pairedClear(Position at, RoadMeeting.Witness upper) {
    var below = new Position(at.x(), at.y() - 1, at.z());
    var lower = witnesses.get(below);
    var restoration = cells.get(below);
    return meeting.roadExists(upper.writer())
        && lower != null
        && upper.writer().equals(lower.writer())
        && plantPair(upper.original(), lower.original())
        && cells.get(at).state().equals(upper.original())
        && restoration != null
        && restoration.state().equals(lower.original())
        && restores(below, restoration);
  }

  /// Another keeper can take back its old railing after this road solves. The actual owner must
  /// still be known, and the old block must be outside the winning deck at this elevation.
  boolean retiring(Position at, BlockState before) {
    var witness = witnesses.get(at);
    if (witness == null
        || !witness.retired()
        || witness.keeper().equals(road)
        || !meeting.roadExists(witness.keeper())
        || meeting.covers(at)
        || RoadCheck.waterLevel(before) != null) {
      return false;
    }
    if (problem.world().hasBlockEntity((int) at.x(), (int) at.y(), (int) at.z())) {
      return false;
    }
    var positions = List.of(at);
    var builder = problem.builders(positions).get(at);
    if (builder == null && problem.ownBlocks(positions).contains(at)) {
      return settled(witness, before, road)
          || matches(witness, before)
              && (road.equals(witness.writer())
                  || road.equals(witness.observedBuilder()) && before.equals(witness.witnessed()));
    }
    return provesBuilder(at, before, witness, builder);
  }

  private static boolean matches(RoadMeeting.Witness witness, BlockState before) {
    return before.equals(witness.target())
        || before.equals(witness.witnessed())
        || before.equals(witness.applied());
  }

  /// Neighbor updates can change a verified predecessor's properties. Only its live builder can
  /// vouch for the exact settled state. It cannot extend the scope of a transfer.
  private static boolean settled(RoadMeeting.Witness witness, BlockState before, Name builder) {
    return builder.equals(witness.writer())
        && builder.equals(witness.observedBuilder())
        && !builder.equals(witness.transferredFrom())
        && witness.target() != null
        && before.block().equals(witness.target().block())
        && before.equals(witness.settled());
  }

  private boolean provesBuilder(
      Position at, BlockState before, RoadMeeting.Witness witness, Builder builder) {
    if (builder == null) {
      return matches(witness, before) && transfer(at, before, witness);
    }
    var name = builder.element();
    if (!meeting.roadExists(name)) {
      return false;
    }
    if (settled(witness, before, name)) {
      return true;
    }
    if (!matches(witness, before)) {
      return false;
    }
    return name.equals(witness.writer())
        || name.equals(witness.keeper())
        || meeting.joins(at, name)
        || name.equals(witness.observedBuilder()) && before.equals(witness.witnessed())
        || name.equals(witness.transferredFrom()) && transfer(at, before, witness);
  }

  /// A transfer is specific to its position and state. Its successor must still participate in the
  /// meeting or be the recorded writer or keeper of this particular block.
  private boolean transfer(Position at, BlockState before, RoadMeeting.Witness witness) {
    var successor = witness.successor();
    var from = witness.transferredFrom();
    if (from == null
        || successor == null
        || from.equals(successor)
        || !before.equals(witness.transferredState())
        || !meeting.roadExists(successor)) {
      return false;
    }
    return successor.equals(witness.writer())
        || successor.equals(witness.keeper())
        || meeting.joins(at, successor)
        || successor.equals(road) && meeting.writesDeck(at);
  }

  private Stop stop(Position at, String reason) {
    return new Stop(reason, new Box(at, at), new StopSubject(road, new Name("line")));
  }
}
