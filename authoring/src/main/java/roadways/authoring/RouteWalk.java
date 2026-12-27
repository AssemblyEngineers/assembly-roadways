package roadways.authoring;

import java.util.Map;
import java.util.Set;
import org.assemblyengine.extension.api.space.Position;
import roadways.authoring.RoadCheck.WalkingSurface;
import roadways.authoring.RoadDeck.Column;
import roadways.authoring.RoadDeck.Use;
import roadways.authoring.RouteEndpoints.Deck;

/// Check the path on either side of a named meeting. Use the crossing surface throughout the
/// overlap and the path's own surface where it emerges from the other road.
final class RouteWalk {
  private final Map<Position, Column> local;
  private final boolean drives;
  private final Deck peer;
  private final Set<Position> rails;

  RouteWalk(Map<Position, Column> local, boolean drives, Deck peer, Set<Position> rails) {
    this.local = local;
    this.drives = drives;
    this.peer = peer;
    this.rails = rails;
  }

  /// Two exposed walking faces can meet outside the overlap. A mixed sidewalk also needs a usable
  /// step where the winning surface changes inside a street crossing.
  void faces(Position key) {
    var own = local.get(key);
    boolean walking = own.strip().use() == Use.WALK;
    if (!walking && peer.drives() || localRail(key)) {
      return;
    }
    for (var next : RoadLanes.neighbors(key)) {
      var saved = peer.columns().get(next);
      if (saved == null || Math.abs(own.at().y() - saved.at().y()) > 1) {
        continue;
      }
      if (!walkingFace(key, next, walking)) {
        continue;
      }
      var here = proposedTop(own);
      var there = namedTop(next);
      if (there == null || !here.meets(there)) {
        blocked(own);
      }
    }
  }

  /// A shared sidewalk can be won by either road. Ignore a pair of shared sidewalks with the same
  /// candidates on both faces, since a single road supplies both.
  private boolean walkingFace(Position key, Position next, boolean walking) {
    var saved = peer.columns().get(next);
    boolean otherWalk = saved.use() == Use.WALK.ordinal();
    boolean sidewalks = walking && otherWalk && drives && peer.drives();
    boolean walkOnly = walking && !drives || otherWalk && !peer.drives();
    boolean separate = !local.containsKey(next) && !peer.columns().containsKey(key);
    if (sidewalks && joined(key) && joined(next)) {
      return false;
    }
    return !peer.rails().contains(next)
        && RoadConnections.walkingFace(sidewalks, false, walkOnly, separate);
  }

  /// A sidewalk on a mixed street is not a walk-only road. It can obstruct the other path even
  /// where the two saved strip uses are both WALK.
  void crossing(Position key) {
    var own = local.get(key);
    var saved = peer.columns().get(key);
    boolean localPath = !drives && own.strip().use() == Use.WALK;
    boolean namedPath = !peer.drives() && saved.use() == Use.WALK.ordinal();
    if (localPath && !localRail(key) && !reaches(key, true)) {
      blocked(own);
    }
    if (namedPath && !reaches(key, false)) {
      blocked(own);
    }
  }

  private void blocked(Column own) {
    throw new RouteMeasure.Rejected(
        own.at(),
        "the crossing with "
            + peer.name().text()
            + " blocks the walk. Check the border, paint and step heights");
  }

  /// Follow the original walking strip through the meeting. Its next cell can still belong to the
  /// crossing road. Compare with the saved or proposed top that actually survives there.
  private boolean reaches(Position key, boolean localPath) {
    return RoadConnections.meetsApproach(
        key,
        surface(key, localPath),
        next -> walk(next, localPath),
        next -> guarded(next, localPath),
        next -> surface(next, localPath));
  }

  private boolean walk(Position key, boolean localPath) {
    if (localPath) {
      var own = local.get(key);
      return own != null && own.strip().use() == Use.WALK;
    }
    var saved = peer.columns().get(key);
    return saved != null && saved.use() == Use.WALK.ordinal();
  }

  private boolean localRail(Position key) {
    var own = local.get(key);
    return own != null && rails.contains(new Position(key.x(), own.top() + 1, key.z()));
  }

  /// A saved rail occupies a separate body layer. A wall painted as the surface cannot claim this
  /// exception. At a shared crossing the other road can take over the rail's column.
  private boolean guarded(Position key, boolean localPath) {
    if (joined(key)) {
      return localPath && localRail(key);
    }
    return localPath ? localRail(key) : peer.rails().contains(key);
  }

  private boolean joined(Position key) {
    var own = local.get(key);
    var saved = peer.columns().get(key);
    return own != null && saved != null && Math.abs(own.at().y() - saved.at().y()) <= 1;
  }

  private WalkingSurface surface(Position key, boolean localPath) {
    boolean fromLocal = joined(key) ? !localPath : localPath;
    return fromLocal ? proposed(key) : named(key);
  }

  /// The future road has no kit. Its geometry provides the support level and any step, while the
  /// eventual road solve checks the fractional height of its paint.
  private WalkingSurface proposed(Position key) {
    var own = local.get(key);
    var use = own.strip().use();
    boolean walk = use == Use.WALK;
    boolean travel = use == Use.DRIVE || walk && !drives;
    if (!RoadConnections.walkableCrossing(travel, false, walk, own.top() != own.at().y())) {
      return null;
    }
    return proposedTop(own);
  }

  private static WalkingSurface proposedTop(Column own) {
    var top = new Position(own.at().x(), own.top(), own.at().z());
    return own.step().isPresent()
        ? WalkingSurface.pending(top)
        : new WalkingSurface(top, (top.y() + 1) * 32);
  }

  /// The verified top excludes rail bodies. Use the actual bearing block, including a slab, and
  /// never count a raised edge or a sidewalk on a mixed road as an open crossing.
  private WalkingSurface named(Position key) {
    var saved = peer.columns().get(key);
    var cell = peer.tops().get(key);
    if (cell == null) {
      return null;
    }
    boolean walk = saved.use() == Use.WALK.ordinal();
    boolean travel = saved.use() == Use.DRIVE.ordinal() || walk && !peer.drives();
    if (!RoadConnections.walkableCrossing(travel, false, walk, cell.at().y() != saved.at().y())) {
      return null;
    }
    return namedTop(key);
  }

  private WalkingSurface namedTop(Position key) {
    var cell = peer.tops().get(key);
    if (cell == null || !RoadConnections.walkableBlock(cell.target())) {
      return null;
    }
    return RoadCheck.walkingSurface(cell.at(), cell.target(), null);
  }
}
