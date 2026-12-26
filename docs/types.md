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
    { name = walk_left use = walk width = 2 up = 1 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 2 up = 1 paint = sidewalk }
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
column gets three stations of paint followed by three without paint. The sidewalks rise
one block above the deck. The road uses the plain kit and the type's grade and curve limits.

## Reading the tables

The label and group give the Inspector text. A dash in the unit column means a name, choice,
file or list with no numeric unit. The corners use blocks on all three axes, shown in the
help for `line`. The Engine's unit field applies to numbers and integer lists. An integer
is signed 64-bit. A number is exact, written
as an integer, decimal or fraction such as `1/8`. A name is a bare word. An element names
another element of the site. A file is a quoted path under `data/` or a locked library path
with the library id first. Required members have to be written.

The Engine checks the shape of the data, declared choices and local names. Its numeric
minimum and maximum are hints for editors. The solver checks every range below, including
those on optional members and record fields, before laying anything. A stop names the
member and the offending corner, run, strip, marking or cell where applicable.

## Road

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `line` | Corners | Line | Positions | Blocks on x, y, z | Required | 2 to 1,024 positions inside the site, in travel order. Each y is the height of the deck block. |
| `radius` | Corner radii | Line | Integers | Blocks | All sharp | One per inner corner, in order, each 0 to 33,554,432. Zero keeps the corner sharp. |
| `width` | Width | Line | Integer | Blocks | Required | Odd, at least 1, within the site's horizontal span. The full deck width, including edges and walks. |
| `type` | Road type | Surface | Element | - | Required | One `road_type`. Supplies the strips, markings and limits. |
| `kit` | Kit | Surface | Kit file | - | `"roadways:kits/plain.aekit"` | One `.aekit` with every role the type uses. |
| `min_radius` | Minimum radius | Limits | Integer | Blocks | Type's value | 0 to 33,554,432. Replaces the type's limit for this road. |
| `max_grade` | Maximum grade | Limits | Number | Blocks per station | Type's value | At least 0. Replaces the type's limit for this road. |
| `structures` | Structure proposals | Structures | Choice | - | `auto` | `auto` proposes missing structures. `none` leaves all proposals to the builder. |
| `bridge_type` | Bridge type | Structures | Element | - | Absent | One `bridge_type` for a proposed bridge. Required to propose one. |
| `tunnel_type` | Tunnel type | Structures | Element | - | Absent | One `tunnel_type` for a proposed tunnel. Required to propose one. Its method controls how the tunnel is built. |
| `follows` | Follow plan | Plan | Element | - | Absent | One `route` or `interchange` whose plan supplies the line. |
| `move` | Turn | Plan | Name | - | Absent | One turn from the named interchange. Required with an interchange, omitted otherwise. |
| `remove` | Take out | Build | Choice | - | `no` | `yes` takes the road out of the world. `no` keeps it in the design. |
| `solved` | Host solution | Solution | Solved data file | - | Absent | One file for the host's line, slots and cells, readable by Urban Infrastructure. |
| `formation` | Formation | Solution | Solved data file | - | Absent | One Earthworks formation for the standing deck. |
| `detail` | Road solution | Solution | Solved data file | - | Absent | One Roadways file for the road's decisions and ground record binding. |

The three solution members are implicit. Never write `solved`, `formation` or `detail`
in an `.ae` file. The Engine reports `AE2341` for a written solution member. It finds
each file by the road's name under `data/solved/`. The solver writes them together.
Keep them together on edits so the next solve can check the previous result against
the store before reusing the ground record.

An empty kit selection means the `kit` member is absent. To use a site kit, write
`kit = "kits/brick.aekit"` for a file at `data/kits/brick.aekit`. A written kit must
name a file. Its roles should use blocks that Earthworks can distinguish from natural
ground by block id. A change to the type or kit bytes makes the road stale.

### Corners and heights

The host contract is the same for roads, bridges, tunnels, walls and fixtures. Consecutive
corners must differ in x or z. Add up the absolute changes in x and z over all legs.
The sum may be at most 1,048,575 blocks. A road must fit inside the site at its full width.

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
members ask for bents over a river and a covered tunnel under a ridge.

