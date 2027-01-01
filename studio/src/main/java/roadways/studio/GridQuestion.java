package roadways.studio;

import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import org.assemblyengine.studio.api.Controls;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.Tokens;

/// One draft. Studio owns the focus order, number editing and field error messages.
final class GridQuestion {
  private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]*");

  private final JPanel content = new JPanel(new GridBagLayout());
  private final GridBagConstraints row = new GridBagConstraints();
  private final Controls controls;
  private final Tokens tokens;
  private final Supplier<RoadTypes> types;
  private final Map<String, Controls.NumberField> numbers = new LinkedHashMap<>();
  private final Controls.TextField local;
  private final Controls.TextField main;
  private final Controls.TextField prefix;
  private final Controls.TextField path;

  GridQuestion(StudioContext context, Supplier<RoadTypes> types, Jobs.SurveyRequest last) {
    this.types = types;
    controls = context.controls();
    tokens = context.tokens();
    row.gridx = 0;
    row.weightx = 1;
    row.fill = GridBagConstraints.HORIZONTAL;
    row.insets = new Insets(0, 0, tokens.size("space-8"), 0);

    var values = last.settings();
    note("Draw an empty box. The survey only adds new streets.");
    note("Measure between centers. X spacing separates roads along Z.");
    number("Spacing along X", "spacing_x", values, "blocks", false);
    number("Spacing along Z", "spacing_z", values, "blocks", false);

    note("Enter assembly or library type names. Use odd widths.");
    local = text("Road type", Objects.requireNonNull(values.get("type")));
    number("Road width", "width", values, "blocks", true);
    note("Count from 1 each way. Set 3 for main streets at 3, 6, 9 and so on.");
    number("Main street every", "main_every", values, "roads", false);
    main = text("Main street type", Objects.requireNonNull(values.get("main_type")));
    number("Main street width", "main_width", values, "blocks", true);

    prefix = text("Name prefix", Objects.requireNonNull(values.get("prefix")));
    path = text("Design file", last.path());
  }

  JComponent content() {
    return content;
  }

  private void note(String words) {
    var label = new JLabel(words);
    label.setFont(tokens.type("ui-small"));
    label.setForeground(tokens.color("text-secondary"));
    content.add(label, row);
  }

  private Controls.TextField text(String label, String value) {
    var field = controls.text(label, value);
    content.add(controls.row(label, field.component()).component(), row);
    return field;
  }

  /// Let Studio parse expressions and submit edits. Keep a rejected draft in its field.
  private void number(
      String label, String key, Map<String, String> values, String unit, boolean width) {
    var field = controls.number(label, Long.parseLong(values.get(key)), unit);
    field.setRange(1, Long.MAX_VALUE);
    field.onCommit(value -> {
      if (width && value % 2 == 0) field.setInvalidMessage(label + " must be odd.");
      else field.setValue(value);
    });
    numbers.put(key, field);
    content.add(controls.row(label, field.component()).component(), row);
  }

  /// Check the current draft, including text that has yet to lose focus. The request checks
  /// assembly-relative design paths, including reserved folders and unsafe segments.
  Optional<String> refusal() {
    if (!NAME.matcher(prefix.value()).matches()) {
      return Optional.of(
          "Start the prefix with a lowercase letter. Use lowercase letters, digits and underscores.");
    }
    if (prefix.value().length() > 251) {
      return Optional.of("Use at most 251 characters so the street names fit.");
    }
    if (!NAME.matcher(local.value()).matches() || types.get().source(local.value()) == null) {
      return Optional.of("Enter the name of a road type in the assembly or a locked library.");
    }
    if (!NAME.matcher(main.value()).matches() || types.get().source(main.value()) == null) {
      return Optional.of("Enter the name of a road type for main streets.");
    }
    if (path.value().equalsIgnoreCase("site.ae") || path.value().equalsIgnoreCase("assembly.ae")) {
      return Optional.of("Choose a design file other than the assembly header.");
    }
    try {
      request();
    } catch (IllegalArgumentException invalid) {
      return Optional.of("Choose an assembly-relative .ae file outside data and hidden folders.");
    }
    return Optional.empty();
  }

  Jobs.SurveyRequest request() {
    var settings = new LinkedHashMap<String, String>();
    numbers.forEach((key, field) -> settings.put(key, Long.toString(field.value())));
    settings.put("type", local.value());
    settings.put("main_type", main.value());
    settings.put("prefix", prefix.value());

    return new Jobs.SurveyRequest("street_grid", Jobs.SurveyArea.DRAWN_BOX, settings, path.value());
  }
}
