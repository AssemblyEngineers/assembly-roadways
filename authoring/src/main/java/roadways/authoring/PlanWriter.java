package roadways.authoring;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import org.assemblyengine.extension.api.Name;
import org.assemblyengine.extension.api.lowering.LoweringRefusal;
import org.jspecify.annotations.Nullable;
import roadways.RoadPlan;
import urban_infrastructure.Solved;

/// The shared AERP writer. Its caller supplies the accepted design digest and ordered inputs.
final class PlanWriter {
  /// A directly named input and its Engine digest.
  record Input(Name name, ByteBuffer digest) {}

  /// The pattern is absent on a route. A caller can retain prior proposals or append new ones.
  record Plan(
      Name owner,
      ByteBuffer design,
      RoadSettings settings,
      @Nullable Input pattern,
      Input type,
      List<Input> inputs,
      List<RoadPlan.Line> lines,
      List<RoadPlan.Proposal> proposals,
      List<RoadPlan.Arm> arms) {
    Plan(
        Name owner,
        ByteBuffer design,
        RoadSettings settings,
        @Nullable Input pattern,
        Input type,
        List<Input> inputs,
        List<RoadPlan.Line> lines,
        List<RoadPlan.Proposal> proposals) {
      this(owner, design, settings, pattern, type, inputs, lines, proposals, List.of());
    }
  }

  private PlanWriter() {}

  /// Check the settings digest in authoring, where SHA-256 is available.
  static RoadPlan read(ByteBuffer bytes) throws LoweringRefusal {
    var plan = RoadPlan.read(bytes);
    var settings = RoadFiles.settings(plan.side(), plan.fill(), plan.cut(), plan.clearance());
    if (!Arrays.equals(plan.settings(), RoadFiles.digest(settings))) {
      throw new LoweringRefusal(
          "The road plan has a damaged settings digest. Restore the matching file.");
    }
    return plan;
  }

  /// Bound the whole answer before allocating the output. Read it back before proposing it.
  static ByteBuffer write(Plan plan) throws LoweringRefusal {
    return write(plan, null);
  }

  /// Only a route can supply a walk. Retain interchange arms in their original layout.
  static ByteBuffer write(Plan plan, @Nullable RouteTrace trace) throws LoweringRefusal {
    checkSize(plan, trace);
    var writer = new RoadWriter("Road plan");
    try {
      header(writer, plan, trace != null);
      writer.out.writeInt(plan.inputs().size());
      for (var input : plan.inputs()) {
        input(writer, input);
      }
      writer.out.writeInt(plan.lines().size());
      for (var line : plan.lines()) {
        line(writer, line);
      }
      writer.out.writeInt(plan.proposals().size());
      for (var proposal : plan.proposals()) {
        writer.token(proposal.line().text());
        writer.token(proposal.road().text());
      }
      if (!plan.arms().isEmpty()) {
        writer.out.writeInt(plan.arms().size());
        for (var arm : plan.arms()) {
          writer.token(arm.name().text());
          writer.out.writeByte(arm.from());
          writer.out.writeByte(arm.depart());
          writer.out.writeByte(arm.source());
          writer.out.writeByte(arm.target());
        }
      }
      if (trace != null) trace.write(writer);
      var bytes = writer.finish();
      read(bytes);
      return bytes;
    } catch (IOException impossible) {
      throw new UncheckedIOException(impossible);
    }
  }

  private static void header(RoadWriter writer, Plan plan, boolean traced) throws IOException {
    writer.out.writeInt(0x41455250);
    int version = traced || !plan.arms().isEmpty() ? 2 : 1;
    writer.out.writeByte(version);
    writer.out.writeInt(traced ? 3 : plan.pattern() == null ? 2 : version);
    writer.token(plan.pattern() == null ? "route" : "interchange");
    writer.token(plan.owner().text());
    writer.digest(plan.design());
    var settings = plan.settings().bytes();
    writer.out.write(RoadFiles.digest(settings));
    writer.out.write(settings.array());
    writer.out.writeBoolean(plan.pattern() != null);
    if (plan.pattern() != null) {
      input(writer, plan.pattern());
    }
    input(writer, plan.type());
  }

  private static void input(RoadWriter writer, Input input) throws IOException {
    writer.token(input.name().text());
    writer.digest(input.digest());
  }

  private static void line(RoadWriter writer, RoadPlan.Line line) throws IOException {
    writer.token(line.name().text());
    writer.out.writeInt(line.width());
    writer.token(line.type().text());
    var corners = line.corners();
    writer.out.writeInt(corners.size());
    for (var point : corners) {
      writer.position(point);
    }
    var radii = line.radii();
    writer.out.writeInt(radii.size());
    for (long radius : radii) {
      writer.out.writeInt(Math.toIntExact(radius));
    }
  }

  private static void checkSize(Plan plan, @Nullable RouteTrace trace) {
    long size =
        9
            + (plan.pattern() == null ? 6 : 12)
            + tokenSize(plan.owner())
            + 32
            + 32
            + 24
            + 1
            + 32
            + tokenSize(plan.type().name())
            + 12
            + 4;
    if (plan.pattern() != null) {
      size += 32 + tokenSize(plan.pattern().name());
    }
    for (var input : plan.inputs()) {
      size += 32 + tokenSize(input.name());
    }
    for (var line : plan.lines()) {
      size +=
          tokenSize(line.name())
              + 12
              + tokenSize(line.type())
              + 12L * line.corners().size()
              + 4L * line.radii().size();
    }
    for (var proposal : plan.proposals()) {
      size += tokenSize(proposal.line()) + tokenSize(proposal.road());
    }
    if (!plan.arms().isEmpty()) {
      size += 4;
      for (var arm : plan.arms()) {
        size += tokenSize(arm.name()) + 4;
      }
    }
    if (trace != null) size += trace.size();
    if (size > Solved.MAX_BYTES) {
      throw new IllegalArgumentException(
          "The road plan exceeds 16 MiB. Split the route or assembly.");
    }
  }

  private static int tokenSize(Name name) {
    if (name.text().length() > 255) {
      throw new IllegalArgumentException("The plan name " + name.text() + " exceeds 255 bytes.");
    }
    return 1 + name.text().length();
  }
}