```ae
road river_road {
  line = [[8, 64, 8], [160, 64, 8]]
  width = 13
  type = market
  structures = auto
  bridge_type = std_bents
  tunnel_type = std_covered
}
```

The tunnel type's `method` selects `bored`, `covered` or `either`. For another method,
name a type that uses it. The Engine declares reads through top-level element members.
The road declares a digest read through each reference and uses the named type to
check the proposal, including its supports or cover. Both references are optional
and have no registered default. An omitted reference creates no dependency, even
when the site has no structure type library. Leave both out with `structures = none`.

With `auto`, a missing carrier needs the matching type reference. If that reference
is absent, the solver keeps the deck and tells the builder which member to supply
or to add a carrier by hand. It leaves that span unclaimed. A structure already
in the design stays under the builder's control. A hanging span still needs a
carrier, whichever setting the road uses.

The solver reads the type and any named plan through their element references. When a road
follows a plan, the reviewed change copies its corners and radii into `line` and `radius`.
The saved line is the one other roads read. To take control by hand, drop `follows` and its
`move` if present. The corners and radii stay as written.

To take out a built road, keep its members and set `remove = yes`. The road leaves every
meeting. Solve, review and apply the removal. Check that the original ground is back
where no road remains and that the remaining roads have taken over their columns and
ground records.

Only then delete the element and remove its three solution files or archive them outside
`data/solved/`. For `market_street`, take out these files with the element.

* `data/solved/market_street.detail`
* `data/solved/market_street.formation`
* `data/solved/market_street.solved`

Leave the shared ground store in place. If any old solution file remains under
`data/solved/`, the next plan or solve reports `AE2342` for the orphan file.
A rename creates a new element. Add the road under its new name and set `remove = yes`
on the old one. Keep both names while solving and applying the handover. Verify the
new road's claim before deleting the old element and archiving its three files.

## Road type

| Member | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `strips` | Strips | Surface | Records | - | Required | One or more strips, from left to right. |
| `lines` | Painted lines | Markings | Records | - | Empty | Zero or more markings along named strips. |
| `step` | Step role | Surface | Name | - | `step` | One kit role for the low side of a step. Omission uses the role named `step`. |
| `railing` | Railing role | Surface | Name | - | `railing` | One kit role along both outer edges of a hanging deck. |
| `tunnel_railings` | Railings in tunnels | Surface | Choice | - | `no` | `yes` applies the railing rule inside tunnels. `no` leaves tunnel edges open. |
| `rank` | Meeting rank | Meetings | Integer | - | 0 | Any signed integer. Higher wins between equal uses. |
| `taper` | Taper length | Meetings | Integer | Blocks | 8 | At least 1. Length over which a wider road narrows at an end. |
| `min_radius` | Minimum radius | Limits | Integer | Blocks | 0 | 0 to 33,554,432. Smallest allowed turn. |
| `max_grade` | Maximum grade | Limits | Number | Blocks per station | 1/6 | At least 0. Steepest rise or fall. |

### Strips

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `name` | Strip name | Strips | Name | - | Required | Unique within the type. Names a strip for a marking and a slot where applicable. |
| `use` | Use | Strips | Choice | - | Required | `drive` for lanes, `edge` for borders or medians, `walk` for paths and sidewalks. |
| `width` | Strip width | Strips | Integer | Blocks | Remainder | At least 1. At most one strip may omit it. |
| `up` | Raise | Strips | Integer | Blocks | 0 | At least 0. Extra blocks of the strip's paint above the deck. |
| `paint` | Surface role | Strips | Name | - | Required | One kit role for this strip. |

Count the fixed widths first. With a missing width, the remainder must be positive and
goes to that strip. With all widths written, their sum must equal the road's width.
For example, a 7-wide lane between two 1-wide edges has 5 blocks left for the lane.
A strip may be even. The whole width must be odd. A road may have no `drive` strip.

The first strip begins at the left edge looking along the line. On a road of width 7,
the offsets are -3 through 3, with 0 on the line and positive offsets to the right.
Give each deck column the strip covering its offset in the walked band. A strip keeps
its name through a turn. `edge` and `walk` strips offer slots under their own names,
including an `edge` in the middle. A lane crossing, junction or narrow taper can leave
a slot without a place at a station.

### Painted lines

