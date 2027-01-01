package roadways.studio;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Controls.Coordinate;
import org.assemblyengine.studio.api.SiteFiles;
import org.jspecify.annotations.Nullable;

/// Roads and type choices in the effective design and locked libraries.
final class RoadTypes implements Contributions.ElementPictures {
  private static final Pattern LIBRARIES = Pattern.compile("\"libraries\"\\s*:\\s*\\{([^{}]*)}");
  private static final Pattern HASH = Pattern.compile("\"sha256:([0-9a-f]{64})\"");

  record Source(String file, String text, Design.Block block, boolean shipped) {}

  private final TreeSet<String> occupied = new TreeSet<>();
  private final Map<String, Source> sources = new LinkedHashMap<>();
  private final Map<String, RoadLine> roads = new LinkedHashMap<>();
  private final Map<String, Source> elements = new LinkedHashMap<>();
  private final RoadNetwork network = new RoadNetwork();
  private final Map<String, List<Design.Block>> carriers = new LinkedHashMap<>();
  private boolean incompleteCarriers;
  private @Nullable Integer waterClearance;
  private final Map<String, InterchangeType> interchanges = new LinkedHashMap<>();
  private final Map<String, Crossing> choices = new LinkedHashMap<>();
  private final Map<String, Long> widths = new LinkedHashMap<>();
  private final Map<String, Source> targets = new LinkedHashMap<>();
  private final TreeSet<String> ambiguous = new TreeSet<>();
  private final Set<Coordinate> junctionPoints = new HashSet<>();
  private final Map<String, Source> junctions = new LinkedHashMap<>();
  private final Map<String, Contributions.Picture> pictures = new LinkedHashMap<>();
  private int clearance = 4;
  private boolean hasClearance;
  private boolean hasRoadRequest;
  private boolean complete = true;

  /// Read only design files. A library's text is read from its locked directory, never from jars.
  static RoadTypes read(SiteFiles files) throws Exception {
    var types = new RoadTypes();
    types.scanSite(files);
    types.indexChoices();
    return types;
  }

  private void scanSite(SiteFiles files) throws Exception {
    var site = files.list("");
    network.observe(site);
    scan(files, "", site);
    String lock;
    try {
      lock = files.readText("ae.lock");
    } catch (InterruptedException cancelled) {
      throw cancelled;
    } catch (Exception missing) {
      if (site.contains("ae.lock")) complete = false;
      return;
    }
    var libraries = LIBRARIES.matcher(lock);
    if (libraries.find()) {
      var hashes = HASH.matcher(libraries.group(1));
      var locked = new TreeSet<String>();
      if (!hashes.find()) return;
      var metadata = children(files, site, ".ae");
      var folders = children(files, metadata, ".ae/libraries");
      do {
        String folder = ".ae/libraries/" + hashes.group(1);
        if (locked.add(folder)) {
          var entries = children(files, folders, folder);
          if (entries.isEmpty()) complete = false;
          scan(files, folder, entries);
        }
      } while (hashes.find());
    }
  }

  /// Resolve choices after both the effective site and the locked libraries are available.
  private void indexChoices() {
    for (var source : roads()) {
      Crossing.road(source, this).ifPresent(road -> choices.put(source.block().name(), road));
    }
    for (var entry : sources.entrySet()) {
      String name = entry.getKey();
      if (ambiguous(name) || name.length() > 255 || !name.matches("[a-z][a-z0-9_]*")) continue;
      var block = entry.getValue().block();
      CrossSection.of(block, 7)
          .or(() -> CrossSection.of(block, 0))
          .ifPresent(section -> widths.put(name, section.width()));
    }
  }

  boolean complete() {
    return complete;
  }

  @Nullable Source element(String name) {
    return elements.get(name);
  }

  List<Source> roads() {
    return targets.values().stream()
        .filter(source -> source.block().kind().equals("road"))
        .toList();
  }

  Map<String, Crossing> choices() {
    return choices;
  }

