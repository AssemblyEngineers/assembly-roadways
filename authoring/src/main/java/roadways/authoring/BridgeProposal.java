package roadways.authoring;

import earthworks.authoring.Refusal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.Lowered;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.SpatialClass;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.assemblyengine.extension.api.space.Position;
import urban_infrastructure.Bridge;
import urban_infrastructure.HostSlots;
import urban_infrastructure.Solved;
import urban_infrastructure.StructureMembers;
import urban_infrastructure.StructureRoles;
import urban_infrastructure.authoring.Ground;
import urban_infrastructure.authoring.KeepOut;
import urban_infrastructure.authoring.StructureEdit;
import urban_infrastructure.authoring.StructureLine;
import urban_infrastructure.authoring.StructureType;
import urban_infrastructure.authoring.Supports;
import urban_infrastructure.authoring.TypeDeck;
import urban_infrastructure.authoring.TypeRequest;
import urban_infrastructure.authoring.TypeSupports;

/// The proposed stretch on the edited road. Its deck cells are the new held claims, including the
/// host's cells outside the stretch. The crossing list carries each lower road's whole surface.
record BridgeProposal(
    Name road,
    Name type,
    StructureLine line,
    TypeDeck deck,
    Set<Position> carriedCells,
    List<Supports.Below> below,
    Map<Name, TypeSupports.Supply> supplies,
    List<Name> beside,
    Set<Name> bridges,
    Rational maxGrade,
    boolean inWater) {
  static final Name FOLLOWS = new Name("follows");
  private static final Rational DEFAULT_GRADE = new Rational(1, 6);

  private static final Member KIT = Member.optional(Member.kitFile(new Name("bridge_kit")));

  /// Use the choices of the proposed edit, with no span override, gaps or boxes of its own.
  TypeSupports.Settled settle(Problem problem, Element host, StructureType bridgeType) {
    var choices =
        new TypeRequest.Choices(
            OptionalLong.empty(),
            Optional.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            OptionalLong.empty(),
            Optional.empty(),
            maxGrade,
            1,
            List.of());
    var kit = host.kitOrDefault(KIT);
    var path =
        host.has(KIT.name()) ? Optional.<String>empty() : Optional.of(StructureMembers.DEFAULT_KIT);
    // The Engine lowers these probes as the road. No layout part uses the fixture role.
    var roles = CarrierLine.roles();
    var request =
        new TypeRequest(
                line,
                problem::lower,
                kit,
                Ground.level(problem.bounds().min().y()),
                roles,
                deck,
                choices,
                path)
            .keeping(new KeepOut(road, List.of(), List.of()));
    // The trial must see each dependency. Only the actual crossings go into the edit's crosses.
    var dependencies = new ArrayList<>(below);
    for (var neighbor : beside) {
      dependencies.add(neighbor(problem, neighbor));
    }
    return TypeSupports.of(bridgeType, request)
        .settle(
            problem,
            problem.world(),
            carriedCells,
            dependencies,
            inWater,
            bridges,
            Optional.empty(),
            supplies);
  }

  /// Give Infrastructure exactly the placed blocks it checks against the neighbor's solved file.
  /// Exclude clears and returned earth. A sweep contributes its lowered cells as well.
  private Supports.Below neighbor(Problem problem, Name name) {
    var roles = CarrierLine.roles();
    try {
      var bridge = problem.named(name);
      var bytes = StructureMembers.solvedFile(bridge);
      // A direct solve can be requested before the bridge has caught up with its host.
      Solved.read(
          bytes.duplicate(),
          StructureRoles.ALL,
          Bridge.inputs(bridge),
          StructureMembers.formationFile(bridge));
      var file =
          HostSlots.read(
              bytes,
              List.of(
                  roles.body(),
                  roles.surface(),
                  roles.edge(),
                  roles.fixture(),
                  StructureRoles.GROUND));
      var cells = new ArrayList<Position>();
      for (var cell : file.cells()) {
        var part = cell.part();
        if (part != null && part.role().spatialClass() != SpatialClass.EARTH) {
          cells.add(cell.at());
        }
      }
      var sweep = file.line();
      if (sweep != null) {
        if (!(problem.lower(List.of(sweep.sweep())) instanceof Lowered lowered)) {
          throw new LoweringRefusal("Cannot lower the neighboring bridge.");
        }
        cells.addAll(lowered.cells().keySet());
      }
      return new Supports.Below(name, Supports.Below.Kind.BESIDE, cells);
    } catch (LoweringRefusal | IllegalStateException | IllegalArgumentException unavailable) {
      throw new Refusal(
          "Cannot read solved supports of "
              + name.text()
              + ". Solve that bridge first or write the bridge by hand with "
              + manualDependencies(name)
              + ".",
          problem.bounds());
    }
  }

  /// The whole grade of a leg applies wherever the stretch contains two of its stations.
  static Rational grade(RoadDeck road, int first, int last) {
    var exact = exactGrade(road, first, last);
    return exact.numerator() * 6 > exact.denominator() ? exact : DEFAULT_GRADE;
  }

  /// The largest grade of all written legs that contribute to this stretch.
  static Rational exactGrade(RoadDeck road, int first, int last) {
    long rise = 0;
    long run = 1;
    for (int i = 1; i < road.corners().size(); i++) {
      int start = road.cornerStations().get(i - 1);
      int end = road.cornerStations().get(i);
      if (end <= first || start >= last) {
        continue;
      }
      long change = Math.abs(road.corners().get(i).y() - road.corners().get(i - 1).y());
      if (change * run > rise * (end - start)) {
        rise = change;
        run = end - start;
      }
    }

    long divisor = BigInteger.valueOf(rise).gcd(BigInteger.valueOf(run)).longValueExact();
    return new Rational(rise / divisor, run / divisor);
  }

  /// Each reservation must be spent, so ask for a name only after a final placement.
  Optional<DesignEdit.NewElement> offer(
      Problem problem, Element host, Supports.Answer answer, StringBuilder summary) {
    String stretch = " stations " + line.first() + " to " + line.last();
    if (answer instanceof Supports.Answer.Unknown unknown) {
      explainUnknown(summary, stretch, unknown);
      return Optional.empty();
    }
    if (answer instanceof Supports.Answer.Refused refused) {
      summary
          .append(" Bridge ")
          .append(type.text())
          .append(" cannot stand at")
          .append(stretch)
          .append(".");
      for (var rejection : refused.rejections()) {
        summary
            .append(" At station ")
            .append(rejection.station())
            .append(", ")
            .append(reason(rejection.reason()));
        rejection.crossed().ifPresent(name -> summary.append(" (").append(name.text()).append(")"));
        summary
            .append(" from ")
            .append(RoadDeck.Refusal.coordinates(rejection.box().min()))
            .append(" to ")
            .append(RoadDeck.Refusal.coordinates(rejection.box().max()))
            .append(".");
      }
      if (refused.rejections().stream()
          .anyMatch(rejection ->
              "unnamed".equals(rejection.reason()) || "built".equals(rejection.reason()))) {
        summary.append(
            " If a previous bridge might be in the way, check the last built design and the block's location."
                + " If you confirm it is that bridge, restore its design, solution files and solver store."
                + " Set remove = yes on the bridge, solve and review the plan, then apply the removal."
                + " Capture the result and verify the bridge is out before deleting it from the design."
                + " See the bridge removal example in docs/types.md.");
      }
      if (!host.has(FOLLOWS)) {
        summary.append(placeConflict());
      }
      return Optional.empty();
    }

    if (!(answer instanceof Supports.Answer.Placed)) {
      throw new IllegalArgumentException("A bridge needs a final support answer.");
    }
    String conflict = host.has(FOLLOWS) ? "" : placeConflict();
    if (!conflict.isEmpty()) {
      summary
          .append(" Add bridge ")
          .append(type.text())
          .append(" by hand at")
          .append(stretch)
          .append(".")
          .append(conflict);
      return Optional.empty();
    }
    var edit = edit(problem, host, problem.firstUnused(names()));
    summary
        .append(" Proposes bridge ")
        .append(edit.name().text())
        .append(" at")
        .append(stretch)
        .append(".");
    if (!beside.isEmpty()) {
      summary.append(
          " Solve the bridges named in beside first. Support clearance depends on their solved"
              + " supports and must be checked when solving this bridge.");
    }
    return Optional.of(edit);
  }

  /// A peer's name alone gives no evidence of its supports. Leave the bridge to its own solve.
  void explainUnknown(StringBuilder summary, String stretch, Supports.Answer.Unknown unknown) {
    summary
        .append(" Cannot check supports for bridge ")
        .append(type.text())
        .append(" at")
        .append(stretch)
        .append(". ")
        .append(unknown.element().text());
    if (unknown.at().isEmpty()) {
      summary
          .append(" is not named by this road and its solved blocks are unavailable. Write the")
          .append(" bridge by hand with ")
          .append(manualDependencies(unknown.element()))
          .append(" and solve the bridge to check its supports.");
      return;
    }
    summary
        .append(" built a block at ")
        .append(RoadDeck.Refusal.coordinates(unknown.at().orElseThrow()))
        .append(". Check the last built design for this element and move the span or choose")
        .append(" a bridge type with supports clear of the block.");
  }

  /// Give the complete lists for the stretch, even if only one dependency stopped the trial.
  private String manualDependencies(Name missing) {
    var members = new ArrayList<String>();
    if (!below.isEmpty()) {
      members.add(
          "crosses = ["
              + String.join(", ", below.stream().map(b -> b.name().text()).toList())
              + "]");
    }
    if (!beside.isEmpty()) {
      members.add("beside = [" + String.join(", ", beside.stream().map(Name::text).toList()) + "]");
    }
    if (members.isEmpty()) {
      return "crosses = [" + missing.text() + "]";
    }
    return String.join(" ", members);
  }

  /// Translate the public Supports reason words, retaining the place and the crossed element.
  private static String reason(String code) {
    return switch (code) {
      case "over_road" -> "a support would enter a road or its clearance";
      case "over_water" -> "a support would not clear water";
      case "in_water" -> "a support would stand in water";
      case "keep" -> "a support would enter a keep box";
      case "protected" -> "a support would enter a protected box";
      case "built" -> "a support would hit an existing structure";
      case "no_bearing" -> "a support has no bearing ground";
      case "on_ground" -> "the ground takes the legs or leaves a cap unsupported";
      case "loose_cap" -> "a cap would be unsupported";
      case "unnamed" -> "an unnamed block is in the way";
      case "spacing" -> "the supports cannot keep their spacing";
      case "max_span" -> "the span exceeds the type's limit";
      case "clearance" -> "the bridge would not clear the road or water";
      case "long" -> "a support would be longer than the bridge";
      case "uncaptured" -> "the capture misses a required cell";
      default -> code;
    };
  }

  /// An exact place wins over every other distance. Equal positions resolve to the first station.
  private String placeConflict() {
    var stations = line.stations();
    int from = stations.indexOf(stations.get(line.first()));
    int to = stations.indexOf(stations.get(line.last()));
    if (from == line.first() && to == line.last()) {
      return "";
    }
    return " Its end places resolve to stations "
        + from
        + " and "
        + to
        + ". Use from and to to select the intended stations.";
  }

  /// The Engine checks the whole site, including other jobs and earlier selections.
  List<Name> names() {
    return CarrierLine.names(road, Bridge.KIND, line.first());
  }

  /// Write only the members a builder would give a new carried bridge.
  DesignEdit.NewElement edit(Problem problem, Element host, Name name) {
    var members =
        CarrierLine.members(road, type, line, Bridge.CROSSES.name(), below, host.has(FOLLOWS));
    if (!beside.isEmpty()) {
      members.add(Edit.words(Bridge.BESIDE.name(), beside));
    }
    if (inWater) {
      members.add(Edit.word(Bridge.IN_WATER.name(), new Name("yes")));
    }
    if (!DEFAULT_GRADE.equals(maxGrade)) {
      members.add(CarrierLine.gradeMember(maxGrade));
    }
    if (host.has(KIT.name())) {
      members.add(
          Edit.string(StructureMembers.KIT.name(), problem.kitReference(KIT).orElseThrow()));
    }
    return StructureEdit.of(StructureEdit.Kind.BRIDGE, name, members);
  }
}
