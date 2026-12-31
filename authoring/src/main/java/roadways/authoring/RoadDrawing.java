package roadways.authoring;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.authoring.api.GestureInput;
import org.assemblyengine.authoring.api.HandlePoint;
import org.assemblyengine.authoring.api.OverlayColumn;
import org.assemblyengine.authoring.api.OverlayLine;
import org.assemblyengine.authoring.api.OverlayMark;
import org.assemblyengine.authoring.api.OverlayStyle;
import org.assemblyengine.authoring.api.Point;
import org.assemblyengine.authoring.api.Proposal;
import org.assemblyengine.authoring.api.SequenceInput;
import org.assemblyengine.authoring.api.SequencePreview;
import org.assemblyengine.authoring.api.SequencePreviewSession;
import org.assemblyengine.authoring.api.State;
import org.assemblyengine.authoring.api.ToolInputRefused;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Position;
import org.jspecify.annotations.Nullable;
import roadways.authoring.RoadDrawingContacts.Choice;
import urban_infrastructure.Solved;

/// A draft with one handle per corner. A newly inserted inner corner takes the preset radius on a
/// new road, or starts sharp on an existing road.
final class RoadDrawing implements SequencePreviewSession {
  private final RoadTool.@Nullable Preset preset;
  private final Optional<RoadDrawingContacts> contacts;
  private final boolean follows;
  private final boolean writtenRadii;
  private final List<Position> corners = new ArrayList<>();
  private final List<Long> radii = new ArrayList<>();

  RoadDrawing(RoadTool.Preset preset) {
    this(preset, Optional.empty());
  }

  RoadDrawing(RoadTool.Preset preset, Optional<RoadDrawingContacts> contacts) {
    this.preset = preset;
    this.contacts = contacts;
    follows = false;
    writtenRadii = false;
  }

  RoadDrawing(Element road) {
    this(road, Optional.empty());
  }

  RoadDrawing(Element road, Optional<RoadDrawingContacts> contacts) {
    this.contacts = contacts;
    preset = null;
    follows = road.has(new Name("follows"));
    writtenRadii = road.has(RoadTool.RADIUS);
    corners.addAll(road.positions(RoadTool.LINE));
    if (writtenRadii) {
      radii.addAll(road.integers(RoadTool.RADIUS));
    }
  }

  @Override
  public State state() {
    var points = new ArrayList<HandlePoint>();
    for (int index = 0; index < corners.size(); index++) {
      var at = corners.get(index);
      var point = new Point(at.x() * 1000, at.y() * 1000, at.z() * 1000);
      points.add(new HandlePoint(RoadTool.LINE, index, point, Optional.empty()));
    }
    if (corners.size() < 2) {
      return new State(points, new Proposal(List.of()));
    }
    var marks = new ArrayList<OverlayMark>();
    marks.add(new OverlayLine(corners, OverlayStyle.PROPOSED));
    contacts.ifPresent(capture -> capture.mark(corners, radii, marks));
    return new State(points, proposal(), marks);
  }

  @Override
  public State gesture(GestureInput input) {
    if (!(input instanceof SequenceInput sequence)) {
      throw new ToolInputRefused("Place 2 to 1,024 corners.");
    }
    return gesture(sequence, List.of());
  }

  /// Validate the full submission before resolving a single height or editing a handle.
  private void checkCorners(List<Position> points, int minimum) {
    if (follows) {
      throw new ToolInputRefused("Remove the followed plan before drawing this road by hand.");
    }
    if (points.size() < minimum || points.size() > RoadTool.MAX_CORNERS) {
      throw new ToolInputRefused("Place " + minimum + " to 1,024 corners.");
    }
    for (var point : points) {
      if (!inRange(point)) {
        throw new ToolInputRefused("Keep the corners inside the road's coordinate limits.");
      }
    }
    for (int index = 1; index < points.size(); index++) {
      var a = points.get(index - 1);
      var b = points.get(index);
      if (a.x() == b.x() && a.z() == b.z()) {
        throw new ToolInputRefused("Move corner " + (index + 1) + " to a different column.");
      }
    }
    if (writtenRadii && points.size() > 1 && points.size() != corners.size()) {
      throw new ToolInputRefused(
          "Keep the number of corners or change the corner radii in the Inspector first.");
    }
  }

  private static boolean inRange(Position point) {
    return point.x() >= -Solved.MAX_COORDINATE
        && point.x() <= Solved.MAX_COORDINATE
        && point.z() >= -Solved.MAX_COORDINATE
        && point.z() <= Solved.MAX_COORDINATE
        && point.y() >= Solved.MIN_HEIGHT
        && point.y() <= Solved.MAX_HEIGHT;
  }

