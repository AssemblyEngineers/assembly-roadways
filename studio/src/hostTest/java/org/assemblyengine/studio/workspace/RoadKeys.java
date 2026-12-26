package org.assemblyengine.studio.workspace;

import javax.swing.JComponent;

/// An off-screen Enter press in a focused control.
public final class RoadKeys {
  private RoadKeys() {}

  public static void enter(JComponent component) {
    RoadWindow.key(component, "ENTER");
  }
}
