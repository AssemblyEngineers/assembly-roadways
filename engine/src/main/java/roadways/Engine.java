package roadways;

import java.util.List;
import org.assemblyengine.extension.api.Component;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.MemberPresentation.Group;
import org.assemblyengine.extension.api.MemberPresentation.Kind;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Registry;
import org.assemblyengine.extension.api.SettingsDeclaration;

/// The entry the Engine loads for Roadways.
public final class Engine implements Component {
  @Override
  public void register(Registry registry) {
    registry.settings(settings());
    RoadForms.register(registry);
    registry.elementKind(RoadType.declaration());
    registry.elementKind(Road.declaration());
    registry.elementKind(JunctionType.declaration());
    registry.elementKind(Junction.declaration());
    registry.elementKind(InterchangeType.declaration());
    registry.elementKind(Interchange.declaration());
    registry.elementKind(Route.declaration());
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
