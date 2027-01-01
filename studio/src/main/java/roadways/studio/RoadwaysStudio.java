package roadways.studio;

import java.awt.BorderLayout;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.api.Workspace;
import org.jspecify.annotations.Nullable;

/// Road drawing, surface choices and solve review for one Studio assembly.
public final class RoadwaysStudio implements StudioModule {
  private final ArrayDeque<Registration> registrations = new ArrayDeque<>();
  private Registration read = () -> {};
  private Registration catalog = () -> {};
  private Registration pictures = () -> {};
  private @Nullable StudioContext context;
  private @Nullable RoadSolves solves;
  private @Nullable GridSurvey grid;
  private @Nullable RoadInspector inspector;
  private RoadTypes types = new RoadTypes();
  private @Nullable RoadSelection road;
  private @Nullable RoadFinish finish;
  private @Nullable JunctionSelection junction;
  private @Nullable InterchangeSelection interchange;
  private Registration question = () -> {};
  private Registration findings = () -> {};
  private Registration meetingLayer = () -> {};
  private @Nullable Registration draft;
  private Controls.@Nullable ReferenceList interchangeRoads;
  private Controls.@Nullable ReferenceList junctionRoads;
  private long revision;
  private boolean loading;
  private @Nullable RouteInspector routeInspector;
  private @Nullable RouteSelection route;
  private @Nullable RoadProfile profile;
  private Viewport.@Nullable Overlay plan;
  private @Nullable Registration planLayer;
  private boolean reading;
  private boolean readFailed;

  @Override
  public void start(StudioContext supplied) {
    context = supplied;
    try {
      solves = new RoadSolves(context.jobs(), context.background(), this::publish);
      registrations.push(solves);
      grid = new GridSurvey(context, () -> types, this::busyReason, this::refreshActions);
      registrations.push(grid);
      inspector =
          new RoadInspector(
              context, solves, this::detachRamp, this::addMeeting, this::meetingReason);
      routeInspector = new RouteInspector(context, solves);
      registrations.push(
          context.inspector(
              new Contributions.InspectorSection("road-facts", "Roadways", this::facts)));
      registrations.push(context.tokens().listen(inspector::refresh));
      registrations.push(context.tokens().listen(routeInspector()::refresh));
      registrations.push(context.checkpointStore("data/stores/roadways"));
      registerTools();
      registerActions();
      registrations.push(context.selection().listen(this::selectionChanged));
      registrations.push(context.siteFiles().listenDesignChanges(this::designChanged));
      designChanged();
    } catch (RuntimeException | Error failure) {
      close();
      throw failure;
    }
  }

  /// Studio calls these actions and listeners only while the module is registered.
  private StudioContext context() {
    return Objects.requireNonNull(context);
  }

  private RoadInspector inspector() {
    return Objects.requireNonNull(inspector);
  }

  private RoadSolves solves() {
    return Objects.requireNonNull(solves);
  }

  private RouteInspector routeInspector() {
    return Objects.requireNonNull(routeInspector);
  }

  /// Share the Roadways title across the mutually exclusive selections.
  private JPanel facts() {
    var panel = new JPanel(new BorderLayout());
    panel.setOpaque(false);
    panel.add(inspector(), BorderLayout.NORTH);
    panel.add(routeInspector(), BorderLayout.SOUTH);
    return panel;
  }

  private void registerTools() {
    var tool =
        context()
            .tool(
                new Viewport.Tool(
                    "road",
                    "Road",
                    "Place or type corners in order. After Finish, check the heights and contacts and set the road type and width in the Inspector.",
                    "smooth",
                    "road",
                    "road",
                    Optional::empty,
                    true));
    registrations.push(tool);
    registrations.push(tool.listenFinished(this::finished));
    registrations.push(
        context()
            .tool(
                new Viewport.Tool(
                    "route",
                    "Route",
                    "Place or type the points the road must pass through. Choose the road type and width in the Inspector, then solve.",
                    "go-to",
                    "route",
                    "route",
                    this::busyReason,
                    true)));
    registrations.push(
        context()
            .shapeTool(
                new Contributions.ShapeTool(
                    "avoid-box",
                    "Avoid box",
                    "Draw a box that the selected route must keep clear of.",
                    "area",
                    Set.of("route"),
                    "avoid")));
  }

