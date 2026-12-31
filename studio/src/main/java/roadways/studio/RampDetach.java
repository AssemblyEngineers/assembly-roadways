package roadways.studio;

import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.SiteFiles;
import org.jspecify.annotations.Nullable;

/// The selected road's explicit link to one named interchange turn. The whole-document guard
/// prevents a review from overwriting a later edit to this or another road in the same file.
record RampDetach(String owner, String turn, ProposedEdits.Proposal proposal) {
  static final String CONSEQUENCE =
      "Detach to keep this line and its radii when the interchange moves. You can then reshape the ramp.";

  static @Nullable RampDetach forRoad(
      SiteFiles files,
      RoadTypes types,
      String file,
      String text,
      Design.Block road,
      Map<String, Design.Value> fields)
      throws InterruptedException {
    var link = fields.get("follows");
    if (!types.complete()
        || link == null
        || !fields.containsKey("move")
        || types.ambiguous(road.name())) return null;
    var source = types.element(road.name());
    if (source == null
        || source.shipped()
        || !source.file().equals(file)
        || !source.text().equals(text)
        || source.block().start() != road.start()) return null;
    try {
      if (!Design.scalar(fields, "remove", "no").equals("no")) return null;
      String owner = link.scalar();
      String turn = fields.get("move").scalar();
      if (!isTurn(files, types, owner, turn, road.name())) return null;

      var change = new ProposedEdits.Replace(file, text, link.withoutAssignment());
      var proposal =
          new ProposedEdits.Proposal(
              "Detach ramp " + road.name() + " from " + owner, List.of(change));
      return new RampDetach(owner, turn, proposal);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }

  /// A route follower, an unresolved name or a different turn cannot establish this link.
  private static boolean isTurn(
      SiteFiles files, RoadTypes types, String owner, String turn, String road)
      throws InterruptedException {
    var plan = types.element(owner);
    if (plan == null || types.ambiguous(owner) || !plan.block().kind().equals("interchange"))
      return false;
    String pattern = Design.scalar(plan.block().fields(), "type", "");
    var type = types.interchange(pattern);
    if (type == null || types.ambiguous(pattern)) return false;
    if (type.moves().stream().anyMatch(move -> move.name().equals(turn))) return true;

    // A retired turn needs one live link and one historical proposal for the turn. A renamed
    // follower is identified by its current members. History can only corroborate the turn and
    // veto a conflicting reuse of the selected name.
    if (!onlyFollower(types, owner, turn, road)) return false;
    try {
      var bytes = files.readBytes("data/solved/" + owner + ".solved", RoadDetail.MAX_FILE);
      var saved = InterchangePlan.fromFile(bytes, owner);
      return saved.history().stream().filter(p -> p.turn().equals(turn)).count() == 1
          && saved.history().stream()
              .noneMatch(p -> p.road().equals(road) && !p.turn().equals(turn));
    } catch (InterruptedException cancelled) {
      throw cancelled;
    } catch (Exception missingOrDamaged) {
      return false;
    }
  }

  /// A second active road claiming the same link makes the handover ambiguous. A road already
  /// marked for retirement cannot compete for the turn.
  private static boolean onlyFollower(RoadTypes types, String owner, String turn, String road) {
    for (var source : types.roads()) {
      if (source.block().name().equals(road)) continue;
      var fields = source.block().fields();
      if (Design.scalar(fields, "follows", "").equals(owner)
          && Design.scalar(fields, "move", "").equals(turn)
          && !Design.scalar(fields, "remove", "no").equals("yes")) return false;
    }
    return true;
  }
}
