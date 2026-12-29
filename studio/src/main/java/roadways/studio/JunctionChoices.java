package roadways.studio;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.GridLayout;
import java.awt.event.ItemEvent;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.swing.ButtonGroup;
import javax.swing.Icon;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JToggleButton;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;
import org.jspecify.annotations.Nullable;

/// Select a junction type with the same drawing that appears in the host's element picker.
final class JunctionChoices {
  private final RoadTypes types;
  private final JPanel tiles;
  private final ButtonGroup group = new ButtonGroup();
  private final JScrollPane pane;

  JunctionChoices(StudioContext context, RoadTypes types, @Nullable String current) {
    this.types = types;
    var tokens = context.tokens();
    int gap = tokens.size("space-4");
    tiles = new JPanel(new GridLayout(0, 2, gap, gap));
    tiles.setOpaque(false);
    List<String> names = types.junctionNames();
    for (String name : names) {
      var tile = new JToggleButton(name);
      tile.setFont(tokens.type("ui-small"));
      tile.setBackground(tokens.color("surface-panel"));
      tile.setForeground(tokens.color("text-primary"));
      tile.setToolTipText(name);
      tile.setActionCommand(name);
      tile.setVerticalTextPosition(SwingConstants.BOTTOM);
      tile.setHorizontalTextPosition(SwingConstants.CENTER);
      types.picture(name).ifPresent(picture -> tile.setIcon(new Plan(picture, tokens)));
      group.add(tile);
      tiles.add(tile);
      tile.setSelected(name.equals(current));
      tile.addItemListener(event -> {
        if (event.getStateChange() == ItemEvent.SELECTED) context.refreshActionAvailability();
      });
    }
    pane = new JScrollPane(tiles);
    pane.setBorder(null);
    pane.setOpaque(false);
    pane.getViewport().setOpaque(false);
    pane.getAccessibleContext().setAccessibleName("Junction type");
    var size = tiles.getPreferredSize();
    int height = Math.min(size.height, 7 * tokens.size("control-height"));
    pane.setPreferredSize(new Dimension(tokens.size("dock-properties-min-width"), height));
  }

  JScrollPane component() {
    return pane;
  }

  @Nullable String choice() {
    var selection = group.getSelection();
    return selection == null ? null : selection.getActionCommand();
  }

  /// A ring needs several approaches. Apply the same rule to a builder's own type.
  Optional<String> refusal(int roads) {
    String name = choice();
    if (name == null) return Optional.of("Choose a junction type.");
    if (types.picture(name).isEmpty())
      return Optional.of("Check this junction type in the design.");
    var ring = Objects.requireNonNull(types.junctionType(name)).block().fields().get("ring");
    if (roads < 2 && ring != null && !ring.items().isEmpty()) {
      return Optional.of("A ring needs more than one road. Add a road or choose another type.");
    }
    return Optional.empty();
  }

  /// A square plan scaled in Studio's control units.
  private record Plan(Picture picture, Tokens tokens) implements Icon {
    @Override
    public int getIconWidth() {
      return 2 * tokens.size("control-height");
    }

    @Override
    public int getIconHeight() {
      return getIconWidth();
    }

    @Override
    public void paintIcon(Component owner, Graphics graphics, int x, int y) {
      var canvas = graphics.create(x, y, getIconWidth(), getIconHeight());
      try {
        RoadInspector.draw(canvas, picture, tokens, getIconWidth(), getIconHeight());
      } finally {
        canvas.dispose();
      }
    }
  }
}
