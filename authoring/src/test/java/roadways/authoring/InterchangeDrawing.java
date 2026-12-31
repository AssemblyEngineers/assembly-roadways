package roadways.authoring;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Only the named examples produce drawing data. The script reads the XML test report, so a remote
/// test can return its station data alongside the result.
final class InterchangeDrawing {
  private InterchangeDrawing() {}

  /// Keep each walk in travel order, with its corner stations and heights.
  static void write(String label, List<RoadDeck> decks, int parents, long clearance) {
    var ramps = decks.subList(parents, decks.size());
    var columns = ramps.stream().flatMap(deck -> deck.columns().stream()).toList();
    var x = columns.stream().mapToLong(c -> c.at().x()).summaryStatistics();
    var z = columns.stream().mapToLong(c -> c.at().z()).summaryStatistics();
    var levels =
        decks.stream()
            .map(deck -> deck.corners().stream().mapToLong(Position::y).max().orElseThrow())
            .distinct()
            .sorted()
            .toList();
    System.out.println(
        "ROOM "
            + label
            + " "
            + x.getMin()
            + " "
            + x.getMax()
            + " "
            + z.getMin()
            + " "
            + z.getMax()
            + " "
            + (clearance == Long.MAX_VALUE ? "-" : clearance)
            + " "
            + levels.size());
    var drawing = new StringBuilder();
    for (int i = 0; i < decks.size(); i++) {
      var deck = decks.get(i);
      drawing
          .append("WALK ")
          .append(label)
          .append(" ")
          .append(i < parents ? "main" : "ramp")
          .append(" ")
          .append(deck.name().text())
          .append(" ")
          .append(deck.width());
      for (int station : deck.cornerStations()) {
        drawing.append(" ").append(station);
      }
      drawing.append("\n");
      for (Position p : deck.stations()) {
        drawing.append(p.x()).append(" ").append(p.z()).append(" ").append(p.y()).append("\n");
      }
      drawing.append("END\n");
    }
    System.out.print(drawing);
  }
}
