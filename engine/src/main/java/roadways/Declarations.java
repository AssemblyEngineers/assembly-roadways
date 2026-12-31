package roadways;

import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.MemberPresentation;
import org.assemblyengine.extension.api.MemberPresentation.Builder;
import org.assemblyengine.extension.api.MemberPresentation.Declaration;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;

/// Shared presentation for a road and its type. Numeric bounds guide the editor.
final class Declarations {
  static final Name LIMITS = new Name("limits");
  static final Name SURFACE = new Name("surface");
  static final long MAX_RADIUS = 33_554_432;

  private Declarations() {}

  static Builder facts(Name group, String label, String description) {
    return MemberPresentation.builder().group(group).label(label).description(description);
  }

  /// The same ordered declarations supply both the member shapes and their editor facts.
  static List<Member> members(List<Declaration> declarations) {
    var members = new ArrayList<Member>();
    for (Declaration declaration : declarations) {
      members.add(declaration.member());
    }
    return members;
  }

  /// The loop's tangent bends share a radius. Its leads use the ramp's own limits.
  static Declaration loopRadius(Name group, String description) {
    return Member.optional(new Name("loop_radius"), Member.Type.INTEGER)
        .withPresentation(
            facts(group, "Loop radius", description)
                .unit("blocks")
                .minimum(1)
                .maximum(MAX_RADIUS)
                .build());
  }

  /// A road inherits an omitted limit from the type it names, so only the type has a fixed default.
  static Declaration minimumRadius(boolean type) {
    var facts =
        facts(LIMITS, "Minimum radius", "Smallest permitted turn, including sharp corners.")
            .unit("blocks")
            .minimum(0)
            .maximum(MAX_RADIUS);
    if (type) {
      facts.defaultValue(0);
    }
    return Member.optional(new Name("min_radius"), Member.Type.INTEGER)
        .withPresentation(facts.build());
  }

  /// Grade is the absolute change in height between corners divided by the station difference.
  static Declaration maximumGrade(boolean type) {
    var facts =
        facts(LIMITS, "Maximum grade", "Steepest rise or fall before the deck steps are placed.")
            .unit("blocks per station")
            .minimum(new Rational(0, 1));
    if (type) {
      facts.defaultValue(new Rational(1, 6));
    }
    return Member.optional(new Name("max_grade"), Member.Type.NUMBER)
        .withPresentation(facts.build());
  }
}
