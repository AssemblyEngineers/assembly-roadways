package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Container;
import java.util.List;

/// Check Studio's actual label placement, including its suppression of overlapping text.
public final class ProfileLabels {
  private ProfileLabels() {}

  public static void check(Container pane) {
    var labels =
        chart(pane).layoutPainted().markers().stream()
            .filter(hit -> hit.label() != null)
            .map(hit -> hit.marker().id() + " " + hit.marker().label())
            .toList();
    for (String text :
        List.of("support-24 Saved span", "support-111 Saved ridge_bore", "1 clear, 0 asked")) {
      assertTrue(labels.stream().anyMatch(label -> label.contains(text)), text + " in " + labels);
    }
  }

  /// Read Studio's painted marker layout, including labels available only through the picker.
  public static List<String> marks(Container pane) {
    return chart(pane).layoutPainted().markers().stream().map(hit -> hit.marker().label()).toList();
  }

  private static ProfileChart chart(Container parent) {
    for (var child : parent.getComponents()) {
      if (child instanceof ProfileChart chart) return chart;
      if (child instanceof Container container) {
        var chart = chart(container);
        if (chart != null) return chart;
      }
    }
    return null;
  }
}
