package org.assemblyengine.studio.actions;

import org.assemblyengine.studio.workspace.RoadKeys;

/// Drive the actual palette's filter and Return binding.
public final class RoadPalette {
  private RoadPalette() {}

  public static void choose(ActionContext workspace, String words, String id) {
    var picker = CommandPalette.createPicker(workspace);
    picker.search().setText(words);
    var matches = picker.results();
    for (int index = 0; index < matches.getModel().getSize(); index++) {
      if (matches.getModel().getElementAt(index).id().equals(id)) {
        matches.setSelectedIndex(index);
        RoadKeys.enter(picker.search());
        return;
      }
    }
    throw new AssertionError("Missing palette entry " + id);
  }
}
