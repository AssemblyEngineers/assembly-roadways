package roadways.studio;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.awt.event.HierarchyEvent;
import java.awt.event.MouseEvent;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.KeyStroke;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Controls.Reference;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.jspecify.annotations.Nullable;

/// Pick two distinct active roads, then a pattern and the road type for its ramps. Studio owns
/// viewport picks, the question and the whole-document review.
final class InterchangeQuestion implements Registration {
  private final StudioContext context;
  private @Nullable Registration search;
  private boolean finding;
  private final JPanel content = new JPanel(new BorderLayout());
  private final Controls.ReferenceList roads;
  private final Controls.TextField name;
  private final Controls.TextField at;
  private final JList<InterchangeType> patterns;
  private final JComboBox<String> ramps;
  private final Map<String, Crossing> choices;
  private final Map<String, Long> widths;
  private final JPanel references = new JPanel(new BorderLayout());
  private final JPanel settings = new JPanel(new BorderLayout());
  private List<Reference> selected = List.of();

  InterchangeQuestion(
      StudioContext context,
      RoadTypes types,
      Controls.ReferenceList roads,
      RoadContacts.@Nullable Meeting meeting) {
    this.context = context;
    this.roads = roads;
    choices = types.choices();
    widths = types.widths();
    var controls = context.controls();
    var tokens = context.tokens();
    roads.setReferences(List.of());
    roads.setPickDisabledReason(null);
    roads.setPickPrompt("Pick the first road, then the second.");
    roads.setEmptyMessage("Choose the first road, then the second.");
    roads.setCandidates(candidates());
    roads.setPickFilter(this::eligible);
    roads.onCommit(this::picked);
    references.add(roads.component(), BorderLayout.NORTH);
    references.add(roads.pickBanner(), BorderLayout.SOUTH);
    content.add(references, BorderLayout.NORTH);
    content.addHierarchyListener(event -> {
      if ((event.getChangeFlags() & HierarchyEvent.SHOWING_CHANGED) != 0 && !content.isShowing()
          || (event.getChangeFlags() & HierarchyEvent.PARENT_CHANGED) != 0
              && event.getChanged().getParent() == null) {
        release();
      }
    });

    patterns = new PatternList(types.interchanges());
    patterns.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
    patterns.setVisibleRowCount(3);
    patterns.setCellRenderer(new PatternTile(tokens));
    patterns.getAccessibleContext().setAccessibleName("Interchange type");
    patterns.addListSelectionListener(event -> context.refreshActionAvailability());
    var gallery = new JScrollPane(patterns);
    gallery.setPreferredSize(new Dimension(tokens.size("dock-properties-min-width"), 220));
    settings.add(gallery, BorderLayout.CENTER);

    name = controls.text("Interchange name", unusedName(types));
    at = controls.text("Crossing x, y, z", "");
    ramps = new JComboBox<>(widths.keySet().toArray(String[]::new));
    ramps.setSelectedIndex(-1);
    ramps.getAccessibleContext().setAccessibleName("Ramp type");
    ramps.addActionListener(event -> context.refreshActionAvailability());
    var fields = new JPanel(new GridLayout(0, 1));
    fields.setOpaque(false);
    fields.add(controls.row("Ramp type", ramps).component());
    fields.add(controls.row("Crossing x, y, z", at.component()).component());
    fields.add(controls.row("Interchange name", name.component()).component());
    settings.add(fields, BorderLayout.SOUTH);
    settings.setVisible(false);
    content.add(settings, BorderLayout.CENTER);
    if (meeting != null) {
      var pair =
          meeting.roads().stream()
              .map(id ->
                  new Reference(
                      id, "road", Objects.requireNonNull(choices.get(id)).source().file(), false))
              .toList();
      picked(pair, meeting.at());
    }
  }

  /// Selecting a picture is always a single choice. Handle its primary press directly so the
  /// generic list handler need not consult the system menu shortcut mask in offscreen Studio.
  @SuppressWarnings("serial")
  private static final class PatternList extends JList<InterchangeType> {
    PatternList(List<InterchangeType> choices) {
      super(choices.toArray(InterchangeType[]::new));
      // The off-screen host may supply a list without the platform's keyboard input map.
      getInputMap().put(KeyStroke.getKeyStroke("HOME"), "selectFirstRow");
      getInputMap().put(KeyStroke.getKeyStroke("END"), "selectLastRow");
      getInputMap().put(KeyStroke.getKeyStroke("UP"), "selectPreviousRow");
      getInputMap().put(KeyStroke.getKeyStroke("DOWN"), "selectNextRow");
    }

    @Override
    protected void processMouseEvent(MouseEvent event) {
      if (event.getID() == MouseEvent.MOUSE_PRESSED && SwingUtilities.isLeftMouseButton(event)) {
        int index = locationToIndex(event.getPoint());
        if (index >= 0 && getCellBounds(index, index).contains(event.getPoint())) {
          requestFocusInWindow();
          setSelectedIndex(index);
        }
        return;
      }
      super.processMouseEvent(event);
    }
  }

  private static String unusedName(RoadTypes types) {
    int index = 1;
    while (types.occupied("interchange_" + index)) index++;
    return "interchange_" + index;
  }

  static Optional<String> unavailable(RoadTypes types) {
    if (!types.complete()) return Optional.of("Check the design files first.");
    if (types.choices().size() < 2) return Optional.of("Draw two active roads first.");
    if (types.interchanges().isEmpty()) return Optional.of("Add an interchange type first.");
    if (types.widths().isEmpty()) return Optional.of("Add a road type for ramps first.");
    return Optional.empty();
  }

