package roadways.studio;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.ProfileSource.Line;
import org.assemblyengine.studio.api.ProfileSource.Marker;
import org.assemblyengine.studio.api.ProfileSource.MarkerState;
import org.assemblyengine.studio.api.ProfileSource.Point;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import roadways.studio.RoadMeetings.Cell;
import roadways.studio.RoadMeetings.Group;
import roadways.studio.RoadMeetings.Kind;

/// One pick per connected contact. Shared columns are outlined individually so that holes remain
/// open. A crossing shows its tightest pair of finished levels in both views.
record RoadMeetingDrawing(
    List<Viewport.Primitive> meetings,
    Viewport.Overlay clearance,
    String note,
    List<Marker> markers,
    List<Line> lines) {
  static final String SHARED = "cad-role-4";
  static final String SHORT = "cad-conflict";
  private static final String CLEAR = "cad-dimension";
  private static final int MAX_OUTLINES = 2048;
  private static final int MAX_LABELS = 16;

  static RoadMeetingDrawing prepare(
      RoadMeetings evidence,
      RoadDrawing drawing,
      boolean stale,
      BiConsumer<Integer, Workspace.Point> pick)
      throws InterruptedException {
    var meetings = new ArrayList<Viewport.Primitive>();
    var clearance = new ArrayList<>(drawing.water().primitives());
    var markers = new ArrayList<>(drawing.markers());
    var lines = new ArrayList<>(drawing.lines());
    String note = evidence.note();
    int number = 0;
    int budget = MAX_OUTLINES;
    for (var group : evidence.groups()) {
      if (Thread.interrupted()) throw new InterruptedException();
      var contact = group.contact();
      var cell = group.mark();
      boolean crossing = contact.kind() == Kind.ABOVE || contact.kind() == Kind.BELOW;
      String color = contact.shortfall() ? SHORT : crossing ? CLEAR : SHARED;
      String label = label(group, stale);
      var parts = new ArrayList<Viewport.Primitive>();
      if (crossing) {
        measure(parts, lines, group, color);
        if (number < MAX_LABELS) {
          var deck =
              new Workspace.Point(
                  cell.column().x() + 0.5, cell.deck() + 0.5, cell.column().z() + 0.5);
          chip(parts, deck, label, color, number, false);
        }
      } else if (group.cells().size() <= budget) {
        for (var at : group.cells()) parts.add(outline(at, color));
        budget -= group.cells().size();
      } else {
        parts.add(outline(cell, color));
        note = "Some columns shown by mark only";
      }

      int station = cell.column().station();
      var target = center(cell);
      if (number < MAX_LABELS) chip(parts, target, label, color, number, crossing);
      var item = new Viewport.Pickable(parts, label, () -> pick.accept(station, target));
      if (crossing) clearance.add(item);
      else meetings.add(item);
      markers.add(marker(number++, group, label));
    }
    return new RoadMeetingDrawing(
        List.copyOf(meetings),
        clearance(drawing.water(), clearance, stale),
        note,
        List.copyOf(markers),
        List.copyOf(lines));
  }

  private static Viewport.Overlay clearance(
      Viewport.Overlay water, List<Viewport.Primitive> parts, boolean stale) {
    if (parts.size() == water.primitives().size()) return water;
    var key =
        List.of(
            new Viewport.LegendEntry("Road and water clearance", CLEAR),
            new Viewport.LegendEntry("Too little clearance", SHORT));
    String caption =
        water.caption().isEmpty() ? (stale ? "Stale road" : "Saved road") : water.caption();
    caption += " · Peer details unverified";
    return new Viewport.Overlay(parts, key, caption);
  }

  /// Keep a shared column's chip on its own Top layer, away from the center line.
  private static void chip(
      List<Viewport.Primitive> parts,
      Workspace.Point target,
      String label,
      String color,
      int number,
      boolean crossing) {
    double side = number % 2 == 0 ? -1 : 1;
    var anchor =
        new Workspace.Point(
            target.x() + 5,
            target.y() + (crossing ? 3 : 0),
            target.z() + (crossing ? 0 : 10 * side));
    parts.add(new Viewport.Line(target, anchor, color, "stroke-hairline"));
    parts.add(new Viewport.Label(anchor, label, color, "ui-caption"));
  }

  private static String label(Group group, boolean stale) {
    var contact = group.contact();
    String prefix = stale ? "Stale · " : "";
    if (contact.kind() == Kind.UNKNOWN) {
      return prefix + "Saved owner " + contact.owner() + " · " + contact.peer() + " unknown";
    }
    if (contact.kind() == Kind.SHARED) {
      return prefix + contact.peer() + " · Saved owner " + contact.owner() + " · Unverified";
    }
    String direction = contact.kind() == Kind.ABOVE ? " above" : " below";
    int room = group.mark().room();
    int asked = contact.asked();
    var crossing = contact.crossing();
    String source = "";
    if (crossing != null) {
      var band = crossing.band();
      source = " · " + crossing.carrier() + " S" + band.first() + " to " + band.last();
      source +=
          group.mark().fits(contact) ? " · Band minimum" : " · Band minimum, location unknown";
    }
    return prefix
        + contact.peer()
        + direction
        + " · "
        + room
        + " clear, "
        + asked
        + " asked"
        + (contact.shortfall() ? " · Short " + (asked - room) : "")
        + (asked == contact.saved() ? "" : " · Saved request " + contact.saved())
        + source
        + " · Saved, unverified";
  }

  private static Marker marker(int number, Group group, String label) {
    var cell = group.mark();
    var at = cell.column();
    var low = new Jobs.Cell(at.x(), cell.low(), at.z());
    var high = new Jobs.Cell(at.x(), cell.high(), at.z());
    var state =
        group.contact().shortfall()
            ? MarkerState.WARNING
            : group.contact().kind() == Kind.UNKNOWN ? MarkerState.SKIPPED : MarkerState.NORMAL;
    // The line already spans both levels. Keep the text beside the crossing surface, away
    // from the selected road's support and corner labels.
    int level = group.contact().kind() == Kind.ABOVE ? cell.high() : cell.low();
    return new Marker(
        "meeting-" + number,
        at.station(),
        level,
        level,
        label,
        state,
        cell.fits(group.contact()) ? Optional.of(new Jobs.Box(low, high)) : Optional.empty());
  }

  private static Workspace.Point center(Cell cell) {
    var at = cell.column();
    return new Workspace.Point(at.x() + 0.5, cell.low() + 0.5, at.z() + 0.5);
  }

  private static Viewport.Outline outline(Cell cell, String color) {
    return outline(cell, cell.low(), color);
  }

  private static Viewport.Outline outline(Cell cell, int height, String color) {
    var at = cell.column();
    return new Viewport.Outline(
        new Workspace.Point(at.x(), height, at.z()),
        new Workspace.Point(at.x() + 1, height + 1, at.z() + 1),
        color,
        "stroke-selection",
        Viewport.LineStyle.SOLID);
  }

  /// Never turn a band minimum into an invented block. Only the saved road stacks have outlines. A
  /// matching column can illustrate the measured interval up to the estimated underside.
  private static void measure(
      List<Viewport.Primitive> parts, List<Line> lines, Group group, String color) {
    var cell = group.mark();
    var at = cell.column();
    if (!cell.fits(group.contact())) {
      parts.add(outline(cell, cell.deck(), color));
      return;
    }
    var lower = new Workspace.Point(at.x() + 0.5, cell.low() + 1, at.z() + 0.5);
    var upper = new Workspace.Point(at.x() + 0.5, cell.clearTo(), at.z() + 0.5);
    parts.add(outline(cell, color));
    parts.add(outline(cell, cell.high(), color));
    if (cell.room() > 0) {
      parts.add(
          new Viewport.Line(lower, upper, color, "stroke-selection", Viewport.LineStyle.DASHED));
    }
    int height = group.contact().kind() == Kind.ABOVE ? cell.high() : cell.low();
    int station = at.station();
    String legend = color.equals(SHORT) ? "Short road clearance" : "Crossing road";
    if (cell.clearTo() < cell.high()) {
      lines.add(
          new Line(
              "Carrier minimum",
              List.of(new Point(station, cell.clearTo()), new Point(station, cell.high())),
              color));
    }
    lines.add(
        new Line(
            legend,
            List.of(new Point(station, cell.low()), new Point(station, cell.clearTo())),
            color));
    lines.add(
        new Line(
            legend,
            List.of(
                new Point(Math.max(0, station - 0.5), height), new Point(station + 0.5, height)),
            color));
  }
}
