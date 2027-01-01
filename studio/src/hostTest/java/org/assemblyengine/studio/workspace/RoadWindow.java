package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.RoadPalette;
import org.assemblyengine.studio.artifacts.WorldInspection;
import org.assemblyengine.studio.cli.WorldInspect;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;

/// The installed Studio workspace, on an isolated fixture with its own preferences and capture.
final class RoadWindow implements AutoCloseable {
  final Path site;
  final DemoSite model;
  final WorkspaceView view;
  final List<String> modules = new ArrayList<>();
  DialogScaffold question;

  RoadWindow(Path temporary, Theme theme) throws Exception {
    this(temporary, theme, false);
  }

  RoadWindow(Path temporary, Theme theme, boolean reopen) throws Exception {
    this(temporary, theme, reopen, false);
  }

  static RoadWindow grid(Path temporary, Theme theme) throws Exception {
    return new RoadWindow(temporary, theme, false, true);
  }

  /// Include the design in the initial world inspection and the first language server check.
  static RoadWindow withDesign(
      Path temporary, Theme theme, boolean grid, String file, String design) throws Exception {
    var site = temporary.resolve("site");
    install(site, grid);
    Files.writeString(site.resolve(file), design);
    return new RoadWindow(temporary, theme, true, grid);
  }

  /// Use the same offline capture as the grid test and the four-arm streets in the ring proof.
  static RoadWindow junction(Path temporary, Theme theme) throws Exception {
    var site = temporary.resolve("site");
    install(site, true);
    Files.writeString(
        site.resolve("roads/roads.ae"),
        """
        road west {
          line = [[8, 65, 48], [88, 65, 48]]
          width = 13
          type = std_street
        }

        road north {
          line = [[48, 65, 8], [48, 65, 88]]
          width = 13
          type = std_street
        }
        """);
    return new RoadWindow(temporary, theme, true, true);
  }

  private RoadWindow(Path temporary, Theme theme, boolean reopen, boolean grid) throws Exception {
    site = temporary.resolve("site");
    if (!reopen) install(site, grid);
    var engine = Path.of(System.getProperty("roadways.ae"));
    var inspection = new WorldInspect().read(engine, site, null);
    model = DemoSite.openWorld((WorldInspection.World) inspection);
    var preferences =
        new StudioPreferences(
            temporary.resolve(
                reopen ? "reopened/preferences.properties" : "state/preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(engine);
    var prompts =
        new WorkspacePrompts(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            (title, dialog) -> {},
            null,
            null,
            (name, fingerprint) -> modules.add(name),
            dialog -> question = dialog);
    view =
        edt(() -> {
          StudioTheme.install(theme);
          var workspace =
              WorkspaceView.of(model)
                  .preferences(preferences)
                  .prompts(prompts)
                  .onQuit(() -> {})
                  .changeTheme(changed -> {})
                  .build();
          workspace.setSize(1600, 1600);
          return workspace;
        });
    view.extensionSession().ready().get(60, TimeUnit.SECONDS);
    await(() -> view.extensionSession().loadedModules().size() == 3, "three modules");
    var design = Path.of("roads/roads.ae");
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(design));
    await(() -> view.editorPanel().openDesignText(design).isPresent(), "design file");
    if (grid) await(() -> model.lsp().designCurrent(), "checked grid assembly");
  }

  void openChecked(Path file, String element) throws Exception {
    SwingUtilities.invokeAndWait(() -> view.editorPanel().open(file));
    await(() -> view.editorPanel().openDesignText(file).isPresent(), "the open tab for " + file);
    var lsp = model.lsp();
    var path = file.toString().replace('\\', '/');
    await(() -> lsp.designCurrent(), "the checked version of " + path, 30);
    edt(() -> {
      var tab = view.editorPanel().tabOfFile(file);
      assertNotNull(tab);
      assertEquals(file, tab.editor.file());
      var version = lsp.fileVersions().get(path);
      assertNotNull(version, () -> "Expected " + path + " among " + lsp.fileVersions());
      assertEquals(version, lsp.elementVersions().get(path));
      var buffer = view.editorPanel().editBuffer(file).orElseThrow();
      assertEquals(version.longValue(), buffer.version());
      var source =
          lsp.elements().stream()
              .filter(entry -> element.equals(entry.name()))
              .findFirst()
              .orElseThrow(
                  () -> new AssertionError("Missing " + element + " in " + lsp.elements()));
      assertEquals(path, source.path());
      return null;
    });
  }

  static void install(Path site, boolean grid) throws Exception {
    install(site, grid ? Path.of(System.getProperty("roadways.grid")) : null);
  }

  static void install(Path site, Path ground) throws Exception {
    Path fixture = Path.of(System.getProperty("roadways.site"));
    copy(fixture, site, ground != null);
    if (ground != null) copy(ground, site, false);
    Files.delete(site.resolve("roads/first.ae"));
    Files.delete(site.resolve("roads/second.ae"));
    Files.writeString(site.resolve("roads/roads.ae"), "# Roads\n");
  }

  static void copy(Path fixture, Path site, boolean replaceGround) throws Exception {
    try (var files = Files.walk(fixture)) {
      for (Path path : files.toList()) {
        var relative = fixture.relativize(path);
        if (replaceGround
            && (relative.startsWith(".ae-world/snapshots")
                || relative.equals(Path.of("roads/assembly.ae")))) continue;
        var target = site.resolve(relative);
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
  }

  static String action(String id) {
    return ModuleContext.actionId("roadways", id);
  }

  static <T> T edt(Callable<T> work) throws Exception {
    var task = new FutureTask<>(work);
    SwingUtilities.invokeAndWait(task);
    return task.get();
  }

  void await(Callable<Boolean> condition, String description) throws Exception {
    await(condition, description, 5);
  }

  void await(Callable<Boolean> condition, String description, int seconds) throws Exception {
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds);
    while (!edt(condition)) {
      if (System.nanoTime() >= until) {
        throw new AssertionError(
            "Waiting for "
                + description
                + ". "
                + edt(() ->
                    view.toolsForTest().session().message()
                        + " "
                        + view.statusBar().message()
                        + " "
                        + view.unavailableReason(action("road"))
                        + " "
                        + view.unavailableReason("tools.scratch")
                        + " "
                        + view.toolsForTest().session().drawing()
                        + " "
                        + view.view3dPane().mode()
                        + " "
                        + view.unavailableReason("tools.commit")
                        + " "
                        + view.unavailableReason("proposal.accept")));
      }
      Thread.sleep(40);
    }
  }

  /// Trigger a real keyboard binding without a display or an operating-system input device.
  static void key(JComponent field, String stroke) {
    var key = KeyStroke.getKeyStroke(stroke);
    var binding = field.getInputMap().get(key);
    if (binding == null)
      binding = field.getInputMap(JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT).get(key);
    field
        .getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, stroke));
  }