  JComponent content() {
    return content;
  }

  private List<Reference> candidates() {
    return choices.entrySet().stream()
        .map(
            entry -> new Reference(entry.getKey(), "road", entry.getValue().source().file(), false))
        .toList();
  }

  private boolean eligible(Reference reference) {
    return reference.kind().equals("road")
        && !reference.missing()
        && choices.containsKey(reference.name())
        && roads.value().size() < 2
        && roads.value().stream().noneMatch(road -> road.name().equals(reference.name()));
  }

  /// The host can also submit a typed name or a removal. Reject a third or unresolved road without
  /// replacing the accepted pair, and leave the reference list available for repairs.
  private void picked(List<Reference> proposed) {
    picked(proposed, null);
  }

  private void picked(List<Reference> proposed, Controls.@Nullable Coordinate seed) {
    if (proposed.size() > 2
        || proposed.stream()
            .anyMatch(ref ->
                ref.missing() || !ref.kind().equals("road") || !choices.containsKey(ref.name()))
        || proposed.size() == 2 && proposed.getFirst().name().equals(proposed.getLast().name())) {
      roads.setReferences(selected);
      roads.setInvalidMessage("Choose two different active roads.");
      return;
    }
    selected = List.copyOf(proposed);
    roads.setReferences(selected);
    roads.setCandidates(candidates().stream().filter(this::eligible).toList());
    roads.setPickDisabledReason(selected.size() == 2 ? "Remove a road to pick another." : null);
    settings.setVisible(selected.size() == 2);
    if (search != null) search.close();
    finding = false;
    at.setValue("");
    if (seed != null) {
      at.setValue(seed.x() + ", " + seed.y() + ", " + seed.z());
    } else if (selected.size() == 2) {
      var first = Objects.requireNonNull(choices.get(selected.getFirst().name()));
      var second = Objects.requireNonNull(choices.get(selected.getLast().name()));
      finding = true;
      search =
          context
              .background()
              .submit(
                  () -> first.with(second),
                  point -> located(point.map(p -> p.x() + ", " + p.y() + ", " + p.z()).orElse("")),
                  failure -> located(""));
    }
    context.refreshActionAvailability();
  }

  private void located(String crossing) {
    search = null;
    finding = false;
    if (at.value().isEmpty()) at.setValue(crossing);
    context.refreshActionAvailability();
  }

  Optional<String> refusal(RoadTypes latest) {
    if (finding) return Optional.of("Wait for the crossing search.");
    if (latest.occupied(name.value())) return Optional.of("Choose an unused interchange name.");
    if (selected.size() != 2) return Optional.of("Choose two different active roads.");
    if (patterns.getSelectedValue() == null) return Optional.of("Choose an interchange type.");
    if (!(ramps.getSelectedItem() instanceof String rampType) || !widths.containsKey(rampType))
      return Optional.of("Choose a road type for the ramps.");

    if (!name.value().matches("[a-z][a-z0-9_]*")
        || name.value().equals("site")
        || name.value().length() > 251)
      return Optional.of("Use a lowercase name with letters, digits and underscores.");
    for (var move : patterns.getSelectedValue().moves()) {
      String ramp = name.value() + "_" + move.name();
      if (ramp.length() > 255 || latest.occupied(ramp)) {
        return Optional.of("Choose a name that leaves room for the proposed ramps.");
      }
    }
    if (coordinates().isEmpty())
      return Optional.of("Enter x, y, z at the crossing on the lower deck.");
    return Optional.empty();
  }

  /// Keep the lower deck's block coordinates in design order, with no expressions or extra text.
  private Optional<String> coordinates() {
    String[] values = at.value().split(",", -1);
    if (values.length != 3) return Optional.empty();
    try {
      int x = Integer.parseInt(values[0].strip());
      int y = Integer.parseInt(values[1].strip());
      int z = Integer.parseInt(values[2].strip());
      if (Math.abs((long) x) > 33_554_432
          || Math.abs((long) z) > 33_554_432
          || y < -2048
          || y > 2047) return Optional.empty();
      return Optional.of(x + ", " + y + ", " + z);
    } catch (NumberFormatException invalid) {
      return Optional.empty();
    }
  }

  private void release() {
    roads.setPicking(false);
    if (search != null) search.close();
    search = null;
  }

  @Override
  public void close() {
    release();
    roads.onCommit(_ -> {});
    roads.setPickFilter(_ -> false);
    roads.setReferences(List.of());
    roads.setCandidates(List.of());
    references.removeAll();
  }

  ProposedEdits.Proposal proposal() {
    String first = selected.getFirst().name();
    String second = selected.getLast().name();
    var source = Objects.requireNonNull(choices.get(first)).source();
    String ramp = (String) ramps.getSelectedItem();
    String block =
        "interchange "
            + name.value()
            + " {\n"
            + "  roads = ["
            + first
            + ", "
            + second
            + "]\n"
            + "  at = ["
            + coordinates().orElseThrow()
            + "]\n"
            + "  type = "
            + patterns.getSelectedValue().name()
            + "\n"
            + "  ramp = "
            + ramp
            + "\n"
            + "  width = "
            + widths.get(ramp)
            + "\n}\n";
    String text = source.text() + (source.text().endsWith("\n") ? "\n" : "\n\n") + block;
    return new ProposedEdits.Proposal(
        "Add interchange " + name.value(),
        List.of(new ProposedEdits.Replace(source.file(), source.text(), text)));
  }
}
