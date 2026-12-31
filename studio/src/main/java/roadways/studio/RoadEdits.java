package roadways.studio;

import java.util.List;
import java.util.Optional;
import javax.swing.JTextArea;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.StudioContext;

/// Prepare a guarded edit of exactly one named block. Leave every other block and comment intact.
final class RoadEdits {
  private RoadEdits() {}

  static Optional<String> takeOutReason(RoadTypes.Source source) {
    try {
      String value = Design.scalar(source.block().fields(), "remove", "no");
      if (value.equals("yes"))
        return Optional.of(
            "Already marked for removal. Keep the name through apply, recapture and a second solve.");
      if (value.equals("no")) return Optional.empty();
    } catch (IllegalArgumentException invalid) {
      // A malformed field must be repaired before the module can replace it.
    }
    return Optional.of("Check the remove member in the design.");
  }

  static String instructions(SolveTarget target) {
    String effect =
        target.kind().equals("road")
            ? "Before solving, edit each junction that names this road to drop it, or mark that junction for removal. Remaining roads take back their columns."
            : "The roads take back the plain meeting.";
    return effect
        + " Ground returns where nothing else covers it.\n\n"
        + "Keep "
        + target.name()
        + " under its current name. Solve stale, review and apply the removal. "
        + "Recapture and solve again. Check the ground, handover and a plan with no further writes. Remove references before deleting the element and archiving its solution files.";
  }

  static JTextArea explanation(StudioContext context, SolveTarget target) {
    return note(context, instructions(target), 11);
  }

  static JTextArea note(StudioContext context, String message, int rows) {
    var note = new JTextArea(message, rows, 32);
    note.setEditable(false);
    note.setFocusable(false);
    note.setOpaque(false);
    note.setLineWrap(true);
    note.setWrapStyleWord(true);
    note.setForeground(context.tokens().color("text-primary"));
    note.setFont(context.tokens().type("ui-body"));
    return note;
  }

  static ProposedEdits.Proposal takeOut(RoadTypes.Source source) {
    return change(source, "remove", "yes", "Take out " + source.block().name());
  }

  static ProposedEdits.Proposal type(RoadTypes.Source source, String type) {
    return change(source, "type", type, "Use " + type + " for " + source.block().name());
  }

  /// Replace the value alone, or insert a missing member before the closing brace. The complete
  /// document is the expected version passed to Studio, including any open buffer.
  private static ProposedEdits.Proposal change(
      RoadTypes.Source source, String member, String value, String title) {
    var block = source.block();
    var field = block.fields().get(member);
    String old = source.text();
    String next;
    if (field == null) {
      int end = block.end() - 1;
      next = old.substring(0, end) + "\n  " + member + " = " + value + "\n" + old.substring(end);
    } else {
      next = old.substring(0, field.start()) + value + old.substring(field.end());
    }
    return new ProposedEdits.Proposal(
        title, List.of(new ProposedEdits.Replace(source.file(), old, next)));
  }
}
