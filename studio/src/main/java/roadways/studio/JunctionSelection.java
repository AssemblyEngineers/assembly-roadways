package roadways.studio;

import java.util.List;
import java.util.Objects;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.SiteFiles;
import org.assemblyengine.studio.api.Workspace;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.jspecify.annotations.Nullable;

/// A selected junction, with arms observed from the accepted walks or a labeled design preview.
record JunctionSelection(
    String name,
    String file,
    String text,
    String type,
    List<String> roads,
    @Nullable Coordinate at,
    @Nullable SolveState state,
    @Nullable String fingerprint,
    List<String> arms,
    boolean preview,
    boolean removed)
    implements SolveTarget {
  @Override
  public String kind() {
    return "junction";
  }

  static @Nullable JunctionSelection read(
      SiteFiles files, Workspace.Element element, RoadTypes types) throws Exception {
    String file = element.file().orElseThrow();
    String text = files.readDesignText(file);
    for (var block : Design.blocks(text)) {
      if (block.name().equals(element.id()) && block.kind().equals("junction")) {
        return read(files, element, types, file, text, block);
      }
    }
    return null;
  }

  private static JunctionSelection read(
      SiteFiles files,
      Workspace.Element element,
      RoadTypes types,
      String file,
      String text,
      Design.Block block)
      throws InterruptedException {
    var fields = block.fields();
    String type = Design.scalar(fields, "type", "Choose a junction type");
    var roads =
        Objects.requireNonNull(fields.get("roads")).items().stream()
            .map(Design.Value::scalar)
            .toList();
    var at = meetingPoint(fields.get("at"));
    boolean removed = Design.scalar(fields, "remove", "no").equals("yes");
    var state = element.solved().get("solved");
    String fingerprint = null;
    List<String> arms = List.of();
    boolean preview = !removed;
    if (state == SolveState.CURRENT || state == SolveState.STALE) {
      try {
        byte[] bytes =
            files.readBytes("data/solved/" + block.name() + ".solved", RoadDetail.MAX_FILE);
        fingerprint = RoadSelection.fingerprint(bytes);
        if (state == SolveState.CURRENT) {
          var core = JunctionArms.core(bytes, block.name(), roads, removed);
          if (core != null) {
            arms = core.arms(files, types, type, roads);
            preview = arms.isEmpty();
          }
        }
      } catch (InterruptedException cancelled) {
        throw cancelled;
      } catch (Exception unreadable) {
        state = SolveState.INVALID;
      }
    }
    preview = preview && at != null;
    if (preview) arms = JunctionArms.preview(types, roads, Objects.requireNonNull(at));
    return new JunctionSelection(
        block.name(), file, text, type, roads, at, state, fingerprint, arms, preview, removed);
  }

  /// Keep the selected junction available for a solve and its findings during a coordinate repair.
  private static @Nullable Coordinate meetingPoint(Design.@Nullable Value value) {
    if (value == null) return null;
    try {
      return RoadLine.point(value);
    } catch (IllegalArgumentException invalid) {
      return null;
    }
  }
}
