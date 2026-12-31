package roadways;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.jar.JarFile;
import java.util.zip.ZipInputStream;
import org.junit.jupiter.api.Test;

/// Checks the component a site installs, including the boundary between its three parts.
class ComponentJarTest {
  private final Path component = Path.of(System.getProperty("roadways.jar"));

  @Test
  void packingTheSameInputsTwiceGivesTheSameBytes() throws IOException {
    var second = Path.of(System.getProperty("roadways.reassembled"));

    assertArrayEquals(Files.readAllBytes(component), Files.readAllBytes(second));
  }

  @Test
  void libraryIsAvailableToTheHostAlongsideTheNestedJars() throws IOException {
    try (var jar = new JarFile(component.toFile())) {
      String root = "META-INF/assembly/library/";
      assertNotNull(jar.getJarEntry(root + "library.json"));
      assertNotNull(jar.getJarEntry(root + "roads.ae"));
      assertNotNull(jar.getJarEntry(root + "data/kits/plain.aekit"));
    }
  }

  @Test
  void onlyEngineClassesAreOnTheOuterClasspath() throws IOException {
    try (var jar = new JarFile(component.toFile())) {
      assertNotNull(jar.getJarEntry("component.json"));
      assertNotNull(jar.getJarEntry("META-INF/LICENSE"));
      var classes =
          jar.stream()
              .map(entry -> entry.getName())
              .filter(name -> name.endsWith(".class"))
              .toList();

      assertEquals(
          List.of(
              "roadways/CoveredGround.class",
              "roadways/Declarations.class",
              "roadways/Engine.class",
              "roadways/Interchange.class",
              "roadways/InterchangeType.class",
              "roadways/Junction.class",
              "roadways/JunctionDetail$Column.class",
              "roadways/JunctionDetail$Fitting.class",
              "roadways/JunctionDetail.class",
              "roadways/JunctionExtent.class",
              "roadways/JunctionForms.class",
              "roadways/JunctionKit.class",
              "roadways/JunctionPlace.class",
              "roadways/JunctionRecords.class",
              "roadways/JunctionTurn.class",
              "roadways/JunctionType.class",
              "roadways/Road.class",
              "roadways/RoadDetail$Cell.class",
              "roadways/RoadDetail$Claim.class",
              "roadways/RoadDetail$Column.class",
              "roadways/RoadDetail$Point.class",
              "roadways/RoadDetail$Slot.class",
              "roadways/RoadDetail$Station.class",
              "roadways/RoadDetail$Step.class",
              "roadways/RoadDetail.class",
              "roadways/RoadForms.class",
              "roadways/RoadPlan$Arm.class",
              "roadways/RoadPlan$Line.class",
              "roadways/RoadPlan$Proposal.class",
              "roadways/RoadPlan.class",
              "roadways/RoadRecords.class",
              "roadways/RoadType.class",
              "roadways/RoadWire$Token.class",
              "roadways/RoadWire.class",
              "roadways/Route.class",
              "roadways/RouteTrace.class",
              "roadways/TravelClearance.class"),
          classes);
      var authoring = classesIn(jar, "authoring");
      assertTrue(authoring.contains("roadways/authoring/Library.class"));
      assertTrue(authoring.contains("roadways/authoring/RoadDeck.class"));
      assertTrue(authoring.contains("roadways/authoring/RoadSurface.class"));
      for (String name : authoring) {
        assertTrue(name.matches("roadways/authoring/[^/]+\\.class"), name);
      }
      assertTrue(authoring.contains("roadways/authoring/RoadTool.class"));
      var studio = classesIn(jar, "studio");
      assertTrue(studio.contains("roadways/studio/RoadwaysStudio.class"));
      assertTrue(studio.contains("roadways/studio/RoadInspector.class"));
      for (String name : studio) {
        assertTrue(name.matches("roadways/studio/[^/]+\\.class"), name);
      }
    }
  }

  /// Reads the classes the host sees when it opens one nested part.
  private static List<String> classesIn(JarFile jar, String part) throws IOException {
    var entry = jar.getJarEntry("META-INF/assembly/" + part + ".jar");
    assertNotNull(entry);
    var classes = new ArrayList<String>();
    try (var nested = new ZipInputStream(jar.getInputStream(entry))) {
      for (var file = nested.getNextEntry(); file != null; file = nested.getNextEntry()) {
        if (file.getName().endsWith(".class")) {
          classes.add(file.getName());
        }
      }
    }
    return classes;
  }
}
