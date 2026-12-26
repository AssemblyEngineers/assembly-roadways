package org.assemblyengine.studio.workspace;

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
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;

/// The installed Studio workspace, on an isolated fixture with its own preferences and capture.
final class RoadWindow implements AutoCloseable {
  final Path site;
  final WorkspaceView view;
  final List<String> modules = new ArrayList<>();

  RoadWindow(Path temporary, Theme theme) throws Exception {
    site = temporary.resolve("site");
    Path fixture = Path.of(System.getProperty("roadways.site"));
    try (var files = Files.walk(fixture)) {
      for (Path path : files.toList()) {
        var target = site.resolve(fixture.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(target);
        else Files.copy(path, target);
      }
    }
    Files.delete(site.resolve("first.ae"));
    Files.delete(site.resolve("second.ae"));
    Files.writeString(site.resolve("roads.ae"), "# Roads\n");
    var model = DemoSite.openLocal(site);
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setSiteTrust(model.root(), true);
    preferences.setEnginePath(Path.of(System.getProperty("roadways.ae")));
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
            (name, fingerprint) -> modules.add(name));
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
    long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(45);
    while (!edt(condition)) {
      if (System.nanoTime() >= until) {
        throw new AssertionError(
            "Waiting for "
                + description
                + ". "
                + edt(() ->
                    view.toolsForTest().session().message() + " " + view.statusBar().message()));
      }
      Thread.sleep(40);
    }
  }

  /// Trigger a real keyboard binding without a display or an operating-system input device.
  static void key(JComponent field, String stroke) {
    var binding = field.getInputMap().get(KeyStroke.getKeyStroke(stroke));
    field
        .getActionMap()
        .get(binding)
        .actionPerformed(new ActionEvent(field, ActionEvent.ACTION_PERFORMED, stroke));
  }

  void choose(String words, String id) throws Exception {
    await(() -> view.unavailableReason(id) == null, id);
    SwingUtilities.invokeAndWait(() -> RoadPalette.choose(view, words, id));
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
    root.invalidate();
    root.doLayout();
    for (var child : root.getComponents()) {
      if (child instanceof Container container) layout(container);
    }
  }

  BufferedImage picture() throws Exception {
    return edt(() -> {
      layout(view);
      layout(view);
      var image = new BufferedImage(view.getWidth(), view.getHeight(), BufferedImage.TYPE_INT_RGB);
      var graphics = image.createGraphics();
      try {
        view.paint(graphics);
      } finally {
        graphics.dispose();
      }
      return image;
    });
  }

  @Override
  public void close() {
    try {
      SwingUtilities.invokeAndWait(view::dispose);
    } catch (InterruptedException failure) {
      Thread.currentThread().interrupt();
      throw new AssertionError(failure);
    } catch (java.lang.reflect.InvocationTargetException failure) {
      throw new AssertionError(failure);
    }
  }
}
