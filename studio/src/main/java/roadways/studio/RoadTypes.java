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

  private final TreeSet<String> occupied = new TreeSet<>();
  private final Map<String, Source> sources = new LinkedHashMap<>();
  private final Map<String, Contributions.Picture> pictures = new LinkedHashMap<>();

  /// Read only design files. A library's text is read from its locked directory, never from jars.
  static RoadTypes read(SiteFiles files) throws Exception {
    var types = new RoadTypes();
    types.scan(files, "");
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
        types.scan(files, folder);
      }
    }
    return types;
  }

  /// Apply the Engine's directory rules relative to the site or each library root. A hidden file
  /// can be a design, and only the site's own site.ae is reserved.
  private void scan(SiteFiles files, String root) throws Exception {
    var pending = new ArrayDeque<String>();
    var visited = new TreeSet<String>();
    pending.add(root);
    while (!pending.isEmpty()) {
      String parent = pending.removeFirst();
      String prefix = parent.isEmpty() ? "" : parent + "/";
      List<String> entries;
      try {
        entries = files.list(parent);
      } catch (java.nio.file.NotDirectoryException | java.nio.file.NoSuchFileException missing) {
        continue;
      }
      for (String entry : entries) {
        if (Thread.interrupted()) throw new InterruptedException();
        // Studio resolves links before listing. A canonical child outside this directory
        // cannot belong to the requested subtree, even when the entry itself ends in .ae.
        if (!entry.startsWith(prefix) || entry.length() == prefix.length() || !visited.add(entry))
          continue;
        String relative = root.isEmpty() ? entry : entry.substring(root.length() + 1);
        if (skip(relative, root.isEmpty())) continue;
        if (entry.endsWith(".ae")) {
          readEntry(files, entry, !root.isEmpty(), pending);
        } else if (entry.indexOf('/', prefix.length()) < 0
            && !entry.substring(prefix.length()).startsWith(".")) {
          pending.add(entry);
        }
      }
    }
  }

  private static boolean skip(String relative, boolean site) {
    if (site && relative.equals("site.ae")) return true;
    if (relative.equals("data") || relative.startsWith("data/")) return true;
    int slash = relative.lastIndexOf('/');
    if (slash < 0) return false;
    String ancestors = relative.substring(0, slash);
    return ancestors.startsWith(".") || ancestors.contains("/.");
  }

  /// A directory can itself end in .ae. Only descend if Studio can list it.
  private void readEntry(SiteFiles files, String entry, boolean shipped, ArrayDeque<String> pending)
      throws Exception {
    String text;
    try {
      text = shipped ? files.readText(entry) : files.readDesignText(entry);
    } catch (IllegalArgumentException refused) {
      // Studio lists confined aliases but refuses a design link to a non-design target.
      if (!shipped && "A design file is required.".equals(refused.getMessage())) return;
      throw refused;
    } catch (java.io.IOException unreadable) {
      pending.add(entry);
      return;
    }
    add(entry, text, shipped);
  }

  private void add(String file, String text, boolean shipped) {
    for (var block : Design.blocks(text)) {
      if (block.kind().equals("settings")) continue;
      occupied.add(block.name());
      if (!block.kind().equals("road_type")) continue;
      var source = new Source(file, text, block, shipped);
      // Studio may read a site alias to a locked library. Only the library declaration
      // can decide whether this definition is editable and how its strips are drawn.
      var previous = sources.get(block.name());
      if (previous != null && (previous.shipped() || !shipped)) continue;
      sources.put(block.name(), source);
      pictures.remove(block.name());
      CrossSection.of(block, 0).ifPresent(section -> pictures.put(block.name(), section.picture()));
    }
  }

  boolean occupied(String name) {
    return occupied.contains(name);
  }

  String copyName(String original) {
    String prefix = original + "_copy";
    String candidate = prefix;
    for (int number = 2; occupied(candidate); number++) {
      candidate = prefix + "_" + number;
    }
    return candidate;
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
