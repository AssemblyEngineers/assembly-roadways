package org.assemblyengine.studio.ui.kit;

import javax.swing.JList;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import org.assemblyengine.studio.workspace.RoadKeys;

/// The real search popup, created without asking Swing to put a window on a screen.
public final class RoadReferences {
  private RoadReferences() {}

  public static void choose(ReferenceList list, String name, boolean keyboard) {
    var popup = list.createSearchPopup();
    var search = (JTextField) popup.getClientProperty("kit.search");
    search.setText(name);
    if (keyboard) {
      RoadKeys.enter(search);
      return;
    }
    var body = (javax.swing.JPanel) popup.getComponent(0);
    var scroll = (JScrollPane) body.getComponent(1);
    var choices = (JList<?>) scroll.getViewport().getView();
    if (choices.getModel().getSize() != 1) throw new AssertionError("Missing road " + name);
    choices.setSize(choices.getPreferredSize());
    var row = choices.getCellBounds(0, 0);
    choices.dispatchEvent(
        new java.awt.event.MouseEvent(
            choices,
            java.awt.event.MouseEvent.MOUSE_CLICKED,
            1,
            0,
            row.x + 1,
            row.y + 1,
            1,
            false,
            java.awt.event.MouseEvent.BUTTON1));
  }
}