  Map<String, Long> widths() {
    return widths;
  }

  List<InterchangeType> interchanges() {
    return interchanges.values().stream().filter(type -> !ambiguous(type.name())).toList();
  }

  @Nullable InterchangeType interchange(String name) {
    return ambiguous(name) ? null : interchanges.get(name);
  }

  /// Follow only a listed child. The testkit returns paths of nested files directly, so those
  /// entries can also be consumed without listing their inferred parents.
  private List<String> children(SiteFiles files, List<String> entries, String child)
      throws Exception {
    if (entries.contains(child)) return listDirectory(files, child);
    return entries.stream().filter(entry -> entry.startsWith(child + "/")).toList();
  }

  /// Keep the zero-byte probe even with Studio 2.3.0's directory check for JDK-8392711. Only the
  /// host's specific refusal is evidence of a non-regular entry.
  private List<String> listDirectory(SiteFiles files, String path) throws Exception {
    try {
      files.readBytes(path, 0);
      return List.of();
    } catch (IOException failure) {
      if (!nonRegular(failure)) {
        // World file refusals identify the logical path of the regular file.
        var message = failure.getMessage();
        if (!"The file exceeds the byte limit.".equals(message)
            && !(path + " exceeds the byte limit.").equals(message)) {
          complete = false;
        }
        return List.of();
      }
    } catch (IllegalArgumentException refused) {
      // A world exposes .ae as a virtual directory. It can be listed but has no file
      // behind it for the zero-byte probe. Keep the probe for all physical paths.
      if (!path.equals(".ae")) {
        complete = false;
        return List.of();
      }
    }

    try {
      return files.list(path);
    } catch (NotDirectoryException | NoSuchFileException missing) {
      complete = false;
      return List.of();
    }
  }

  private static boolean nonRegular(IOException failure) {
    return failure.getClass() == IOException.class
        && "A regular site file is required".equals(failure.getMessage())
        && failure.getCause() == null
        && failure.getSuppressed().length == 0;
  }

  /// Apply the Engine's directory rules relative to the assembly or each library root. A hidden
  /// file can be a design, and Studio reserves the virtual site.ae for the headers.
  private void scan(SiteFiles files, String root, List<String> rootEntries) throws Exception {
    var pending = new ArrayDeque<String>();
    var visited = new TreeSet<String>();
    pending.add(root);
    while (!pending.isEmpty()) {
      String parent = pending.removeFirst();
      String prefix = parent.isEmpty() ? "" : parent + "/";
      var entries = parent.equals(root) ? rootEntries : listDirectory(files, parent);
      for (String entry : entries) {
        if (Thread.interrupted()) throw new InterruptedException();
        // Studio resolves links before listing. A canonical child outside this directory
        // cannot belong to the requested subtree, even when the entry itself ends in .ae.
        if (!entry.startsWith(prefix) || entry.length() == prefix.length() || !visited.add(entry))
          continue;
        String relative = root.isEmpty() ? entry : entry.substring(root.length() + 1);
        if (skip(relative, root.isEmpty())) continue;

        if (entry.endsWith(".ae") && !readEntry(files, entry, !root.isEmpty())) continue;
        if (entry.indexOf('/', prefix.length()) < 0 && !entry.startsWith(".", prefix.length())) {
          pending.add(entry);
        }
      }
    }
  }

  private static boolean skip(String relative, boolean site) {
    // The virtual metadata directory itself ends in .ae. Its libraries are scanned separately.
    if (site && (relative.equals("site.ae") || relative.equals(".ae"))) return true;
    if (relative.equals("data") || relative.startsWith("data/")) return true;
    int slash = relative.lastIndexOf('/');
    if (slash < 0) return false;
    String ancestors = relative.substring(0, slash);
    return ancestors.startsWith(".") || ancestors.contains("/.");
  }