  void choose(String words, String id) throws Exception {
    await(() -> view.unavailableReason(id) == null, id);
    SwingUtilities.invokeAndWait(() -> RoadPalette.choose(view, words, id));
  }

  /// Follow the normal workspace controls in a pointer flow, including the unnamed dock stripe
  /// buttons and preview tabs.
  void clickControl(String id) throws Exception {
    var button =
        edt(() ->
            find(
                view,
                AbstractButton.class,
                b ->
                    id.equals(b.getClientProperty("studio.actionId"))
                        || id.equals(b.getAccessibleContext().getAccessibleName())));
    if (button == null) throw new AssertionError("Missing control " + id);
    click(button);
  }

  void press(String id) throws Exception {
    await(() -> view.unavailableReason(action(id)) == null, id);
    click(button("extension-action-" + action(id)));
  }

  AbstractButton button(String name) throws Exception {
    await(
        () ->
            find(view, AbstractButton.class, b -> name.equals(b.getName()) && b.isEnabled())
                != null,
        name);
    return edt(() -> find(view, AbstractButton.class, b -> name.equals(b.getName())));
  }

  void click(Component button) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      layout(view);
      clickAt(button, button.getWidth() / 2, button.getHeight() / 2);
    });
  }

  static void clickAt(Component component, int x, int y) {
    for (int id :
        List.of(MouseEvent.MOUSE_PRESSED, MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
      component.dispatchEvent(
          new MouseEvent(component, id, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
    }
  }

  static <T> T find(Component root, Class<T> kind, Predicate<T> wanted) {
    if (!root.isVisible()) return null;
    if (kind.isInstance(root) && wanted.test(kind.cast(root))) return kind.cast(root);
    if (root instanceof Container container) {
      for (var child : container.getComponents()) {
        var match = find(child, kind, wanted);
        if (match != null) return match;
      }
    }
    return null;
  }

  static void layout(Container root) {
    invalidate(root);
    arrange(root);
  }

  private static void invalidate(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof Container container) invalidate(container);
    }
    root.invalidate();
  }

  private static void arrange(Container root) {
    root.doLayout();
    for (var child : root.getComponents()) {
      if (child instanceof Container container) arrange(container);
    }
  }

  BufferedImage picture() throws Exception {
    return picture(view);
  }

  static BufferedImage picture(JComponent component) throws Exception {
    return edt(() -> {
      layout(component);
      layout(component);
      var image =
          new BufferedImage(
              component.getWidth(), component.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      try {
        component.paint(graphics);
      } finally {
        graphics.dispose();
      }
      return image;
    });
  }

  /// Studio finishes checkpoint writes asynchronously after disposal.
  private void awaitCheckpointWrites() throws InterruptedException {
    var folder = site.getParent();
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    long previous = -1;
    while (System.nanoTime() < until) {
      long changed = folder.toFile().lastModified();
      try (var paths = Files.walk(folder)) {
        changed = paths.mapToLong(path -> path.toFile().lastModified()).max().orElse(0);
      } catch (java.io.IOException | java.io.UncheckedIOException retry) {
        previous = -1;
        continue;
      }
      if (previous == changed) return;
      previous = changed;
      Thread.sleep(500);
    }
    throw new AssertionError("Checkpoint writes did not settle.");
  }

  @Override
  public void close() {
    try {
      SwingUtilities.invokeAndWait(view::dispose);
      awaitCheckpointWrites();
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    } catch (java.lang.reflect.InvocationTargetException failure) {
      throw new AssertionError(failure);
    }
  }
}
