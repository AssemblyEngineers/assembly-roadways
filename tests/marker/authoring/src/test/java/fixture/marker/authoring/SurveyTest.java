package fixture.marker.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.lang.reflect.Proxy;
import java.util.List;
import org.assemblyengine.authoring.api.Problem;
import org.assemblyengine.authoring.api.Stopped;
import org.assemblyengine.extension.api.Element;
import org.assemblyengine.extension.api.space.Position;
import org.junit.jupiter.api.Test;

/// Checks the survey stops before making ownership queries for a malformed marker.
class SurveyTest {
  @Test
  void refusesInvalidPointCounts() {
    var point = new Position(3, -60, 4);
    for (var points :
        List.of(List.<Position>of(), List.of(point), List.of(point, point, point, point))) {
      var stopped = assertInstanceOf(Stopped.class, Survey.survey(problem(points)));
      assertEquals("A marker needs two or three points.", stopped.summary());
    }
  }

  /// Supply just the positions. Any ownership query fails the test.
  private static Problem problem(List<Position> points) {
    var element =
        (Element)
            Proxy.newProxyInstance(
                Element.class.getClassLoader(),
                new Class<?>[] {Element.class},
                (_, method, _) -> {
                  if (method.getName().equals("positions")) {
                    return points;
                  }
                  throw new AssertionError(method);
                });
    return (Problem)
        Proxy.newProxyInstance(
            Problem.class.getClassLoader(),
            new Class<?>[] {Problem.class},
            (_, method, _) -> {
              if (method.getName().equals("element")) {
                return element;
              }
              throw new AssertionError(method);
            });
  }
}
