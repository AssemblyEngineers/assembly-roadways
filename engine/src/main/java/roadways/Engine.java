package roadways;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.PeerPlace;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;
import urban_infrastructure.Solved;

/// The entry the Engine loads for Roadways.
public final class Engine implements Component {
  @Override
  public void register(Registry registry) {
    registry.settings(settings());
    RoadForms.register(registry);
    registry.elementKind(RoadType.declaration());
    registry.elementKind(Road.declaration(), roadPlace());
    registry.elementKind(JunctionType.declaration());
    registry.elementKindWithReferencePlace(Junction.declaration(), JunctionPlace.declaration());
    registry.elementKind(InterchangeType.declaration());
    registry.elementKind(Interchange.declaration());
    registry.elementKind(Route.declaration());
    TravelClearance.register(registry);
  }

  /// Include the through width, the added width, every bend radius and two extra cells for rounding
  /// and face contacts. Raised strips and grade steps can span the entire host height. Leave room
  /// above for the largest clear_over_road setting. A road following a plan has unknown reach until
  /// the copied line is checked.
  static PeerPlace roadPlace() {
    var radius = new Name("radius");
    var added = new Name("widen_by");
    int height = Solved.MAX_HEIGHT - Solved.MIN_HEIGHT;
    return new PeerPlace(
        List.of(new Name("line")),
        2,
        height + 64,
        height,
        List.of(new Name("width"), radius, added),
        List.of(radius),
        List.of(
            new Name("type"),
            new Name("bridge_type"),
            RoadDetail.BRIDGES,
            new Name("tunnel_type")));
  }

  /// The site's traffic side and the limits for standing on fill or in a cut.
  static SettingsDeclaration settings() {
    var traffic = new Name("traffic");
    var ground = new Name("ground");
    var side =
        Member.optional(Member.choice(new Name("drive_on"), "right", "left"))
            .withPresentation(
                Declarations.facts(
                        traffic, "Drive on", "Traffic side for entering lanes and turns.")
                    .defaultValue("right")
                    .build());
    List<Declaration> members =
        List.of(
            side,
            groundLimit(
                "max_fill",
                "Maximum fill",
                "Greatest rise from the ground to the deck.",
                6,
                ground),
            groundLimit(
                "max_cut", "Maximum cut", "Greatest cut from the ground to the deck.", 8, ground));
    return new SettingsDeclaration(
        new Name("roadways"),
        Declarations.members(members),
        new Kind(members, List.of(new Group(traffic, "Traffic"), new Group(ground, "Ground"))));
  }

  private static Declaration groundLimit(
      String name, String label, String description, long limit, Name group) {
    return Member.optional(new Name(name), Member.Type.INTEGER)
        .withPresentation(
            Declarations.facts(group, label, description)
                .unit("blocks")
                .minimum(0)
                .defaultValue(limit)
                .build());
  }
}