| Field | Label | Group | Type | Unit | Default | Range and meaning |
| --- | --- | --- | --- | --- | --- | --- |
| `on_strip` | Strip | Painted lines | Name | - | Required | One strip defined by this type. |
| `at` | Across strip | Painted lines | Number | Fraction of width | Required | 0 through 1 inclusive, from the left edge to the right edge. |
| `paint` | Line role | Painted lines | Name | - | Required | One kit role for the visible top of a marked column. |
| `on` | Painted length | Painted lines | Integer | Stations | 1 | At least 1. Consecutive painted stations. |
| `off` | Gap length | Painted lines | Integer | Stations | 0 | At least 0. Consecutive unpainted stations. Zero makes a solid line. |

In a strip of width w, count columns from 0 at the left. Multiply `at` by w minus one
and round to the nearest integer, with halves going right. The first station starts the
painted run. Count through gaps and crossings, so a line resumes at the same point in
the pattern. A marking replaces the top paint. Where two markings reach the same cell,
the later one in the list wins. Leave out paint where another road's lanes cross.

The step role sits on the low side of a rise or fall, across the full step including
the edges. The plain kit uses a slab. The railing role stands along both outer edges
where the deck hangs. Leave an opening where another road joins and leave out the
shared inner edge of two hanging roads. In a tunnel, apply this rule only with
`tunnel_railings = yes`. The solver resolves every named role against the road's kit,
including roles unused on this particular line. A missing role stops the solve and
names the role and kit. Check that raised strips, markings, steps and railings fit
the site and leave the lanes clear.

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

## Where roads meet

Every solver derives the same footprint, height and strip from the road's members and
its type. A peer supplies members without files. The decision uses no kit, store,
ground, saved solution or file order. With a shared column, a height difference of 0
or 1 joins the roads. From 2 through `clear_over_road` the solve stops and says how far
to move one. Above that the roads pass over each other, subject to actual clearance.

At a join, `drive` wins over `edge`, and `edge` over `walk`. For the same use, the
higher `rank` wins. A tie goes to the alphabetically first road name. The winner
builds the column. A lane can thus open a curb even on a higher-ranked street.

To change width, end one road and start another at the same point in the same direction.
The wider one narrows at that end over its type's `taper` length. The full `width` stays
in the design for readers. A taper that cannot keep the edges connected or would lie on
a hanging stretch stops the solve. Ends meeting at an angle use the ordinary join rule.

## Type examples

The widths below are examples for roads using these types. The first six give the
library's starting sizes. The freeway's radius and grade and the ramp's grade come
from the Fabricator criteria. Other sizes can be tuned. Use new names when copying
types into a site that already has the library.

| Type | Example width in blocks | Minimum radius in blocks | Maximum grade |
| --- | --- | --- | --- |
| `std_path` | 3 | 0 | 1/3 |
| `std_lane` | 7 | 4 | 1/6 |
| `std_street` | 13 | 6 | 1/8 |
| `std_avenue` | 21 | 12 | 1/10 |
| `std_freeway` | 13 | 48 | 1/16 |
| `std_ramp` | 7 | 16 | 2/25 |
| `towpath` | 5 | 0 | 1/6 |
| `parade` | 15 | 6 | 1/8 |
| `skywalk` | 5 | 0 | 1/6 |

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
    { name = walk_left use = walk width = 2 up = 1 paint = sidewalk },
    { name = curb_left use = edge width = 1 paint = curb },
    { name = lanes use = drive paint = asphalt },
    { name = curb_right use = edge width = 1 paint = curb },
    { name = walk_right use = walk width = 2 up = 1 paint = sidewalk }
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
    { name = walk_left use = walk width = 2 up = 1 paint = sidewalk },
    { name = west use = drive width = 7 paint = asphalt },
    { name = median use = edge width = 3 up = 1 paint = planter },
    { name = east use = drive paint = asphalt },
    { name = walk_right use = walk width = 2 up = 1 paint = sidewalk }
  ]
}

road_type std_freeway {
  rank = 4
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
```

Run the towpath with the canal on its left. The parade leaves 6 blocks on each side
of its planted middle. The skywalk has a 3-block walk between its edges. Give its
road a kit with `glass_floor`, `glass_rail`, `edge` and `step`, and a carrier for
the hanging stretch between buildings.
