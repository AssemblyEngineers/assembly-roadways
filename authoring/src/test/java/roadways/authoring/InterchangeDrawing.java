package roadways.authoring;

import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Only the six named examples produce drawing data. The script reads the XML test report, so a
/// remote test can return its station data alongside the result.
final class InterchangeDrawing {
  private InterchangeDrawing() {}

  /// Keep each walk in travel order, with its corner stations and heights.
  static void write(String label, List<RoadDeck> decks, int parents) {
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
