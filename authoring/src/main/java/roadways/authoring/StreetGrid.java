package roadways.authoring;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Job;
import org.assemblyengine.authoring.api.Stop;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.authoring.api.SurveyDeclaration;
import org.assemblyengine.authoring.api.SurveyOutcome;
import org.assemblyengine.authoring.api.SurveyProblem;
import org.assemblyengine.authoring.api.SurveyProposal;
import org.assemblyengine.extension.api.Member;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.RecordValue;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;
import roadways.RoadDetail;
import urban_infrastructure.Solved;

/// Proposes independent roads in the request's file. A common level keeps crossings flush even for
/// a type whose maximum grade is zero.
final class StreetGrid {
  private static final Name TYPE = new Name("type");
  private static final Name MAIN_TYPE = new Name("main_type");
  private static final Name PREFIX = new Name("prefix");

  // Design names are ASCII. Reserve the dot and the longest implicit member, .formation.
  private static final int MAX_STREET_NAME = 255 - 1 - RoadDetail.FORMATION.text().length();

  private record Surface(Name type, long width) {}

  private final Box box;
  private final Name prefix;
  private final Surface local;
  private final Surface main;
  private final long every;
  private final List<GridStreet> streets = new ArrayList<>();

  static SurveyDeclaration declaration() {
    return new SurveyDeclaration(
        new Name("street_grid"),
        List.of(
            integer("spacing_x"),
            integer("spacing_z"),
            Member.openName(TYPE, new Name("road_type")),
            integer("width"),
            Member.openName(MAIN_TYPE, new Name("road_type")),
            integer("main_width"),
            integer("main_every"),
            Member.openName(PREFIX, new Name("road"))),
        StreetGrid::survey);
  }

  private static Member integer(String field) {
    return Member.required(new Name(field), Member.Type.INTEGER);
  }

  private StreetGrid(SurveyProblem problem, Box box) {
    this.box = box;
    RecordValue settings = problem.settings();
    prefix = settings.name(PREFIX);
    local = new Surface(settings.name(TYPE), width(settings, "width"));
    main = new Surface(settings.name(MAIN_TYPE), width(settings, "main_width"));
    every = positive(settings, "main_every");

    addStreets(true, positive(settings, "spacing_z"));
    addStreets(false, positive(settings, "spacing_x"));
    for (var street : streets) {
      if (problem.hasElement(street.name())) {
        throw new IllegalArgumentException(
            "The name " + street.name().text() + " is taken. Choose another prefix.");
      }
    }
    requireType(problem, local);
    requireType(problem, main);
  }

  /// The worker checks the kind when it binds the edit. A missing name can stop the survey now.
  private static void requireType(SurveyProblem problem, Surface surface) {
    if (!problem.hasElement(surface.type())) {
      throw new IllegalArgumentException(
          "Choose a road type in the design. The name " + surface.type().text() + " is missing.");
    }
  }

  private static long positive(RecordValue settings, String field) {
    long value = settings.integer(new Name(field));
    if (value < 1) {
      throw new IllegalArgumentException("Set " + fieldLabel(field) + " to at least 1.");
    }
    return value;
  }

  /// Match the spacing questions in Studio and keep the request keys for scripts.
  private static String fieldLabel(String field) {
    return switch (field) {
      case "spacing_x" -> "Spacing along X (spacing_x)";
      case "spacing_z" -> "Spacing along Z (spacing_z)";
      default -> field;
    };
  }

  private static long width(RecordValue settings, String field) {
    long value = positive(settings, field);
    if (value % 2 == 0 || value > RoadBand.MAX_HOST_LAYERS) {
      throw new IllegalArgumentException(
          "Set " + field + " to an odd width within the host limit.");
    }
    return value;
  }