  /// A directory can itself end in .ae. Return true only when the entry warrants a separate
  /// directory check. Never turn an unreadable design into a listing.
  private boolean readEntry(SiteFiles files, String entry, boolean shipped) throws Exception {
    String text;
    try {
      text = shipped ? files.readText(entry) : files.readDesignText(entry);
    } catch (IllegalArgumentException refused) {
      // Studio lists confined aliases but refuses a design link to a non-design target.
      if (!shipped && "A design file is required.".equals(refused.getMessage())) {
        complete = false;
        return false;
      }
      throw refused;
    } catch (IOException unreadable) {
      if (nonRegular(unreadable)) return true;
      complete = false;
      return false;
    }
    add(entry, text, shipped);
    return false;
  }

  private void add(String file, String text, boolean shipped) {
    var parsed = Design.parse(text);
    complete &= parsed.complete();
    for (var block : parsed.blocks()) {
      if (block.kind().equals("bridge") || block.kind().equals("tunnel")) indexCarrier(block);
      if (settings(block)) continue;
      if (!occupied.add(block.name())) ambiguous.add(block.name());
      var element = new Source(file, text, block, shipped);
      elements.put(block.name(), element);
      if (block.kind().equals("interchange_type")) {
        addInterchange(block);
        continue;
      }
      if (block.kind().equals("junction")) {
        indexJunctionPoint(block);
        targets.put(block.name(), element);
        continue;
      }
      if (block.kind().equals("road")) {
        targets.put(block.name(), element);
        RoadLine.of(block).ifPresent(line -> roads.put(line.name(), line));
        continue;
      }
      if (block.kind().equals("junction_type")) {
        addJunction(element);
        continue;
      }
      if (!block.kind().equals("road_type")) continue;
      var source = new Source(file, text, block, shipped);
      // Studio may read an assembly alias to a locked library. Only the library declaration
      // can decide whether this definition is editable and how its strips are drawn.
      var previous = sources.get(block.name());
      if (previous != null && (previous.shipped() || !shipped)) continue;
      sources.put(block.name(), source);
      pictures.remove(block.name());
      CrossSection.of(block, 0).ifPresent(section -> pictures.put(block.name(), section.picture()));
    }
  }

  private void addJunction(Source source) {
    var block = source.block();
    var previous = junctions.get(block.name());
    if (previous == null || source.shipped() && !previous.shipped()) {
      junctions.put(block.name(), source);
      pictures.remove(block.name());
      JunctionPicture.of(block).ifPresent(picture -> pictures.put(block.name(), picture));
    }
  }

  private void addInterchange(Design.Block block) {
    InterchangeType.read(block)
        .ifPresent(type -> {
          interchanges.put(type.name(), type);
          if (type.picture() != null) pictures.put(type.name(), type.picture());
        });
  }

  boolean hasRoads() {
    return roads.keySet().stream().anyMatch(name -> !ambiguous.contains(name));
  }

  private boolean settings(Design.Block block) {
    if (!block.kind().equals("settings")) return false;
    if (block.name().equals("urban_infrastructure")) {
      if (hasClearance) {
        incompleteCarriers = true;
        waterClearance = null;
      } else {
        indexClearance(block);
      }
      readClearance(block);
    }
    return true;
  }

  /// The pinned infrastructure component defaults to four clear blocks. A duplicate or invalid
  /// setting leaves the separation undecided.
  private void readClearance(Design.Block block) {
    if (hasClearance) {
      clearance = -1;
      return;
    }
    hasClearance = true;
    try {
      var value = block.fields().get("clear_over_road");
      if (value == null) return;
      hasRoadRequest = true;
      int blocks = Integer.parseInt(value.scalar());
      clearance = blocks < 0 || blocks > 64 ? -1 : blocks;
    } catch (IllegalArgumentException invalid) {
      clearance = -1;
    }
  }

  RoadNetwork network() {
    return network;
  }

  @Nullable Integer roadClearance() {
    return hasRoadRequest && clearance >= 0 ? clearance : null;
  }

  int clearance() {
    return clearance;
  }

