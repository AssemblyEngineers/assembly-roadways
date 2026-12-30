package fixture.marker.authoring;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.assemblyengine.authoring.api.Authoring;
import org.assemblyengine.authoring.api.AuthoringRegistry;
import org.assemblyengine.authoring.api.Outcome;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Solution;
import org.assemblyengine.authoring.api.SolverDeclaration;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Name;

/// Captures both ownership answers in the marker's versioned survey.
public final class Survey implements Authoring {
  private static final Name SURVEY = new Name("survey");

  @Override
  public void register(AuthoringRegistry registry) {
    registry.solver(
        new SolverDeclaration(
            SURVEY, List.of(new Name("fixture_marker")), (problem, _) -> survey(problem)));
  }

  /// The first point belongs to the marker. The second asks about the adjacent element. A third
  /// point requests the original block and requires a guarded review.
  static Outcome survey(Problem problem) {
    var points = problem.element().positions(new Name("points"));
    if (points.size() < 2 || points.size() > 3) {
      return new Stopped("A marker needs two or three points.", List.of());
    }

    if (points.size() == 3 && problem.originalBlocks(List.of(points.getLast())).isEmpty()) {
      return new Stopped("The original block at the third point is unknown.", List.of());
    }

    var own = problem.ownBlocks(List.of(points.getFirst()));
    var builder = problem.builders(List.of(points.get(1))).get(points.get(1));
    var name = builder == null ? "" : builder.element().text();
    var bytes = name.getBytes(StandardCharsets.US_ASCII);
    var payload = ByteBuffer.allocate(2 + bytes.length);
    payload.put((byte) 1).put((byte) (own.isEmpty() ? 0 : 1)).put(bytes).flip();
    return new Solution(SURVEY, payload, "Neighbor " + name, List.of());
  }
}
