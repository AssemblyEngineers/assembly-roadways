package org.assemblyengine.cli;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/// Runs only offline fixture commands. The private launcher patches this class into the CLI module
/// so the Engine and its child workers retain the installed module path and build ID.
public final class OfflineHost {
  private static final int MAX_REQUEST = 1 << 20;

  private OfflineHost() {}

  /// One request at a time. A clean EOF between requests ends the worker.
  public static void main(String[] args) throws IOException {
    Thread.setDefaultUncaughtExceptionHandler(new UncaughtFaults(System.err));
    var input = new DataInputStream(new BufferedInputStream(System.in));
    var reply = new DataOutputStream(new FileOutputStream(FileDescriptor.out));
    while (true) {
      var header = input.readNBytes(Integer.BYTES);
      if (header.length == 0) {
        return;
      }
      int size = ByteBuffer.wrap(header).getInt();
      if (size < 4 || size > MAX_REQUEST) {
        throw new IOException("Invalid offline request size");
      }
      var frame = new byte[size];
      input.readFully(frame);
      var request = ByteBuffer.wrap(frame);
      respond(reply, request.getInt(), fields(request));
    }
  }

  /// Decode complete UTF-8 fields before dispatching any operation.
  private static List<String> fields(ByteBuffer frame) throws IOException {
    var fields = new ArrayList<String>();
    while (frame.hasRemaining()) {
      int length = frame.getInt();
      if (length < 0 || length > frame.remaining()) {
        throw new IOException("Invalid offline argument size");
      }
      var value = frame.slice(frame.position(), length);
      fields.add(StandardCharsets.UTF_8.newDecoder().decode(value).toString());
      frame.position(frame.position() + length);
    }
    return fields;
  }

  /// Keep standard output and error separate, and send a reply only after the command returns.
  private static void respond(DataOutputStream reply, int id, List<String> fields)
      throws IOException {
    var site = Path.of(fields.get(0));
    if (!site.isAbsolute()) {
      throw new IOException("Expected an absolute offline site");
    }
    var arguments = fields.subList(1, fields.size());
    var stdout = new ByteArrayOutputStream();
    var stderr = new ByteArrayOutputStream();
    int status;
    try (var out = new PrintStream(stdout, false, StandardCharsets.UTF_8);
        var err = new PrintStream(stderr, false, StandardCharsets.UTF_8)) {
      status = run(site, arguments, out, err);
    }

    reply.writeInt(id);
    reply.writeInt(status);
    reply.writeInt(stdout.size());
    reply.writeInt(stderr.size());
    stdout.writeTo(reply);
    stderr.writeTo(reply);
    reply.flush();
  }

  /// Keep the transaction simulator behind its own site and plan checks.
  private static int run(Path site, List<String> args, PrintStream out, PrintStream err) {
    if (args.get(0).equals("OfflineIndex")) {
      if (args.size() != 3) {
        throw new IllegalArgumentException("Expected a plan and a tick");
      }
      try {
        OfflineIndex.record(site, args.get(1), args.get(2), out);
        return 0;
      } catch (Exception failure) {
        failure.printStackTrace(err);
        return 1;
      }
    }

    if (!args.get(0).equals("--json") || !offline(args.subList(1, args.size()))) {
      throw new IllegalArgumentException("Expected an offline command");
    }
    return Ae.run(args, site, out, err);
  }

  /// Limit component installation to local jars. The other commands read only saved captures.
  private static boolean offline(List<String> args) {
    return switch (args.get(0)) {
      case "plan", "solve", "fmt", "check" -> true;
      case "index" -> args.get(1).equals("diff");
      case "component" -> {
        if (!args.get(1).equals("add") || args.size() < 4 || args.size() % 2 != 0) {
          yield false;
        }
        for (int i = 2; i < args.size(); i += 2) {
          if (!args.get(i).equals("--file")) {
            yield false;
          }
        }
        yield true;
      }
      default -> false;
    };
  }
}
