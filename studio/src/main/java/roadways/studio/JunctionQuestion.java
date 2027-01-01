package roadways.studio;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.HierarchyEvent;
import java.util.List;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.ProposedEdits;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// A draft for a new junction. Only the Studio question's confirmation can submit the review.
final class JunctionQuestion implements Registration {
  private static final long UNSET = -RoadLine.LIMIT - 1;
  private final StudioContext context;
  private final RoadTypes types;
  private final JPanel content = new JPanel(new GridBagLayout());
  private final GridBagConstraints row = new GridBagConstraints();
  private final Controls.ReferenceList roads;
  private final Controls.CoordinateField place;
  private final Controls.TextField name;
  private final JunctionChoices choices;
  private final boolean[] supplied = new boolean[3];
  private @Nullable Registration search;
  private boolean finding;
  private boolean closed;

  JunctionQuestion(
      StudioContext context,
      RoadTypes types,
      Workspace.Selected selection,
      Controls.ReferenceList roads,
      RoadContacts.@Nullable Meeting meeting) {
    this.context = context;
    this.types = types;
    this.roads = roads;
    var tokens = context.tokens();
    var controls = context.controls();
    row.gridx = 0;
    row.weightx = 1;
    row.fill = GridBagConstraints.HORIZONTAL;
    row.insets = new Insets(0, 0, tokens.size("space-8"), 0);

    roads.setPickPrompt("Pick a road for this junction.");
    roads.setEmptyMessage("Add a road for a midblock crossing, or several for a meeting.");
    roads.setCandidates(types.roadNames().stream().map(JunctionQuestion::reference).toList());
    roads.setPickFilter(this::eligible);
    var initial =
        meeting == null
            ? selection.elements().stream()
                .map(Workspace.Element::id)
                .filter(id -> types.line(id) != null)
                .distinct()
                .toList()
            : meeting.roads();
    roads.setReferences(initial.stream().map(JunctionQuestion::reference).toList());
    roads.onCommit(next -> {
      roads.setReferences(next);
      locate();
    });
    content.add(roads.component(), row);
    content.add(roads.pickBanner(), row);

    place = controls.coordinate("Meeting point", 0, 0, 0);
    place.axis(0).setRange(-RoadLine.LIMIT, RoadLine.LIMIT);
    place.axis(1).setRange(-2048, 2047);
    place.axis(2).setRange(-RoadLine.LIMIT, RoadLine.LIMIT);
    place.onCommit((axis, value) -> {
      supplied[axis] = true;
      place.axis(axis).setValue(value);
    });
    content.add(controls.row("Meeting point", place.component()).component(), row);
    name = controls.text("Junction name", suggestedName());
    content.add(controls.row("Junction name", name.component()).component(), row);
    var heading = new JLabel("Junction type");
    heading.setFont(tokens.type("ui-body"));
    heading.setForeground(tokens.color("text-primary"));
    content.add(heading, row);
    choices = new JunctionChoices(context, types, null);
    content.add(choices.component(), row);
    content.addHierarchyListener(this::mountChanged);
    if (meeting == null) locate();
    else located(Optional.of(meeting.at()));
  }

  /// Studio confirms after the dialog disappears and gives no callback on Cancel. Release the
  /// viewport and the search when the dialog goes away, keeping the draft for a queued
  /// confirmation.
  private void mountChanged(HierarchyEvent event) {
    if (closed) return;
    long flags = event.getChangeFlags();
    boolean hidden = (flags & HierarchyEvent.SHOWING_CHANGED) != 0 && !content.isShowing();
    boolean detached =
        (flags & HierarchyEvent.PARENT_CHANGED) != 0 && event.getChanged().getParent() == null;
    if (hidden || detached) release();
    else if (content.isShowing() && finding && search == null) locate();
  }

  private String suggestedName() {
    int number = 1;
    while (types.occupied("junction_" + number)) number++;
    return "junction_" + number;
  }

  private static Controls.Reference reference(String road) {
    return new Controls.Reference(road, "road", "", false);
  }

