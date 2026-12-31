package roadways.studio;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.ListCellRenderer;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Tokens;
import org.jspecify.annotations.Nullable;

/// The question uses the same measured picture as the Inspector picker. A custom type with no
/// measured example keeps its name and turn description in the keyboard-accessible list.
@SuppressWarnings("serial")
final class PatternTile extends JPanel implements ListCellRenderer<InterchangeType> {
  private final Tokens tokens;
  private final JPanel labels = new JPanel(new BorderLayout());
  private final JLabel name = new JLabel();
  private final JLabel description = new JLabel();
  private final Diagram diagram = new Diagram();

  PatternTile(Tokens tokens) {
    super(new BorderLayout(tokens.size("space-8"), 0));
    this.tokens = tokens;
    labels.setOpaque(false);
    name.setFont(tokens.type("ui-body"));
    description.setFont(tokens.type("ui-small"));
    labels.add(name, BorderLayout.NORTH);
    labels.add(description, BorderLayout.CENTER);
    int size = tokens.size("control-height") * 2;
    diagram.setPreferredSize(new Dimension(size, size));
    diagram.setOpaque(false);
    add(diagram, BorderLayout.WEST);
    add(labels, BorderLayout.CENTER);
  }

  @Override
  public Component getListCellRendererComponent(
      JList<? extends InterchangeType> list,
      InterchangeType value,
      int index,
      boolean selected,
      boolean focus) {
    name.setText(value.name());
    description.setText(value.description());
    diagram.picture = value.picture();
    name.setForeground(tokens.color("text-primary"));
    description.setForeground(tokens.color("text-secondary"));
    setBackground(tokens.color("surface-editor"));
    var border = tokens.color(selected ? "cad-selection" : "surface-editor");
    setBorder(BorderFactory.createLineBorder(border, selected ? 2 : 1));
    getAccessibleContext().setAccessibleName(value.name() + " " + value.description());
    return this;
  }

  /// A renderer in an offscreen CellRendererPane has no native peer. Its normal validate call
  /// cannot lay out its children there, so give them the actual tile bounds before painting.
  @Override
  protected void paintChildren(Graphics graphics) {
    if (!isDisplayable()) {
      doLayout();
      labels.doLayout();
    }
    super.paintChildren(graphics);
  }

  private final class Diagram extends JPanel {
    private @Nullable Picture picture;

    @Override
    protected void paintComponent(Graphics graphics) {
      super.paintComponent(graphics);
      if (picture == null) return;
      var canvas = (Graphics2D) graphics.create();
      try {
        canvas.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        canvas.setStroke(new BasicStroke(2, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (var stroke : picture.strokes()) {
          var path = new Path2D.Double();
          for (var point : stroke.points()) {
            double x = point.x() * getWidth() / picture.width();
            double y = getHeight() - point.y() * getHeight() / picture.height();
            if (path.getCurrentPoint() == null) path.moveTo(x, y);
            else path.lineTo(x, y);
          }
          canvas.setColor(tokens.color(stroke.colorToken()));
          canvas.draw(path);
        }
      } finally {
        canvas.dispose();
      }
    }
  }
}