  private void registerActions() {
    action(
        "junction",
        "Junction",
        "Pick one or more roads, choose a meeting point and select a junction type.",
        "layers",
        this::junctionReason,
        this::askJunction);
    registerInterchangeActions();
    action(
        "street-grid",
        "Street grid",
        "Set the spacing and road types, then draw an empty box to survey for new streets.",
        "grid",
        this::busyReason,
        Objects.requireNonNull(grid)::ask);
    action(
        "type",
        "Type",
        "Choose a junction type, or open, change or copy a road type.",
        "layers",
        this::typeReason,
        this::openType);
    action(
        "take-out",
        "Take out",
        "Mark a road or junction for removal. Keep its name through apply, recapture and a second solve.",
        "close",
        this::takeOutReason,
        this::takeOut);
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
        "Solve the selected road, junction, interchange or route and review the proposed work.",
        "solve",
        this::targetReason,
        () -> solves().start(Objects.requireNonNull(target()), context()));
    action(
        "road-profile",
        "Road profile",
        "Show the saved deck and ground. Pick a station in the profile or a saved corner in the view.",
        "elevation",
        () ->
            profile == null || !profile.active()
                ? Optional.of("Select a road with a saved walk first.")
                : Optional.empty(),
        context()::showProfile);
    action(
        "route-profile",
        "Route profile",
        "Show the measured deck, ground and required points on the current side of the route review.",
        "elevation",
        () ->
            solves().profileAvailable()
                ? Optional.empty()
                : Optional.of("Open a route review with a measured line first."),
        context()::showProfile);
    action(
        "solve-stale",
        "Solve stale",
        "Solve all out-of-date elements and review the results.",
        "stale",
        this::busyReason,
        () -> context().jobs().solveOutOfDate());
    registerToolbar();
  }

  private void registerToolbar() {
    registrations.push(
        context()
            .toolbar(
                new Contributions.ToolbarGroup(
                    "roads",
                    "Roadways",
                    List.of(
                        "road",
                        "route",
                        "avoid-box",
                        "junction",
                        "interchange",
                        "street-grid",
                        "type",
                        "kit",
                        "solve",
                        "solve-stale",
                        "take-out"))));
  }

  private void registerInterchangeActions() {
    action(
        "interchange",
        "Interchange",
        "Pick two main roads, choose a pattern and set the type for the ramps.",
        "layers",
        this::interchangeReason,
        this::askInterchange);
    action(
        "detach-ramp",
        "Detach ramp",
        "Keep the selected ramp's line and radii when its interchange moves.",
        "close",
        this::detachReason,
        () -> detachRamp(Objects.requireNonNull(road)));
  }

  private void action(
      String id,
      String title,
      String description,
      String icon,
      Supplier<Optional<String>> reason,
      Runnable run) {
    registrations.push(
        context()
            .action(
                new Contributions.Action(
                    id, title, description, Optional.of(icon), Optional.empty(), reason, run)));
  }

  private Optional<String> roadReason() {
    if (reading) return Optional.of("Wait for the selected road to load.");
    if (readFailed) return Optional.of("Check the selected road and its design files.");
    return road == null ? Optional.of("Select one road first.") : Optional.empty();
  }

  private Optional<String> busyReason() {
    if (Objects.requireNonNull(grid).busy())
      return Optional.of("Finish the street grid survey and review first.");
    return solves().busy()
        ? Optional.of("Finish the current solve and review first.")
        : Optional.empty();
  }

  private @Nullable SolveTarget target() {
    if (road != null) return road;
    if (route != null) return route;
    return junction == null ? interchange : junction;
  }

  private Optional<String> targetReason() {
    if (reading) return Optional.of("Wait for the selected element to load.");
    if (readFailed) return Optional.of("Check the selected element and its design files.");
    if (target() == null)
      return Optional.of("Select one road, route, junction or interchange first.");
    return busyReason();
  }

  private Optional<String> junctionReason() {
    if (loading) return Optional.of("Wait for Studio to read the roads and junction types.");
    if (!types.hasRoads()) return Optional.of("Add an active road first.");
    if (!types.hasJunctionTypes()) return Optional.of("Add a junction type first.");
    return busyReason();
  }

  /// A successful edit check binds the action to a unique, writable source.
  private RoadTypes.Source editableSource(SolveTarget selected) {
    return Objects.requireNonNull(types.editable(selected));
  }

  private Optional<String> takeOutReason() {
    if (interchange != null || route != null)
      return Optional.of("Select a road or junction to take out.");
    return editableReason()
        .or(() -> RoadEdits.takeOutReason(editableSource(Objects.requireNonNull(target()))));
  }

  private Optional<String> editableReason() {
    return targetReason()
        .or(() ->
            types.editable(Objects.requireNonNull(target())) == null
                ? Optional.of("Choose one local road or junction with a unique name.")
                : Optional.empty());
  }

  private Optional<String> interchangeReason() {
    if (loading) return Optional.of("Wait for Studio to read the roads and interchange types.");
    return busyReason().or(() -> InterchangeQuestion.unavailable(types));
  }

  private void askInterchange() {
    long opened = revision;
    askInterchange(null, () -> checkRevision(opened).or(this::interchangeReason));
  }

  private void askInterchange(
      RoadContacts.@Nullable Meeting meeting, Supplier<Optional<String>> reason) {
    if (reason.get().isPresent()) return;
    closeQuestion();
    if (interchangeRoads == null)
      interchangeRoads = context().controls().referenceList("Main roads");
    var next = new InterchangeQuestion(context(), types, interchangeRoads, meeting);
    draft = next;
    Supplier<Optional<String>> refusal = () -> reason.get().or(() -> next.refusal(types));
    question =
        context()
            .ask(
                new Contributions.Question(
                    "Interchange",
                    next.content(),
                    "Review interchange",
                    refusal,
                    () -> {
                      if (draft != next) return;
                      if (refusal.get().isEmpty())
                        context().proposedEdits().review(next.proposal());
                      next.close();
                      draft = null;
                    }));
  }

  private Optional<String> detachReason() {
    return roadReason()
        .or(this::busyReason)
        .or(() ->
            road == null || road.detach() == null
                ? Optional.of("Select one local ramp that follows an interchange turn.")
                : Optional.empty());
  }

  private void detachRamp(RoadSelection selected) {
    if (selected != road || detachReason().isPresent()) return;
    closeQuestion();
    var detach = Objects.requireNonNull(selected.detach());
    long opened = revision;
    Supplier<Optional<String>> refusal = () -> checkTarget(selected, opened).or(this::detachReason);
    question =
        context()
            .ask(
                new Contributions.Question(
                    "Detach ramp " + selected.name(),
                    RoadEdits.note(context(), RampDetach.CONSEQUENCE, 4),
                    "Review detachment",
                    refusal,
                    () -> {
                      if (refusal.get().isEmpty())
                        context().proposedEdits().review(detach.proposal());
                    }));
  }

  private void askJunction() {
    long opened = revision;
    askJunction(null, () -> checkRevision(opened).or(this::junctionReason));
  }

  private void askJunction(
      RoadContacts.@Nullable Meeting meeting, Supplier<Optional<String>> reason) {
    if (reason.get().isPresent()) return;
    closeQuestion();
    if (junctionRoads == null) junctionRoads = context().controls().referenceList("Roads");
    var next =
        new JunctionQuestion(
            context(), types, context().selection().current(), junctionRoads, meeting);
    draft = next;
    question =
        context()
            .ask(
                new Contributions.Question(
                    "Junction",
                    next.content(),
                    "Review junction",
                    () -> reason.get().or(next::refusal),
                    () -> {
                      if (draft != next) return;
                      if (reason.get().isEmpty() && next.refusal().isEmpty())
                        context().proposedEdits().review(next.proposal());
                      next.close();
                      draft = null;
                    }));
  }

  private Optional<String> checkRevision(long opened) {
    if (revision != opened) return Optional.of("The design changed. Reopen the question.");
    return Optional.empty();
  }

  /// Bind each shortcut to the validated meetings of the current selection.
  private Optional<String> meetingReason(RoadContacts.Meeting meeting) {
    return roadReason()
        .or(() ->
            Objects.requireNonNull(road).meetings().contains(meeting)
                ? Optional.empty()
                : Optional.of("The written road changed. Check the meeting again."))
        .or(() -> meetingAvailability(meeting));
  }

  private Optional<String> meetingAvailability(RoadContacts.Meeting meeting) {
    return meeting.interchange() ? interchangeReason() : junctionReason();
  }

  /// A refresh of the same road can replace the Inspector snapshot while a question is open.
  private void addMeeting(RoadContacts.Meeting meeting) {
    if (meetingReason(meeting).isPresent()) return;
    var selected = Objects.requireNonNull(road);
    long opened = revision;
    Supplier<Optional<String>> reason =
        () ->
            checkRevision(opened)
                .or(() -> {
                  var elements = context().selection().current().elements();
                  if (elements.size() != 1
                      || !selected.name().equals(elements.getFirst().id())
                      || !elements.getFirst().file().filter(selected.file()::equals).isPresent())
                    return Optional.of("The selection changed. Reopen the question.");
                  if (!reading && (road == null || !road.meetings().contains(meeting)))
                    return Optional.of("The written road changed. Check the meeting again.");
                  return meetingAvailability(meeting);
                });
    if (meeting.interchange()) askInterchange(meeting, reason);
    else askJunction(meeting, reason);
  }

  private Optional<String> checkTarget(SolveTarget selected, long opened) {
    if (selected != target()) return Optional.of("The selection changed. Reopen the question.");
    return checkRevision(opened).or(this::targetReason);
  }

  private void takeOut() {
    if (takeOutReason().isPresent()) return;
    closeQuestion();
    var selected = Objects.requireNonNull(target());
    long opened = revision;
    question =
        context()
            .ask(
                new Contributions.Question(
                    "Take out " + selected.name(),
                    RoadEdits.explanation(context(), selected),
                    "Review removal",
                    () -> checkTarget(selected, opened).or(this::takeOutReason),
                    () -> {
                      if (checkTarget(selected, opened).isEmpty()) {
                        context()
                            .proposedEdits()
                            .review(RoadEdits.takeOut(editableSource(selected)));
                      }
                    }));
  }

  private void openType() {
    if (junction == null) {
      selectedInspector().openType((TypeTarget) Objects.requireNonNull(target()), types);
      return;
    }
    closeQuestion();
    var selected = junction;
    long opened = revision;
    var choices = new JunctionChoices(context(), types, selected.type());
    question =
        context()
            .ask(
                new Contributions.Question(
                    "Junction type",
                    choices.component(),
                    "Review type",
                    () ->
                        checkTarget(selected, opened)
                            .or(() -> choices.refusal(selected.roads().size()))
                            .or(() ->
                                selected.type().equals(choices.choice())
                                    ? Optional.of("Choose a different junction type.")
                                    : Optional.empty()),
                    () -> {
                      if (checkTarget(selected, opened).isEmpty()) {
                        context()
                            .proposedEdits()
                            .review(
                                RoadEdits.type(
                                    editableSource(selected),
                                    Objects.requireNonNull(choices.choice())));
                      }
                    }));
  }

  private void closeQuestion() {
    question.close();
    if (draft != null) draft.close();
    draft = null;
  }

  private Optional<String> typeReason() {
    if (junction != null) return editableReason();
    if (route == null && road == null) return roadReason();
    return targetReason()
        .or(() ->
            !(target() instanceof TypeTarget selected) || selected.type() == null
                ? Optional.of("Choose a road type in the Inspector first.")
                : Optional.empty())
        .or(() ->
            selectedInspector().availableForEditing()
                ? Optional.empty()
                : Optional.of("Open the Inspector for the selected road or route first."));
  }

  private InspectorRows selectedInspector() {
    return route == null ? inspector() : routeInspector();
  }

  private Optional<String> kitReason() {
    return roadReason()
        .or(() ->
            kit()
                .map(name -> context().hostActionUnavailableReason("kit.open", name))
                .orElseGet(() -> Optional.of("Wait for Studio to read the road's kit.")));
  }

  private Optional<String> kit() {
    return context().selection().dataFile(Objects.requireNonNull(road).name(), "kit");
  }

  private void openKit() {
    kit().ifPresent(name -> context().runHostAction("kit.open", name));
  }

  /// Finish delivers the edited buffer even when no design notification has arrived. Rescan
  /// effective files so old peers, including the road's previous line, cannot supply the result.
  private void finished(Viewport.Finished event) {
    finish = RoadFinish.of(event);
    designChanged();
  }

  private void selectionChanged(Workspace.Selected selection) {
    if (finish != null && !finish.matches(selection)) clearFinish();
    read(selection);
  }

  private void clearFinish() {
    finish = null;
    inspector().finished(null);
  }

  /// Selection and solved-member notifications can arrive together, particularly after a batch
  /// review. Scan the assembly once per design revision and read the latest selection from that
  /// scan.
  private void designChanged() {
    inspector()
        .finished(finish == null ? null : new RoadContacts.Report("Checking the written road…"));
    revision++;
    if (!loading) scan();
    selectionChanged(context().selection().current());
  }

  private void scan() {
    loading = true;
    long requested = revision;
    var files = context().siteFiles();
    var drawing = finish;
    catalog =
        context()
            .background()
            .submit(
                () -> {
                  var next = RoadTypes.read(files);
                  return new Catalog(next, drawing == null ? null : drawing.describe(next));
                },
                result -> {
                  if (requested != revision) {
                    scan();
                    return;
                  }
                  loading = false;
                  var next = result.types();
                  if (!types.samePictures(next)) {
                    var previous = pictures;
                    pictures = context().pictures(next);
                    previous.close();
                  }
                  types = next;
                  if (finish != null && finish == drawing) {
                    if (result.report() == null) clearFinish();
                    else inspector().finished(result.report());
                  }
                  read(context().selection().current());
                },
                failure -> {
                  if (requested != revision) scan();
                  else unavailable();
                });
  }

  /// The drawing and its neighbors must come from the same effective design scan.
  private record Catalog(RoadTypes types, RoadContacts.@Nullable Report report) {}

  /// A superseded selection cannot publish observations for the next element.
  private void read(Workspace.Selected selection) {
    read.close();
    clearPlan();
    meetingLayer.close();
    meetingLayer = () -> {};
    if (profile != null) profile.clear();
    readFailed = false;
    findings.close();
    var elements = selection.elements();
    var element = elements.size() == 1 ? elements.getFirst() : null;
    reading = element != null && element.file().isPresent();
    var selected = target();
    if (!reading) closeProfile();
    if (element == null || !reading || selected != null && !selected.name().equals(element.id())) {
      junction = null;
      interchange = null;
      road = null;
      route = null;
      routeInspector().showRoute(null, types);
      inspector().showRoad(null, types);
    } else {
      inspector().checkingMeetings();
      inspector().loadingTypes();
      routeInspector().loadingTypes();
    }
    publish();
    if (element == null || !reading || loading) return;
    var files = context().siteFiles();
    var snapshot = types;
    read =
        context()
            .background()
            .submit(
                () -> {
                  var current = RoadSelection.read(files, element, snapshot);
                  if (current != null) return AcceptedPlan.prepare(current);
                  var meeting = JunctionSelection.read(files, element, snapshot);
                  if (meeting != null) return AcceptedPlan.prepare(meeting);
                  return AcceptedPlan.prepare(InterchangeSelection.read(files, element, snapshot));
                },
                this::selected,
                failure -> unavailable());
  }

  private void selected(AcceptedPlan loaded) {
    var selected = loaded.target();
    plan = loaded.drawing();
    reading = false;
    road = selected instanceof RoadSelection current ? current : null;
    route = selected instanceof RouteSelection current ? current : null;
    routeInspector().showRoute(route, types);
    junction = selected instanceof JunctionSelection current ? current : null;
    interchange = selected instanceof InterchangeSelection current ? current : null;
    solves().observed(selected);
    if (interchange != null) {
      inspector().showInterchange(interchange);
    } else if (junction == null) {
      inspector().showRoad(road, types);
      if (road != null) showMeetings(road);
    } else {
      inspector().showJunction(junction, types);
      findings = context().findings().listen(junction.name(), _ -> inspector().refresh());
    }
    publish();
  }

  /// A written contact is selectable before the first solve. Capture this selection so an old
  /// overlay cannot start a question after a new selection or a design edit.
  private void showMeetings(RoadSelection selected) {
    if (selected.meetings().isEmpty() || selected.saved() != null) return;
    var items = new ArrayList<Viewport.Primitive>();
    for (var meeting : selected.meetings()) {
      items.add(
          meeting.pickable(picked -> {
            if (road == selected) addMeeting(picked);
          }));
    }
    var key = List.of(new Viewport.LegendEntry("Written meetings", "cad-snap"));
    var overlay = new Viewport.Overlay(items, key, "Written meetings");
    meetingLayer = context().overlay("road-contact-actions", () -> overlay);
  }

  private void closeProfile() {
    if (profile != null) profile.close();
    profile = null;
  }

  private void unavailable() {
    closeProfile();
    clearFinish();
    if (loading) {
      types = new RoadTypes();
      pictures.close();
    }
    loading = false;
    readFailed = reading;
    junction = null;
    interchange = null;
    reading = false;
    road = null;
    route = null;
    routeInspector().showRoute(null, types);
    inspector().showRoad(null, types);
    publish();
  }

  private void publish() {
    updatePlan();
    if (!reading) updateProfile();
    var status =
        Optional.ofNullable(target())
            .map(selected ->
                new Contributions.SolveStatus(
                    selected.name(),
                    solves().standing(selected),
                    Optional.of("solve"),
                    Optional.empty(),
                    Optional.empty()));
    context().publishSolveStatus(status);
    refreshActions();
    routeInspector().refreshSearch();
  }

  /// Survey activity changes the availability of both registered actions and Inspector buttons.
  private void refreshActions() {
    context().refreshActionAvailability();
    inspector().refresh();
  }

  /// A guarded comparison owns its own before and proposed geometry. Restore only the last
  /// selection read when it closes, including after rejection.
  private void updatePlan() {
    if (plan == null || solves().reviewing(target())) {
      if (planLayer != null) planLayer.close();
      planLayer = null;
    } else if (planLayer == null) {
      var snapshot = plan;
      planLayer = context().overlay("saved-plan", () -> snapshot);
    }
  }

  private void clearPlan() {
    plan = null;
    if (planLayer != null) planLayer.close();
    planLayer = null;
  }

  /// A first solve may stop before a walk exists. Keep a stop-only source while the structured
  /// refusal is current, and retain the saved profile subscription across a selection refresh.
  private void updateProfile() {
    var walk = road == null || road.saved() == null ? null : road.saved().profile();
    var stops =
        road == null
            ? List.<RoadConflict>of()
            : RoadConflict.current(road.name(), solves().stops(road));
    if (walk == null && stops.isEmpty()) {
      if (profile != null) profile.close();
      profile = null;
    } else if (profile != null && profile.active()) {
      profile.update(stops);
    } else {
      if (profile == null) profile = new RoadProfile(context(), this::addMeeting);
      profile.show(
          walk == null ? new RoadProfile.Walk(Objects.requireNonNull(road).name()) : walk,
          stops,
          Objects.requireNonNull(road).meetings());
    }
  }

  @Override
  public void close() {
    if (finish != null) clearFinish();
    read.close();
    clearPlan();
    meetingLayer.close();
    closeProfile();
    catalog.close();
    findings.close();
    closeQuestion();
    junctionRoads = null;
    interchangeRoads = null;
    pictures.close();
    while (!registrations.isEmpty()) registrations.pop().close();
    if (context != null) context.publishSolveStatus(Optional.empty());
    context = null;
    junction = null;
    interchange = null;
    route = null;
    road = null;
    types = new RoadTypes();
  }
}
