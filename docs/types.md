# Roads and road types

A `road` gives the corners of one line, its width and a `road_type`. The type describes the
strips across that width and the markings along them. The road's kit supplies the blocks for
the roles the type names. A type lays no cells of its own. A copy under a new name follows the
same rules as any other type.

## A street

These three blocks can go in separate design files. The street runs east, then southeast.
Looking from the first point toward the last, the left sidewalk comes first in the type.

```ae
settings roadways {
  drive_on = right
  max_fill = 6
  max_cut = 8
}

road_type market {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  taper = 8
  step = step
  railing = railing
  strips = [
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}

road market_street {
  line = [[120, 64, 80], [196, 64, 80], [240, 66, 124]]
  radius = [16]
  width = 13
  type = market
}
```

The two sidewalks and two curbs take 6 blocks. The remaining 7 go to `lanes`. Its middle
column gets three blocks of paint followed by three without paint. The sidewalks rise
half a block above the deck. The road uses the plain kit and the type's grade and curve limits.

## Reading the tables

The label and group give the Inspector text. A dash in the unit column means a name, choice,
file or list with no numeric unit. The corners use blocks on all three axes, shown in the
help for `line`. The Engine's unit field applies to numbers and integer lists. An integer
is signed 64-bit. A number is exact, written
as an integer, decimal or fraction such as `1/8`. A name is a bare word. An element names
another element of the assembly. A file is a quoted path under `data/` or a locked library path
with the library id first. Required members have to be written.

The Engine checks the shape of the data, declared choices and local names. Its numeric
minimum and maximum are hints for editors. The solver checks every range below, including
those on optional members and record fields, before laying anything. A stop names the
member and the offending corner, run, strip, marking or cell where applicable.

## Road

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `line` | Corners | Line | Positions | Blocks on x, y, z | Required | 2 to 1,024 positions inside the assembly, in travel order. Each y is the height of the deck block. |
| `radius` | Corner radii | Line | Integers | Blocks | All sharp | One per inner corner, in order, each 0 to 33,554,432. Zero keeps the corner sharp. |
| `width` | Width | Line | Integer | Blocks | Required | Odd, at least 1, within the assembly's horizontal span. The through width, including edges and walks. |
| `widen_by` | Added width | Line | Integer | Blocks | 0 | Positive extra width for one auxiliary lane. Supply with `widen`. |
| `widen` | Wider stretches | Line | Records | - | Absent | One or more separated intervals. Each gives `side`, `from` and `to`. |
| `type` | Road type | Surface | Element | - | Required | One `road_type`. Supplies the strips, markings and limits. |
| `walk_ends` | Walk ends | Surface | Positions | Blocks on x, y, z | Empty | Pairs of deck positions, here then across the face, where a walk deliberately ends. |
| `kit` | Kit | Surface | Kit file | - | `"roadways:kits/plain.aekit"` | One `.aekit` with every role the type uses. |
| `min_radius` | Minimum radius | Limits | Integer | Blocks | Type's value | 0 to 33,554,432. Replaces the type's limit for this road. |
| `max_grade` | Maximum grade | Limits | Number | Blocks per station | Type's value | At least 0. Replaces the type's limit for this road. |
| `structures` | Structure proposals | Structures | Choice | - | `auto` | `auto` proposes missing structures. `none` leaves all proposals to the builder. |
| `bridge_type` | Bridge type | Structures | Element | - | Absent | One `bridge_type` for a proposed bridge. Required to propose one. |
| `bridges` | Adjoining bridges | Structures | Elements | - | Absent | Bridges whose solved supports this road reads before proposing a span. |
| `bridge_kit` | Bridge kit | Structures | Kit | - | `urban_infrastructure:kits/plain_stone.aekit` | Support blocks for the proposed bridge. |
| `tunnel_type` | Tunnel type | Structures | Element | - | Absent | One `tunnel_type` for a proposed tunnel. Required to propose one. Its method controls how the tunnel is built. |
| `tunnel_kit` | Tunnel kit | Structures | Kit | - | `urban_infrastructure:kits/plain_stone.aekit` | Lining and portal blocks for the proposed tunnel. |
| `follows` | Follow plan | Plan | Element | - | Absent | One `route` or `interchange` whose plan supplies the line. |
| `move` | Turn | Plan | Name | - | Absent | One turn from the named interchange. Required with an interchange, omitted with a route and ignored without `follows`. |
| `remove` | Take out | Build | Choice | - | `no` | `yes` takes the road out of the world. `no` keeps it in the design. |
| `solved` | Host solution | Solution | Solved data file | - | Absent | One file for the host's line, slots and cells, readable by Urban Infrastructure. |
| `formation` | Formation | Solution | Solved data file | - | Absent | One Earthworks formation with standing pins and deck claims. |
| `detail` | Road solution | Solution | Solved data file | - | Absent | One Roadways file for the road's decisions and ground record binding. |

The three solution members are implicit. Never write `solved`, `formation` or `detail`
in an `.ae` file. The Engine reports `AE2341` for a written solution member. It finds
each file by the road's name under `data/solved/`. The solver writes them together.
Keep them together on edits so the next solve can check the previous result against
the store before reusing the ground record.

An empty kit selection means the `kit` member is absent. To use a local kit, write
`kit = "kits/brick.aekit"` for a file at `data/kits/brick.aekit`. A written kit must
name a file. Its roles should use blocks that Earthworks can distinguish from natural
ground by block id. A change to the type or kit bytes makes the road stale.

### Corners and heights

The host contract is the same for roads, bridges, tunnels, walls and fixtures. Consecutive
corners must differ in x or z. Add up the absolute changes in x and z over all legs.
The sum may be at most 1,048,575 blocks. A road must fit inside the assembly at its full width.

The line passes through each sharp corner and rounds the others. A station is one cell of
the finished walk, counted from 0 at the first corner. A straight run advances once for
each step along x or z. A rounded corner takes the nearest station
in plan between the preceding corner and the next corner the line passes through. A tie
goes to the earlier station. A sharp corner takes the last station of the walk up to it.
The stations of successive corners must increase. A walk that folds back, a radius that
doesn't fit or a width that cannot be laid around a turn stops the solve.

For example, the walk from `[2, 64, 2]` to `[7, 65, 7]` has 11 stations, numbered 0
through 10. It takes five steps along x and five along z. The grade is `1/10`, and the
even height first rounds up to 65 at station 5, before any adjustment for deck steps.

Between corners the height changes evenly by station. Round once to a whole block, with
halves going up. To start a climb partway along a straight, put a sharp corner there.
Each run's grade is the absolute change in y divided by the difference in corner station
numbers. Compare it exactly with `max_grade` before placing steps. Zero permits level
runs only. Every turn, including a sharp one of radius 0, must meet `min_radius`. A
straight point that only changes the grade is free of the turn limit.

Use the columns of Earthworks' `Line.cells(width)`. Each takes the height of its nearest
station in plan, with ties going to the earlier station. Place climbing steps with Urban
Infrastructure's `SteppedHeights` so a carrier agrees with the deck. Lay the deck cell
by cell. A road cannot return over itself at a different height. A step of more than one
block between adjacent stations or side-sharing lane columns stops the solve, even with a
grade override. A bridge can carry at most 33 blocks of width.

### Structures, following and removal

The structure settings belong to the road. To choose the types for automatic proposals,
write `bridge_type` and `tunnel_type` beside `structures = auto`. For example, these
members ask for a bridge over a river and a covered tunnel under a ridge.
Copy the [sample bridge types](../tests/city/roads/bridges.ae) into the assembly first.
The `lined_river` type covers the deck with `underside = beam` and uses a
one-block cap. Allow room for the underside and the cap below the deck
as well as the assembly's clearance over the water.

```ae
road river_road {
  line = [[8, 64, 8], [160, 64, 8]]
  width = 13
  type = market
  structures = auto
  bridge_type = lined_river
  tunnel_type = std_covered
}
```

To accept a bridge or tunnel proposal, include Urban Infrastructure in `world.ae`.
For a world using Earthworks and Roadways, write
`uses = ["earthworks", "urban_infrastructure", "roadways"]` in the world block.
The Engine refuses a new bridge or tunnel edit if `urban_infrastructure` is absent. This
stops the whole solve. Add it and solve again, or use `structures = none` to
solve the road alone. Plain roads can use the shorter declaration.

A road checks for bridges that already carry it, including those in other files.
When a road passes below a carried stretch, either road's solve
can tell you to add the lower road to the bridge's `crosses`. Edit the bridge
yourself. The road leaves it under your control.

For an uncovered stretch over low ground or water, the road tries the chosen type's
supports against the captured ground, the lower roads and the protections for a new
bridge. A box that allows the road can still keep out a pier. If the supports fit,
the road offers a bridge with the deck. It lists lower roads in `crosses`, permits
supports in water where needed and writes `max_grade` for a climb steeper than 1 in 6.
Accept the change, then run `ae solve --assembly roads --stale` to solve the bridge and check the plan.

A refusal explains the obstacle and leaves the deck available to accept. A hanging
span still needs a carrier. The road tests the blocks in `bridge_kit` separately from
the road's `kit`. Leave out `bridge_kit` to use the installed default for the trial
and leave `kit` out of the proposal. The Engine checks the default kit on every
road that omits `bridge_kit`, even without a selected bridge type. The assembly's
registry must include the kit's blocks and states, including its fixture parts.
For a local kit, write `bridge_kit = "kits/bents.aekit"`.
The proposal copies the exact local or library reference into the bridge's `kit`.
Changing the reference makes the road stale even when both files have identical bytes.
A change to the installed kit also makes a road that names a bridge type and uses
the default stale. A plain road stays current.
A road without `follows` gives the ends as places in `from_at` and `to_at`.
If either end place occurs earlier on the line, the bridge would take the earlier
station. In that case add the bridge by hand using the intended `from` and `to` stations.

A road with `follows` gives the bridge ends as stations in `from` and `to` on the
proposed line. The stations move with the road. A change to the length or radius
before a crossing can shift the stations away from the hanging stretch. If that
leaves a gap, the road names the bridge and gives the replacement stations when
it can identify the stretch. Check the ends yourself if several bridges or stretches
could match. For an older bridge with place ends that are too far from the line,
remove the place members you wrote and set the advised `from` and `to`. A bridge
can have one place end and one station end. Edit the bridge yourself, then solve
again. This check also runs without `bridge_type`. If a bridge stops a stale review,
solve the plan first and preview the road on its own to see the advice.

The support check uses the lower roads' written decks. The bridge solve checks their
finished blocks. For adjoining bridges, solve the higher ranked road first. At equal
ranks the continuing road takes precedence over a departing ramp. Check ambiguous
ties by hand.

A ramp can see the freeway bridge's design before it can read its supports. The
first review can offer a change to the ramp alone, such as `bridges = [freeway_bridge_0]`.
Accept it, solve the named bridge and solve the ramp again. The ramp now checks
the finished supports before proposing a span with `beside = [freeway_bridge_0]`.
An adjoining deck opens the shared edge. Railings resume on each exposed edge
where the decks separate. The ramp bridge starts at the first station of its
own hanging stretch, including an available bank. On a wholly suspended ramp
this is station 0, even when the freeway supplies part of the first column band.
Use `crosses = [freeway]` only where the ramp actually passes over the freeway.

