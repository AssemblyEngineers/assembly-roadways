package roadways.authoring;

import java.util.List;
import org.assemblyengine.authoring.api.DesignEdit;
import org.assemblyengine.authoring.api.Edit;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.space.Box;
import org.assemblyengine.extension.api.space.Position;

/// An axis-aligned band with a single centerline through the full box.
record GridStreet(Name name, Name type, long width, Box box, boolean alongX, long center) {
  int length() {
    long span = alongX ? box.max().x() - box.min().x() : box.max().z() - box.min().z();
    if (span >= 1_048_576 || !RoadBand.fitsWalk(width, (int) span + 1)) {
      throw new IllegalArgumentException(
          "Street "
              + name.text()
              + " exceeds the road host limit. Shorten the box or reduce the width.");
    }
    return (int) span + 1;
  }

  Position at(int station, long offset, long y) {
    return alongX
        ? new Position(box.min().x() + station, y, center + offset)
        : new Position(center + offset, y, box.min().z() + station);
  }

  DesignEdit.NewElement road(long level) {
    Position a = at(0, 0, level);
    Position b = at(length() - 1, 0, level);
    String line =
        "[[" + a.x() + ", " + level + ", " + a.z() + "], [" + b.x() + ", " + level + ", " + b.z()
            + "]]";
    return new DesignEdit.NewElement(
        "roadways",
        new Name("road"),
        name,
        List.of(
            new Edit(RoadTool.LINE, line),
            new Edit(new Name("width"), Long.toString(width)),
            Edit.word(new Name("type"), type)));
  }
}
