package roadways.studio;

import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.StudioContext;

/// Opens the selected type inline. Changes go through Studio's guarded review. A locked source
/// stays read-only, with a local copy and a change to this road offered in one review.
@SuppressWarnings("serial")
final class TypeEditor extends JPanel {
  private final RoadSelection road;
  private final JTextArea source = new JTextArea(9, 16);
  private final JTextField name = new JTextField();
  private final JTextArea message = new JTextArea();
  private final ProposedEdits edits;
  private RoadTypes types;

  TypeEditor(StudioContext context, RoadSelection road, RoadTypes types, Runnable close) {
    super(new BorderLayout());
    this.road = road;
    this.types = types;
    edits = context.proposedEdits();
    var type = road.type();
    var tokens = context.tokens();
    setOpaque(false);
    add(chooser(types.names()), BorderLayout.NORTH);
    source.setText(type.block().source());
    source.setEditable(!type.shipped());
    source.setLineWrap(true);
    source.setWrapStyleWord(true);
    source.setFont(tokens.type("code-small"));
    source.setForeground(tokens.color("text-primary"));
    source.setBackground(tokens.color("surface-editor"));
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
    message.setFont(tokens.type("ui-body"));
    message.setForeground(tokens.color("text-secondary"));
    controls.add(message, BorderLayout.NORTH);
    if (type.shipped()) {
      message.setText("Locked library. Copy this type under a new name for " + road.name() + ".");
      name.setText(types.copyName(type.block().name()));
      name.getAccessibleContext().setAccessibleName("New road type name");
      controls.add(name, BorderLayout.CENTER);
    } else {
      message.setText("Changes affect every road that uses this type.");
    }
    var buttons = new JPanel(new FlowLayout(FlowLayout.LEADING, tokens.size("space-4"), 0));
    buttons.setOpaque(false);
    var review = new JButton(type.shipped() ? "Copy type" : "Review changes");
    review.setToolTipText("Save all design files before reviewing changes.");
    review.addActionListener(_ -> review());
    buttons.add(review);
    var dismiss = new JButton("Close");
    dismiss.addActionListener(_ -> close.run());
    buttons.add(dismiss);
    controls.add(buttons, BorderLayout.SOUTH);
    add(controls, BorderLayout.SOUTH);
  }

  /// Studio's generic element picker includes other kinds. This list only offers road types.
  private JPanel chooser(List<String> types) {
    var row = new JPanel(new BorderLayout());
    row.setOpaque(false);
    var choices = new JComboBox<>(types.toArray(String[]::new));
    choices.getAccessibleContext().setAccessibleName("Choose road type");
    choices.setSelectedItem(road.type().block().name());
    var use = new JButton("Use type");
    use.setEnabled(false);
    use.setToolTipText("Save all design files before reviewing a type change.");
    choices.addActionListener(
        _ -> use.setEnabled(!road.type().block().name().equals(choices.getSelectedItem())));
    use.addActionListener(_ -> {
      String type = (String) choices.getSelectedItem();
      edits.review(
          new ProposedEdits.Proposal(
              "Use " + type + " for " + road.name(), List.of(reassign(road, type))));
    });
    row.add(choices, BorderLayout.CENTER);
    row.add(use, BorderLayout.EAST);
    return row;
  }

  void updateTypes(RoadTypes types) {
    this.types = types;
  }

  void focus() {
    var field = road.type().shipped() ? name : source;
    field.scrollRectToVisible(field.getVisibleRect());
    field.requestFocusInWindow();
  }

  private void review() {
    if (road.type().shipped()) {
      String copy = name.getText().strip();
      if (!copy.matches("[a-z][a-z0-9_]*") || copy.equals(road.type().block().name())) {
        message.setText(
            "Choose a new name starting with a lowercase letter. Use lowercase letters, digits and underscores.");
        return;
      }
      if (types.occupied(copy)) {
        message.setText(copy + " is already in use. Choose another name.");
        return;
      }
      edits.review(copy(road, copy));
      return;
    }
    String text = source.getText();
    var blocks = Design.blocks(text);
    var type = road.type();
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
  private static ProposedEdits.Replace reassign(RoadSelection road, String name) {
    var reference = road.fields().get("type");
    String old = road.text();
    String next = old.substring(0, reference.start()) + name + old.substring(reference.end());
    return new ProposedEdits.Replace(road.file(), old, next);
  }

  static ProposedEdits.Proposal copy(RoadSelection road, String name) {
    var replacement = reassign(road, name);
    var block = road.type().block();
    String source = block.source();
    String header = source.substring(0, block.body().start() - block.start());
    int at = header.lastIndexOf(block.name());
    String copy = source.substring(0, at) + name + source.substring(at + block.name().length());
    String text = replacement.text().stripTrailing() + "\n\n" + copy + "\n";
    return new ProposedEdits.Proposal(
        "Copy " + block.name() + " for " + road.name(),
        List.of(new ProposedEdits.Replace(road.file(), replacement.expectedText(), text)));
  }
}
