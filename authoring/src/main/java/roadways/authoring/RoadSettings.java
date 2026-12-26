package roadways.authoring;

import java.nio.ByteBuffer;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.extension.api.Name;

/// Standing limits and traffic side are inputs to every road and junction.
record RoadSettings(int side, long fill, long cut, int clearance) {
  static RoadSettings read(Problem problem) {
    int side = problem.element().setting(new Name("drive_on")).choiceOrDefault();
    long fill = limit(problem, "max_fill");
    long cut = limit(problem, "max_cut");
    long clearance =
        problem
            .setting(new Name("urban_infrastructure"), new Name("clear_over_road"))
            .integerOrDefault();
    if (clearance < 0 || clearance > 64) {
      throw new IllegalArgumentException("Set clear_over_road from 0 to 64 blocks.");
    }
    return new RoadSettings(side, fill, cut, (int) clearance);
  }

  private static long limit(Problem problem, String name) {
    long value = problem.element().setting(new Name(name)).integerOrDefault();
    if (value < 0) {
      throw new IllegalArgumentException("Set " + name + " to at least zero.");
    }
    return value;
  }

  ByteBuffer bytes() {
    return RoadFiles.settings(side, fill, cut, clearance);
  }
}
