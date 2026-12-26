package roadways.studio;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.SiteFiles;

/// Road type choices in a site's effective design and its locked libraries.
final class RoadTypes implements Contributions.ElementPictures {
  private static final Pattern LIBRARIES = Pattern.compile("\"libraries\"\\s*:\\s*\\{([^{}]*)}");
  private static final Pattern HASH = Pattern.compile("\"sha256:([0-9a-f]{64})\"");

  record Source(String file, String text, Design.Block block, boolean shipped) {}

  private final Map<String, Source> sources = new LinkedHashMap<>();
  private final Map<String, Contributions.Picture> pictures = new LinkedHashMap<>();

  /// Read only design files. A library's text is read from its locked directory, never from jars.
  static RoadTypes read(SiteFiles files) throws Exception {
    var types = new RoadTypes();
    for (String file : designs(files, "")) {
      if (Thread.interrupted()) throw new InterruptedException();
      types.add(file, files.readDesignText(file), false);
    }
    String lock;
    try {
      lock = files.readText("ae.lock");
    } catch (Exception missing) {
      return types;
    }
    var libraries = LIBRARIES.matcher(lock);
    if (libraries.find()) {
      var hashes = HASH.matcher(libraries.group(1));
      while (hashes.find()) {
        String folder = ".ae/libraries/" + hashes.group(1);
        for (String file : designs(files, folder)) {
          if (Thread.interrupted()) throw new InterruptedException();
          types.add(file, files.readText(file), true);
        }
      }
    }
    return types;
  }

  /// Studio lists immediate children. Ignore hidden directories, data and site metadata.
  private static List<String> designs(SiteFiles files, String folder) throws Exception {
    var paths = new TreeSet<String>();
    var pending = new ArrayDeque<String>();
    pending.add(folder);
    while (!pending.isEmpty()) {
      String parent = pending.removeFirst();
      List<String> entries;
      try {
        entries = files.list(parent);
      } catch (Exception missing) {
        continue;
      }
      for (String entry : entries) {
        if (Thread.interrupted()) throw new InterruptedException();
        String relative = parent.isEmpty() ? entry : entry.substring(parent.length() + 1);
        if (relative.startsWith(".")
            || relative.contains("/.")
            || relative.equals("data")
            || relative.startsWith("data/")
            || relative.equals("site.ae")) continue;
        if (entry.endsWith(".ae")) {
          paths.add(entry);
        } else if (!relative.contains("/")) {
          pending.add(entry);
        }
      }
    }
    return List.copyOf(paths);
  }

  private void add(String file, String text, boolean shipped) {
    for (var block : Design.blocks(text)) {
      if (!block.kind().equals("road_type")) continue;
      var source = new Source(file, text, block, shipped);
      if (sources.putIfAbsent(block.name(), source) != null) continue;
      CrossSection.of(block, 0).ifPresent(section -> pictures.put(block.name(), section.picture()));
    }
  }

  List<String> names() {
    return List.copyOf(sources.keySet());
  }

  Source source(String name) {
    return sources.get(name);
  }

  boolean samePictures(RoadTypes other) {
    return pictures.equals(other.pictures);
  }

  @Override
  public boolean pictures(String kind, String member) {
    return kind.equals("road") && member.equals("type");
  }

  @Override
  public Optional<Contributions.Picture> picture(String element) {
    return Optional.ofNullable(pictures.get(element));
  }
}
