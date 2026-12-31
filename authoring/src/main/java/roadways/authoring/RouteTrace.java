package roadways.authoring;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.assemblyengine.extension.api.space.Position;

/// Review evidence for the selected walk only. Read the same original columns the fit measured.
record RouteTrace(List<Position> walk, List<RouteSurface.Column> ground, List<Integer> held) {
  static RouteTrace selected(RouteRequest request, RouteTerrain terrain, RouteMeasure line) {
    var walk = line.deck().stations();
    var ground = new ArrayList<RouteSurface.Column>(walk.size());
    var held = new ArrayList<Integer>();
    for (int i = 0; i < walk.size(); i++) {
      if ((i & 255) == 0) request.poll();
      var at = walk.get(i);
      ground.add(terrain.measured(at));
      if (held.size() < request.points.size() && at.equals(request.points.get(held.size()))) {
        held.add(i);
      }
    }
    if (held.size() != request.points.size()) {
      throw new IllegalStateException("The route trace misses a required point.");
    }
    return new RouteTrace(walk, List.copyOf(ground), List.copyOf(held));
  }

  long size() {
    return 8L + 20L * walk.size() + 4L * held.size();
  }

  void write(RoadWriter writer) throws IOException {
    writer.out.writeInt(walk.size());
    for (int i = 0; i < walk.size(); i++) {
      writer.position(walk.get(i));
      writer.out.writeInt(ground.get(i).ground());
      writer.out.writeInt(ground.get(i).water());
    }
    writer.out.writeInt(held.size());
    for (int station : held) writer.out.writeInt(station);
  }
}