  /// Count from the low edge of each axis. Leave the last strip empty if a full street cannot fit.
  private void addStreets(boolean alongX, long spacing) {
    long low = alongX ? box.min().z() : box.min().x();
    long high = alongX ? box.max().z() : box.max().x();
    long center = low + surface(1).width() / 2;
    String field = fieldLabel(alongX ? "spacing_z" : "spacing_x");
    int number = 1;
    while (center <= high) {
      Surface surface = surface(number);
      if (center + surface.width() / 2 > high) {
        break;
      }
      if (number > 1 && spacing < (surface(number - 1).width() + surface.width()) / 2) {
        throw new IllegalArgumentException(
            "Increase " + field + " so parallel streets do not overlap.");
      }
      if (streets.size() == 1024) {
        throw new IllegalArgumentException(
            "A survey can propose at most 1,024 streets. Increase the spacing.");
      }

      String name = prefix.text() + (alongX ? "_x_" : "_z_") + number;
      if (name.length() > MAX_STREET_NAME) {
        throw new IllegalArgumentException(
            "Shorten the prefix so each solved filename fits in 255 bytes.");
      }
      streets.add(
          new GridStreet(new Name(name), surface.type(), surface.width(), box, alongX, center));
      number++;
      if (spacing > high - center) {
        break;
      }
      center += spacing;
    }
    if (number < 3) {
      throw new IllegalArgumentException("The box is too small for two streets at " + field + ".");
    }
  }

  private Surface surface(int number) {
    return number % every == 0 ? main : local;
  }

  private static SurveyOutcome survey(SurveyProblem problem, Job job) {
    if (problem.boxes().size() != 1) {
      return new Stopped("Give one box for the street grid.", List.of());
    }
    Box box = problem.boxes().getFirst();
    try {
      checkBounds(box, problem.bounds());
      return new StreetGrid(problem, box).propose(problem, job);
    } catch (GridGround.Refusal refusal) {
      return new Stopped(
          Objects.requireNonNull(refusal.getMessage()),
          List.of(new Stop(Objects.requireNonNull(refusal.getMessage()), refusal.box)));
    } catch (IllegalArgumentException invalid) {
      return new Stopped(
          Objects.requireNonNull(invalid.getMessage()),
          List.of(new Stop(Objects.requireNonNull(invalid.getMessage()), box)));
    }
  }

  /// Keep all arithmetic within the host coordinate range before computing spans or offsets.
  private static void checkBounds(Box box, Box site) {
    Position low = box.min();
    Position high = box.max();
    if (low.x() < site.min().x()
        || low.y() < site.min().y()
        || low.z() < site.min().z()
        || high.x() > site.max().x()
        || high.y() > site.max().y()
        || high.z() > site.max().z()) {
      throw new IllegalArgumentException("Keep the street grid box inside the assembly.");
    }
    if (low.x() < -Solved.MAX_COORDINATE
        || low.z() < -Solved.MAX_COORDINATE
        || high.x() > Solved.MAX_COORDINATE
        || high.z() > Solved.MAX_COORDINATE
        || low.y() < Solved.MIN_HEIGHT
        || high.y() > Solved.MAX_HEIGHT) {
      throw new IllegalArgumentException(
          "Keep the street grid box within the road host coordinate range.");
    }
  }

  private SurveyOutcome propose(SurveyProblem problem, Job job) {
    var ground = new GridGround(problem, box, job);
    ground.scan(streets);
    if (!ground.hasDryGround()) {
      return new Stopped(
          "No dry bearing ground. Every street needs a bridge. Choose another box.",
          ground.warnings());
    }
    long level = ground.level();
    var roads = new ArrayList<DesignEdit.NewElement>();
    for (var street : streets) {
      roads.add(street.road(level));
    }

    String summary =
        "Proposed "
            + roads.size()
            + " roads at y "
            + level
            + ". Use an empty box. A survey cannot change or remove existing elements. "
            + "Review the streets and any earthworks needed before building.";
    if (!ground.warnings().isEmpty()) {
      summary +=
          " Streets over water or without bearing ground need bridges. See the named streets.";
    }
    return new SurveyProposal(List.of(), roads, summary, ground.warnings());
  }
}
