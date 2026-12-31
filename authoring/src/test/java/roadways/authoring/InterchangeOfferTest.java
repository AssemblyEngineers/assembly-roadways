package roadways.authoring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.Rational;
import org.assemblyengine.extension.api.RecordValue;
import org.junit.jupiter.api.Test;

/// Check the requests against the fitted keys, independent of their order in the pattern.
class InterchangeOfferTest {
  @Test
  void refusesAMissingTurnAndRepeatedRequests() {
    var right = new Name("right");
    var turns =
        List.of(new InterchangeGeometry.Turn(right, List.of(), List.of(), 16, new Rational(0, 1)));
    var requested = request("right", "orchard");
    var owner = RoadMembers.element("valley", Map.of("requests", List.of(requested)));
    assertEquals(Map.of(right, new Name("orchard")), InterchangeOffer.requests(owner, turns));

    var repeated =
        RoadMembers.element(
            "valley", Map.of("requests", List.of(requested, request("right", "mill"))));
    assertThrows(IllegalArgumentException.class, () -> InterchangeOffer.requests(repeated, turns));
    var absent =
        RoadMembers.element("valley", Map.of("requests", List.of(request("left", "mill"))));
    assertThrows(IllegalArgumentException.class, () -> InterchangeOffer.requests(absent, turns));
  }

  private static RecordValue request(String move, String road) {
    return RoadMembers.strip(Map.of("move", new Name(move), "road", new Name(road)));
  }
}
