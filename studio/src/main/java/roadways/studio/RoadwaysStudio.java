package roadways.studio;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;

/// Road drawing, surface choices and solve review for one Studio site.
public final class RoadwaysStudio implements StudioModule {
  private final ArrayDeque<Registration> registrations = new ArrayDeque<>();
  private Registration read = () -> {};
  private Registration pictures = () -> {};
  private StudioContext context;
  private RoadSolves solves;
  private GridSurvey grid;
  private RoadInspector inspector;
  private RoadTypes types = new RoadTypes();
  private RoadSelection road;
  private boolean reading;
  private boolean readFailed;

  @Override
  public void start(StudioContext supplied) {
    context = supplied;
    try {
      solves = new RoadSolves(context.jobs(), context.background(), this::publish);
      registrations.push(solves);
      grid = new GridSurvey(context, () -> types, this::busyReason);
      registrations.push(grid);
      inspector = new RoadInspector(context, solves);
      registrations.push(
          context.inspector(
              new Contributions.InspectorSection("road-facts", "Road", () -> inspector)));
      registrations.push(context.tokens().listen(inspector::refresh));
      registrations.push(context.checkpointStore("data/stores/roadways"));
      registerActions();
      registrations.push(context.selection().listen(this::read));
      registrations.push(
          context.siteFiles().listenDesignChanges(() -> read(context.selection().current())));
      read(context.selection().current());
    } catch (RuntimeException | Error failure) {
      close();
      throw failure;
    }
  }

  private void registerActions() {
    registrations.push(
        context.tool(
            new Viewport.Tool(
                "road",
                "Road",
                "Place or type corners in order. Finish the line, then set its road type and width in the Inspector.",
                "smooth",
                "road",
                "road",
                Optional::empty,
                true)));
    action(
        "street-grid",
        "Street grid",
        "Set the spacing and road types, then draw an empty box to survey for new streets.",
        "grid",
        this::busyReason,
        grid::ask);
    action(
        "type",
        "Type",
        "Choose a road type, open the current type or copy it from a locked library.",
        "layers",
        this::typeReason,
        () -> inspector.openType(types));
    action(
        "kit",
        "Kit",
        "Open the selected road's kit. Studio offers a copy of locked kits.",
        "block-pack",
        this::kitReason,
        this::openKit);
    action(
        "solve",
        "Solve",
        "Solve the selected road and review the proposed work.",
        "solve",
        this::solveReason,
        () -> solves.start(road));
    action(
        "solve-stale",
        "Solve stale",
        "Solve all out-of-date elements and review the results.",
        "stale",
        this::busyReason,
        () -> context.jobs().solveOutOfDate());
    registrations.push(
        context.toolbar(
            new Contributions.ToolbarGroup(
                "roads",
                "Roadways",
                List.of("road", "street-grid", "type", "kit", "solve", "solve-stale"))));
  }

  private void action(
      String id,
      String title,
      String description,
      String icon,
      Supplier<Optional<String>> reason,
      Runnable run) {
    registrations.push(
        context.action(
            new Contributions.Action(
                id, title, description, Optional.of(icon), Optional.empty(), reason, run)));
  }

  private Optional<String> roadReason() {
    if (reading) return Optional.of("Wait for the selected road to load.");
    if (readFailed) return Optional.of("Check the selected road and its design files.");
    return road == null ? Optional.of("Select one road first.") : Optional.empty();
  }

  private Optional<String> busyReason() {
    if (grid.busy()) return Optional.of("Finish the street grid survey and review first.");
    return solves.busy()
        ? Optional.of("Finish the current solve and review first.")
        : Optional.empty();
  }

  private Optional<String> solveReason() {
    return roadReason().or(this::busyReason);
  }

  private Optional<String> typeReason() {
    return roadReason()
        .or(() ->
            road.type() == null
                ? Optional.of("Choose a road type in the Inspector first.")
                : Optional.empty())
        .or(() ->
            inspector.availableForEditing()
                ? Optional.empty()
                : Optional.of("Open the Inspector for the selected road first."));
  }

  private Optional<String> kitReason() {
    return roadReason()
        .or(() ->
            kit()
                .map(name -> context.hostActionUnavailableReason("kit.open", name))
                .orElseGet(() -> Optional.of("Wait for Studio to read the road's kit.")));
  }

  private Optional<String> kit() {
    return context.selection().dataFile(road.name(), "kit");
  }

  private void openKit() {
    kit().ifPresent(name -> context.runHostAction("kit.open", name));
  }

  /// Suppress callbacks from a superseded selection. Read effective buffers and locked libraries on
  /// the background executor, then publish the picture provider only when changed.
  private void read(Workspace.Selected selection) {
    read.close();
    readFailed = false;
    var elements = selection.elements();
    var element = elements.size() == 1 ? elements.getFirst() : null;
    reading = element != null && element.file().isPresent();
    if (!reading || road != null && !road.name().equals(element.id())) {
      road = null;
      inspector.showRoad(null, types);
    } else {
      inspector.loadingTypes();
    }
    publish();
    var files = context.siteFiles();
    read =
        context
            .background()
            .submit(
                () -> RoadTypes.read(files), next -> load(next, element), failure -> unavailable());
  }

  private void load(RoadTypes next, Workspace.Element element) {
    if (!types.samePictures(next)) {
      var previous = pictures;
      pictures = context.pictures(next);
      previous.close();
    }
    types = next;
    context.refreshActionAvailability();
    if (!reading) return;
    var files = context.siteFiles();
    read =
        context
            .background()
            .submit(
                () -> RoadSelection.read(files, element, next),
                selected -> {
                  reading = false;
                  road = selected;
                  solves.observed(selected);
                  inspector.showRoad(road, types);
                  publish();
                },
                failure -> unavailable());
  }

  private void unavailable() {
    readFailed = reading;
    reading = false;
    road = null;
    inspector.showRoad(null, types);
    publish();
  }

  private void publish() {
    var status =
        Optional.ofNullable(road)
            .map(selected ->
                new Contributions.SolveStatus(
                    selected.name(),
                    solves.standing(selected),
                    Optional.of("solve"),
                    Optional.empty(),
                    Optional.empty()));
    context.publishSolveStatus(status);
    context.refreshActionAvailability();
    inspector.refresh();
  }

  @Override
  public void close() {
    read.close();
    pictures.close();
    while (!registrations.isEmpty()) registrations.pop().close();
    if (context != null) context.publishSolveStatus(Optional.empty());
    context = null;
    road = null;
    types = new RoadTypes();
  }
}