  /// Resolve each submitted vertex independently. A later sequence supplies its own choices.
  private List<Choice> choices(SequenceInput input, List<Integer> explicitHeights, int minimum) {
    var points = input.points();
    checkCorners(points, minimum);
    int previous = -1;
    for (var index : explicitHeights) {
      if (index == null || index <= previous || index >= points.size()) {
        throw new ToolInputRefused("Choose heights in corner order, once per corner.");
      }
      previous = index;
    }

    var result = new ArrayList<Choice>(points.size());
    int next = 0;
    for (int index = 0; index < points.size(); index++) {
      var point = points.get(index);
      boolean explicit = next < explicitHeights.size() && explicitHeights.get(next) == index;
      if (explicit) {
        next++;
      }
      result.add(
          contacts.isPresent()
              ? contacts.orElseThrow().choose(point, explicit)
              : new Choice(point, explicit, false, false));
    }
    return result;
  }

  private List<Long> radiiFor(int count) {
    if (preset == null) {
      return List.copyOf(radii);
    }
    return Collections.nCopies(Math.max(0, count - 2), preset.turnRadius());
  }

  @Override
  public State gesture(SequenceInput input, List<Integer> explicitHeights) {
    var choices = choices(input, explicitHeights, 2);
    var nextRadii = radiiFor(choices.size());
    corners.clear();
    choices.forEach(choice -> corners.add(choice.at()));
    radii.clear();
    radii.addAll(nextRadii);
    return state();
  }

  @Override
  public SequencePreview preview(SequenceInput input, List<Integer> explicitHeights) {
    var choices = choices(input, explicitHeights, 1);
    var points = choices.stream().map(Choice::at).toList();
    var marks = new ArrayList<OverlayMark>();
    var active = choices.getLast();
    if (points.size() == 1) {
      var at = active.at();
      marks.add(new OverlayColumn(at.x(), at.z(), at.y(), at.y(), OverlayStyle.PROPOSED));
    } else {
      marks.add(new OverlayLine(points, OverlayStyle.PROPOSED));
    }

    String text = active.description() + ".";
    if (contacts.isEmpty()) {
      text += " Road heights unavailable.";
    } else {
      String meeting = contacts.orElseThrow().mark(points, radiiFor(points.size()), marks);
      if (!meeting.isEmpty()) {
        text += " " + meeting;
      }
    }
    return new SequencePreview(marks, Optional.of(text));
  }

  @Override
  public State move(Name handle, int index, Point to) {
    requireEditable(handle);
    corners.set(index, cell(to));
    return state();
  }

  @Override
  public State insert(Name handle, int index, Point at) {
    requireEditable(handle);
    if (corners.size() >= RoadTool.MAX_CORNERS) {
      throw new IllegalArgumentException("A road can have at most 1,024 corners.");
    }
    corners.add(index, cell(at));
    if (corners.size() > 2 && (writtenRadii || preset != null)) {
      radii.add(radiusIndex(index), preset == null ? 0L : preset.turnRadius());
    }
    return state();
  }

  @Override
  public State remove(Name handle, int index) {
    requireEditable(handle);
    if (corners.size() <= 2 && preset == null) {
      throw new IllegalArgumentException("Keep at least two corners.");
    }
    if (corners.size() > 2 && !radii.isEmpty()) {
      radii.remove(radiusIndex(index));
    }
    corners.remove(index);
    return state();
  }

  /// At either end, the adjoining corner gains or loses its radius.
  private int radiusIndex(int index) {
    return Math.clamp(index - 1, 0, corners.size() - 3);
  }

  private void requireEditable(Name handle) {
    if (!RoadTool.LINE.equals(handle) || follows) {
      throw new IllegalArgumentException("Only corners of a road drawn by hand can move.");
    }
  }

  /// The worker has snapped all three axes to whole blocks.
  static Position cell(Point point) {
    return new Position(point.x() / 1000, point.y() / 1000, point.z() / 1000);
  }

  private Proposal proposal() {
    var edits = new ArrayList<Edit>();
    edits.add(new Edit(RoadTool.LINE, RoadLine.cornerText(corners)));
    if (writtenRadii || !radii.isEmpty()) {
      edits.add(new Edit(RoadTool.RADIUS, radii.toString()));
    }
    if (preset != null) {
      edits.add(new Edit(new Name("width"), Long.toString(preset.width())));
      edits.add(Edit.word(new Name("type"), preset.type()));
    }
    return new Proposal(edits);
  }

  @Override
  public Proposal commit() {
    return corners.size() < 2 ? new Proposal(List.of()) : proposal();
  }

  @Override
  public void cancel() {
    corners.clear();
    radii.clear();
  }
}