The road can solve before a listed bridge is current. It needs the bridge's current
solution to check supports. Keep only bridges you want to read.
Remove a reference yourself before deleting its bridge.

If the earlier bridge depends on the ramp, including through another bridge, the
road leaves the reference out. You can also decline the edit and write the bridge
by hand using the listed `crosses` and `beside` members. Solve the handwritten
bridge after its road and the bridges it names.
The road includes railings over the whole proposed span in the same review as the deck.
Deleting a bridge makes its stretch available for another proposal on the next solve.

To remove a built bridge, keep its members and add `remove = yes`. For example,
a bridge written as `bridge arch { carries = river_road type = lined_river }`
becomes `bridge arch { carries = river_road type = lined_river remove = yes }`.
Solve and review the removal, apply it, capture the result and verify the bridge
is out before deleting its design. If the plan reports AE4173, follow the
[bridge removal procedure](reference.md#removing-a-bridge-before-a-road-edit)
to check the station ranges before applying any removal. Use `structures = none` on the road to leave
the stretch for a handwritten replacement.

When ground exceeds `max_cut`, the road checks the uncovered stretch against the
selected tunnel type. A written tunnel reserves its inclusive range. The trial
checks the full road width and measures `clear_over_road` above the finished
strips, steps and railings. It tests the lining with `tunnel_kit` independently
of `bridge_kit`. Omit the kit to use the installed default. An explicit kit
reference goes into the proposed tunnel. The road records the selected type and
kit even when a written tunnel already carries the road or proposals are disabled.

Accept both carriers together when a road crosses a river and a ridge. The
tunnel uses place ends and the steepest grade of that stretch. Solve both
carriers after acceptance. The tunnel selects the effective mouths and cuts
the bore. Fit earthwork to the road and tunnel to cut the approaches. If the
hill lacks enough cover, allow a deeper cut or choose another line. Add
`guard = bore` on the tunnel to request protection that allows the carried road.

A road under another road needs the upper formation to check the crossing.
Write the tunnel by hand with the upper road in `crosses`, then solve the
tunnel before building. Both roads report a missing crossing on a written tunnel.

The tunnel type's `method` selects `bored`, `covered` or `either`. For another method,
name a type that uses it. The Engine declares reads through top-level element members.
The road declares a digest read through each reference and uses the named type to
check the proposal, including its supports or cover. Both references are optional
and have no registered default. An omitted reference creates no dependency, even
when the assembly has no structure type library. Leave both out with `structures = none`.

With `auto`, a missing carrier needs the matching type reference. If that reference
is absent, the solver keeps the deck and tells the builder which member to supply
or to add a carrier by hand. It leaves that span unclaimed. A structure already
in the design stays under the builder's control. A hanging span still needs a
carrier, whichever setting the road uses.

The solver reads the type and any named plan through their element references. When a road
follows a plan, the reviewed change copies its corners and radii into `line` and `radius`.
The saved line is the one other roads read. To take control by hand, delete only
`follows`. The corners and radii stay as written. A remaining `move` has no effect
without `follows` and can be removed separately.

A follower needs the Engine to verify the current plan and guard its acceptance.
A missing or stale plan makes the road wait. A current plan supplies its line in the same solve.
Other roads use its written line when checking crossings and connections.
A detached road can solve with `move` still present.

To take out a built road, keep its members and set `remove = yes`. The road leaves every
meeting. Solve, review and apply the removal. Recapture and solve again before deleting
the road. Check that the original ground is back where no road remains and that the
remaining roads have taken over their columns and ground records. Remove the old name
from `fits` and other references.

Only then delete the element and remove its three solution files or archive them outside
`data/solved/`. For `market_street`, take out these files with the element.

* `data/solved/market_street.detail`
* `data/solved/market_street.formation`
* `data/solved/market_street.solved`

Leave the shared ground store in place. If any old solution file remains under
`data/solved/`, the next plan or solve reports `AE2342` for the orphan file.
If blocks still stand under a missing name, the plan reports `AE5009` and names the
element to restore. This also applies to the last road and to an accepted removal
that has yet to be applied. A later solve can stop on a missing participant in the
shared ground history even if the plan has no standing blocks to report.

A rename creates a new element. Add the road under its new name and set `remove = yes`
on the old one. Keep both names while solving and applying the handover. Verify the
new road's claim before deleting the old element and archiving its three files.
If the new name has only confirmed the old paving, it can still lack an ownership
record. See [Take out a built road or junction](reference.md#take-out-a-built-road-or-junction).

## Road type

Road type version 2 adds the optional `merge_only` choice. Version 1 types
allow junctions by default.

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `strips` | Strips | Surface | Records | - | Required | One or more strips, from left to right. |
| `lines` | Painted lines | Markings | Records | - | Empty | Zero or more markings along named strips. |
| `step` | Step role | Surface | Name | - | `step` | One kit role for the low side of a step. Omission uses the role named `step`. |
| `railing` | Railing role | Surface | Name | - | `railing` | One kit role along both outer edges of a railed deck. |
| `standing_rail_limit` | Standing railing limit | Surface | Integer | blocks | `0` | Maximum number of consecutive standing stations to rail between railed runs. Zero leaves standing ground open. |
| `tunnel_railings` | Railings in tunnels | Surface | Choice | - | `no` | `yes` applies the railing rule inside tunnels. `no` leaves tunnel edges open. |
| `rank` | Meeting rank | Meetings | Integer | - | 0 | Any signed integer. Higher wins between equal uses. |
| `merge_only` | Merges only | Meetings | Choice | - | `no` | `yes` warns when a move uses a junction on this road. |
| `taper` | Taper length | Meetings | Integer | Blocks | 8 | At least 1. Length over which a wider road narrows at an end. |
| `min_radius` | Minimum radius | Limits | Integer | Blocks | 0 | 0 to 33,554,432. Smallest allowed turn. |
| `max_grade` | Maximum grade | Limits | Number | Blocks per station | 1/6 | At least 0. Steepest rise or fall. |

### Strips

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `name` | Strip name | Strips | Name | - | Required | Unique within the type. Names a strip for a marking and a slot where applicable. |
| `use` | Use | Strips | Choice | - | Required | `drive` for lanes, `edge` for borders or medians, `walk` for paths and sidewalks. |
| `opens_walk` | Open a walk | Strips | Choice | - | `no` | On an edge, `yes` lets it open another road's walk even without a drive strip. |
| `auxiliary` | Auxiliary lane | Strips | Choice | - | `no` | Set `yes` on one widthless drive strip to let a road add it outside its through lanes. |
| `width` | Strip width | Strips | Integer | Blocks | Remainder | At least 1. At most one through strip may omit it. A fixture row needs a width. Set it to 0 to turn off the row and its slot. |
| `fixtures` | Fixture row | Strips | Choice | - | `no` | Set to `yes` on a level edge strip with a full bearing block. Use its name as the fixture slot. |
| `up` | Raise | Strips | Number | Blocks | 0 | At least 0. Extra height of the strip's paint above the deck. Omit on a walk to allow a meeting step. |

A strip always has its full base block. For a fractional raise such as
`up = 1/2`, the kit chooses the nearest available height for the base and
raise together. Ties go up. With a half-height variant the result is one full
block and that variant. A kit offering only whole blocks builds two full blocks
and the review gives both heights. A marking that replaces the top needs a
variant at the same height. Only the top can be partial. The occupied layers
include that top, even for a fixture or a carrier above it.

At an intersection, the junction uses its own kit for the road's named roles.
The height at a shared face must agree with the adjoining road or allow a
walkable transition. A change of paint must preserve the selected height.
| `paint` | Surface role | Strips | Name | - | Required | One kit role for this strip. |

Count the fixed widths first, leaving out the auxiliary strip. With a missing width, the remainder must be positive and
goes to that strip. With all widths written, their sum must equal the road's width.
For example, a 7-wide lane between two 1-wide edges has 5 blocks left for the lane.
A strip may be even. The whole width must be odd. A road may have no `drive` strip.

The first strip begins at the left edge looking along the line. On a road of width 7,
the offsets are -3 through 3, with 0 on the line and positive offsets to the right.
Give each deck column the strip covering its offset in the walked band. A strip keeps
its name through a turn. `edge` and `walk` strips offer slots under their own names,
including an `edge` in the middle. On an even walk, the slot uses the middle column
nearer the closest drive strip at that station. If both sides are equally
close or the section has no drive, use the middle column closer to offset zero.
An even edge uses the right middle column.
A lane crossing, junction or narrow taper can leave
a slot without a place at a station. Walk slots have no places when the road
has no winning drive columns. A clear or restoration at a place also leaves
a gap, even when the road writes air there.

### Painted lines

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `on_strip` | Strip | Painted lines | Name | - | Required | One strip defined by this type. |
| `at` | Across strip | Painted lines | Number | Fraction of width | Required | 0 through 1 inclusive, from the left edge to the right edge. |
| `paint` | Line role | Painted lines | Name | - | Required | One kit role for the visible top of a marked column. |
| `on` | Painted length | Painted lines | Integer | Blocks | 1 | At least 1. Length of a painted run in plan. |
| `off` | Gap length | Painted lines | Integer | Blocks | 0 | At least 0. Length of a gap in plan. Zero makes a solid line. |

In a strip of width w, count columns from 0 at the left. Multiply `at` by w minus one
and round to the nearest integer, with halves going right. Follow that offset in travel
order. Count from zero at its first column in the full band. Where a neighboring offset
takes a column, continue along the walk. From each sample, take two perpendicular steps
as one diagonal if the destination belongs to the offset. Keep a written sharp corner on
the centerline. Otherwise take one face step. Only the sampled columns receive paint.
At a taper use the current strip's fraction and the full walk of its selected offset.
Columns added to close notches and holes between walks carry the strip's own paint
unless a solid outer line needs the join described below.

When a marking changes offsets, a skipped stair elbow may connect the two walks.
Keep it if exactly one diagonal endpoint belongs to the marking and a sample of
that marking on another offset touches the elbow but cannot touch that endpoint.
Count corner contact as touching. Use the midpoint of the diagonal for the elbow's
distance. Apply the usual pattern and crossing rules there too.

For a solid line, two consecutive samples on adjacent offsets can still leave a
gap of two or three steps at a taper. Join them with the fewest corner or face
steps within the rectangle they span, without reversing along either axis.
Use only columns of the same strip on those two offsets. Prefer an available
column at the written fraction, then the earlier station and then plan order.
Keep the original samples and reserved columns fixed while finding each join.
When solid lines share a connector, the last one in the list supplies its paint.
Leave other markings and crossings clear.

If a solid line at `0` or `1` still has a two-step gap, use a restored notch at
the exact midpoint of its consecutive samples when both samples and the notch
belong to the same named strip. The notch must be on that outer edge and touch
only those two samples of the line. Leave the strip paint where a different
fraction also rounds to that edge, even during a dash gap. The last solid at
the same fraction supplies the join. A restored column adds no sample and
never advances the pattern. A bend, a longer gap or a gap with no single
midpoint can still leave a break.

Count one block per face step and 1.414213562373 blocks per diagonal. Take the whole
part of the cumulative distance at each sample and divide it by `on + off`. Paint
when the remainder is less than `on`. A three-on, three-off stripe at 45 degrees
paints the first three diagonal samples, skips two and paints two more.
The first seven samples fall in blocks 0, 1, 2, 4, 5, 7 and 8.
The deck still carries every face step.

Count through gaps and crossings, so a line resumes at the same point in the pattern.
A marking replaces the top paint. Where two markings reach the same cell, the later one
in the list wins. A later dash changes the paint at a shared sample. The sample
still belongs to the earlier solid line, so the line never detours around the
dash. Leave out paint where another road's lanes cross.

On a level, parallel lead, a road can end inside a wider or equally wide road of
higher rank. If both have a drive strip between single, level edge strips, the
projecting shoulder of the ending road narrows to the continuing rim. The shared
drive stays open. The shoulder returns to full width over its type's `taper` length,
limited by the shared straight run. If the run is too short for one column per
station, the edge closes across the projecting part of the end instead. An end
shared by both roads stays open. The written width and station numbers stay the
same for carriers.

The step role sits on the low side of a rise or fall, across the full step including
the edges. The plain kit uses a slab. The railing role stands along both outer edges
where the deck hangs and throughout each written or proposed bridge span that carries
the road. Both bridge ends count. A bridge still requires rails where the survey
allows fill. Leave an opening where another road joins and leave out the shared
inner edge of two hanging roads. In a tunnel, apply this rule only with
`tunnel_railings = yes`. Count the uncovered standing stations between two runs
that require railings. If the count is at most `standing_rail_limit`, continue both
rails across the whole stretch, including around bends. A longer stretch or one with an open
end stays unrailed. The standing stations keep their pins, and joining roads
still open the edges. The solver resolves every named role against the road's kit,
including roles unused on this particular line. A missing role stops the solve and
names the role and kit. Check that raised strips, markings, steps and railings fit
the assembly and leave the lanes clear.

## Settings

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `drive_on` | Drive on | Traffic | Choice | - | `right` | `right` or `left`. The traffic side for entering lanes and turns. |
| `max_fill` | Maximum fill | Ground | Integer | Blocks | 6 | At least 0. Greatest rise from ground to deck that can stand on fill. |
| `max_cut` | Maximum cut | Ground | Integer | Blocks | 8 | At least 0. Greatest cut from ground to deck that can stand in a cut. |

The defaults apply even without a `settings roadways` block. A stretch within the
limits stands on the ground and can ask Earthworks for a cut or fill. Over water or
ground farther below, it hangs and needs a bridge. Ground farther above calls for
a tunnel. Use `clear_over_road` from `settings urban_infrastructure` for clearance.
Read the first survey at the station center, including the water flag, even after a
fill, cut or abutment. A hanging station stays in its run even if it is the only
one. A dry dip within the fill limit stands. Consecutive stations with the same
support and carrier form one span. A standing station between runs keeps its pin.
Two adjacent runs with different reasons can use the same bridge.

The road width includes the columns occupied by railings. A railing on a walk
strip takes one block of its usable width. The solve report gives the requested
width, the narrowest clear width and its location on each affected walk. A
passage that only connects at corners is blocked. On a 13-block
`std_street`, each two-block sidewalk has one clear block beside the railing.
For two clear blocks on each side of a straight span, use `std_bridge_street`
with `width = 15`.
It adds an outer edge on each side for the railings and keeps the seven-block
drive and both curbs. See the [river crossing](../tests/city/roads/river.ae). On a
bend, the walked outer edge can share a cell with the sidewalk. Even a separate
edge can leave a single clear route around a bend. Check the solve report for
the limiting place. For two clear rows, keep the bridge on a straight stretch
like the river crossing and check the approaches separately. For a guarded turn,
try the [wider bend example](#room-for-two-walkers-on-a-bend).

Only the winning road supplies a span at a shared column. The railing goes one
block above the highest layer of each outer offset, including a raised strip or
step. A road with drive strips needs room outside them for both rails. For a
walk-only road each group of adjacent walk strips needs a continuous route
between its ends. Use the first and last cells of each walked offset to find
the two ends, even on a slant. All usable cells in that group must connect by
faces. A median can separate two such routes. Widen a path where the railings
leave only diagonal gaps. At an approach or shared side, open the railing
where the winning deck extends beyond the rim at the joining height. A walk
that meets a sidewalk across a shared face uses the ordinary walk rules below. The
same rule applies to two sidewalks on streets with drive strips. Count the
raise, any climbing step and the height of the actual paint. Where sidewalks
overlap, check the face between the two winning strips, even if it lies
inside the original width of either road. A road sharing only the inside of
a rim leaves the rail above the exposed edge. The winner paints it once.
When a new road takes a railing, the first keeper retains its original claim.
Solve both roads before building so only the winning road supplies the
guarded block.

## Where roads meet

Every solver derives the same footprint, height and strip from the road's members and
its type. A peer supplies members without files. The decision uses no kit, store,
ground, saved solution or file order. With a shared column, a height difference of 0
or 1 joins the roads. From 2 through `clear_over_road` the solve stops and says how far
to move one. Above that the roads pass over each other. Check the space from the
winning lower road's highest layer, including a raised strip, step or railing,
to the upper road's first block. If the space falls short, the stop gives the
additional rise needed on the upper road. A railing needs the
same clear space above it. With four clear blocks, a rail at y = 73 needs
the upper road at y = 78 or higher. At an opening, measure from the deck.

At an ordinary join, a `drive` wins first. Edges alongside a drive, including a
median, come next. An edge with `opens_walk = yes` has the same priority. Then
come walks, then other edges. A walk continues across an ordinary bank or planter
wherever its walked band runs through that strip. Protect the whole walk, including
the approach to its end. An edge belongs to the drive opening if it is in a run of
edges next to a drive in the written cross section. A taper keeps each strip's
purpose. A junction owns its outline first. At equal priority the higher `rank` wins. A tie goes to the alphabetically first road name. The winner
builds the column. A lane can thus open a curb even on a higher-ranked street.
The road that loses leaves out all its layers, including raised walks, planters,
railings and steps. Where another drive strip meets the winning column, use the
strip's own paint and pause the marking there. Continue counting the pattern
along the whole line.

### Joining walks

Compare the winning walks across each shared face, including a face outside
the overlap and a direct end. Where the lower walk leaves `up` out, put its
step role on the low side of a one-layer rise. This uses the same placement as
a grade step and leaves the line and grade alone. A written `up`, including
zero, fixes the walk's layers. The step needs room in the assembly, and the walk
needs its usual headroom. If adding the step would put a roof or an overpass
inside that clearance, leave the written surface and warn about the rise.
The local kit must supply a full supporting top and a half-block entry.
For a stair, check both halves of the face and each raised neighbor. An open
face needs at least one free block above the step even with `clear_over_road = 0`.
A bottom slab on another bottom slab leaves space under it. A full block
or a backward stair in place of a step needs a jump. In these cases leave
the written surface and report the actual rise. Until peer paint is known,
reserve the nominal step when checking clearance.

If you lower a sidewalk from a full block to half a block beside a path,
use `solve --stale` and accept both roads together. The path drops its
automatic step where the new surfaces meet within half a block. This works
whether the path ends beside the sidewalk or extends onto it, and whether
the old step has been built or only accepted.

Check the finished tops when both surfaces are available, including the approach
to an automatic step. Use a half-block step in either direction, including the
low and high sides of bottom stairs.
A bottom slab is half a block high. An upside-down stair, top slab or double
slab has a full top. An ordinary walk face that needs a jump gives a warning
in the solve report, with both heights and an edit for that face. For a strip
edit, copy the type and kit for the named road alone. Set the indicated raise
or leave `up` out as directed. Give the named strip a new full-block paint
role. Remove its painted lines so a marking cannot cover the new surface.
A grade step stays on that strip. If a stair leaves a jump on the approach,
the warning can call for a bottom slab in its step role.
A fixed raise replaces an automatic meeting step. If a roof or an overpass
leaves no room to raise the lower walk, the warning can suggest lowering
the higher strip instead. Check any other affected faces after the edit.
The first road can solve
before the other supplies its paint. Solve both to see the warning. The
check still requires bearing, headroom, railings and a safe crossing. At a
standing face each road checks its own fitted cuts against its formation pins.
The other road can see the accepted paint and occupied layers, but only
the owner can verify its fit.

To deliberately end a walk at a face, add its deck position and the other
walk's deck position to `walk_ends` on the first road. Both positions can
belong to the same road at the approach to a step. For example, the path
at x = 31 ends against the street at x = 30 with
`walk_ends = [[31, 65, 42], [30, 65, 42]]`. Repeat the pair for each face
to close. This suppresses that warning and any automatic step there. It
does not change ownership or excuse a blocked crossing.

### Hanging walks

A hanging walk can cross a lane on a flat, bearing border with clear space
above it. A raised curb, wall or railing cannot supply that passage. Compare
the walking heights of the finished blocks across each shared face. A bottom
slab at y = 72 meets a full block at y = 72, but a full block at y = 73 is
one and a half blocks higher. If the other road has yet to solve, use its
designed layers provisionally and check its actual paint when it solves.
Check every shared face across the crossing, including the transition from
the border to the lane. A standing road must check a hanging walk it crosses
even when it needs no bridge itself. Test the whole route when any station
hangs, even if that station loses every column. When two walks share a rim,
the railing closes its own column. The remaining cells must still connect
the ends of each walk. This also applies where a walk meets a lane with a
railing on its outside edge. A standing path must check the crossing when
the winning road hangs. A blocked face still stops the solve if its neighbor
offers a detour. Check the actual winners on both sides of each face, even
when two different roads supply the crossing. Where the road crosses itself,
leave its interior open. A one-column path beside another deck still needs a
rail on its exposed side. Widen the path if the rail would occupy its only
walking column.

### Shared heights

Use the deck height at the nearest station for the meeting. On a hand-drawn ramp,
write the parent road's height into the line until the two decks part. Put the
start of the climb beyond that overlap. A group that joins at one column
must fit in one block of height. If a third road would join two roads that must
pass over each other, move one of the lines to separate the groups. The stop
names the roads and the column.

Each road reads nearby roads and junctions, including those in other files,
and the types across the assembly. The Engine keeps the questions and their
answers. A road that arrives from elsewhere can change an empty answer.
A road marked for removal leaves the meeting. A peer with a missing type or an
unlayable line or strip is skipped and gets its own stop when solved. A peer's
kit, solved files and proposed blocks are unavailable. The Engine records the
peer reads, so a changed line or type can make a road stale. A solve that asks
for roads cannot propose another road. Check the final plan with all roads
solved to see the combined surface.

A winning road keeps each block of its deck and clears its own required space.
When two roads need the same tree removed, each takes the parts above its own
winning columns. The first road by name clears the remaining blocks they both
need removed. A tree that only one road needs to clear can reach over a second
road. The check requires the exact original vegetation above the second road's
clear height. A road that covers the lower half of a plant keeps the original
of both halves for restoration.

The check can read the last accepted blocks of a peer through the ground catalog
while the peer's road and type digests still match. These blocks give the actual
surface for checking a step, including a slab. The first solve can proceed before
a peer has supplied its blocks. The second checks the meeting against the first.
A kit edit alone is invisible to peers. Solve the road with the changed kit to
check its new surface against the others.

### A wider stretch on one road

```ae
road_type wider {
  taper = 6
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = through use = drive paint = asphalt },
    { name = exit use = drive auxiliary = yes paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
  lines = [
    { on_strip = through at = 1/2 paint = line on = 3 off = 3 },
    { on_strip = exit at = 1/2 paint = line on = 3 off = 3 },
    { on_strip = right at = 1 paint = line }
  ]
}

road east {
  line = [[8, 65, 40], [88, 65, 40]]
  width = 7
  type = wider
  widen_by = 3
  widen = [{ side = right from = 16 to = 64 }]
}
```

Count stations from zero along the written line. Face along the selected leg
in the written direction to choose `left` or `right`. The auxiliary strip has zero
width at `from` and `to`. It grows outside the through drives and moves
the edge and its slot outward. Here the five through offsets stay at -2
through 2. At stations 22 through 58 the exit takes offsets 3 through 5
and the right edge moves to 6. Without the two widening members the type
gives the ordinary seven-block deck.

Check the finished road between the edges. On this straight example the
clear drive is five blocks at both ends and eight at full width. Count the
painted drive columns too. Check that each has support and `clear_over_road`
free blocks above its finished top, including any step. Follow shared faces
from the through lanes into the exit and back. A rail or wall across that
route would interrupt travel.

The through stripe stays at offset 0. The exit stripe appears only on the
auxiliary drive, at offset 4 when the exit reaches full width. The right
stripe moves with the edge. Each dash counts from the start of its full
offset walk, even across stations where the exit is absent. A returned
edge outside its nominal strip keeps its strip paint. The kit needs all
the strip and line roles even when the auxiliary lane is absent.

Each taper lasts the smaller of the type's `taper` and half the interval's
length rounded down. Allow at least `widen_by` steps per taper. Multiply
the added width by the distance from the nearer endpoint and divide by the
taper length. Round to the nearest block, ties up, and cap at `widen_by`.
Leave a gap between intervals, including those on opposite sides. When
reversing a road, swap sides and subtract the old end and start stations
from the last station to get the new start and end.

Use level strips with an optional outer edge on each side. On a road with
more than two corners, use a width of at least three and keep all the wider
stretches on one written leg. Leave room at both ends for the ordinary
turns. The full intervals, including their endpoints and two neighboring
stations where present, must follow the same walk, band and rims as the
leg on its own. Leave more than the largest reach plus two blocks along
the leg beyond each tangent. The largest reach is half the written width
rounded down plus `widen_by`. Keep other passes of the road more than twice
that reach plus four blocks from the selected part.

On a slant or a road with several legs, keep the original band, including
each column's station, offset and height. Walk the largest requested reach
on each side of the selected leg. Ordinary offsets count paint distance
from the start of the road. Added offsets count from the start of the
written leg, including any part before the first wider stretch. Take
an extra column only where its nearest station calls for its side and offset.
Ties go to the earlier station in the written direction. Reversing the line
can change which side of a taper gets a tied column. A station can have
several cells at the same offset or none. The edge follows the actual outside
of the taper, including where it returns toward the through lanes.

To check a slant, follow each drive offset along the leg. At a tie, use the
width at the earlier station and check the actual edge there. Count the
distinct drive offsets in the full-width part. For example, on a diagonal
running southeast with the exit on the right, the eight drive offsets above
can occupy six cells in a row of constant x plus z. Check both alternating
rows for gaps and follow shared faces through both tapers.

At a notch with at least three covered faces, trim the bordering extra column
of greatest absolute offset, breaking ties by smaller z then x. Check each
new gap in turn. Every surviving column must reach the original deck by shared
faces. Each stretch must reach its full width and retain at least one auxiliary
drive column after the edge is placed.

The 16 MiB host limit allows 838,860 column positions. For a straight
axis-aligned road, count the width at each station, including both endpoints.
For a single slant, count the full walked band with the largest extension
on each side, before trimming. For several legs, count the ordinary road
and both the ordinary and expanded walks of the selected leg. The separate
marking limit is 1,677,720 placements and samples together. Count each
distinct line pattern placed on a strip and each column where it could apply
before skipping gaps or covering paint.

Keep the wider part on standing ground. End it before a bridge
or tunnel. Use matching widths at continuations and keep wider stretches off parallel
merges. Use a type without walks or fixture rows. Use a constant width for
junction arms and roads following plans.

### Changing width

End one road and start another at the same position, including height. One
terminal leg must continue the other in plan. Compare the vectors from the
common endpoint to each road's next corner. They must be
parallel and point in opposite directions. This works for either written order,
even on a climb. Ends that meet at an angle, point back along the same leg or
differ in height use the ordinary join rule.

At each end of the wider road, take the widest strictly narrower continuation.
Break ties by the first road name alphabetically. Use the written widths and
strips of both roads before any taper. Resolve all roads' tapers before deciding
who builds each shared column. The full `width` stays in the design for carriers.
A peer with an unbuildable taper has no vote. Its own solve reports the problem.

Count stations inward from the end, starting at zero. Use the type's `taper`
length, limited to the road's length in station steps. Each end needs at least
half the difference in widths in steps. If the type gives fewer, increase
`taper` or reduce the width change. If the road has fewer steps than both ends
need together, lengthen the road or reduce the width changes. When two tapers
would overlap, split the available steps equally, giving an odd extra step to
the first end. Transfer as many steps as needed to meet either end's minimum.
The two tapers reach full width at the same station.

For a taper of length L and inward distance d from zero through L, interpolate
from the narrower half-width to the full half-width by d/L. Use integer half-widths
and round to the nearest integer, with halves up. Keep walked offsets between
the negative and positive results inclusive. Use each column's nearest station,
its original offset and its placed height. Check the surviving neighbors for
steps again. Stations from zero through L minus one belong to the taper.
If any hangs, move the named end so the taper stays on the ground.

On a slant the nearest station can run backward along an outer offset. To close
a notch, count the retained columns and the original bands of the chosen narrower
continuations as covered. Restore a discarded column of the wider band when at
least three of its four sides touch covered columns. Repeat until no more qualify.
A restored column keeps its station and height. Use the outermost surviving strip
and its outermost offset on that side at that station. This rule never adds a
column outside the full band.

A notch outside both original bands needs a trim. In the wider band's original
order (z then x), take each retained taper column outside the chosen narrower
bands. Queue its uncovered neighbors in order -x, +x, -z, +z. Take gaps from
the front of the queue. If a gap has at least three covered sides, trim one
of those bordering taper columns outside the narrower bands. Choose the greatest
absolute original offset, then smaller z and x. If none qualifies, leave the gap
alone. Queue each trimmed position at the back and continue until the queue is
empty. Do not fill again.

Walk the remaining coverage by shared sides from the wider road's first corner.
If any retained column of that road is unreachable, stop at the first such column
in band order. Lengthen the taper or the road, or reduce the width change.

### Strips through a taper

Read the narrower strips in the wider road's direction. Reverse their order
if the roads share two first ends or two last ends. Keep the wider road's
names, paint and raises. Work out the widths at the joint as follows.

1. On each road take `drive` as the travel use, or `walk` if there is no drive,
   or `edge` if neither is present. The envelope runs from the first travel
   strip through the last, including any interior borders.
2. In each of the three regions (left exterior, envelope and right exterior),
   pair strips of each use in order. Read the right exterior from the right
   edge inward. Give each non-travel strip of the wider road the lesser of
   its width and its partner's width. Unpaired non-travel strips close to zero.
3. Divide the remaining joint width among the wider road's travel strips in
   proportion to their full widths. Round the cumulative travel widths to
   the nearest integer, with halves up. Take successive differences for the
   individual widths.

Starting at the negative joint half-width, add these widths to locate each
boundary. A boundary belongs to the strip on its right. Interpolate each
interior boundary from its joint offset to its full offset by d/L and round
to the nearest integer.

Keep every strip that has the same width at both ends at that width throughout.
Its two boundaries move together and share a rounding direction. The outer
edges and any strips moving with them round outward on a tie.

Two boundaries mirror each other when their offsets add to 1 at the joint
and also at full width. If they move outward by the same distance as the
outer edges, round them outward on a tie. Otherwise round them toward the
centerline. Carry that choice across any strips moving with those boundaries.
All other ties go to the right.
Omit zero-width strips. Markings use the current strip width and first offset,
with the pattern measured from the start of the selected offset walk. A marking at
`1/2` stays on the road's centerline when its strip is centered at both ends.

A drive strip that narrows away still needs a route to the continuing lanes
or another drive opening. A raised median and a sidewalk can enclose a strip
before it reaches either end. Open the median earlier or change the widths so
that the strip connects. Separate carriageways that continue through the taper
can stay divided.

A 13-wide `std_street` meeting a 7-wide `std_lane` has widths 0, 1, 5, 1, 0
at the joint. The sidewalks close and the curbs continue. Halfway through
the eight-step taper the drive boundaries at -2½ and 3½ round to -2 and 3.
The five drive columns run from -2 through 2. Each sidewalk has two columns
here and shares an offset with the sidewalk at the next station on either side.
A 21-wide `std_avenue` meeting a 13-wide `std_street` has widths 2, 5, 0, 4, 2.
Both sidewalks stay two columns wide.
The median closes and the two carriageways meet. The street supplies its own
curbs wherever its columns win.

For an asymmetric two-to-one example, take a 9-wide road with an edge of 1,
two drive strips of 4 and 2, and a walk of 2. Meet a 5-wide road with an edge
of 1, one drive strip of 3 and a walk of 1. The wider road's joint widths are
1, 2, 1, 1. Its half-open boundaries are -2, -1, 1, 2, 3. Halfway through
an eight-step taper the boundaries are -3, -2, 1, 3, 4. At full width they
are -4, -3, 1, 3, 5.

## Type examples

The widths below are examples for roads using these types. The first nine give the
library's starting sizes. The freeway's radius and grade and the ramp's grade come
from the Fabricator criteria. Other sizes can be tuned. Use new names when copying
types into an assembly that already has the library.

| Type | Example width in blocks | Minimum radius in blocks | Maximum grade |
| --- | --- | --- | --- |
| `std_path` | 3 | 0 | 1/3 |
| `std_lane` | 7 | 4 | 1/6 |
| `std_street` | 13 | 6 | 1/8 |
| `std_bridge_street` | 15 | 6 | 1/8 |
| `std_fixture_street` | 15 | 6 | 1/8 |
| `std_fixture_bridge_street` | 17 | 6 | 1/8 |
| `std_avenue` | 21 | 12 | 1/10 |
| `std_freeway` | 13 | 48 | 1/16 |
| `std_ramp` | 7 | 16 | 2/25 |
| `towpath` | 5 | 0 | 1/6 |
| `parade` | 15 | 6 | 1/8 |
| `skywalk` | 5 | 0 | 1/6 |
| `broad_bend` | 19 | 6 | 1/8 |

```ae
road_type std_path {
  max_grade = 1/3
  strips = [
    { name = path use = walk paint = surface }
  ]
}

road_type std_lane {
  min_radius = 4
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = lanes use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}

road_type std_street {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}

road_type std_bridge_street {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = edge_left use = edge width = 1 up = 1 paint = edge },
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = edge_right use = edge width = 1 up = 1 paint = edge }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}

road_type std_fixture_street {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = fixtures_left use = edge fixtures = yes width = 1 paint = edge },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = fixtures_right use = edge fixtures = yes width = 1 paint = edge },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}

road_type std_fixture_bridge_street {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = edge_left use = edge width = 1 up = 1 paint = edge },
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = fixtures_left use = edge fixtures = yes width = 1 paint = edge },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = fixtures_right use = edge fixtures = yes width = 1 paint = edge },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = edge_right use = edge width = 1 up = 1 paint = edge }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}

road_type std_avenue {
  rank = 3
  min_radius = 12
  max_grade = 1/10
  strips = [
    { name = walk_left use = walk width = 2 up = 1/2 paint = sidewalk },
    { name = west use = drive width = 7 paint = asphalt },
    { name = median use = edge width = 3 up = 1 paint = planter },
    { name = east use = drive paint = asphalt },
    { name = walk_right use = walk width = 2 up = 1/2 paint = sidewalk }
  ]
}

road_type std_freeway {
  rank = 4
  merge_only = yes
  min_radius = 48
  max_grade = 1/16
  strips = [
    { name = shoulder_left use = edge width = 1 paint = edge },
    { name = lanes use = drive paint = asphalt },
    { name = shoulder_right use = edge width = 1 paint = edge }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 4 off = 6 }
  ]
}

road_type std_ramp {
  rank = 3
  standing_rail_limit = 14
  min_radius = 16
  max_grade = 2/25
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = lanes use = drive paint = asphalt },
    { name = right use = edge width = 1 paint = edge }
  ]
}

road_type towpath {
  strips = [
    { name = bank use = edge width = 1 paint = edge },
    { name = path use = walk paint = surface }
  ]
}

road_type parade {
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = left use = walk width = 6 paint = surface },
    { name = garden use = edge width = 3 up = 1 paint = planter },
    { name = right use = walk paint = surface }
  ]
}

road_type skywalk {
  railing = glass_rail
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = path use = walk paint = glass_floor },
    { name = right use = edge width = 1 paint = edge }
  ]
}

road_type broad_bend {
  rank = 2
  min_radius = 6
  max_grade = 1/8
  strips = [
    { name = edge_left use = edge width = 2 up = 1 paint = edge },
    { name = walk_left use = walk width = 3 up = 1/2 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 3 up = 1/2 paint = sidewalk },
    { name = edge_right use = edge width = 2 up = 1 paint = edge }
  ]
  lines = [
    { on_strip = lanes at = 1/2 paint = line on = 3 off = 3 }
  ]
}
```

Run the towpath with the canal on its left. The parade leaves 6 blocks on each side
of its planted middle. The skywalk has a 3-block walk between its edges. Give its
road a kit with `glass_floor`, `glass_rail`, `edge` and `step`, and a carrier for
the hanging stretch between buildings.

### Room for two walkers on a bend

Copy `broad_bend` into your assembly and set the road width to 19. From either
outside edge toward the center, allow two edge blocks, three sidewalk blocks
and one curb block. The seven blocks left in the middle carry the same drive
and center line as `std_bridge_street`. Make room for the extra two blocks on
each side along the entire road and check the carrier and ground under them.

```ae
road lane {
  type = broad_bend
  width = 19
  line = [[12, 75, 24], [56, 75, 24], [56, 75, 76]]
  radius = [16]
}
```

On this guarded corner the 15-block street has just one clear route on each
side. The wider design leaves two routes on each side that share no blocks.
Each step crosses a shared face and changes height by at most half a block.
The wider design still warns on both walks because it requests three clear
blocks and the bend narrows to two. Check the report for your own line and
grade, especially near other roads or openings in the railings.

## Junction

A junction gives a meeting its own design. Roads join without one. Add one for rounded
corners, markings, parts or a ring. A single road gives a midblock crossing. This one
uses the lane and crossing types in the examples below.

```ae
road mill_lane {
  line = [[0, -61, 7], [15, -61, 7]]
  width = 7
  type = std_lane
}

junction mill_crossing {
  roads = [mill_lane]
  at = [7, -61, 7]
  type = std_crosswalk
}
```

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `roads` | Roads | Meeting | Elements | - | Required | One or more distinct active roads. Name each road once, even when it runs through the meeting. |
| `at` | Meeting point | Meeting | Integers | Blocks | Required | Exactly three coordinates in x, y, z order, inside the assembly. Each of x and z is between -33,554,432 and 33,554,432 inclusive. The y coordinate gives the common deck height. |
| `type` | Junction type | Surface | Element | - | Required | One `junction_type`. |
| `kit` | Kit | Surface | Kit file | - | `"roadways:kits/plain.aekit"` | One `.aekit` with the junction's roles and parts. |
| `remove` | Take out | Build | Choice | - | `no` | `yes` withdraws the junction from the meeting. |
| `solved` | Junction solution | Solution | Solved data file | - | Absent | The junction's cells and ground record binding. |
| `formation` | Formation | Solution | Solved data file | - | Absent | Earthworks formation for the standing deck. |

The Engine takes `at` as a list of integers. Write one triple such as `[7, -61, 7]`.
The solver checks the count, coordinates and height before choosing a meeting.
The junction declares digest reads through each entry in `roads` and through `type`.
Roads find junctions through peers. The junction resolves its own roles and parts
against its kit. Where an arm continues a road strip, use the role from that road's
type in the junction kit. Check all these roles and parts, including unused ones.
A missing entry stops the solve and names the entry and kit. Record the type and
kit bytes, including the default kit, as solve inputs.

Both solution members are implicit. Leave them out of the design. Keep
`data/solved/mill_crossing.solved` and `data/solved/mill_crossing.formation` together.
The solution binds the formation. An earthwork can list the junction in `fits`
beside its roads. A junction stands on the ground at one deck height. Check
`max_fill`, `max_cut` and `clear_over_road` as for roads. A bridge or tunnel cannot
carry it in this version.

## Junction type

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `corner` | Curb radius | Corners | Integer | Blocks | 0 | 0 to 33,554,432. Radius of the curb between neighboring arms. Zero keeps the corner sharp. |
| `marks` | Marks | Arms | Records | - | Empty | Paint in list order. A midblock crossing shares one transverse mark between its approaches. |
| `parts` | Parts | Arms | Records | - | Empty | Stand kit parts on each arm in list order. |
| `ring` | Ring | Center | Records | - | Empty | Zero or one ring around an island. |
| `island` | Island | Center | Records | - | Empty | Strips from the edge of the island inward. Required with a ring. |

For a roundabout, give one ring and at least one island strip. Use more than one
road, with drive strips on every approach. Leave both lists empty for ordinary
meetings, including midblock crossings.

The Engine checks record shapes and choices. The solver checks counts, ranges,
dependencies and fit. All distances and widths fit the assembly. Check sums and products
before converting them to coordinates or allocating cells. A type names kit roles
and kit parts. A part carries blocks and their properties. A sign has no text
because parts have no block entity data.

### Marks

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `name` | Mark name | Marks | Name | - | Required | Unique within the type. |
| `back` | Setback | Marks | Integer | Stations | Required | At least 1. First station back from the meeting edge. For a shared mark, reserve this distance on both approaches. |
| `deep` | Depth | Marks | Integer | Stations | Required | At least 1. Length along the road, centered for a shared mark. |
| `lanes` | Lanes | Marks | Choice | - | `all` | `all` crosses the full roadway. `entering` covers only arriving lanes. |
| `on` | Painted width | Marks | Integer | Blocks | 1 | At least 1. Consecutive painted columns across the selected lanes. |
| `off` | Gap width | Marks | Integer | Blocks | 0 | At least 0. Gap between painted runs. Zero gives a solid line. |
| `paint` | Mark role | Marks | Name | - | Required | One kit role for the visible top. |
| `up` | Raise | Marks | Number | Blocks | 0 | From 0 to 1. Raise the entire marked crossing, including gaps. A rise requires `lanes = all`. |

### Parts

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `part` | Kit part | Parts | Name | - | Required | One part in the junction's kit. |
| `back` | Setback | Parts | Integer | Stations | Required | At least 1. Station back from the meeting edge. |
| `side` | Side | Parts | Choice | - | `near` | `near` stands on the arriving traffic side, `far` on the other side and `both` on each. |

### Ring

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `shape` | Shape | Ring | Choice | - | `round` | `round` for a circle or `square` for a square aligned to x and z. |
| `radius` | Island radius | Ring | Integer | Blocks | Required | At least 1. Distance from the center to the last island column. |
| `lanes` | Lanes | Ring | Integer | Lanes | 1 | At least 1. Number of circulating lanes. |
| `width` | Lane width | Ring | Integer | Blocks | Required | At least 1. Width of each circulating lane. |
| `walk` | Sidewalk width | Ring | Integer | Blocks | 0 | At least 0. Width beyond the outer curb. |
| `splitter` | Splitter width | Ring | Integer | Blocks | 0 | At least 0. Width of the island dividing entering and leaving lanes at each mouth. |
| `paint` | Lane role | Ring | Name | - | Required | Kit role for the circulating lanes. |
| `curb` | Curb role | Ring | Name | - | Required | Kit role for the inner and outer curbs and splitters. |
| `sidewalk` | Sidewalk role | Ring | Name | - | Absent | Kit role for the outer walk. Required exactly when `walk` is positive. |
| `up` | Raise | Ring | Number | Blocks | 1 | Extra height of the outer sidewalk above the deck. |

Measure from the center to each column center in plan. Use Euclidean distance for
`round` and the larger absolute coordinate difference for `square`. Include the
outer boundary of each band. For each positive radius of a circle, omit the single
column at the end of each axis. The next row has at least three columns for a
radius of two or more. A radius of one leaves the center. Apply the same rule to
each island strip, curb, lane and walk, keeping the widths along each axis. The
core still uses its full radius for the approaches. The island ends at `radius`.
From there add one block
of inner curb, `lanes * width` blocks of roadway, one block of outer curb and
`walk` blocks of sidewalk. A right-hand assembly circulates counterclockwise looking
down with north at the top. A left-hand assembly circulates clockwise.
The roadway and both curbs are flush with the deck. The outer sidewalk rises
by `up`. The standard roundabout uses a half block on that walk and the
island's sidewalk. Splitters rise one block. A square
uses the larger absolute displacement for the core as well as the bands.

Open the outer curb and walk at each mouth across its arriving and leaving lanes.
Center a splitter on the road's zero offset, with an even width taking the extra
column on the arriving side. It runs from the outer curb to the outside edge of
the sidewalk, including both. Leave a lane on each side. The inner curb and the
ring itself stay continuous. If mouths cannot fit separately or the ring fails
to connect the lanes, stop and report the least radius that fits the roads with
the other settings fixed. Try successive larger radii through the first
fit. A later radius can change the stations at a mouth. Check the crossing
bands and each part's support at its written setback before recommending a
radius. The kit determines whether the model fits above that support. If no
radius fits, name the obstruction.

### Island strips

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `width` | Strip width | Island strips | Integer | Blocks | Remainder | At least 1 on every strip before the last. Omit on the last. |
| `paint` | Surface role | Island strips | Name | - | Required | Kit role for this strip. |
| `up` | Raise | Island strips | Number | Blocks | 0 | At least 0. Extra height of this role above the deck. |
| `part` | Center part | Island strips | Name | - | Absent | Optional kit part on the innermost strip only. |

Each fixed width subtracts from the previous outer radius. The outer strip takes
columns farther than the new radius through the previous radius inclusive. Leave
at least the center column for the last strip. For a round island, leave at least
one block of radius after the fixed widths. A radius of one and a radius of zero
both cover only the center. If a fixed strip would vanish, report the least fitting
radius as for a blocked mouth. Fill each column with the strip's
role from deck height through `up` blocks above it. Place the part with its origin at
the center, one block above the top, in the kit's unturned orientation. Require
the entire part to fit on that strip. An island requires a ring and a ring needs
at least one island strip.

## Junction type examples

The first four are the library's starting designs. The square has a fountain on a
raised center and a walk around it. The last design raises a pedestrian crossing
to sidewalk height. Use a kit with the named roles and parts. For the square,
supply a local kit with a `fountain` part. The examples use no special type names
to select behavior.

```ae
junction_type std_crossing {
  corner = 4
  marks = [
    { name = crosswalk back = 1 deep = 3 on = 1 off = 1 paint = line }
  ]
}

junction_type std_signals {
  corner = 4
  marks = [
    { name = crosswalk back = 1 deep = 3 on = 1 off = 1 paint = line },
    { name = stop back = 5 deep = 1 lanes = entering paint = line }
  ]
  parts = [
    { part = signal back = 5 side = near }
  ]
}

junction_type std_roundabout {
  corner = 3
  ring = [
    { radius = 8 lanes = 1 width = 5 walk = 2 splitter = 1 paint = asphalt curb = curb sidewalk = sidewalk up = 1/2 }
  ]
  island = [
    { width = 2 paint = sidewalk up = 1/2 },
    { paint = planter up = 1 }
  ]
  marks = [
    { name = crossing back = 1 deep = 3 on = 1 off = 1 paint = line }
  ]
  parts = [
    { part = sign_post back = 5 side = near }
  ]
}

junction_type std_crosswalk {
  marks = [
    { name = crossing back = 1 deep = 3 on = 1 off = 1 paint = line }
  ]
}

junction_type fountain_square {
  corner = 3
  ring = [
    { shape = square radius = 16 width = 7 walk = 2 paint = asphalt curb = curb sidewalk = sidewalk }
  ]
  island = [
    { width = 4 paint = sidewalk up = 1 },
    { paint = surface up = 1 part = fountain }
  ]
}

junction_type raised_crossing {
  corner = 2
  marks = [
    { name = crossing back = 2 deep = 3 on = 2 off = 1 paint = line up = 1 }
  ]
}
```

For the square, run five 13-block streets from the center out to the five endpoints
shown here. Each street gives one arm. The square's island spans 33 columns along
each axis. Its outer four columns on each side are a walk. A fountain up to 25
blocks wide fits the center if its offsets stay within 12 blocks of the origin.

```ae
road north_street {
  line = [[100, 64, 100], [100, 64, 20]]
  width = 13
  type = std_street
}

road east_street {
  line = [[100, 64, 100], [180, 64, 100]]
  width = 13
  type = std_street
}

road southeast_street {
  line = [[100, 64, 100], [150, 64, 170]]
  width = 13
  type = std_street
}

road southwest_street {
  line = [[100, 64, 100], [50, 64, 170]]
  width = 13
  type = std_street
}

road west_street {
  line = [[100, 64, 100], [20, 64, 100]]
  width = 13
  type = std_street
}

junction plaza {
  roads = [north_street, east_street, southeast_street, southwest_street, west_street]
  at = [100, 64, 100]
  type = fountain_square
  kit = "kits/plaza.aekit"
}
```

For a raised crossing, give a level stretch of `std_street` a junction with one road
and `type = raised_crossing`. Both approaches share one three-station crossing with
one extra block under the paint and a step on each low side.

## Finding the outline

All roads and junctions use the same calculation. Start with the written lines,
radii, widths, types and removal states. Resolve the road bands, tapers, strips,
heights and nearest stations by the road rules above. Work in plan with column
centers at integer coordinates. Use squared distances for comparisons and include
equality at an outer boundary. Use exact comparisons, including for ties. No kit,
saved file, terrain, solve order or order of `roads` enters the outline.

Each road's travel surface consists of its `drive` strips, or its `walk` strips
when it has no drive. A road with neither cannot supply an arm. On each side,
the exterior begins beyond the outermost travel strip. The envelope spans the
full interval between those two outside edges, including any internal strips.
Use the resolved strips at each station, including any taper.

### Find the meeting

1. For one road, take the station nearest `at` in plan. Break ties by earlier station.
   It must be an interior station. This is the center. For several roads, collect
   the columns at the written height where two named decks share a column or share
   a side. Include both sides of a side contact. Group the collected columns by
   side connectivity. Keep only groups touched by every named road. Use the
   column nearest `at` in these groups, breaking ties by smaller z then smaller x.
   Its group is the meeting and this column is the center.
2. Require a center at the written height, within half the widest named road's
   width of `at` in plan. Stop with `at` if there is no such center. A missing,
   removed or wrong-kind road stops with its name. For each road, anchor its
   interval at the station nearest the center, breaking ties by earlier station.
   Include the nearest stations of all its columns in the meeting. For one
   road the meeting consists of the center alone.
3. Start the core radius at the largest of the following, rounded up to a whole
   block. Use half the widest road's width rounded down, the distance from the
   center to the farthest meeting column or included station, and `corner` plus
   the greatest width of the strips outside the travel envelope on either side
   of any named road. For a ring include its full outer radius. Use a circle
   around the center, or the square for a square ring.

### Find the arms and their edges

For each road, take the contiguous interval of stations inside the core that
contains its anchor. The interval must contain all its included stations.
Every continuation of this interval is an arm. A road ending in the core gives
one arm, a through road gives two. An end with no continuation gives no arm
on that side. Each named road must have an arm. On a single road require two
and use the midblock rule below. A ring requires more than one road.
Stop if the same road returns into the core on a separate interval.

The last station inside on each arm is its edge. Count outwards along the walk
from there. The first station outside is 1. This works on a bend and when the
walk alternates x and z. Order arms clockwise from north by the vector from
the center to that first outside station. Compare quadrants and cross products,
then road name and station number for ties. Use the actual station bands for
the mouths. Never snap an arm to a compass direction.

The core owns the full deck columns assigned to the included intervals, even
where the outer strip extends past the circle. A ring also owns every column
inside its outer boundary. The junction extends along each arm for the greatest
of `back + deep - 1` for its arm marks and `back` for its parts, or zero for empty
lists. Skip `entering` marks on walk-only arms when counting this distance.
Include every strip of every station through that distance. For a raised arm
mark include the two adjacent low stations for steps, extending the arm by
one more station if necessary. Count these extensions from the same edge.
The edge stays fixed when the extensions are added.

### One crossing on one road

On a single road each `lanes = all` mark is shared. For a center station s and
depth d, start at s minus the integer part of (d minus 1) divided by 2. Take d
consecutive stations in written line order. An even depth takes its extra station
after s. Apply the pattern once, counting from the first offset in written strip
order. At a bend use the same station numbers and walked offsets as on a straight.

For each shared mark reserve `back` stations on each approach beyond the nearest
end of its band. Include the entire band and both reserves in the core, enlarging
the radius until the interval covers them. The first reserved station is the low
step for a raised band. A shared mark needs no further extension. The two edges
of the resulting core still start the independent counts for `entering` marks and
parts. Require enough road on both sides for the core, steps and extensions.

On `mill_lane`, the selected station is 7. With `std_crosswalk`, the crossing
spans x = 6, 7, 8 at y = -61. Its five lane offsets give paint at z = 5, 7, 9
on each of those three stations. The one-station reserves are x = 5 and 9.
There is no second band on either approach.

For `raised_crossing` on a straight 13-wide `std_street` from [0, 64, 7] to
[15, 64, 7] at [7, 64, 7], the band again spans x = 6, 7, 8. Its two-station
reserves are x = 4, 5 and x = 9, 10. The lanes at z = 4 through 10 rise to
y = 65, with paint at z = 4, 5, 7, 8, 10. Put the low-side steps at x = 5
and 9. The crossing meets the sidewalks at y = 65.

### Round the corners

Use every column of the travel envelope as a closed unit square. Take their
union for the rounding boundary. For a ring add its lane band, stopping the
arms at the inner curb. Preserve the inner curb and island. Require drive
strips on every ring approach. A single road keeps its own edges.

Use the ordinary join rule where decks overlap. The envelope is a boundary
for rounding only. Inside it retain the resulting strips, including medians
and their raised layers, except where an all-lane crossing opens them.

Assign a gap by the direction from the center to the point in question. Use the
two consecutive arm vectors on either side of that direction in clockwise order.
An exact tie with an arm vector belongs to the gap immediately clockwise of it.
Consider only the exterior space between those two arms, including the pair
across north. For a positive `corner`, roll a disk of that radius through the
gap with its interior clear of the envelope. Keep every point the disk's
interior can cover. Add a column to the travel surface if its center is outside
the envelope in that gap and no disk center at least `corner` from the envelope
lies strictly less than `corner` from the column center. This gives the tangent
arc between straight edges and works with unequal widths and bends. Zero adds
no columns.

Continue the exterior strips around the new boundary. In each gap use the
nearer bordering arm, measured to its travel envelope squares. Break equal
distances by the ordinary road rank and name, then arm order. Give an added
travel column the use, paint and rise of that arm's outermost travel strip
on the side facing the gap.
Read the strips from the outside of that travel strip toward the verge.
Give them successive bands of their resolved widths, measured outward from
the rounded roadway, with the outer boundary included. Use the ring's curb
and sidewalk at the outer ring boundary. Include the added roadway and its
exterior columns in the outline. Leave other ground alone.

For example, run a 21-wide `std_avenue` east along z = 100 through a 13-wide
`std_street` at x = 100 with `corner = 4`. The avenue's travel envelope spans z = 92 through
108. Its two seven-column carriageways flank the median at z = 99, 100, 101.
A disk of radius 4 cannot fit between those carriageways. The three median
columns are inside the envelope, so rounding leaves their raised planter
intact on the approaches, for example at x = 110. At x = 100 the crossing
street's drive strip wins the ordinary join and opens the median there.

Use the smallest core radius at which the joins, rounded corners and their
outer strips finish inside the core and the arm extensions fit separately.
To test this, look at the columns where two arms share a deck, or where rounding
changes the travel surface or its outer strips. Include the entire side-connected
change touching the meeting. Every such column must be in the core, and every
named road column it touches must belong to the included intervals. Outside
the core the extensions must have disjoint columns and a full travel connection
to their original roads. Require side-connected travel columns from each arm
through the meeting to every other arm, using walks for a walk-only approach.
If a change reaches an edge or extensions overlap, increase the radius by one
and repeat. Stop if the assembly or an arm ends before
a fit. For a ring, separate the mouths at the ring itself by increasing
`radius` in the design if necessary. A larger core alone cannot fix a narrow ring.

### Place marks and parts

Look along each arm toward the center. For `drive_on = right`, the right side
is near and carries arriving traffic. For `left`, use the left. Reverse the
strip order and offset signs when looking against the written line. Count only
drive columns in this order. The half on the near side enters, the other half
leaves. Skip an unpaired middle column for `entering`. A single drive column
serves both directions.

Lay the road and corner surfaces first. Apply marks in list order. For an arm
mark, start at station `back` and end at `back + deep - 1`. Count selected
drive offsets from the near side, starting at zero. Paint when the remainder
after division by `on + off` is less than `on`. Repeat the same pattern at
every station. Later paint wins. An all-lane mark opens the curb and median
between the walks across its full depth. Bring the walks down to the marked
height there. Raise the whole crossing including the gaps to the nearest
height of its mark role. A gap or opened sidewalk needs a matching top in
its own paint. A half-height crossing needs no step against a level lane.
Where an opened walk meets a full-height sidewalk, the low side gets a
step. A full-height crossing uses the road's step role at each low side. A stop line on entering lanes
leaves the walks and median intact. For a raised arm mark, count the low
stations immediately before and after its band, including the edge at 0 if
the band starts at 1.

Check the cells each mark would paint on its own band. Each bar must stay in
one piece within each uninterrupted span of travel strips. A median separates
the spans while the paint pattern continues counting across it. A gap must
keep adjacent bars apart. For a repeating pattern the
bars must run parallel, with the specified depth and painted width, including
any shorter final repeat across the lanes. A bend can keep these shapes even
when the road changes direction. A slant can also break them on a straight road.

If a mark fails, the solve stops before offering paint. The review names the
mark, road and first station of the band. It gives the nearest usable meeting
point on that road, or says when none fits. Distance is measured from the
requested `at` in blocks, with ties going to the earlier written station.
The solver tries the complete junction at each candidate, including its
approaches, other marks, parts, nearby roads and standing ground. Set `at` to the suggested
point and solve again.

On a slant, follow shared faces across the whole marked band. Each sidewalk
must connect to the drive surface through the opening. If an arm misses a
walk, try a larger core. A shared band stays centered and stops if it misses
a walk. Change its depth or position to reach the other side.

Check the space above every opened walk and curb, including any block a
keeper would restore. Leave at least one air block there, or the full
`clear_over_road` height if greater.
The finished top of each opening must bear traffic, including any step.
Stand posts outside the opening. A part above a crossing must leave this
clearance over the walks and curbs as well as the lanes.

Where a later mark changes the rise, take the steps from the finished
travel heights. A flat mark covering an earlier raised band removes the
two steps. A flat mark between raised stations adds a low step there.
At the end of an arm, check the first adjoining road columns outside the
junction. Keep the low-side step above the paint when the road rises there.

On a walk-only arm skip `entering` marks. Apply an `all` mark across walk
offsets in the same order and pattern, keeping the surface a walk. Preserve
the edges and use the same rise and low-side steps for a raised mark. On a
three-wide `std_path` the offsets -1, 0, 1 are all walk. With `on = 1` and
`off = 1` the two outside offsets get paint and the middle stays walk.

Place parts after the marks, in arm order and then list order, near before far.
Use the first walk or edge column outward from the outermost lane on that side
at the given station. On a walk-only arm use the first exterior edge beyond
the walk on that side. If there is no such edge, stop with the part and arm.
An unbordered `std_path` has no place to stand a part outside its walk.
If several columns have the same offset, take the one nearest the station,
then smaller z and x. Put the origin one block above the
finished surface. Turn the kit's forward direction to face the arriving driver,
using the nearest cardinal direction to the outward vector from the preceding
station to this station. Check all occupied cells against the assembly, other
parts and the lanes. Stop if a part cannot stand there, crosses the outline or
enters lane clearance. A kit can change the fit, never the outline.

In a kit part, x points forward, y points up and z points right. The unturned
part faces east. Turn its cells and their directional properties together.
Write directional properties explicitly when a turn would change a default.
The origin needs a block at offset zero and a bearing surface below it. Every
other occupied cell must connect to the origin by shared faces. An overhang
must leave at least `clear_over_road` air blocks above travel, with a minimum
of one even when the setting is zero. Reserve the space through the highest
occupied block and leave the gaps empty. Do not use blocks with block entity
data.

### Ownership and removal

An active junction takes precedence over the ordinary road join rule throughout
its outline. Its named roads leave those columns to it, including markings,
raised layers and slots. All named decks must be level with `at` there. Stop
if an unnamed road meets the outline at joining height and give its name.
Respect the ordinary clearance rule for other heights. Two active junctions
at joining height whose outlines overlap or touch along a side or corner stop
with both names. Move them apart or design one meeting. The rule applies across
files and within one file.

For a cell already built by a road, that road keeps its original ground record
while the junction supplies the new target. The junction records new cells,
such as an added corner. Only the keeper claims the original in its formation.
Apply the handover and restoration rules in [Saved roads and ground](formats.md)
to every occupied layer. The junction records each new part cell separately,
including a head over a lane. Its formation clears through the highest occupied
layer in each column. The road leaves the same columns free regardless of the
kit or the order of solving.

To take out a built junction, keep it in the design with `remove = yes`. Its
outline disappears from the meeting calculation. The roads take back the plain
meeting and any ground records they now need. Restore cells left uncovered.
Solve, review and apply, then recapture and solve again. Verify the handover
and restorations. Only then delete the element and archive both solution files
outside `data/solved/`. The same `AE5009` check applies to missing junctions.
Keep the shared store. A rename uses the same exchange with a new element.

## Interchange

An interchange supplies one line per turn. Each ramp is an ordinary road. The
interchange owns no blocks. This small assembly shows the references at a crossing.
For a build, extend the approaches and leave room for the curves and climbs.

```ae
road route_3 {
  line = [[0, -53, 7], [15, -53, 7]]
  width = 13
  type = std_street
}

road mill_road {
  line = [[7, -61, 0], [7, -61, 15]]
  width = 7
  type = std_lane
}

interchange valley {
  roads = [route_3, mill_road]
  at = [7, -61, 7]
  type = std_diamond
  ramp = std_ramp
}
```

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `roads` | Roads | Crossing | Elements | - | Required | Two to four distinct active roads in the order below. |
| `at` | Crossing point | Crossing | Integers | Blocks | Required | Exactly three coordinates in x, y, z order in the assembly. |
| `type` | Interchange type | Crossing | Element | - | Required | One `interchange_type` with the turns to plan. |
| `ramp` | Ramp type | Ramps | Element | - | Required | One `road_type` for the proposed ramps and their design limits. |
| `width` | Ramp width | Ramps | Integer | Blocks | 7 | Positive odd deck width within the assembly span. Its strips must fit, and a bridge can carry at most 33 blocks. |
| `loop_radius` | Loop radius | Ramps | Integer | Blocks | Automatic | 1 to 33,554,432. Radius of the central bends of each loop unless the turn sets its own. |
| `requests` | Ramp requests | Ramps | Records | - | Empty | One-time requests for named roads, at most one per active turn. |
| `solved` | Plan | Solution | Solved data file | - | Absent | The implicit [AERP plan](formats.md#road-plans-aerp-1) with the lines and proposal history. |

### Main roads and directions

Write the first and second roads in `roads`. A two-way road supplies both
directions. Its forward traffic follows its written line, and backward traffic
runs from the last corner to the first. When a freeway has separate carriageways,
write the forward road in its main position and the reverse road after the two
main roads. Both carriageways run in their own written direction.

| Roads | First forward | First backward | Second forward | Second backward |
| --- | --- | --- | --- | --- |
| `[highway, avenue]` | highway | highway reversed | avenue | avenue reversed |
| `[east, avenue, west]` | east | west | avenue | avenue reversed |
| `[east, south, west, north]` | east | west | south | north |

For three entries the first road is the divided one. Put the divided road first
when only one is divided. Match each reverse carriageway to its forward partner
at the crossing. A road that ends there can supply the stem of a trumpet. Each
turn needs room on the chosen approaches, including at a slant or on a curve.
Use `at` to select the crossing in plan and give the lower deck's height there.
Stop on an ambiguous crossing, a missing approach, an invalid pair, a removed
road or a reference that leads back to this plan. A ramp cannot be its own input.

The interchange declares digest reads through every entry in `roads`, through
`type` and through `ramp`. Read these elements by name. The main roads supply
their written lines, radii and widths. The ramp type supplies the limits. The
interchange never asks for road peers. A solve that asks for road peers cannot
also propose a road. A follower reads the plan through `follows` in the other
direction, so it cannot be an interchange dependency.

### Interchange type

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `moves` | Turns | Turns | Records | - | Required | 1 to 8 distinct directed turns. Each of the four approaches can join either direction of the other road. |

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `name` | Turn name | Turns | Name | - | Required | Unique within this type. The line key and the road's `move`. |
| `from` | From road | Turns | Choice | - | Required | `first` or `second`, the road the ramp leaves. |
| `depart` | Departure | Turns | Choice | - | Required | `forward` or `backward` on the source road. |
| `to` | To road | Turns | Choice | - | Required | The other road, `first` or `second`. |
| `arrive` | Arrival | Turns | Choice | - | Required | `forward` or `backward` on the destination road, or `near` for a near-side turn. |
| `form` | Form | Turns | Choice | - | Required | `direct` for a connection, `loop` for a single loop, `over` for a flyover. |
| `loop_radius` | Loop radius | Turns | Integer | Blocks | From the interchange | 1 to 33,554,432. Only for `form = loop`. Overrides the interchange's radius for this turn. |
| `meeting` | Meeting | Turns | Choice | - | `auto` | `junction` gives a direct turn a separate arm on the second road. |
| `level` | Level | Turns | Integer | - | Required | Any signed 64-bit integer. Higher levels pass over lower ones where ramps cross. |

A turn runs from its departure to its arrival. Use the assembly's `drive_on` to
choose the side of each approach in the direction of travel. For directed rows the line order,
road slots and direction fields determine travel. Names such as `east` and
`first_right` are labels. A builder can change a turn name without changing
its geometry. The new name changes which line a road follows.

In version 2 of the interchange type examples, set `arrive = near` on a
direct turn to choose the arrival by traffic side. Use two undivided roads.
The source's local direction at the crossing points toward increasing x,
or increasing z when x is constant. For a near turn, `depart = forward`
means traffic traveling in that direction, and `backward` means the other
direction. The destination follows the right turn for `drive_on = right`
and the left turn for `drive_on = left`. Reversing a written line leaves
these physical connections in place. For divided roads, loops and flyovers,
use directed rows. Check for duplicate connections after resolving directions.

If a directed fit fails, the solver can check a two-way road in reverse.
It suggests a change only when the entire pattern fits the reversed deck,
including the radii, grade, strips, bounds and clearance. The message names
the affected turns and the changed travel direction. Review the other uses
of the road before making the edit yourself.

Set `meeting = junction` on a direct turn to approach the second road
across its width, with a separate arm for a junction. With `auto`, a
turn across traffic uses that arm and other direct turns merge along
the road. A loop or flyover uses `auto`. A loop takes
the long way around one quadrant. An over turn carries traffic across the
interchange on a flyover. Where two ramps cross without joining, give the upper
one a higher level and leave the required clear height. At equal levels, keep
them apart. Levels order crossings. Each ramp still meets the height of its
parent until their decks part. Check the full widths, all corners, the type's
`min_radius` and `max_grade` and `clear_over_road`. Stop with the turn and the
missing room if a curve, climb, clearance or merge cannot fit. A road cannot
pass over itself. A second revolution cannot solve a shortfall in length.
Reject duplicate directed turns and a turn from a road back to itself.

Set `loop_radius = 64` on an interchange to ask for a 64-block radius on
the central bends of every loop. A row with `form = loop` in the type's
`moves` can set its own `loop_radius` instead. Leave both settings out
to let the solver choose. The ramp's minimum radius and width still apply.
The entry and exit bends follow the ramp type.

The review gives each loop's actual radius as well as the tightest bend
on the line. If the requested size cannot fit, the review names the
obstruction. It suggests another radius only after checking the whole
layout with that change. The search tests a limited set of sizes, so
there may be another size that works even if no suggestion appears.

If a direct turn uses a junction on a second road with `merge_only = yes`,
the interchange summary names the move and the road. This includes both
`meeting = junction` and automatic turns across traffic. For a divided road,
the warning follows the carriageway that meets the ramp. The plan still
offers the fitted junction. Merges, loops and flyovers give no warning.

## Interchange type examples

Here the first road runs east and the second runs south, with traffic on the
right. The diamond uses four ramps. Each ends at a meeting on the crossroad
where traffic can turn either way. The half diamond serves eastbound traffic
in this example and keeps its directed rows. The partial clover also keeps
its directed rows so that its loops and their companion ramps keep the
specified connections.
For the trumpet the second road comes from the north and ends at the first.
The partial clover adds two loops. The full clover uses four. The stack
separates crossing flyovers by level. In the turbine the four flyovers sweep
past one another at the same level. The first seven definitions are in
[interchanges.ae](../library/interchanges.ae). Use the shipped name in
`type` or give your own pattern a fresh name. The [geometry examples](interchange-geometry.md)
show how much room the fitted ramps use.

```ae
interchange_type std_diamond {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = near form = direct meeting = junction level = 0 },
    { name = first_left from = second depart = backward to = first arrive = near form = direct meeting = junction level = 0 },
    { name = second_right from = first depart = backward to = second arrive = near form = direct meeting = junction level = 0 },
    { name = second_left from = second depart = forward to = first arrive = near form = direct meeting = junction level = 0 }
  ]
}

interchange_type std_half_diamond {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct meeting = junction level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct meeting = junction level = 0 }
  ]
}

interchange_type std_trumpet {
  moves = [
    { name = east_north from = first depart = forward to = second arrive = backward form = loop level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct level = 0 },
    { name = south_east from = second depart = forward to = first arrive = forward form = over level = 1 }
  ]
}

interchange_type std_partial_clover {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct meeting = junction level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct meeting = junction level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct meeting = junction level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct meeting = junction level = 0 },
    { name = east_north from = first depart = forward to = second arrive = backward form = loop level = 0 },
    { name = west_south from = first depart = backward to = second arrive = forward form = loop level = 0 }
  ]
}

interchange_type std_clover {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct level = 0 },
    { name = east_north from = first depart = forward to = second arrive = backward form = loop level = 0 },
    { name = west_south from = first depart = backward to = second arrive = forward form = loop level = 0 },
    { name = south_east from = second depart = forward to = first arrive = forward form = loop level = 0 },
    { name = north_west from = second depart = backward to = first arrive = backward form = loop level = 0 }
  ]
}

interchange_type std_stack {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct level = 0 },
    { name = east_north from = first depart = forward to = second arrive = backward form = over level = 1 },
    { name = west_south from = first depart = backward to = second arrive = forward form = over level = 1 },
    { name = south_east from = second depart = forward to = first arrive = forward form = over level = 2 },
    { name = north_west from = second depart = backward to = first arrive = backward form = over level = 2 }
  ]
}

interchange_type std_turbine {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct level = 0 },
    { name = east_north from = first depart = forward to = second arrive = backward form = over level = 1 },
    { name = west_south from = first depart = backward to = second arrive = forward form = over level = 1 },
    { name = south_east from = second depart = forward to = first arrive = forward form = over level = 1 },
    { name = north_west from = second depart = backward to = first arrive = backward form = over level = 1 }
  ]
}

interchange_type one_exit {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 }
  ]
}

interchange_type five_turns {
  moves = [
    { name = first_right from = first depart = forward to = second arrive = forward form = direct level = 0 },
    { name = first_left from = second depart = backward to = first arrive = forward form = direct level = 0 },
    { name = second_right from = first depart = backward to = second arrive = backward form = direct level = 0 },
    { name = second_left from = second depart = forward to = first arrive = backward form = direct level = 0 },
    { name = east_north from = first depart = forward to = second arrive = backward form = over level = 1 }
  ]
}
```

### A partial interchange with three turns

For a town south of the freeway, let drivers leave the eastbound freeway
for the town and enter the freeway from the town in either direction.
Write the freeway eastbound first and the avenue southbound second.
The westbound entrance crosses the avenue at an ordinary meeting.
Leave out a westbound exit and any turns from the north.

```ae
interchange_type town_access {
  moves = [
    { name = into_town from = first depart = forward to = second arrive = forward form = direct meeting = junction level = 0 },
    { name = toward_east from = second depart = backward to = first arrive = forward form = direct meeting = junction level = 0 },
    { name = toward_west from = second depart = backward to = first arrive = backward form = direct meeting = junction level = 0 }
  ]
}
```

In the interchange above, set `type = town_access`. Use a freeway and
an avenue with the room shown in the geometry examples. Solve
the main roads first, then the interchange. Check the three proposed lines
before accepting the roads. The turn names become the suffixes of the
three proposed road names.

### Ramp requests and names

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `move` | Turn | Ramps | Name | - | Required | One current turn name, unique in the requests. |
| `road` | Ramp name | Ramps | Name | - | Required | One unused road name, unique in the requests. |

The first solve proposes a road for each turn. Later solves propose only turns
absent from the accepted proposal history and explicit requests. The default
name is the interchange name, an underscore and the turn name. For example,
`valley` proposes `valley_first_right`. Use `requests` to choose another name
on the first solve or to ask for a deleted ramp again.

```ae
interchange valley {
  roads = [route_3, mill_road]
  at = [7, -61, 7]
  type = std_diamond
  ramp = std_ramp
  requests = [{ move = first_right road = valley_1_right }]
}
```

Names in requests are local words so a deleted road can stay absent. Keep the
plan file with the design. A request is consumed by the same reviewed change
that creates its road. After acceptance the design reads `requests = []`. A
refused or canceled solve leaves the request and the old history in place.

The history is keyed by turn name within the interchange. Reordering turns,
changing the ramp type, moving a main road or changing a ramp's style never
releases a turn for a second proposal. A ramp can use a different kit or a
compatible road type without changing its turn. Deleting a ramp leaves its turn
in the history. Removing `follows` detaches the ramp and leaves its corners, radii
and style as written. Its `move` is then inert and can also be removed.
The plan still supplies the line in case someone follows it again.

A smaller type drops the missing lines and keeps their history. A road still
following a dropped turn stops with the plan and turn names. Detach it or
take it out using the road removal procedure. Restoring that turn restores
the line without proposing another road. A new turn name gets a new proposal.
Keep the same name for a turn that should keep its follower.

When a named turn changes to `arrive = near`, first migrate the old
AERP 1 plan with the original main road names, digests and traffic side.
The fitted corners and radii must match the accepted line, and both mouths
must identify a unique traffic direction. A center lane cannot do so.
If the old connection cannot be confirmed, keep
the directed row or choose a new turn name. AERP 2 retains each near-side
declaration and both physical arms even when the turn is omitted. Changing
the declared departure or the physical connection requires a new turn
name. A directed row can reuse the name when it selects the same two
physical arms. Move the crossing after migration to refit the current decks.

To rename `valley_first_right` to `orchard_exit`, use the road handover above.
Keep `follows = valley` and `move = first_right` on the replacement. Retire the
old road and verify its removal before deleting it. The follower is identified
by those two members, even if the old name is later reused. The plan remembers
its proposal under the old name. It never proposes the old name again for that
turn merely because the road moved, was renamed, detached or deleted.

### Before accepting a proposal

Solve the main roads first. Then run `ae solve roads.valley --component roadways
--solver interchange` with the same registry and snapshot. Review the added roads
and the plan together. The interchange checks each current road's saved detail,
formation and host solution before laying its full written deck. It supplies no
cells. After acceptance, run `ae solve --assembly roads --stale` and review the roads. Repeat
until all are current. A new ramp can change the meetings on a main road and
make its plan stale again.

For a ramp that hangs over low ground, add a compatible `bridge_type` to the
proposed road after accepting the interchange. With `structures = auto`, the
ramp can propose a bridge over the hanging stations. Accept the road review
and run `ae solve --assembly roads --stale` again for the new bridge.

The Engine checks that each proposed name is unused across the assembly, including
library elements. For each addition it also checks that no road already has
both `follows = valley` and that turn's `move`. It requires exactly one new
road with that pair after the edits. These conditions apply to the captured
design and again at acceptance of the whole review. A refused offer leaves
the plan and requests in place.

If `valley_first_right` is already a service road, ask for `valley_1_right`
as above. For a handwritten follower, detach it before requesting a new road.
Transfer the line to the handwritten road through the handover procedure.
Clear a repeated request for a turn that already has a follower.

The summary lists the last proposed name for each current turn and the Engine's
report on its present links. A matching road can be present, missing, renamed
or detached. A road that still has the turn's `move` but has lost `follows`
can be reported as detached. Name reuse or ambiguous matches can leave a
report unverified. These reports describe the current design. Use the edit
history to confirm a deletion or handover. A missing name alone never triggers
a new proposal.

## Checking the examples

Run `./gradlew --max-workers=4 typeExamples` with the pinned offline fixture.
The Engine plans nine road types, six junction types and ten interchange types
without findings. The check then adds both sample crossings and their roads and
requests their Inspector members from `ae serve` without a world selection. This
checks binding and declared reads. The combined plan reports `AE3005` for the
three unsolved roads and `AE3003` for the dependent junction and interchange.
Planning the crossings needs their respective solvers.
