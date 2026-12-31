package roadways.studio;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.GraphicsEnvironment;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.View;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.jspecify.annotations.Nullable;

/// Shared width-aware rows for the scrolling Inspector form.
@SuppressWarnings("serial")
abstract class InspectorRows extends JPanel {
  final StudioContext context;
  final Tokens tokens;
  private @Nullable TypeEditor editor;

  InspectorRows(StudioContext context) {
    this.context = context;
    this.tokens = context.tokens();
    setLayout(null);
    setOpaque(false);
    setVisible(false);
  }

  abstract void refresh();

  final boolean availableForEditing() {
    return mounted(this, GraphicsEnvironment.isHeadless());
  }

  /// A closed desktop dock can retain an entirely visible subtree outside any showing window. The
  /// off-screen host has no window, so use the visibility of its mounted ancestors there.
  static boolean mounted(Component section, boolean offscreen) {
    if (!offscreen && !section.isShowing()) return false;
    if (section.getParent() == null) return false;
    for (Component part = section; part != null; part = part.getParent()) {
      if (!part.isVisible()) return false;
    }
    return true;
  }

  final void rebaseType(@Nullable TypeTarget selected, RoadTypes types) {
    if (editor != null && !editor.rebase(selected, types)) editor = null;
  }

  final void loadingTypes() {
    if (editor != null) editor.updateTypes(null);
  }

  final void openType(TypeTarget selected, RoadTypes types) {
    if (editor == null) editor = new TypeEditor(context, selected, types, this::closeType);
    refresh();
    editor.focus();
  }

  final void clearType() {
    editor = null;
  }

  private void closeType() {
    editor = null;
    refresh();
  }

  final void addTypeEditor() {
    if (editor != null) {
      editor.refreshTheme();
      addRow(editor);
    }
  }

  final JButton button(String title, Runnable action) {
    var button = new JButton(title);
    button.setFont(tokens.type("ui-body"));
    button.addActionListener(_ -> action.run());
    addRow(button);
    return button;
  }

  final JTextArea line(String text, String color) {
    var area = new JTextArea(text);
    area.setFont(tokens.type("ui-body"));
    area.setForeground(tokens.color(color));
    area.setOpaque(false);
    area.setEditable(false);
    area.setFocusable(false);
    area.setLineWrap(true);
    area.setWrapStyleWord(true);
    addRow(area);
    return area;
  }

  final void addRow(JComponent row) {
    row.setAlignmentX(Component.LEFT_ALIGNMENT);
    add(row);
  }

  /// The Inspector measures this section before it lays out the scrolling form. Wrap every sentence
  /// at the available width and keep the diagram and editor at their natural heights.
  @Override
  public Dimension getPreferredSize() {
    int width = availableWidth();
    return new Dimension(width, heightAt(width, false));
  }

  @Override
  public Dimension getMinimumSize() {
    return new Dimension(0, getPreferredSize().height);
  }

  @Override
  public Dimension getMaximumSize() {
    return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
  }

  private int availableWidth() {
    var viewport = (JViewport) SwingUtilities.getAncestorOfClass(JViewport.class, this);
    if (viewport != null && viewport.getWidth() > 0) {
      int width = viewport.getWidth();
      for (var parent = getParent(); parent != viewport; parent = parent.getParent()) {
        var insets = parent.getInsets();
        width -= insets.left + insets.right;
      }
      return Math.max(1, width);
    }
    return getWidth() > 0 ? getWidth() : tokens.size("dock-properties-min-width");
  }

  @Override
  public void doLayout() {
    heightAt(Math.max(1, getWidth()), true);
  }

  private int heightAt(int width, boolean layout) {
    int y = 0;
    for (var row : getComponents()) {
      if (y > 0) y += tokens.size("space-4");
      int height = row.getPreferredSize().height;
      if (row instanceof JTextArea area) {
        var root = area.getUI().getRootView(area);
        var insets = area.getInsets();
        root.setSize(Math.max(1, width - insets.left - insets.right), Float.MAX_VALUE);
        height = (int) Math.ceil(root.getPreferredSpan(View.Y_AXIS)) + insets.top + insets.bottom;
      }
      if (layout) row.setBounds(0, y, width, height);
      y += height;
    }
    return y;
  }
}