  private boolean eligible(Controls.Reference road) {
    return !road.missing()
        && road.kind().equals("road")
        && types.line(road.name()) != null
        && roads.value().stream().noneMatch(item -> item.name().equals(road.name()));
  }

  JComponent content() {
    return content;
  }

  private List<String> names() {
    return roads.value().stream().map(Controls.Reference::name).toList();
  }

  /// Replace every previous guess and draft when the roads change. A late search cannot overwrite a
  /// newer selection. An ambiguous or single-road choice starts with three blank axes.
  private void locate() {
    cancelSearch();
    for (int axis = 0; axis < 3; axis++) {
      supplied[axis] = false;
      // Studio retains the accepted number on setUnset. Give every valid entry a new value
      // to commit on focus loss, including zero and the previous meeting point.
      place.axis(axis).setValue(UNSET);
      place.axis(axis).setUnset();
    }
    finding = false;
    place.setDisabledReason(null);
    if (roads.value().size() < 2 || roadRefusal().isPresent()) return;
    var lines = names().stream().map(types::line).toList();
    finding = true;
    place.setDisabledReason("Finding the meeting.");
    search =
        context
            .background()
            .submit(
                () -> RoadLine.crossing(lines),
                this::located,
                failure -> located(Optional.empty()));
  }

  private void located(Optional<Controls.Coordinate> at) {
    search = null;
    finding = false;
    place.setDisabledReason(null);
    at.ifPresent(point -> {
      place.setValues(point.x(), point.y(), point.z());
      for (int axis = 0; axis < 3; axis++) supplied[axis] = true;
    });
    context.refreshActionAvailability();
  }

  private Optional<String> roadRefusal() {
    if (roads.value().isEmpty()) return Optional.of("Choose at least one road.");
    for (var road : roads.value()) {
      if (road.missing() || types.line(road.name()) == null || !road.kind().equals("road")) {
        return Optional.of("Choose active roads from the assembly or a locked library.");
      }
    }
    if (names().stream().distinct().count() != roads.value().size()) {
      return Optional.of("Choose each road only once.");
    }
    return Optional.empty();
  }

  /// Check the live text and the committed coordinates without rereading any assembly files.
  Optional<String> refusal() {
    var unavailable = roadRefusal();
    if (unavailable.isPresent()) return unavailable;
    if (finding) return Optional.of("Wait for the meeting search.");
    for (boolean present : supplied) {
      if (!present) return Optional.of("Enter the meeting point in X, Y and Z.");
    }
    if (!name.value().matches("[a-z][a-z0-9_]*")
        || name.value().length() > 251
        || name.value().equals("site")) {
      return Optional.of(
          "Use up to 251 lowercase letters, digits or underscores. Start with a letter and avoid site.");
    }
    if (types.occupied(name.value()))
      return Optional.of("Choose a name that is free in this assembly.");
    return choices.refusal(roads.value().size());
  }

  ProposedEdits.Proposal proposal() {
    var point = place.value();
    String id = name.value();
    String text =
        "junction "
            + id
            + " {\n  roads = ["
            + String.join(", ", names())
            + "]\n  at = ["
            + point.x()
            + ", "
            + point.y()
            + ", "
            + point.z()
            + "]\n  type = "
            + choices.choice()
            + "\n}\n";
    return new ProposedEdits.Proposal(
        "Add junction " + id, List.of(new ProposedEdits.Create(id + ".ae", text)));
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    release();
    // Studio retains its reference controls for the assembly lifetime. Drop the draft and its
    // catalog
    // before the next question mounts this list and banner.
    roads.onCommit(_ -> {});
    roads.setPickFilter(_ -> false);
    roads.setReferences(List.of());
    roads.setCandidates(List.of());
    content.remove(roads.component());
    content.remove(roads.pickBanner());
  }

  private void release() {
    cancelSearch();
    roads.setPicking(false);
  }

  private void cancelSearch() {
    if (search != null) search.close();
    search = null;
  }
}
