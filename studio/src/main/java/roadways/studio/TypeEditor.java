package roadways.studio;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import java.util.Objects;
import javax.swing.DefaultComboBoxModel;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.jspecify.annotations.Nullable;

/// Opens the selected type inline. Changes go through Studio's guarded review. A locked source
/// stays read-only, with a local copy and a change to the selected element offered in one review.
@SuppressWarnings("serial")
final class TypeEditor extends JPanel {
  private TypeTarget target;
  private @Nullable String suggestedName;
  private boolean conflict;
  private final Tokens tokens;
  private final JTextArea source = new JTextArea(9, 16);
  private final JTextField name = new JTextField();
  private final JTextArea message = new JTextArea();
  private final ProposedEdits edits;
  private final JComboBox<String> choices = new JComboBox<>();
  private final JButton use = new JButton("Use type");
  private final JButton review;
  private @Nullable RoadTypes types;
  private List<String> names = List.of();

  TypeEditor(StudioContext context, TypeTarget target, RoadTypes types, Runnable close) {
    super(new BorderLayout());
    this.target = target;
    edits = context.proposedEdits();
    var type = type();
    tokens = context.tokens();
    setOpaque(false);
    add(chooser(), BorderLayout.NORTH);
    source.setText(type.block().source());
    source.setEditable(!type.shipped());
    source.setLineWrap(true);
    source.setWrapStyleWord(true);
    source.setCaretPosition(0);
    source.getAccessibleContext().setAccessibleName("Road type " + type.block().name());
    add(new JScrollPane(source), BorderLayout.CENTER);

    var controls = new JPanel(new BorderLayout());
    controls.setOpaque(false);
    message.setOpaque(false);
    message.setRows(3);
    message.setEditable(false);
    message.setLineWrap(true);
    message.setWrapStyleWord(true);
    controls.add(message, BorderLayout.NORTH);
    if (type.shipped()) {
      message.setText("Locked library. Copy this type under a new name for " + target.name() + ".");
      suggestedName = types.copyName(type.block().name());
      name.setText(suggestedName);
      name.getAccessibleContext().setAccessibleName("New road type name");
      controls.add(name, BorderLayout.CENTER);
    } else {
      message.setText("Changes affect every road and route that uses this type.");
    }
    var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, tokens.size("space-4"), 0));
    buttons.setOpaque(false);
    review = new JButton(type.shipped() ? "Copy type" : "Review changes");
    review.setToolTipText("Save all design files before reviewing changes.");
    review.addActionListener(_ -> review());
    buttons.add(review);
    var dismiss = new JButton("Close");
    dismiss.addActionListener(_ -> close.run());
    buttons.add(dismiss);
    controls.add(buttons, BorderLayout.SOUTH);
    add(controls, BorderLayout.SOUTH);
    updateTypes(types);
    refreshTheme();
  }

  /// The editor only opens for a known type and rebases only on the same type.
  private RoadTypes.Source type() {
    return Objects.requireNonNull(target.type());
  }

  /// The editor survives theme switches. Refresh its styling in place to preserve the draft.
  void refreshTheme() {
    var foreground = tokens.color("text-primary");
    var background = tokens.color("surface-editor");
    var body = tokens.type("ui-body");
    source.setFont(tokens.type("code-small"));
    source.setForeground(foreground);
    source.setBackground(background);
    source.setCaretColor(foreground);
    name.setFont(body);
    name.setForeground(foreground);
    name.setBackground(background);
    name.setCaretColor(foreground);
    choices.setFont(body);
    choices.setForeground(foreground);
    choices.setBackground(background);
    message.setFont(body);
    message.setForeground(tokens.color("text-secondary"));
  }

  /// Studio's generic element picker includes other kinds. This list only offers road types.
  private JPanel chooser() {
    var row = new JPanel(new BorderLayout());
    row.setOpaque(false);
    choices.getAccessibleContext().setAccessibleName("Choose road type");
    use.setToolTipText("Save all design files before reviewing a type change.");
    choices.addActionListener(_ -> use.setEnabled(canAssign()));
    use.addActionListener(_ -> {
      if (!canAssign()) return;
      String type = (String) choices.getSelectedItem();
      edits.review(
          new ProposedEdits.Proposal(
              "Use " + type + " for " + target.name(), List.of(reassign(target, type))));
    });
    row.add(choices, BorderLayout.CENTER);
    row.add(use, BorderLayout.EAST);
    return row;
  }

  private boolean canAssign() {
    return types != null
        && choices.getSelectedItem() instanceof String selected
        && types.source(selected) != null
        && !type().block().name().equals(selected);
  }

  /// Rebase against the latest whole files only when the edited block is still the same. A conflict
  /// keeps the draft available for copying and blocks all proposals until the original target
  /// returns or the builder explicitly closes the editor.
  boolean rebase(@Nullable TypeTarget selected, RoadTypes catalog) {
    if (selected != null && sameTarget(selected)) {
      target = selected;
      if (conflict) {
        message.setText(
            type().shipped()
                ? "Locked library. Copy this type under a new name for " + target.name() + "."
                : "Changes affect every road and route that uses this type.");
      }
      conflict = false;
      updateTypes(catalog);
      return true;
    }
    if (!hasDraft() || applied(selected)) return false;
    conflict = true;
    updateTypes(null);
    message.setText(
        "The selection or its type changed. Copy your draft before closing, then reopen Type.");
    return true;
  }

  private boolean sameTarget(TypeTarget selected) {
    if (selected == null
        || selected.type() == null
        || !selected.kind().equals(target.kind())
        || !selected.name().equals(target.name())) return false;
    var previous = type();
    var current = selected.type();
    return current.shipped() == previous.shipped()
        && current.file().equals(previous.file())
        && current.block().name().equals(previous.block().name())
        && current.block().source().equals(previous.block().source());
  }

  private boolean hasDraft() {
    return type().shipped()
        ? !Objects.requireNonNull(suggestedName).equals(name.getText())
        : !type().block().source().equals(source.getText());
  }

  /// The host can refresh the design as soon as a proposed edit is applied.
  private boolean applied(@Nullable TypeTarget selected) {
    if (selected == null
        || selected.type() == null
        || !selected.kind().equals(target.kind())
        || !selected.name().equals(target.name())) return false;
    var current = selected.type();
    if (current.shipped()) return false;
    if (type().shipped()) {
      String copy = name.getText().strip();
      return current.block().name().equals(copy)
          && current.block().source().equals(copyBlock(type().block(), copy));
    }
    return current.file().equals(type().file())
        && current.block().name().equals(type().block().name())
        && current.block().source().equals(source.getText().strip());
  }

  /// During a refresh keep the draft, but hold review until the new catalog is available.
  void updateTypes(@Nullable RoadTypes types) {
    this.types = types;
    choices.setEnabled(types != null);
    review.setEnabled(types != null);
    if (types != null) {
      var updated = types.names();
      if (!updated.equals(names)) {
        String selected = (String) choices.getSelectedItem();
        names = updated;
        choices.setModel(new DefaultComboBoxModel<>(names.toArray(String[]::new)));
        choices.setSelectedItem(
            selected != null && names.contains(selected) ? selected : type().block().name());
      }
    }
    use.setEnabled(canAssign());
  }

  void focus() {
    var field = type().shipped() ? name : source;
    field.scrollRectToVisible(field.getVisibleRect());
    field.requestFocusInWindow();
  }

  private void review() {
    if (types == null) return;
    var type = type();
    if (type.shipped()) {
      String copy = name.getText().strip();
      if (!copy.matches("[a-z][a-z0-9_]*") || copy.equals(type.block().name())) {
        message.setText(
            "Choose a new name starting with a lowercase letter. Use lowercase letters, digits and underscores.");
        return;
      }
      if (types.occupied(copy)) {
        message.setText(copy + " is already in use. Choose another name.");
        return;
      }
      edits.review(copy(target, copy));
      return;
    }
    String text = source.getText();
    var blocks = Design.blocks(text);
    if (blocks.size() != 1
        || !blocks.getFirst().kind().equals("road_type")
        || !blocks.getFirst().name().equals(type.block().name())
        || !blocks.getFirst().source().equals(text.strip())) {
      message.setText("Keep one complete road type with its original name.");
      return;
    }
    if (text.equals(type.block().source())) {
      message.setText("Change the type before reviewing.");
      return;
    }
    String replacement =
        type.text().substring(0, type.block().start())
            + text
            + type.text().substring(type.block().end());
    edits.review(
        new ProposedEdits.Proposal(
            "Edit road type " + type.block().name(),
            List.of(new ProposedEdits.Replace(type.file(), type.text(), replacement))));
  }

  /// Guard the entire road file, including unsaved changes. Keep comments and strings untouched.
  private static ProposedEdits.Replace reassign(TypeTarget target, String name) {
    var reference = Objects.requireNonNull(target.reference());
    String old = target.text();
    String next = old.substring(0, reference.start()) + name + old.substring(reference.end());
    return new ProposedEdits.Replace(target.file(), old, next);
  }

  static ProposedEdits.Proposal copy(TypeTarget target, String name) {
    var replacement = reassign(target, name);
    var block = Objects.requireNonNull(target.type()).block();
    String copy = copyBlock(block, name);
    String text = replacement.text().stripTrailing() + "\n\n" + copy + "\n";
    return new ProposedEdits.Proposal(
        "Copy " + block.name() + " for " + target.name(),
        List.of(new ProposedEdits.Replace(target.file(), replacement.expectedText(), text)));
  }

  private static String copyBlock(Design.Block block, String name) {
    String source = block.source();
    String header = source.substring(0, block.body().start() - block.start());
    int at = header.lastIndexOf(block.name());
    return source.substring(0, at) + name + source.substring(at + block.name().length());
  }
}