  @Nullable Source writtenRoad(String name) {
    var source = targets.get(name);
    return source != null && source.block().kind().equals("road") && !ambiguous.contains(name)
        ? source
        : null;
  }

  /// Only an active junction at this point can take the place of a new meeting.
  private void indexJunctionPoint(Design.Block block) {
    try {
      var fields = block.fields();
      var point = fields.get("at");
      if (point == null) return;
      if (!Design.scalar(fields, "remove", "no").equals("yes"))
        junctionPoints.add(RoadLine.point(point));
    } catch (IllegalArgumentException invalid) {
      // An unfinished junction cannot establish its location.
    }
  }

  boolean served(Coordinate point) {
    return junctionPoints.contains(point);
  }

  /// A missing or ambiguous peer could change a meeting, including its winning surface.
  boolean completeRoads() {
    if (!complete) return false;
    for (var source : targets.values()) {
      var block = source.block();
      if (ambiguous.contains(block.name())) return false;
      if (!block.kind().equals("road")) continue;
      if (line(block.name()) != null) continue;
      try {
        if (!Design.scalar(block.fields(), "remove", "no").equals("yes")) return false;
      } catch (IllegalArgumentException invalid) {
        return false;
      }
    }
    return true;
  }

  boolean ambiguous(String name) {
    return ambiguous.contains(name);
  }

  boolean hasJunctionTypes() {
    return junctions.keySet().stream().anyMatch(name -> !ambiguous.contains(name));
  }

  /// Keep duplicate candidates visible even when another declaration wins the element lookup.
  private void indexCarrier(Design.Block block) {
    try {
      String road = Design.scalar(block.fields(), "carries", "");
      if (!road.isEmpty()) carriers.computeIfAbsent(road, unused -> new ArrayList<>()).add(block);
    } catch (IllegalArgumentException malformed) {
      incompleteCarriers = true;
    }
  }

  List<Design.Block> carriers(String road) {
    return carriers.getOrDefault(road, List.of());
  }

  boolean incompleteCarriers() {
    return !complete || incompleteCarriers;
  }

  /// Only an explicit setting in the effective design overrides the saved clearance.
  private void indexClearance(Design.Block block) {
    try {
      var value = block.fields().get("clear_over_water");
      if (value == null) return;
      int asked = Integer.parseInt(value.scalar());
      if (asked < 0 || asked > 64) {
        incompleteCarriers = true;
        waterClearance = null;
      } else {
        waterClearance = asked;
      }
    } catch (IllegalArgumentException malformed) {
      incompleteCarriers = true;
      waterClearance = null;
    }
  }

  @Nullable Integer waterClearance() {
    return waterClearance;
  }

  List<String> roadNames() {
    return roads.keySet().stream().filter(name -> !ambiguous.contains(name)).toList();
  }

  @Nullable RoadLine line(String name) {
    return ambiguous.contains(name) ? null : roads.get(name);
  }

  List<String> junctionNames() {
    return junctions.keySet().stream().filter(name -> !ambiguous.contains(name)).toList();
  }

  @Nullable Source junctionType(String name) {
    return junctions.get(name);
  }

  /// Reject an ambiguous or locked target before preparing a change to its whole document.
  @Nullable Source editable(SolveTarget target) {
    var source = targets.get(target.name());
    if (source == null
        || source.shipped()
        || ambiguous.contains(target.name())
        || !source.file().equals(target.file())
        || !source.text().equals(target.text())) return null;
    return source;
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

  @Nullable Source source(String name) {
    return sources.get(name);
  }

  boolean samePictures(RoadTypes other) {
    return pictures.equals(other.pictures);
  }

  @Override
  public boolean pictures(String kind, String member) {
    // Interchange references share an untyped host picker. Only the creation question can filter
    // them.
    return (kind.equals("road") || kind.equals("junction") || kind.equals("route"))
        && member.equals("type");
  }

  @Override
  public Optional<Contributions.Picture> picture(String element) {
    return Optional.ofNullable(pictures.get(element));
  }
}
