# Roadways reference

Roadways is an Assembly Engine component for roads, streets, paths and the places where they meet.
The Engine reads roads, junctions, interchanges, their types and the `roadways` settings.
The library supplies nine road types, four junction types, seven interchange types
and the default plain kit.
The road solver lays roads, including crossings, T intersections and ramps. It marks
hanging stretches for bridges and tunnels and stops at meetings with insufficient
clearance. The junction solver lays roundabouts and meetings with rounded curbs,
crosswalks, stop lines and roadside parts. The interchange solver fits turns to solved
main roads and proposes one following ramp per turn. For a ramp over low ground, set
its `bridge_type` before solving the roads so the ramp can propose a bridge.

## What fits

Give a road one odd width for its whole length. To change grade along a straight
stretch, add a corner at the change. A road cannot pass over itself. Use separate
roads for the two levels of an overpass.

Keep junctions on standing ground. Put the crossing outside the bridge span and
allow room for the whole junction, including the walks and markings. A bridge
can carry a road up to 33 blocks wide, counting the edges that carry the rails.
Roadside signs use kit parts. They have no text.

For a first build, follow [the street walkthrough](first-street.md). It includes
the bridge, crossing, lamps and the steps for taking them out again.

## Roads and road types

Write the corners of a road in order, with the height of the deck at each one. Give
it an odd width and name a type. The type lists strips from left to right looking
along the line. Here the two edges take one block each and the path takes the other
three. The bend is sharp because the road leaves out `radius`.

```ae
road_type garden_path {
  max_grade = 1/6
  strips = [
    { name = left use = edge width = 1 paint = edge },
    { name = path use = walk paint = surface },
    { name = right use = edge width = 1 paint = edge }
  ]
}

road garden_walk {
  line = [[8, 64, 8], [24, 64, 8], [24, 64, 24]]
  width = 5
  type = garden_path
}
```

The plain kit supplies the blocks. To round the bend, add `radius = [4]` to the road.
To change the paving, give the road a kit that fills the type's roles. A type or kit
edit makes the roads using it stale. A road may override its type's `min_radius` or
`max_grade`.

The [meeting rules](types.md#where-roads-meet) choose one winner at each shared
column. Roads read their neighbors' designs, so they can solve in either order and in
separate files. Keep ramps at the parent road's height until their decks part. If the
solve reports a height conflict, move one line by the stated distance to join or to
pass over the other road. At a T, extend the lane through the sidewalk and curb
until the two driving surfaces meet. Roads can share the edge of a walk without
joining their lanes.

The first solve uses the written decks. When the other road solves, the check
uses the accepted blocks of the first road and the newly lowered blocks of
the second. It measures the real step, including thin surfaces. A difference
of one block between the written heights can leave a step of a block and a
half. If it does, adjust the heights or change the kit and solve again.

Each road reports its own missing type, invalid strips or unusable line.
Leave at least one block below the lowest deck for its pin. A road with
`follows` waits for a current plan. The solver copies its line and radii when
they differ and reports how far the road moved. Accept the whole review,
then run `ae solve --assembly roads --stale` again to refresh affected roads. Delete `follows`
to edit the line by hand. If the check reports a missing readable deck, solve the
named road and check the lines and types before planning.

The arms of a tight U can overlap at two heights even when the center line
never crosses itself. The returning road stops at the shared column. Move
the arms farther apart, narrow the road or keep the overlap level.

For an extra lane on a straight stretch, use [a wider stretch on one road](types.md#a-wider-stretch-on-one-road).
To change width at an endpoint, continue one road from the other's endpoint along the same
line in plan. The wider road narrows over its type's `taper` length, eight
station steps by default. A street's sidewalks close into a lane and an
avenue's median closes into a street. A short turn lane can narrow at both
ends. Give each drive strip a way out on both approaches. A short lane
inside a median can leave both lanes trapped. Connect it through the median
to a continuing lane. See [Changing width](types.md#changing-width)
for the station and strip rules.

A lane can end at a footpath. For example, join a 7-wide `std_lane` to a
3-wide `std_path` at their common endpoint. Cars stop there. Leave a clear
walking face between the lane and the path, with at most one block of rise
between the finished surfaces. A raised curb can block that opening. A lane
behind a median still needs its own way out. Two footpaths can also meet
at different widths.

A road asks about each leg of its line and the ground it previously occupied.
The Engine expands the boxes for width, bends, rounding, raised strips and
clearance. For a crossing road, the solver checks continuations at both written
ends, including height. A shared walk or taper can require winners along the
rest of that approach. The ground record checks membership across the assembly
and reads distant keepers, writers and transfer parties by name.

For a flat junction with straight arms, the Engine can bound the outline from
the named roads and the junction type. A bend, an unbounded outline or a road
following a plan can require an assembly-wide read. Road and junction types are
read across the assembly. An edit can make a road stale when it changes an answer
to an earlier question, including one that returned no neighbors.

The file that describes a road to its carriers has a 16 MiB limit. A very
long or wide road, or one with tall raised strips, can exceed it. Split
the road into shorter roads that share an end and a direction.

A road can join a built street. The first road to cover a block keeps its original
ground and publishes the claim in its formation. The winner supplies the paint and
the guard. Only the keeper puts the ground back when the last road leaves. This applies
to each height separately, including a raised sidewalk, a step or a railing.

For example, on level ground at y = 64, build the street and lane together.

```ae
road west {
  line = [[16, 65, 40], [64, 65, 40]]
  width = 13
  type = std_street
}
road lane {
  line = [[40, 65, 12], [40, 65, 40]]
  width = 7
  type = std_lane
}
```

Move both lane corners six blocks east to x = 46. Solve stale, review the plan and
check that the old sidewalk closes at x = 40 and the new mouth opens at x = 46.
For a cut or fill, list both names in the earthwork's `fits` and solve it after the
roads. To withdraw the lane from the meeting, end it at z = 22. Check the street
and the ground beyond it after applying each move.

You can add a lane or move its mouth across a raised walk built over grass.
The first road to clear a plant above its deck keeps the original. The street
clears its raised layer above the lane when the mouth moves onto the walk.
Moving the lane away restores the walk. Withdrawing both roads returns the plant
when its original ground can support it.

You can also accept the street and leave its plan unapplied before adding or
moving the lane. If tall grass still stands above the drive or either edge at
the new mouth, solve both roads in either order or use `solve --stale`. The
street keeps both original halves and clears them while the lane lays its deck.
Check both guards in the joint plan, apply it, recapture and solve stale roads
again. Moving the mouth away restores the walk. Removing both roads returns
the grass to its soil.
With `clear_over_road = 1`, only the lower half is in the lane's clearance.
The street's guards still cover both halves of the plant.

If you withdraw the street first, the lane keeps the plant clear and takes over
its ground record. This includes both halves of tall grass cleared above the
lane. After applying the opening, set `remove = yes` on the street and solve
stale roads before planning the withdrawal.

The same move works when tall grass grows on the soil at either mouth. The
first road keeps both halves. A flat lane clears both positions. When the
raised walk returns, it covers the lower half and keeps the upper one clear.
You can move the lane back to the same mouth, build and solve again. The
keeper retains both halves while the lane stays open. If the lane and street
were first built together and the return has already landed, solve stale
roads with the saved ground record, receipts and ownership index in place.
You can also withdraw just the lane after the return. The street takes over
both originals, restores its raised walk and keeps the upper half clear.

When upgrading a built road from solver revision 5 or earlier, a previous
plant clear can still belong to the lane at the old mouth. If the street asks
you to solve that lane first, accept the lane's new solution, then solve stale
roads before planning. The lane checks its saved clear against the original
column and the builder index before keeping the plant.
In revision 5, a solve after apply could drop the clear for a single plant
or both halves of a two-block plant from the road detail.
In that case the saved column alone cannot show who cleared the plant. The
solver leaves those cells as captured, so the old plant may stay gone when
the road moves. A backup with the original guarded clear preserves that evidence.

After accepting roads separately, solve the named winner and then the keeper again
if a review calls for a handover. This also applies to a kit-only change or an earlier
restoration that a new road supersedes before apply. Changing the private store can
leave the earlier solution current. Check that only one road writes each block and
one road claims the original before planning.

### Take out a built road or junction

Keep the element under its original name and set `remove = yes`. Before
solving, drop a departing road from each active junction that names it or
mark that junction for removal. Solve stale elements, review the ground claims
and apply the plan. A departing junction
leaves the plain meeting to its roads. When a road leaves, the survivor closes
the gap in its curbs, sidewalk and markings. If the first road held the original
ground, the survivor takes that record and can return it on its own withdrawal.

For a street with lamps on a bridge and a marked crossing, first set
`remove = yes` on the fixtures alone. Solve, check the plan and build.
Recapture and check for an empty repeat. In the two-road example, taking
out the crossing alone would leave an unsupported walk. Set `remove = yes`
on both roads, the bridge and the junction together. Keep the earthwork's
`fits` entry through this build so it can return the ground. Check the
restored capture and a settled plan before dropping the fit. See the
[carried street checks](../tests/city_edits.md#other-offline-sequences).

Recapture and solve again with the departing name still present. Check the
restored ground, the successor's claims and a plan with no further writes.
Remove references to the departing name, including any `fits` entry. Delete
the element and archive its solved files outside `data/solved/`. Keep both
shared ground files, the receipts and the ownership index. Solve the remaining
elements and check the plan again.

Deleting a built road or junction, even the last one, can give `AE5009`.
The plan names the missing element and shows where its blocks still stand.
Restore its original name and files and finish the take-out. Accepting a solve
without applying the plan leaves the blocks in place. An unbuilt element has
no standing blocks. If a solve already recorded it in the shared ground
store, use the same removal sequence and skip the apply when nothing changes.

To rename a built lane, add the same lane under the new name and set
`remove = yes` on the old one. Solve the new name first, then the old name,
then the new name again. The new lane takes the original ground record and
keeps the upper half of a two-block plant clear when its deck covers the lower
half. The solver checks the saved pair and the builder index under the clear.

The Engine treats a rename as a deletion and a new element. A new name that
only confirms identical blocks has no writes of its own. The old name can
still get `AE5009` after the handover. Keep both names until the successor
has built at least one cell and the plan shows it taking over the remaining
blocks. To change only the name, you can also take out the old road completely
and then build the new one.

For a paint change alone, you can set `remove = yes` on the former keeper
before applying that change. Solve the former keeper first, then the winner.

If the old deck covers the lower half of a two-block plant, solve the winner
and then the keeper to accept the repaint. You can set `remove = yes` on
the keeper before applying the paint. Solve both names again in either order.
The solver checks the saved pair, the vacant upper cell and the former
keeper's indexed paving.

Keep both names through the handover. Review the plan, apply it and check
the result. Recapture the world and solve the winner again against the new
paint before deleting the old road and its three solved files.

The [road and type contract](types.md) gives each member's units, limits and
defaults, the settings for cut and fill, and examples of nine road types. It also
explains how to follow a plan and how to take a built road out before deleting it.

### Measuring nearby roads

These historical measurements come from the earlier Roadways development trials. The public release has different Engine and component versions. The trials used a shared Apple M4 Max with 16 cores and 128 GiB of memory. The Engine used `-XX:TieredStopAtLevel=1` for both versions. Each crossing has two 56-block `std_lane` roads, width 7, with centers 48 blocks apart. The grid has no junction elements. The first pass solves the whole assembly. The move extends the northwest eastbound road four blocks west. Each pass solves stale elements, accepts the offers and plans on the same capture. Times are single elapsed measurements and exclude acceptance.

Each pair gives all peers first and nearby peers second. Solved bytes include the saved observations. Store bytes give the size of both ground files together in the nearby run.

| Roads | Pass | Solves | Solve (s) | Plan (s) | Solved bytes | Store bytes |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 12 | first | 12 / 12 | 12.271 / 12.325 | 2.780 / 2.854 | 3,280,506 / 3,277,767 | 712,277 |
| 12 | move | 12 / 5 | 14.842 / 8.731 | 2.672 / 2.908 | 2,677,104 / 3,163,539 | 727,178 |
| 60 | first | 60 / 60 | 75.457 / 69.210 | 11.710 / 11.379 | 17,072,142 / 16,502,277 | 3,241,175 |
| 60 | move | 60 / 5 | 127.031 / 27.430 | 11.454 / 13.568 | 13,975,056 / 16,389,018 | 3,271,598 |
| 200 | first | 200 / 200 | 439.410 / 351.309 | 40.837 / 38.683 | 63,627,384 / 55,979,760 | 10,529,625 |
| 200 | move | 200 / 5 | 979.112 / 60.642 | 36.045 / 41.228 | 53,261,592 / 55,866,501 | 10,604,785 |

The road payloads, planned cells and ground records matched. The query records differ because they describe what the solver asked. The catalog embeds the last writer's road detail. On a move the nearby run stored a 6,228-byte larger anchor. Both anchors matched their writers, and the ground and catalog bodies and their checksums were verified independently. Each solve still reads the shared ground store.

In the 200-road case, only five roads solved after the move. The new plan changed 28 cells. The saved observation records still take space, and planning still reads the whole assembly. In a connected grid of twelve long roads with 36 crossings, a move after building solved eleven streets. Some parallel streets are included because the Engine expands the ends of a crossing street by both roads' reach.

#### Exact written ends

The later exact-end trial on studio-duo used the same flat grids and
compiler setting. The numbers below are single runs on a shared machine. The first
and moved plans and all road payloads matched the all-peer comparison above.
Each move started six roads, and every repeat started zero.

| Roads | Pass | Solves | Solve (s) | Plan (s) | Solved bytes | Store bytes |
| ---: | --- | ---: | ---: | ---: | ---: | ---: |
| 12 | first | 12 | 13.043 | 3.024 | 3,565,170 | 712,277 |
| 12 | move | 6 | 11.134 | 3.236 | 3,896,289 | 720,950 |
| 60 | first | 60 | 74.544 | 13.494 | 18,370,674 | 3,241,175 |
| 60 | move | 6 | 27.949 | 13.208 | 18,746,841 | 3,265,370 |
| 200 | first | 200 | 351.317 | 37.245 | 62,740,926 | 10,529,625 |
| 200 | move | 6 | 74.015 | 36.462 | 63,117,093 | 10,598,557 |

For the twelve long streets with 36 crossings, moving one built street started
ten roads with pooled end questions and nine with exact ends. On the 60-road grid
with a junction at each of its 30 crossings, the same four-block extension as
above started 29 elements with pooled questions and 12 with exact ends. The
12 were the two streets and the junction at each of the four crossings in the
nearest corner. Both plans changed the same 82 cells. All road payloads and
junction formations matched. The junctions recorded different digests for their
two named road inputs because those include the saved observations. Both runs
settled with no further starts. Planning still checks the whole assembly.

#### Public connected grid

The offline check in [end_comparison.py](../tests/end_comparison.py) uses the
pinned Engine. After building `fixtureSite`, run
`python3 -E -B tests/end_comparison.py "$AE_RUNTIME" build/fixture` with the
pinned runtime. It builds a flat six by five grid with 60 roads and 30
junctions in a temporary world, then extends the northwest eastbound road
four blocks west on the same capture. It checks the saved questions and
answers separately. The script reports SHA-256 digests of all 240 payloads by
member name and every planned cell in order. It checks the revision 16
road and revision 4 junction headers and checksums. Both passes compare the
current payload and plan hashes with the values in the script.

The half-height sidewalks produce 7,596 bottom slabs on the first plan and
7,612 after the move. The 60 road details, 60 road solutions and 30 junction
solutions changed. All 90 formation payloads stayed the same. In a comparison with the earlier
full-height grid, replacing just those slabs with smooth stone recovered the
two earlier plan hashes exactly.

The following measurements are from the earlier revision 16 run on Engine
bea7cefe. The script checks the current payloads separately from these historical hashes.

| Pass | Payloads | Planned cells |
| --- | --- | --- |
| First | `47d9be5ee0822f42f3e60d4ae6ee72235f98baad8aabcc42ffc904c5777445de` | `b87dada12c1e45cb3d06bbdd4b9602929849faa68c93898a50e52cba447a2280` |
| Extension | `84bf99ff495a5eb3c4934cf0f0f3bf70a2717e804db60c4c6e4344a649e138b3` | `f78dc0ba33ae6ce929a6ddc8281285bdd35d065929da67f79ebe7c8a15b0fe86` |

On studio-duo the revision 16 run took 807.028 seconds for the first 90
solves and 14.463 seconds to plan 41,373 cells. The extension started 20
solves in 321.505 seconds. Planning took 14.781 seconds for 41,441 cells. The full comparison
found 82 changed cells. The next stale run started zero solves.

The edited road and seven elements with direct box answers account for eight
starts. Seven more had a named read of the edited road and one more read
it through an additional contact question. Four junctions also had a
changed fingerprint for a named arm. These counts use the first matching
category for each element. The walk check includes the rest of an affected
sidewalk when deciding whether a raise would leave enough room.

#### Public network without junctions

On studio-duo, the public solver at 9cd9997f with Engine bea7cefe used a
flat ten by ten grid of 200 seven-block lanes. Each crossing had two
56-block roads and no junction. The first solve took 260.503 seconds
for 200 starts. Planning took 15.205 seconds for 63,560 cells. The
600 solved members occupied 62,740,926 bytes and the stores 10,529,625.

Extending the northwest eastbound lane four blocks west started six
roads in 29.154 seconds. Planning took 15.106 seconds for 63,588 cells.
The solved members occupied 63,144,201 bytes and the stores 10,598,557.
The 56 changed cells were near the extension. All other roads retained
their payloads, and the next stale solve started none.

## Round a meeting

Add a [junction](types.md#junction) to the street and lane above. The meeting
point gives the common deck height and selects the crossing when the same roads
meet more than once. Name all the roads that touch the outline at this height.

```ae
junction_type town_corner {
  corner = 4
}
junction market {
  roads = [west, lane]
  at = [40, 65, 40]
  type = town_corner
}
```

The roads leave the [outline](types.md#finding-the-outline) to the junction.
The junction continues each winning strip in its own kit. The drive surface opens
the curb at the lane mouth. The curb and walk follow the rounded edge. Keep
the roads level through the meeting and leave enough room for every approach.

For a marked meeting, use a type from [junctions.ae](../library/junctions.ae).
`std_crossing` paints a three-station crosswalk on each arm and lowers the walks
to the marked height. Where a climb starts immediately outside the crossing,
a half-height walk rises in half-block treads. A full-height walk keeps its
ordinary approach step and can meet a curb one block lower. If the crossing is too short,
move the climb farther from the junction. `std_signals` adds a stop line on the entering lanes and
a signal at the first curb or edge on the arriving side. Both sit five stations
back from the core edge. Set `drive_on = left` in `settings roadways` to move
the stop lines and signals to the other side. The plain kit gives the signal a
directional face and a cap one block to its right. Each part must fit the
outline and leave the travel surface clear through `clear_over_road`.

A slant can leave one side of a station empty. A part uses the first available
walk or edge beyond the lanes on its side at that station. A post on a partial
walk stands on the full block of the same paint at its foot. The rest of the
walk keeps its height. If there is no walk cell beside the post, the junction
leaves it out and says why. Give the walk more width or add an edge for the
post. If the side is
empty, or a mark finds no selected lanes anywhere in its band, change `back`
to reach a different station.

An all-lane crossing must reach each sidewalk through face-connected, opened
cells. For an arm the solver can grow the core to reach both walks. For a
shared band, change its depth or position if it misses a sidewalk. Place
posts outside the opening and keep the same clearance over its walks and curbs.

For a roundabout, use `std_roundabout` at a meeting of two or more roads with
drive strips. Its planted island has radius 8. A flush curb, five blocks of
circulating roadway, another curb and a two-block sidewalk surround it. Each
mouth has a raised splitter. Each approach gets a crosswalk and a sign post
on the arriving side. If the mouths need more space, copy the type under a
new name and set `ring.radius` to the least fitting radius in the solve report.
See the [ring and island examples](types.md#junction-type-examples) for
a square with five streets and a fountain.

With just one road, `std_crosswalk` puts one shared band across the middle
of the block. The solver counts stations along the walked line, including bends.
If the painted bars would break apart or lose their alignment, the solve stops.
The review gives the nearest place on the same road where the junction fits,
or says when none fits. Set `at` to the suggested position and solve again.
For example, try this on the street `west` alone before adding `lane` and `market`.

```ae
junction school {
  roads = [west]
  at = [40, 65, 40]
  type = std_crosswalk
}
```

For a custom band and a pair of posts on each approach, change the type of
`school` to `school_zone` and add this definition. The two painted columns
alternate with a gap. The posts face arriving drivers on both sides.

```ae
junction_type school_zone {
  marks = [
    { name = band back = 1 deep = 2 on = 2 off = 1 paint = amber }
  ]
  parts = [
    { part = sign_post back = 4 side = both }
  ]
}
```

Solve stale after adding the junction, changing its type or moving an approach.
Raising or lowering one street can leave its deck at a different height from
the junction's `at` point. If the solve stops there, restore the street's
last built line. For example, if the cross street and meeting are at height 65,
put the edited street back at 65. Run `ae solve --assembly roads --stale` and check that the
plan has no writes.

Review the junction's two implicit members, `solved` and `formation`, with the same
two shared store files as the roads. For a fitted cut or fill, include the junction
and its roads in the earthwork's `fits`. The junction pins the columns inside its
outline. On a built crossing, the original keeper still claims each block it held.
The junction claims new ground, such as a rounded corner. See the
[junction format](formats.md#junction-solution-aerj-1-to-3) for the saved layers.

## Interchanges

An [interchange](types.md#interchange) names the main roads, a turn pattern
and a ramp type. Its [plan](formats.md#road-plans-aerp-1) supplies a line
for each turn. Each ramp follows one line as an ordinary road. The interchange
owns no blocks. The plan remembers its proposals so a deleted ramp stays deleted.

For a clover, set `loop_radius = 64` on the interchange to request a
64-block radius for the central bends of every loop. A turn can override
it in the type. The review shows each fitted radius. Leave the setting
out for automatic sizing. See [interchange types](types.md#interchange-type).

The [interchange library](../library/interchanges.ae) supplies seven patterns.
The diamond connects the four near-side turns on two undivided roads.
Reversing either line keeps the same connections. The half diamond and
partial clover use the written directions to select specific movements.
These right-hand examples use the 7-wide `std_ramp` on level ground. The
first road is a 13-wide freeway running east. The second runs south.
The diamond, half diamond and partial clover use a 21-wide avenue at the
freeway's height. The others use a second 13-wide freeway eight blocks
below the first. For the trumpet, that road ends at the crossing.

| Type | Plan | Turns | Levels | Ramp footprint in blocks | Least clear height in blocks |
| --- | --- | --- | --- | --- | --- |
| `std_diamond` | ![Diamond](interchanges/std_diamond.png) | 4 | 1 | 473 by 479 | - |
| `std_half_diamond` | ![Half diamond](interchanges/std_half_diamond.png) | 2 | 1 | 401 by 238 | - |
| `std_trumpet` | ![Trumpet](interchanges/std_trumpet.png) | 4 | 3 | 597 by 509 | 4 |
| `std_partial_clover` | ![Partial clover](interchanges/std_partial_clover.png) | 6 | 1 | 473 by 479 | - |
| `std_clover` | ![Clover](interchanges/std_clover.png) | 8 | 2 | 681 by 681 | 7 |
| `std_stack` | ![Stack](interchanges/std_stack.png) | 8 | 4 | 849 by 849 | 5 |
| `std_turbine` | ![Turbine](interchanges/std_turbine.png) | 8 | 3 | 2007 by 1801 | 4 |

On the avenue, each diamond ramp has a separate arm. For example, at a
crossing at `[256, 65, 256]` with the interchange named `valley`, this
junction adds signals to the eastbound freeway exit toward the south.

```ae
junction meeting {
  roads = [north, valley_first_right]
  at = [248, 65, 420]
  type = std_signals
}
```

Name the avenue `north` and solve the ramps first. The meeting uses a
10-block core radius and five extension stations on each arm. The first
station beyond the signal on the ramp is 16 blocks from the mouth.

Room is the east-west by north-south span of all ramp columns, including
shoulders. Allow additional room for the main roads beyond the mouths.
Levels count the main decks and the distinct flyover heights. A dash means
the roads meet on one level. The [geometry checks](interchange-geometry.md#reproduce-the-drawings)
measure empty blocks above the lower surface, including steps and raised
strips. A raised deck also needs support in a build. See the
[three-turn example](types.md#a-partial-interchange-with-three-turns)
for a town with fewer connections.

## Survey a street grid

Use the `street_grid` survey in an empty box. It proposes ordinary roads together in
one review. It cannot move or remove an existing element. Give the design file as
`path` in the `ae/job/start` request to `ae serve` with a registry and snapshot selected.
For six streets each way, use these parameters.

```json
{
  "component": "roadways",
  "survey": "street_grid",
  "path": "roads/streets.ae",
  "boxes": [{"min": [11, 50, 11], "max": [123, 80, 123]}],
  "settings": {
    "spacing_x": 20,
    "spacing_z": 20,
    "type": "std_lane",
    "width": 7,
    "main_type": "std_street",
    "main_width": 13,
    "main_every": 3,
    "prefix": "township"
  }
}
```

Each street spans the box along x or z. The first street fits against the low edge.
Spacing along X (`spacing_x`) separates the streets running along z. Spacing along Z
(`spacing_z`) separates those running along x. Both are center distances in blocks.
Each width must be positive and odd. Count from one in each direction. Every
`main_every`th street uses the main type and width. Here streets 3 and 6 are main
streets. The survey needs room for two full streets each way. It stops on overlapping
parallel streets, a name already in use or a box outside the assembly.

Keep each solved filename within 255 bytes. The longest ends in `.formation`, so
the prefix can have up to 241 characters for at most nine streets in each direction.
Allow one fewer character for each extra digit in the largest street number.
For example, ten streets along x and six along z allow a 240-character prefix.

On flat ground at y 64, the first proposed road reads as follows.

```ae
road township_x_1 {
  line = [[11, 65, 14], [123, 65, 14]]
  type = std_lane
  width = 7
}
```

The survey reads the ground beneath each street across its full width, counting a
shared column once. It picks one level for all roads. The pin below the deck takes
the lower median dry ground height, adjusted to fit the box and the assembly's
`max_cut` and `max_fill` limits. This minimizes total vertical movement of the pins.
The roads inherit their own type limits. A level line has grade zero and every
crossing joins at the same height. If the dry ground cannot support one level,
the survey stops and names the conflicting ground. If the box misses the allowed
deck heights, lower its bottom or raise its top as the stop suggests. The deck can
sit up to `max_fill` blocks above ground or `max_cut` blocks below it, with room for
the pin inside the assembly. The survey also stops on missing capture data or a grid
without dry bearing ground.

The review names streets over water or without bearing ground that need bridges.
Add a bridge for each hanging stretch. Check each street's type and
width in the design and include a fitted earthwork wherever the road review
calls for one. A request can propose up to 1,024 streets and read up to 1,048,576
street columns counting overlaps, with a limit of 16,777,216 block reads.

After accepting the proposal, edit each street independently. For example, bend
`township_x_1` by inserting `[68, 65, 14]` before a new endpoint `[123, 65, 22]` and
setting `radius = [6]`. Delete `township_z_6` and give `township_x_2` type
`std_street` and width 13. Solve the remaining roads before building.

## Solve a road

Select the world's registry and capture. From the world root, use `ae solve --assembly roads --stale`
for all pending elements in the `roads` assembly, or solve one road by its full name.

```sh
"$AE_RUNTIME/ae" solve roads.garden_walk --component roadways --solver road \
  --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
```

Review the five road files and the assembly's binding table together. Each world
offer ends with `solutionBindings` and `solveGuard`. Studio checks the complete
review before accepting it. A host using the CLI must
run `ae --json check-solve` with the same capture and registry selectors and the
complete ordered offers and open documents on standard input. Keep the world and
buffers fixed through acceptance. Require a successful approval of the exact guard
fingerprint before writing any files. Check the staged table in each job against
its fingerprint and require identical bytes across the review. Check the old
table's fingerprint again before replacing it. Publish the table once with the
accepted files. If any replacement fails, restore the whole set. If the check
refuses, solve again.

The three solved members record the guarded deck, the Urban Infrastructure host
and the Earthworks formation. Two private store files keep the original ground
across roads. Back up the world with its solved files, stores, binding table,
captures, plans, history and ownership index together. See [Saved roads and ground](formats.md) for the formats and recovery.

The review gives the walked length in blocks between stations, the smallest turn radius
and the steepest absolute grade between corners. A station stands where the first bearing
block is at most `max_fill` blocks below or `max_cut` blocks above the deck. Water or ground
outside those limits makes the station hang. A dry dip within the limits can take fill
even for a single station. Consecutive stations with the same reason make one stretch.
A station between two stretches keeps its pin if it stands.

For low ground or water, set the road's bridge type to review a proposed bridge
with the deck. See [bridge proposals](types.md#structures-following-and-removal).
When a ramp needs the supports of a freeway bridge, the first review can offer
`bridges = [freeway_bridge_0]` on the ramp. Accept that road edit, solve the
freeway bridge and solve the ramp again. The ramp checks the solved supports
before offering its own bridge with `beside = [freeway_bridge_0]`.

When both ends of a ramp bridge meet other bridge decks, its bridge type can
set `abutments = none` to leave out the end walls. Check what supports each
end and review the plan before building. The [clover example](interchange-geometry.md)
also shows a ramp with one end supported by ground or a footing.

Set `tunnel_type` to review a tunnel where the ground exceeds `max_cut`.
Write a bridge or tunnel by hand to choose its own span. For example, a
bridge below a road named `river_road` can use this design.

```ae
bridge crossing {
  carries = river_road
  type = lined_river
  in_water = yes
}
```

To cover the road from below, copy a bridge type into your assembly under a new name,
add `underside = beam` and `underside_deep = 1`, and name that type on the bridge
or in the road's `bridge_type` for proposals.
The cover is optional. A type without it still works where there is too little
room for the extra layer.

The [sample bridge types](../tests/city/roads/bridges.ae) include the `lined_river` used
above. A custom bridge kit needs a solid `beam` role as well as the parts for
the supports and footings. See the [city kit](../tests/city/roads/data/kits/bents.aekit).
Leave room below the deck for the lining, any cap and the required clearance
over water or another road. In the city, the deck at y 65 leaves two blocks
above water at y 62. The lining occupies y 64 and the one-block cap sits at
y 63 with `clear_over_water = 0`. Use `lined_bents` where there is room for
a two-block cap or `lined_piers` for a single row of piers.

Solve the road before the bridge. A plan with a missing carrier reports AE4173 for
each uncovered stretch and names its stations. A bridge can carry up to 33 blocks
of width. The width includes both railings. For two clear sidewalk blocks on
each side of a straight seven-block drive, use `std_bridge_street` with `width = 15`.
Its raised edges carry the railings. On a bend, check the solve report for a width
warning. See the [river crossing](../tests/city/roads/river.ae).
The road rails the entire written or proposed bridge span, including both ends and
stations within the fill limit. The railing opens at a joining road and along a
shared edge. A tunnel uses railings only when its road type sets
`tunnel_railings = yes`. Set `standing_rail_limit` to continue both rails across
up to that many standing stations between railed runs.
The default is zero. The standard ramp allows 14 stations.

A slanted road can meet rock at the edge of a cliff while its center is still
over the gap. The center determines the support for the whole station. A tunnel
can leave stone above a column assigned to the bridge, even when both structures
cover their stations. If the road stops at `clear_over_road` there, cross the
cliff on a straight section along x or z.

A straight road can also meet a bank at the edge of a lane. When the center
hangs over low ground, the entire station has no pins for a fitted earthwork.
Move the line clear of the bank or, before the first solve, grade the assembly so
the center stands within the fill limit. Capture the new ground and solve again.
Once a road records that center, it keeps the original survey across captures.

Check the full width and height of the clear space over the deck in the finished
plan. Across a level trench, a bridge can carry the road while rock blocks both
approaches. The plan reports AE4361 at the first blocked cell in each lane column.
Use a tunnel through the high ground or adjust the line. A fitted earthwork can
cut a standing grade.

### Removing a bridge before a road edit

Try the road edit with the bridge in place first. If the road stops at a block
whose indexed builder carries it, check the named element in the design. The
index gives its name and the `carries` reference identifies the road. Check that
the element is a bridge and that the proposed road still has room for its supports.

1. Restore the last built road design. On the bridge alone, set `remove = yes`.
   Solve stale elements and inspect the plan. AE4173 blocks the build while a
   span is uncovered. Check each station range against the bridge being removed.
2. If those are the only spans that will lose support, temporarily downgrade
   AE4173 on that road. The downgrade covers every uncovered span on the road.
   For the `river_road` example, use a separate design file.

   ```ae
   downgrade river_road {
     code = "AE4173"
     reason = "The crossing is out for a width and alignment change."
   }
   ```

3. Check the plan again and apply the bridge removal. Capture the result, solve
   stale elements and check that the repeat plan has no writes.
4. Edit the road. Solve, inspect every uncovered span again and build. Capture
   and check the repeat plan after each edit. For example, widen from 7 to 9
   blocks, then move the line from z40 to z44.
5. Set `remove = no` on the bridge. Solve and build, then capture and check the
   repeat plan. When AE5470 reports the unused downgrade, remove its declaration.
   Check that the final plan has no uncovered spans or writes.

### Moving a road through a built tunnel

If the road stops at a block placed by the tunnel that carries it, restore
the last built road design and check the plan.
Taking out a tunnel can return rock over the road or leave the proposed line
blocked by restored stone. Check the intended route on a separate copy of the
world before changing the built road.

If the stop names ground cut or filled for the last tunnel build, the tunnel
needs to read the hill at that spot again. Try the move in two stages.

1. Move the road line clear of the altered ground. Solve stale elements, check
   the plan and build.
2. Move the road back to the intended line. Solve stale elements again, check
   the new plan and build.

### Bridge decks and road handovers

A bridge with `carries` leaves the road's deck, steps, curbs and railings to the road.
A bridge with its own `path` draws its deck from its kit. The shipped kits use a top slab
for the curb on level runs and a full block (`curb_step`) on the high side of each step.
A local kit can add the same role beside `curb`.

For a fitted bridge that stays under a replacement road, keep the original
road, bridge and earthwork through the handover. For example, start with
`arch` carrying `west` and `fits = [west, arch]` on `grade`.

1. Add `east` on the same line. In this example the new kit changes the
   asphalt and the wall railings to bricks. Set `remove = yes` on `west`,
   change `arch` to `carries = east` and set `fits = [west, east, arch]`.
2. Solve `east`, then `west`, then `arch` and finally `grade`. Verify the
   claims and apply the plan. A new deck color below an unchanged wall can
   stop the next solve if the deck and railing have different builders.
3. Recapture and solve stale elements. Check that the supports and
   surrounding ground are unchanged. A fitted earthwork can report
   `AE5008` where a support already stands over its guarded fill.
4. Set `fits = [east, arch]`, delete `west` and archive its three files.
   Solve again and check the plan for any remaining work.

To take out the last road and its fitted bridge, set `remove = yes` on both
`west` and `arch` in the original example. Keep `carries = west` and
`fits = [west, arch]`. Solve all three elements and apply the plan together.
Recapture and solve again. Check that the supports and deck are gone, the
original ground is back and the plan has no more writes. Keep the names
through these checks.

To end a hanging footpath at a raised sidewalk, put the path's last block beside the
sidewalk. The walking surfaces must meet with a step of at most one block. Extending
the path onto the sidewalk can give "The crossing blocks the walk" even at the same
height. Shorten that end by one block to keep the two faces touching.

The fill and cut counts estimate the change from the original bearing surface to the pin
one block below the deck in each standing column. They use the first survey at stations and the
saved column runs elsewhere. Cut includes the blocks the deck replaces, up through any
raised strip or step. The review shows how many of the cut blocks the deck replaces.
A road flush with the ground can replace the topsoil without an earthwork when the block
below supports it. A road one block above solid ground already rests on it.

The road needs an earthwork if the bearing surface lies below the pin or ground stands
above the deck's highest layer in a standing column. The clearance check can also find new rock
above a built road. The review calls for a cut there while retaining the first survey's
counts. List the road in the earthwork's `fits` and solve it after accepting
the road. Earthworks also grades the surroundings. Without that work, an unsupported deck
can remain in the air with only warning `AE4091`. Plan against the same capture. After the
build, solve again against the new capture and ownership index.
For a climb to a bridge, see [Grading a bridge approach](routes.md#grading-a-bridge-approach)
for the room a grass bank or retaining wall needs.

When a street gives back grass and then covers it, the road keeps the original
grass block even if it turns to dirt under the paving or a fitted fill. Lifting
the street away restores the saved block. Natural grass that the street never
wrote can also turn to dirt under it. With no saved original there, the dirt can
remain after removal and the assembly still settles with no further writes.

If you put a grass block back into a cut by hand, Earthworks can leave it there
on the next solve. This happens when the block matches the original, the cut
keeps its level and another cleared cell in the column shows the cut ran.
Break the block to reopen the cut.

Widening a built road over a fitted grade can give a different result from
building at the wider width on the original hill. The road keeps its first
survey where it already covered the ground. At a new edge it can record the
graded surface and the air above it. For example, a cut can replace stone
with grass and clear the dirt above. The wider road can then record grass
and air where a fresh solve would record stone and dirt. The formation rows
can agree even when the saved ground claims differ. Narrowing a street and
returning to its former width can likewise leave different soil under the road.
In the valley example, a change from 13 to 11 and back left buried dirt where
the first build had stone. Withdrawing the road restored the original ground.

To start from the original hill, keep the road in `fits`, set `remove = yes`
and solve and build the withdrawal with the earthwork. Capture the restored
ground and solve again before setting the new width and `remove = no`. Keep
the accepted ground record, receipts and ownership index through both builds.

When a rise of soil or rock continues through the finished top of a curb or
sidewalk, it buries that strip. When an edit lowers a built sidewalk to a curb,
the solver checks the original ground beneath the indexed paving.
Fit an earthwork to cut the ground there or adjust the road's height. The cut must
cover both the soil and any plant growing on it. The road leaves those blocks for
the earthwork, which keeps their originals when it cuts them. Check the grade's
report for rows outside its areas. Plants on intact dry soil or rock above a gap
over a curb can stay when the road needs no cut there. Drive strips and walks on roads
without a drive strip still need the full clear height.

The same check applies when a built street gives back soil from its raised
sidewalk over another street's curb. List both roads in `fits` and include the
shared border in the earthwork areas, or adjust the lines to keep the curb clear.

The road leaves a sugar cane stack together when its soil and stems stay in
place. If paving would replace the soil under a sapling with a growth stage,
the solve stops before clearing the sapling. Move the line to keep its support.
The road can still hold and return ordinary flowers and flowering azalea above
the paving.

When a raised road gives back grass or mycelium directly under a held placement,
it lays dirt there and keeps the original in its ground record. The first solve
that exposes the cell restores the original. Ground already standing there stays
in place. Kit paint, including grass under a fixture, keeps its specified block.

When the deck replaces grass marked `snowy=true`, the road keeps the grass and
the snow above it together. It records the exact layer count from 1 through 8.
A path or curb clears the snow above the paving. A raised sidewalk can occupy
that cell too. Moving or withdrawing the road returns both original states.

When you remove a built junction and a street still covers the same soil, the
street keeps the original soil and the cleared pink petals or marked snow
above it. Keep the ownership index and receipts for the paving. Removing the
last covering street returns the soil before the plant or snow.

If the capture shows snow on `snowy=false` grass or without support, move the
line or correct the ground and capture it again. The game sets the snow mark
when it places snow, so a return could change unmarked grass. A fresh layer on
built paving can also stop the solve, even at the original thickness. Check the
world and the ownership index before clearing it and capturing again. A raised
walk that replaces snow needs known support in the capture. A lower snow layer
must have all eight layers to support another.
Snow on a bank above the deck can still block the lane even with a fitted cut.
Adjust the line or height to leave the bank intact, or grade the bank separately
and capture the result before solving the road.

The surface can hide a cavity under a thin roof. The review checks the pin in both the
saved column and the current capture. If either shows missing support, it names the first
place to check. Fill any gap below the deck or move the road. A surface grade can leave
an underground cavity open.

The solver clears trees and plants by Earthworks' rules. It records both halves of a
two-block plant when the deck covers the lower half or clears the whole plant
immediately above the deck. Covering the upper half alone
stops the solve. When a road moves, the history restores the ground it covered,
including a log under a deck block or a plant that can stand again. The other blocks
of a felled tree stay gone. A house in the way stops the solve and names the block.

To lay the same street again after an applied withdrawal, keep the street in the
earthwork's `fits` and set `remove = no`. Keep the accepted ground record, receipts
and ownership index. Use a fresh capture and run `ae solve --assembly roads --stale`. Accept the street
and its earthwork before planning. This also works if the previous solve stopped on
grass built by the fitted earthwork. The road checks the live builder and the full
state of each plant it clears for headroom, including the direction and flower count
of pink petals. The fitted earthwork can return those plants on the next withdrawal.

After moving a street, its former cut can return a plant where the new deck now
needs a block. When you lay the street again after withdrawal, the road keeps that
plant's exact original if it paves the cell or clears it immediately above the
new paving. The solver checks the live builder, the plant and its soil against
the new guards and claims. It also checks the earlier plant guard if you solve
again before applying the plan.
You can set `remove = no` as soon as you have a fresh capture of the applied
withdrawal. Where the road gave back air and the earthwork restored a plant,
the solver also checks the withdrawal's exact guard on the former paving.

On a climb, a plant cleared immediately above a curb or sidewalk step stays in the
road's ground record. If the deck rises into cleared grass, a flower or a patch of pink petals, the
keeper can return the original soil below it in the same edit. The old paving must
still match the saved block and the ownership index. On the way down, the keeper
checks the returned soil against the saved column and clears its own paving while
keeping the plant for a later withdrawal. Keep the receipts and index through both edits.

A raised sidewalk can also cover cleared grass, flowers or pink petals while the same
road keeps the paving below. You can solve the same raise again before applying it.
The solver checks both saved guards, the original plant and soil, and the indexed
lower block. It needs vacant air above that exact paving and the same two placements.
You can also cancel the raise by returning to the lane before applying it. The solver
keeps the clear and both originals when the same indexed paving remains below vacant air.
The solve stops if the original plant reappears because the air guard no longer matches.
Even matching sidewalk paint needs the road's indexed writes at both levels to prove
the raise was built.
Keep the receipts and ownership index with the saved road.
Lowering the sidewalk clears the upper block again. Withdrawing either layout returns
the original soil and plant, including the saved direction and flower count of pink petals.

A width change or a shared curb can return a plant and its soil to the fitted
earthwork. If the earthwork cuts both away, the road keeps the original plant
in its ground record. The cell stays empty until the plant has support again.
When the soil returns, the road or the fitted earthwork can restore the plant
with its saved properties. Keep the road and its ground files even after
withdrawal while that return is pending.

If a solve after the build stopped with "The restoration of minecraft:grass
would be unsupported" at the old edge on Earthworks 0.1.4, keep the accepted
road and earthwork solutions, their stores, the builder index and the receipt
from that build together. Back up the world. Install Earthworks 0.1.9 and the
matching Roadways, Infrastructure and Engine versions. Update the world lock.

Keep the edited width and take a fresh capture of the built world. Run
`ae solve --assembly roads --stale` with that capture and registry, review and accept the road
and fitted earthwork together, then plan again. Check that the plan leaves
the missing soil and plant alone and that an otherwise settled assembly has zero
writes. If the matching accepted files are missing, recover them from the
backup for that build before solving. Air alone gives no permission to rebuild
the soil.

A move or removal can leave a plant unsupported on the old deck. The solver clears
that plant with a guard on the block it saw. On removal, these clears belong only
to the road detail and its footprint. The withdrawn host stays empty and the clears
create no claim. Solve again after the last build so the history can release the
footprint and any settled restorations before deleting the road.

### Lamps and other parts

Use `std_fixture_street` at width 15 for a street such as `market`. The plain
`std_street` has half-block sidewalks. A bottom slab cannot support a fixture.
The fixture street has a level row beside each curb, leaving two blocks to walk
on. Its 17-wide form, `std_fixture_bridge_street`, adds a railing edge on each
side and keeps the drive, curbs, rows and walks in line. Name the strip in an
Urban Infrastructure `fixtures` element. This row stands every eight stations.

```ae
fixtures lamps {
  carries = market
  slot = fixtures_left
  part = lamp_single
  faces = road
  every = 8
}
```

In your own type, add an edge strip with `fixtures = yes`, a fixed width and
full-block paint. Its position in the strip list puts it beside the curb or
outside the walk. Set its width to 0 to remove both the row and its slot.
Adjust the road width to keep the same drive.

On an avenue, use `slot = median` and `part = lamp_double` to reach toward both
lanes. Solve stale after moving a road. Its fixtures follow the new places in
the same run. A bridge carrying the road lets the row continue across the gap.
Check the bridge proposal or supply a bridge by hand.

If the new lane would run under an old post, the road stops at that post.
On the current Engine, move the road and lamps clear of both footprints first.
Solve stale, build and recapture that move, then repeat for the desired line.
For example, a 15-wide fixture street centered at z = 24 can move to z = 56 and then
to z = 27. The direct move would put the south post at z = 29 over a lane.

| Road type | Slots |
| --- | --- |
| `std_path` | `path` |
| `std_lane` | `left`, `right` |
| `std_street` | `curb_left`, `curb_right`, `walk_left`, `walk_right` |
| `std_bridge_street` | `edge_left`, `edge_right`, `curb_left`, `curb_right`, `walk_left`, `walk_right` |
| `std_fixture_street` | `curb_left`, `curb_right`, `walk_left`, `walk_right`, `fixtures_left`, `fixtures_right` |
| `std_fixture_bridge_street` | `edge_left`, `edge_right`, `curb_left`, `curb_right`, `walk_left`, `walk_right`, `fixtures_left`, `fixtures_right` |
| `std_avenue` | `median`, `walk_left`, `walk_right` |
| `std_freeway` | `shoulder_left`, `shoulder_right` |
| `std_ramp` | `left`, `right` |

The [AEUI 5 host](formats.md#slots-and-lanes) lists every edge and walk
strip under its own name. The place is one block above the finished middle
column, including raised paint, steps and rails. For an even walk, use the
middle column nearer the closest drive strip at that station. If the distances
tie or the section has no drive, use the middle column closer to the centerline.
An even edge uses the right middle column. On a 15-wide fixture street running east at z = 24, the posts stand at z = 19
and z = 29. Their lanterns face the road at z = 20 and z = 28.
A crossing lane, a junction, a narrowed strip, a lost column or a guarded
clear or restoration can leave a gap. Keep the place above a connected
sidewalk clear for travel. A road with no winning drive column keeps its walk
slots empty to leave the walking route open. For example, `std_path` declares `path` but offers no
places there. An edge can still offer places. The review names empty slots
and lost strips. Remove any fixture row that relies on a slot before its last
place goes away.

An Engine part from another component can use `on` and `slot` for a straight,
level row of at least two consecutive places facing along the row. Its origin
is the same first free cell. Put the part's foot at offset `[0, 0, 0]`. A part
designed to start one block above an occupied parapet would float here.
With the current Engine, a split row or a change of height or direction can
give an unknown slot finding for a generic part.
Urban Infrastructure fixtures read the full saved list.

A new road leaves out a slot point where an independent post already stands.
The strip keeps its name and other available points. Move the post and build
that change, then solve the road again to offer the freed point. If the road
already offered that point, a post there needs its direct binding to this road.
Move an independent post away and build before solving the road again.

Fixtures can follow a road by `offset` today. A lamp on a sidewalk or verge can
stay through another solve when the ownership index and receipts show which
element built it and what stood there before. The road leaves the lamp's cells
to that element. After building, solve stale elements and accept the results
together. A block placed by hand still stops the road, as does a block that
obstructs a drive lane or a path's walking surface.

If lamps along one street need the edge of a crossing street for support,
build the crossing before adding the lamps. A fixture solve sees the road in
`carries` and blocks already built. If you plan both streets and the lamps
together, the solve can skip those places as `no_bearing`. Once the crossing
is built, use a fresh capture and run `ae solve --assembly roads --stale`. Review and accept
the results, then plan and build the lamps.

If lamps block a sideways move, first add a `keep` box to the `fixtures` element
that covers all the lamps. For example, on the road-first guide assembly use

```ae
keep = [{ box = { min = [0, 40, 0] max = [191, 140, 191] } }]
```

Solve and build with the road in its old position. Once the lamps are gone,
remove the box and move the road in the same edit. Solve and build again.
A lane can clear grass that its lamps put back when the index and receipts
confirm the exact original plant on soil. The new lamp positions still need
support and room for the parts.

If shortening a street would leave a lamp unsupported, move the lamps off the
old support and build that change first. For a 15-block `std_fixture_street` with lamps
at offset 5, try offset 8 where the ground can carry the posts. Then shorten
the street and return the lamps to offset 5 in the same edit.

The host also lists the winning drive columns at their finished height, including
raised paint and steps. A road with no drive columns declares an empty list.
Withdrawal removes the line and its declarations.

### Upgrade the bridge kits

To move a built world from Urban Infrastructure f2246b8d to c5123be9, back up the world
and work on a copy. Keep the capture, solved files, binding table, private stores, receipts
and builder index together. In `world.lock`, remove the `urban_infrastructure` and `roadways` entries
from both `components` and `libraries`. Install the matching jars from the world directory.

```sh
"$AE_RUNTIME/ae" component add --file "$URBAN_INFRASTRUCTURE_JAR" --file "$ROADWAYS_JAR"
```

The two shipped kits changed. Use Solve stale on the built capture and accept the
reviewed offers for every structure using either kit, including those using the default
and bridges carrying roads. A local copy of a kit keeps its own roles. If you add
`curb_step` to a copy, solve the structures using it again. Solve every road with a
saved detail from revision 9 or earlier before solving its carriers, even if its inputs
still match. The new formation distinguishes a cell cleared to air from a held block.
Solve any changed host before its carrier.

Plan on the built capture. On a climbing bridge with its own deck, check the high curb
at each step and the adjoining parapet. After applying any changes, capture again,
use Solve stale and repeat the plan. Check that the plan writes nothing a second time.

### Upgrade ordinary meetings

Revision 9 changes which road builds a shared column. A bank or planter now leaves
a walk continuous unless it belongs to a drive opening or has `opens_walk = yes`.
A walk with no written `up` can gain a step at a meeting when its paint and
headroom allow it. A jump gives a warning with the finished heights and an edit
for that face. Use `walk_ends` for a deliberate end. Solve the affected roads
again with the built capture and ground history together. Review the handovers, plan
and apply. Repeat the solve and check that the plan is settled before withdrawing
a road. The next solve can return the ground a former meeting covered.

### Upgrade a built road or junction

A road saved in AERD 1 or 2 needs a new solve before planning. Keep its three
solved files and shared stores. The solver reads the old history and writes
AERD 3 with the winning sidewalks that connect to other walks.

A junction saved in AERJ revisions 1 through 3 needs a new solve before planning. Keep its original
formation, solved file and shared stores. The solver reads the old history and writes
AERJ 3, revision 4, with each column's travel or opening status. Review the plan on the
built capture. A roundabout can change at the four compass points of each band.

Keep the solved members, both private ground files, the builder index and receipts
with the capture of the built world. Install the pinned Engine, Urban Infrastructure
and Roadways together. Use the Studio 2.3.0 API with the pinned installer.
Road solutions through revision 15 need a new solve before planning. Revision 16
places fixtures on the inner middle column of even walks. Review the new positions
of any fixtures bound to these slots before applying the plan.
The old AEUI 4 host is stale for planning and slot reads. Use Solve stale on the
built capture, review the new offers and plan again. The solver checks the old
host's binding and recovers the original ground from the saved road and stores.
It writes a new host and updates the road detail to AERD 3. Do not delete a stale
solution to force a solve. For a damaged or unsupported file, restore the
[matching set](formats.md#refusals-and-fixtures) first.

The [offline upgrade test](fixtures/v4/README.md) reopens a built path
with its original receipt and ownership index. It checks the two held plant
halves, a zero-write repeat and the original ground after withdrawal.

The Engine upgrade changes the vanilla pack. Install the pack from the same
runtime as the worker and plan again on a fresh capture. The offline sidewalk
test replaces a snow layer and its supporting grass block in one plan, then
checks the original `snowy=true` grass and the layer after withdrawal. The
solver still uses the saved Roadways ground history for the first block at
each position.

## Checks on a finished road

Before proposing a solution the solver asks the Engine to lower the finished forms.
The check reads the resulting blocks, including clears and restorations. A failed row
stops the solve before it writes anything. Each stop names a road member and marks
the affected place. A median can separate two continuous groups of lanes.

| Check | Stop and what to do |
| --- | --- |
| Span coverage | Each winning hanging base needs one labeled span and no pin. Each winning standing base needs one pin and no span. Check the station heights and solve again. |
| Connected lanes and walk surfaces | A gap, curb or non-bearing block such as a torch breaks the surface. Check the `drive` strips, or the `walk` strips on a road without drive, and use paving or steps for their kit paint. |
| Steps between neighboring lanes | The walking surfaces of two lanes sharing a side differ by more than one block. The height includes layers such as slabs, carpet and snow. A wall or fence can rise a block and a half. Lengthen the climb or adjust the corner heights and strip raises. |
| Clear height | A block stands within `clear_over_road` above a lane or a walk, including the last block of that height. Move the obstruction, adjust the line and strips or fit an earthwork to cut dry ground. |
| Ground and ownership | A change would take a block outside natural ground, vegetation or the road's own work. A built road block needs a matching saved record and the Engine's builder answer or a verified unchanged handover. If a road would take a block recorded by another road outside a handover, the stop names both roads and gives the block's (x, y, z) coordinates. If the index cannot be read, restore the matching receipts and index, then solve again. A block holding data or a player's replacement also stops the solve. Move the line or narrow the road to leave the block in place. If the kit would place a block that can hold data, choose one without data. |
| Water | A change to water, its level or waterlogging lacks a matching declaration. A single open side or water above a clear can let water flow in. Two neighboring sources can also wet a dry slab over solid ground. A dry sponge beside, above or below water can drain it. Use a full block that leaves the water in place or move the line. If a declared change differs from the finished block, check the kit and saved ground record and solve again. |
| Shared columns | The recorded owner differs from the winner by use, rank and name, or a losing road still writes the column. Check the lines, types and heights, then solve the roads again. |
| Connected approaches | A gap, marking, curb or excessive step interrupts a meeting. Open the drive strips, check their paint and adjust the heights or raises. |

The check measures clearance from the highest finished paving, marking or step in
each `drive` column. On a road without a `drive` strip, it checks each `walk` column
instead. Borders and medians marked `edge` can carry decoration. For example, with
the default four clear blocks, a path step at y = 66 needs room from y = 67 through
y = 70. A block at y = 70 stops the solve and marks that position.

For each lane column, the check measures the highest walking surface. It uses
the known shapes of vanilla blocks. For a custom block with no shape information
it assumes a full block. Check narrow or irregular shapes in game before using
them as paving. Replacing a waterlogged block can open a path for water even
when the new block holds the same amount. Check the sides and underside of the
replacement. Keep each stream fed at its old level. An exposed source can
strengthen the stream, and sealing the underside of a wet slab can cut off
a fall. A falling stream can pass an opening on its way down and spill out
where it lands. A dry bottom slab can hold a source but blocks a fall.
When opening a dry cell, the check looks four steps beyond the first outlet.
Water can spread along tied routes. Keep a shorter drop open on the other
side, or leave a solid bank. Capture the outlets too so the check can tell
which route is shorter.
The check may stop a safe change if the only competing outlet would have
to fill a dry waterloggable block first. It needs an open route with both
faces open at the drop. In Minecraft 1.20.1, a dry top slab between two
sources over a pool can fill before the lane opens. Level-one water in
the same spot can become a source. Either change can leave the lane as
the only outlet. The check also rules out a stream if a missing neighbor
could supply the second source. Keep a solid bank or give the stream a
clear downhill outlet, such as a contained fall.

Before moving a built road, save the assembly's design and its `data/`
directory together. After rolling back the move, restore both from that
same copy before solving again. If you keep the newer saved files, the road
may stop at its own paving. A move to a separate location can instead leave
the old paving standing without a warning. Capture the restored area and
check that a fresh solve leaves no block changes to plan.

When running water crosses cells the plan keeps empty, a rollback that takes
more than one tick can fail with `AE6007` (`expectation_failed`). Water can
drain or change level between ticks after the Engine reads it. On the pinned
Engine, rollback accepts grass, mycelium and dirt that turned into one another.
When rollback uses the exact water states it read because soil turned, a failed
expectation at a cell the apply left as air or running water gives `AE6007`
followed by `AE6022` (`changed`). Retry the rollback to read the cells again.
The server writes at most 4,096 blocks per tick. The 20 ms time limit can split
even a smaller rollback across ticks. To take out the build, mark the element
for removal in the design and apply the new plan. See [Take out a built road or
junction](#take-out-a-built-road-or-junction).

If the Engine refuses the forms, check the named cause, the kit blocks and that the
line fits inside the assembly at full width. If a block is missing from the capture,
capture the whole road and the space it needs above the lanes or walks, then solve again.
Matching the paint on an existing block does not give a road permission to change
that block on its next solve. Ownership comes from the Engine's build index. An unchanged adoption can keep a
verified handover of a particular block after its former builder leaves the design.
A change in the captured block or its properties needs a fresh check.

For a cut, the check reads the clearance reserved in the road's formation. A fitted
earthwork can remove dry soil and rock there, including ground it previously placed.
If a move returns soil above the new lanes or walks, the earthwork may cut that soil only
where the yielding restoration matches the original in the giving-back claim.
When a road or junction needs an earthwork, the review says whether any design element
lists it in `fits`. For the first column with surveyed ground above the deck, the review
gives the original bearing block. If the survey shows no such ground, the review can still
point to new ground in the travel clearance.
The solver can read the names of elements that list the road or junction but cannot read
their work areas. Adding or removing a fit makes the road stale. Changing only the areas
of a fitted earthwork can leave the road current.

An earthwork can skip rows outside its areas. Check the full width, height and length of
every required cut, including near the ends, and any fill against the combined areas.
Inspect the plan after solving the earthwork, especially when it reports skipped rows.
The plan checks the blocks left above each winning lane, the walks on a path,
the sidewalks where walks meet and the travel surfaces and opened borders of a
junction. It starts above the highest placed layer and reads through the saved
`clear_over_road` height. An opened junction border
needs at least one clear block. A connected sidewalk needs the same minimum.
A post can still stand on an ordinary curb.

A missed travel cut blocks the plan with `AE4361` at the first occupied cell in each affected
column. For example, if the grade ends at x = 28 and a lane at y = 65 still has soil at
(36, 66, 40), extend the area or add a second earthwork covering the cut. Include the
lane in `fits`, solve the changed earthworks and plan again. The finding also catches
other blocks left in the way. Move the obstruction or adjust the line if it cannot be cut.
A partial fit can pass when the remaining travel space is clear.
A bridge over a trench can leave rock above both approaches. Check the first
blocked cells at each end. Where the road runs through high ground, use a
tunnel for that stretch or adjust the line. Solve the road and carriers
together, then check the plan again.
For a junction fitting, the plan also checks the gaps below and between its
occupied cells, even above the usual clearance.

## Build and check

Use Git, a Java 25 JDK, Python 3.10 or newer as `python3` and the included Gradle 9.8.1 wrapper.
Provision the [pinned Engine runtime](#provision-the-engine-runtime) before running `check`
or `build`. The `assemble` task builds the component without a runtime. The build resolves these
`org.assemblyengine` packages.

| Repository | Packages |
| --- | --- |
| Assembly Engine | `extension-api:0.5.29`, `authoring-api:0.2.19` |
| Assembly Studio | `studio-api:2.3.0`, `studio-testkit:2.3.0` (tests only) |
| Earthworks | `earthworks-authoring:0.1.9`, `earthworks:0.1.9` (offline world) |
| Urban Infrastructure | `urban-infrastructure:0.2.1`, `urban-infrastructure-authoring:0.2.1` |

Earthworks 0.1.9 declares extension API 0.5.28, authoring API 0.2.19 and Studio API 2.0.0.
Urban Infrastructure 0.2.1 declares extension API 0.5.28, authoring API 0.2.19 and
Studio API 2.2.1. Roadways declares extension API 0.5.29, authoring API 0.2.19 and
Studio API 2.3.0. The offline fixture checks each dependency against its own
manifest and loads both with Roadways and the pinned Engine. It also checks the
version of the Urban Infrastructure authoring jar and compares it byte for byte
with the copy inside the component.

The `urbanInfrastructure` pin selects the version and repository. Gradle resolves
both 0.2.1 packages from GitHub Packages. To test an unreleased commit, use a
[staged build](#test-a-staged-commit).

Use `ae` 0.6.0 and Studio 0.6.0 with world format 2. Open the world root in
Studio. The Roadways build uses the published API packages listed above.

### Use GitHub Packages

Set `githubPackagesUsername` and `githubPackagesPassword` in your user Gradle properties, or
use `ORG_GRADLE_PROJECT_githubPackagesUsername` and `ORG_GRADLE_PROJECT_githubPackagesPassword`.
Use a GitHub username and a token with read access to the packages.

From the Roadways root, run the build with the provisioned runtime.

```sh
./gradlew --max-workers=4 spotlessCheck javaQuality build
```

### Use a local Maven repository

Set `apiRepository` to an absolute directory containing all the packages above. This takes
precedence over `urbanInfrastructureRepository`. Maven Central supplies the build tools and
test libraries in both modes.

To prepare the directory from source, use the following commands from a fresh Roadways
checkout. Each build stages packages in its own checkout. The final build uses the combined
repository. Earthworks 0.1.9 builds against extension API 0.5.28, authoring API
0.2.19 and Studio API 2.0.0. Urban Infrastructure 0.2.1 uses the same Engine APIs and
needs Studio API 2.2.1. Stage those two Studio APIs in separate worktrees. Earthworks
needs the older Studio testkit only for its own tests. Roadways needs extension API
0.5.29, so publish that one package from a later Engine commit.

```sh
set -e
sources=$(mktemp -d)
maven="$sources/maven"
mkdir "$maven"
stage_sources() {
  git clone "https://github.com/AssemblyEngineers/$1.git" "$sources/$1"
  git -C "$sources/$1" checkout --detach "$2"
}
stage_sources assembly-engine bea7cefe98e1d346822006459ff35d2e0f31daa5
stage_sources assembly-studio 955228ff4b4622bcd0fbe687acabc3b75975df1e
stage_sources assembly-earthworks 5fc7285322532045803d866ba7d5a6facc30af67
stage_sources assembly-urban-infrastructure 4d26b02e784a0b1f0198b6fc644fb9e36c49d8c2
test "$(git -C "$sources/assembly-urban-infrastructure" rev-parse HEAD)" = 4d26b02e784a0b1f0198b6fc644fb9e36c49d8c2
git -C "$sources/assembly-studio" worktree add --detach "$sources/urban-studio" \
  432f16c983e017802e5fe69db145dae57859df51
git -C "$sources/assembly-engine" worktree add --detach "$sources/roadways-engine" \
  1b92c8edca99cc7e223cef43527488f226b721fd
git -C "$sources/assembly-studio" worktree add --detach "$sources/earthworks-studio" \
  ae387f3a399f6bd1e91e95625b2bec723359d9fc

stage_apis() {
  (
    cd "$sources/$1"
    shift
    ./gradlew --max-workers=4 "$@"
    cp -R build/api-repository/. "$maven/"
  )
}
stage_apis assembly-engine/engine publishAllPublicationsToStagingRepository
stage_apis earthworks-studio :studio-api:publishAllPublicationsToStagingRepository
stage_apis assembly-earthworks -PapiRepository="$maven" publishAllPublicationsToStagingRepository
stage_apis urban-studio publishAllPublicationsToStagingRepository
stage_apis roadways-engine/engine :extension-api:publishAllPublicationsToStagingRepository
stage_apis assembly-studio publishAllPublicationsToStagingRepository
stage_apis assembly-urban-infrastructure -PapiRepository="$maven" \
  publishAllPublicationsToStagingRepository
export ORG_GRADLE_PROJECT_apiRepository="$maven"
./gradlew --max-workers=4 spotlessCheck javaQuality build
```

### Test a staged commit

To use GitHub Packages for the other dependencies, run these commands from the
Roadways root in the same shell as the build. In a separate checkout, first set
`urbanInfrastructure` in `gradle/engine-runtime.json` to the full commit below and
`earthworks` to `0.1.8`. Both Urban Infrastructure packages
take their version from `-Pversion`, using the first eight characters of the full commit.

```sh
set -e
urban=$(mktemp -d)
git clone https://github.com/AssemblyEngineers/assembly-urban-infrastructure.git "$urban"
git -C "$urban" checkout --detach be5c63bad7e73dcf5521964288f9406cd7e67a46
test "$(git -C "$urban" rev-parse HEAD)" = be5c63bad7e73dcf5521964288f9406cd7e67a46
(cd "$urban" && ./gradlew --max-workers=4 -Pversion=0.0.0-be5c63ba publishAllPublicationsToStagingRepository)
urbanRepository="$urban/build/api-repository"
```

For the earlier staged commit, use a separate Roadways checkout. Set
`urbanInfrastructure` in `gradle/engine-runtime.json`
to `a33ab70f40b4c2c8a5487b1ba52af910494ab22f` and `earthworks` to `0.1.8`. This reviewed
commit accepts a build version and uses Earthworks 0.1.6. Provisioning checks that exact
pairing. Roadways still builds and installs Earthworks 0.1.8 with it.

Use the local Maven commands above with this commit in both the checkout and
the revision check.
Replace the Urban Infrastructure publication step with the following commands to
stage Earthworks 0.1.8, the older Engine APIs and Earthworks 0.1.6 first.

```sh
git -C "$sources/assembly-engine" worktree add --detach "$sources/earthworks-engine" \
  e5450da1360ecf7d63f7d951e5db5b5c65450079
git -C "$sources/assembly-earthworks" worktree add --detach "$sources/earthworks-018" \
  b5261c85d10b668be15f75c50d8b364873f68121
stage_apis earthworks-engine/engine publishAllPublicationsToStagingRepository
stage_apis earthworks-018 -PapiRepository="$maven" publishAllPublicationsToStagingRepository
git -C "$sources/assembly-engine" worktree add --detach "$sources/urban-engine" \
  3065746e057dc471004a91a263f7be1edbefc003
stage_apis urban-engine/engine publishAllPublicationsToStagingRepository
git -C "$sources/assembly-earthworks" worktree add --detach "$sources/earthworks-016" \
  6ba6b30e794553de072d864e89446eab21a36467
stage_apis earthworks-016 -PapiRepository="$maven" publishAllPublicationsToStagingRepository
stage_apis assembly-urban-infrastructure -PapiRepository="$maven" -Pversion=0.0.0-a33ab70f \
  publishAllPublicationsToStagingRepository
```

Use the combined `apiRepository` as above, or set `urbanInfrastructureRepository` to
the absolute path of the staged Urban Infrastructure Maven repository and use GitHub
Packages for the other dependencies. The `apiRepository` override takes precedence.

## Continuous integration

GitHub Actions runs [Verify](../.github/workflows/verify.yml) on every push. To run it by hand,
open Actions, select Verify and choose Run workflow. The shared Java workflow reads
[`gradle/engine-runtime.json`](../gradle/engine-runtime.json) and runs `./gradlew assemble`
with the published packages. It stages Urban Infrastructure only for a full commit pin.

It restores or installs the pinned Engine runtime, runs `./gradlew spotlessCheck javaQuality`
and checks that the Checkstyle report covers every tracked Java file. The `checks` job runs
`./gradlew build -x roadTest`. Branch pushes and manual runs also run `roads-1` and
`roads-2`, each with one part of `roadTest` on the same commit. A push to `main` runs
only `checks`. First get all three jobs green on the exact branch commit, then
fast-forward `main` to it. A merge commit or a direct change on `main` would bypass
the road tests.

Run Studio host discovery, screenshots and live sandbox gates separately. Verify leaves
those checks to manual runs.

## Provision the Engine runtime

The [runtime pin](../gradle/engine-runtime.json) names the Engine and Studio installer commits,
the vanilla pack digest, the Earthworks and Urban Infrastructure releases.
From the Roadways root, run these commands to get fresh source checkouts and install the
runtime. Studio 0.6.0 (bcaa64e6) selects Engine 0.6.0 (aff29fe0) for Roadways. Provisioning
checks those revisions and the installer selection. For Urban Infrastructure 0.2.1,
the checkout and tag `v0.2.1` must resolve to
`4d26b02e784a0b1f0198b6fc644fb9e36c49d8c2`. Provisioning checks its build against
Engine aff29fe0, Studio installer 4f32d4cf, the vanilla pack digest and Earthworks 0.1.9.
Urban Infrastructure was built with that installer, and Roadways keeps bcaa64e6.
The older releases and the staged commits need `earthworks` set to `0.1.8`.
For Urban Infrastructure 0.2.0,
the checkout and tag `v0.2.0` must resolve to
`2f9892563c6e4d1a6a29624b3710e78030bf858c`. Provisioning checks its build against
Engine 9fc6bcc4, Studio installer 5619299d, the vanilla pack digest and Earthworks 0.1.8.
The staged commit be5c63ba and the earlier commit 77213ddb were built with
Engine bea7cefe, Studio installer
955228ff and Earthworks 0.1.8. Provisioning checks their original runtime path and
pack digest against that build.
For Urban Infrastructure 0.1.0,
both the checkout and the tag `v0.1.0` must resolve to
`8ea78d4c19ad27d9d5f9a76cbfcbca053c876b83`. Provisioning checks its original Engine
3065746e, runtime path, Studio installer 432f16c9, vanilla pack digest and Earthworks
0.1.8 against the reviewed release. The earlier staged commit a33ab70f uses that
same runtime with Earthworks 0.1.6.

```sh
set -e
sources=$(mktemp -d)
for repository in assembly-engine assembly-studio assembly-urban-infrastructure; do
  git clone --no-checkout "https://github.com/AssemblyEngineers/$repository.git" "$sources/$repository"
done
pin() {
  python3 -c 'import json,sys; print(json.load(open("gradle/engine-runtime.json"))[sys.argv[1]])' "$1"
}
git -C "$sources/assembly-engine" checkout --detach "$(pin revision)"
git -C "$sources/assembly-studio" checkout --detach "$(pin studioInstaller)"
urban=$(pin urbanInfrastructure)
case "$urban" in
  *.*) urban="refs/tags/v$urban" ;;
esac
git -C "$sources/assembly-urban-infrastructure" checkout --detach "$urban"
python3 tests/provision.py "$sources/assembly-engine" "$sources/assembly-studio" \
  "$sources/assembly-urban-infrastructure"
```

The default path is the pin's `path` below your home directory. To install elsewhere, set
`AE_RUNTIME` to an absolute path ending in the full Engine revision before provisioning.
Keep it set for the build. To use an existing installation, point `AE_RUNTIME` at its
directory. The checks verify the installed revision, the launcher, the jar inventory
and hashes, the Java executables and the vanilla pack against the installation record.
For a candidate runtime, put the pinned Studio checkout's
`tools/engine-runtime/candidate-profile.json` at `candidate.json` in the runtime copy.
The checks compare the ordered module path, jar hashes and launcher hash with the
reviewed profile. They check the vanilla pack separately against the Roadways pin.

## Offline checks

Run `./gradlew --max-workers=4 fixtureSite` to install a fresh world in `build/fixture`.
It includes the three components, the vanilla physics pack, the Urban Infrastructure and
Roadways libraries, a flat synthetic capture and the test-only marker component. Installation plans
the empty assembly first, then enables the marker component and adds `roads/first.ae` and `roads/second.ae`.
The tests solve on private copies. For an empty design, copy `world.ae`, `world.lock`,
`roads/assembly.ae` and `.ae-world/format.json` into a new folder. Include the
`components`, `libraries`, `registry` and `snapshots` directories under `.ae-world/`.

The registry and snapshot IDs are SHA-256 digests of their canonical JSON bytes.
Use the filename stems from `.ae-world/registry/<id>.json` and `.ae-world/snapshots/<id>.json`
as `--registry` and `--snapshot` respectively. Replay saves a new snapshot under its
own digest and leaves the earlier capture available.

`./gradlew --max-workers=4 check` runs the Python tests and the Engine checks. The loader
must refuse a deliberately forbidden marker. The two markers solve with `ae solve --assembly roads --stale`,
then `ae plan --assembly roads` must give two exact writes. The harness replays the plan into a later snapshot
and uses the Engine's receipt and index code to record the simulated build. `ae check` must
report `landed`. An individual solve for `roads.first` then sees the other marker as its neighbor's
builder and its own stone through `ownBlocks`. The next plan gives two `AE5007` findings
for unchanged markers and no writes. A final stale solve has no work.

A separate fixture asks for the original block at a third marker point. The Engine guards
the individual solve and both offers in the stale review. The harness checks the full review
with `ae check-solve`, verifies that an incomplete or reordered set is refused, then
accepts the checked files and confirms two stone writes and one clear.

The [shared city check](../tests/city/README.md) runs once during `check`, independently
of the road suites. Run `./gradlew --max-workers=4 cityTest` on its own to compare two
fresh solves and verify that replay leaves no writes after one more stale solve.

Run `./gradlew --max-workers=4 roadTest` to solve a curving, climbing street with a
fitted earthwork, replay the build, move its corner and check the second plan for
writes. The same task checks vegetation and restoration, house stops, repeated
payloads, removal and bad inputs. It checks the owner of every shared column against
the saved details and walks the combined lanes on the planned blocks. Crossings, T
intersections and a ramp run in one and two design files in both solve orders. Three
roads run in all six orders. A road that loses its entire deck gives `AE5007` for
setting no cells. A high pass without earthwork gives `AE4091` on the unsupported
upper road. The task runs during `check`.

With no selection, `roadTest` and `check` run roads, tapers, junctions, marked
junctions, roundabouts, grids and routes in one worker pool. Each suite runs the
methods declared on its own test class. The six individual tasks below remain
available for local runs. Use `-x roadTest` to omit all seven suites from `check`.
To reproduce the two Verify road jobs separately, run

```sh
./gradlew --max-workers=4 roadTest -ProadPart=1/2
./gradlew --max-workers=4 roadTest -ProadPart=2/2
```

Both jobs discover the same unittest cases. They use the elapsed seconds in
`tests/road_times.json` to assign the longest cases first to the part with the
smaller total. Full case IDs break ties and the first part wins a tie in totals. New
cases use the median time until measured. The runner tests compare the combined
case IDs against full discovery to catch missing or repeated cases.
The initial times came from installed runs with three workers on macOS,
using Java 25 and the branch compiler settings. To update them, run
`ROAD_TEST_TIMINGS=1 ./gradlew --max-workers=4 roadTest -ProadWorkers=3`
and record the seconds by full case ID, such as `grid.Grid.test_level`. The
original Roads entries use bare method names. Times only affect scheduling.

Road tests run up to two cases at once, capped by Gradle's `--max-workers`.
Use `-ProadWorkers=1` for serial execution or set a different positive limit.
Each case copies the fixture into a private directory and removes it after the
test. Pass comma-separated unittest names to `-ProadTests` to select cases.
Use a unique bare method name, `Roads.test_name` or `roads.Roads.test_name`.
Use the class or full ID when a method name appears in multiple suites. A class
name selects its whole suite. Repeated selections run once. Choose either
`-ProadPart` or `-ProadTests` for a run.
For example, run two cases in order with

```sh
./gradlew --max-workers=4 roadTest -ProadWorkers=1 \
  -ProadTests=Roads.test_partial_capture,Roads.test_repeat_lowered_road_before_apply
```

The offline fixture, city, road, taper, junction, grid, route and terrain checks use a
temporary copy of the Engine launcher. After clearing inherited Java options
and the classpath, it sets `-XX:TieredStopAtLevel=1` for short-lived CLI processes
and solver workers.
On GitHub Actions branches other than `main`, each active Python test worker
reuses one JVM for offline commands and receipt recording. The host uses the
installed module path, Serial GC and a default heap limit of 256 MiB. Set
`AE_PLAN_MAX_HEAP` to override that limit. Separate plan processes retain the
installed launcher's 6 GiB default and the same override. The host uses
`-XX:TieredStopAtLevel=4` for standard compilation over its lifetime.
The level and rolling grids and the two large interchange cases use the normal
launcher and a separate receipt helper even in warm runs. With multiple workers,
the runner finishes the other cases and closes their hosts before running these
cases one at a time.
Each solve starts a separate solver process that inherits tier 1 through
`JDK_JAVA_OPTIONS`. The fixture closes its hosts at exit. A lost
response or timeout fails the command and the next call starts a fresh host.
Manual GitHub runs on `refs/heads/main` use the installed launcher with standard
optimization for every command and run the receipt helper separately.

Local runs use a fresh process per call by default. Set `ROAD_JAVA_HOST=warm`
to compare reuse with `ROAD_JAVA_HOST=cold`. GitHub Actions chooses by ref
regardless of this setting. Live gates and direct launcher calls stay separate.

Each part prints the full ID and elapsed seconds for every case alongside the
unittest results. Set `ROAD_TEST_TIMINGS=1` for the same output in local runs.
To time the same cases against one installation, set `AE_RUNTIME` to the pinned
runtime and run from the repository root.

```sh
./gradlew --max-workers=4 fixtureSite
set -- Roads.test_partial_capture Roads.test_repeat_lowered_road_before_apply \
  Roads.test_disjoint_roads_repeat_and_remove Roads.test_a_new_lane_takes_a_built_street_column
for mode in cold warm; do
  for workers in 1 2; do
    time env ROAD_JAVA_HOST="$mode" python3 -E -B tests/roads.py "$AE_RUNTIME" build/fixture \
      --workers "$workers" "$@"
  done
done
```

An earlier comparison of separate CLI processes used the pinned runtime and measured elapsed time and
child process CPU time in seconds. The four cases produced identical SHA-256
digests for all 21 files under `data/solved` and `data/stores` before cleanup.

| JVM | Workers | Elapsed | Child CPU |
| --- | ---: | ---: | ---: |
| Standard | 1 | 38.03 | 153.39 |
| Tier 1 | 1 | 53.45 | 73.28 |
| Tier 1 | 2 | 27.07 | 72.31 |
| Standard | 2 | 37.03 | 168.32 |

Run `./gradlew --max-workers=4 :authoring:test` for the member-only meeting tests.
They use 1,000 pairs of roads with varied widths, uses, ranks, slopes and directions.
Each side solves independently and both must agree at every shared column.

Run `./gradlew --max-workers=4 taperTest` to solve tapers with the installed worker.
The tests inspect the planned edges, sidewalks, median and markings, build a
slanted climb in an offline capture and exercise the stops for a short or hanging
taper.

Run `./gradlew --max-workers=4 junctionTest` to solve a crossing, a T, a slanted
crossing and a five-arm meeting. The task checks lane connectivity, rounded walks,
pins, claims and the change of owner on a built crossing. It moves a road and
checks the new outline and restored sidewalk in an offline capture.

Run `./gradlew --max-workers=4 markedJunctionTest` to solve the three marked
crossing types at a crossing, a T and a slanted crossing for both traffic sides. The
task checks painted offsets, the turned parts and their clearance. It builds
representative examples in private captures, then checks the plans for
confirmations only. It also exercises a shared crossing on a straight, a slant
and a bend, a raised crossing, a custom type and refusals for missing or unsafe
parts. The three PDFs in `build/junctions` show the 18 layouts from the saved
solutions.

Run `./gradlew --max-workers=4 roundaboutTest` to solve and build a three-arm
lane, the four-arm library roundabout, a five-arm fountain square and a larger
ring with an avenue. The task checks the island layers, curbs, walks, splitters,
lane connections, markings and parts. It retries a small ring at the reported
radius and one block below. The vector plans in `build/roundabouts` show the
solved columns and placed parts.

Run `./gradlew --max-workers=4 gridTest` to survey and build a six by six street
grid on level and rolling terrain. It checks all 36 crossings in each offline
capture and the result of bending, deleting and restyling streets before building.

Run `./gradlew --max-workers=4 routeTest` to review and plan routes in private
offline worlds. The cases check route choices, protected ground and the drive
and walk connections to named roads. Use `-ProadTests=Routes` with `roadTest`
to run the same cases in the shared worker pool.

The helper `build_snapshot` in `tests/fixture.py` takes the runtime, private fixture world root,
original snapshot id and an unblocked, unstaged plan with writes. It returns the new
snapshot id and the receipt id. The receipt finishes at the selected capture's tick and
the new snapshot advances by one tick. If the plan retains an earlier snapshot, the
helper runs `ae plan --assembly roads` with the plan's registry and the selected capture and requires
the same plan ID and path. Warnings such as `AE5007` are allowed when the manifest
is unblocked. The replay uses the captured predecessor at each cell
and keeps the original capture. The index helper runs only in a marked offline world.

## Component layout

The distribution is `build/libs/roadways.jar`. It holds `component.json`, the engine classes
and two nested jars under `META-INF/assembly`.

| Project | Entry | Compile dependencies |
| --- | --- | --- |
| `engine` | `roadways.Engine` | Extension API and Urban Infrastructure engine exports |
| `authoring` | `roadways.authoring.Library` | Engine part, Extension and Authoring APIs, Earthworks and Urban Infrastructure authoring exports |
| `studio` | `roadways.studio.RoadwaysStudio` | Studio API |

The host supplies the APIs and the other components. The Engine follows the full chain of
`requires` for both engine and authoring exports. Roadways names `urban_infrastructure`,
which already requires `earthworks`, so the authoring worker can use `GroundHistory` and
`Formation` directly.

All three jars use fixed timestamps, sorted entries and uncompressed storage. The build
checks the descriptor, compares two assemblies byte for byte and tests the Studio module
with the published testkit. To compare separate builds, run the same command from two
clones of one revision and compare their `build/libs/roadways.jar` files with `cmp`.

## Install in a world

Use the pinned Engine runtime with extension API 0.5.29 and authoring API 0.2.19. Set
`AE_RUNTIME` to its directory and `ROADWAYS_JAR`, `EARTHWORKS_JAR` and
`URBAN_INFRASTRUCTURE_JAR` to absolute paths to the component jars. In a new empty folder,
create a world named `town` with one assembly named `roads`. Choose bounds that
fit the design and the capture. Install the components and vanilla physics
pack from the world root.

```sh
"$AE_RUNTIME/ae" world create town --assembly roads --dimension minecraft:overworld \
  --min 0,-64,0 --max 191,95,127
```

Set `uses` in `world.ae`. The dimension and inclusive bounds belong in
`roads/assembly.ae`. Put design files in `roads/` and kits in `roads/data/kits/`.
The Engine records the world identity in `.ae-world/format.json`. From the
world root, a road named `garden_walk` in the assembly has the full name
`roads.garden_walk`. The design can use the short name for local references.

```sh
"$AE_RUNTIME/ae" component add \
  --file "$AE_RUNTIME/packs/vanilla-1.20.1/vanilla-1.20.1.jar" \
  --file "$EARTHWORKS_JAR" \
  --file "$URBAN_INFRASTRUCTURE_JAR" \
  --file "$ROADWAYS_JAR"
```

For a plain road, `world.ae` can keep `uses = ["roadways"]`. For a street with an earthwork,
it can keep `uses = ["earthworks", "roadways"]`. Install all three components in either
case. Before adding a bridge or tunnel, set `uses = ["earthworks", "urban_infrastructure", "roadways"]`
and run Solve stale again. Review the new offers. Adding a carrier or changing its
stretch makes the road it carries stale.

A design file can include `settings roadways {}` and road types. Use a registry
and snapshot for the assembly's bounds to compile the design and confirm that
the Engine loads the component.

```sh
"$AE_RUNTIME/ae" plan --assembly roads --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
```

Run `./gradlew --max-workers=4 typeExamples` to check the [type contract](types.md)
and the [plan fixtures](fixtures/v1/README.md#road-plans). This check also runs
during `build`. It plans nine road types, six junction types, ten interchange types
and the settings in a temporary world. It then adds the sample roads, midblock
crossing and interchange and checks their Inspector members with `ae serve`.
The combined plan must report `AE3005` for the three unsolved roads and `AE3003`
for the dependent junction and interchange.

To select another installed world with an assembly named `roads`, set `WORLD` to its absolute path.

```sh
python3 tests/types/check.py --ae "$AE_RUNTIME/ae" --world "$WORLD" \
  --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
```

## Copy a road type

Installing Roadways locks its library. A road can name any of the nine types
in [roads.ae](../library/roads.ae). Leave `kit` out to use
[`roadways:kits/plain.aekit`](../library/data/kits/plain.aekit). A kit must supply every
role the type uses, including its step and railing, even on a level road.

To make a street with a solid line, copy just the `road_type std_street` block into
`market.ae` in your assembly. Rename it `road_type market` and change `off = 3` to
`off = 0` in its `lines` record. Point the road at your copy.

```ae
road market_street {
  line = [[8, 64, 16], [72, 64, 16]]
  width = 13
  type = market
}
```

The [type examples](types.md#type-examples) give widths, minimum radii and maximum
grades. The freeway's radius of 48 and grade of 1/16 and the ramp's grade of 2/25 come
from Fynn's Fabricator criteria. The other numbers are starting points. Tune the strips,
markings and limits in your copy. A road's width must be odd and leave at least one block
for a strip that omits its width.

To change the blocks, copy the plain kit to `data/kits/market.aekit`, edit its roles
and add `kit = "kits/market.aekit"` to the road. Use block IDs distinct from the
assembly's natural ground so Earthworks can tell built blocks from terrain.

## Four roads of your own

Copy the contents of one example directory into the assembly folder, keeping its
`data/kits` directory. Each example defines a type in `type.ae`, uses it on
`approach` and meets a `std_street` named `street`. The four examples reuse
those road names. To combine them, give each road a distinct name and update
the bridge's `carries` reference. Use a separate location for each meeting.

Start with level ground at y = 64. The street runs toward increasing z.
The approach runs toward increasing x, so its left edge faces smaller z.
Solve the street and approach, then the bridge where present. Review the
plan, apply it and check the receipt against a fresh capture.

For the towpath and parade, the street's right sidewalk spans x = 29 and 30.
Start each approach at x = 31 so its bank or garden stays outside the street
and the sidewalk runs uninterrupted. Set `up = 1` on each walk strip. The
finished walks meet the sidewalk face to face. The full walk stands half a
block above the sidewalk at x = 31, a step you can take without jumping.

### Canal towpath

People walking beside the canal use the wooden path, with a stone bank between their feet and the water.

[Type](examples/towpath/type.ae) · [Kit](examples/towpath/data/kits/towpath.aekit) · [Road](examples/towpath/approach.ae) · [Street](examples/towpath/street.ae)

Cut a canal from x = 32 through 115 and z = 20 through 39, with its bed at
y = 58 and water up to y = 63. The road runs along z = 42. Its first strip
reserves one block for a stone brick bank at z = 40. The walk takes the
remaining four blocks in oak planks at z = 41 through 44. The water stays
beside the bank.

### Parade

Pedestrians can take either brick path along this broad walkway, with a three-block strip of oak leaves between them.

[Type](examples/parade/type.ae) · [Kit](examples/parade/data/kits/parade.aekit) · [Road](examples/parade/approach.ae) · [Street](examples/parade/street.ae)

Give the left walk six blocks and the middle edge three. At width 15 the
right walk gets another six. The kit plants a hedge of persistent oak leaves
between the brick walks. The garden's `up = 1` repeats its paint above the
deck, so the hedge fills z = 41 through 43 at y = 65 and 66. Both walks
meet the raised street sidewalk on either side of the hedge.

### Skywalk

People crossing between the two buildings walk on glass above the gap, between blue glass railings.

[Type](examples/skywalk/type.ae) · [Kit](examples/skywalk/data/kits/skywalk.aekit) · [Road](examples/skywalk/approach.ae) · [Street](examples/skywalk/street.ae) · [Bridge](examples/skywalk/bridge.ae) · [Supports](examples/skywalk/data/kits/bents.aekit)

Place two buildings at x = 23 through 30 and x = 73 through 80, both
spanning z = 36 through 48. Give each a floor at y = 65, a roof at y = 76
and openings at z = 40 through 44, y = 66 through 71. In the west hall,
leave natural ground at y = 65 across the five-block-wide passage so the
approach stands on it. Lower the ground between the buildings to y = 54.
The raised street sidewalk meets the glass walk at x = 22 and the walk
reaches the far doorway at x = 73.

The type has a three-block walk between two edges and no drive strip.
The first eight stations run through the west building. The remaining
42 hang above the gap, so the bridge starts at station 8. The road kit
gives the walk a glass floor at y = 66 and blue glass railings at y = 67.
The bridge kit supplies the masonry supports beneath the walk.

### Loading apron

Drivers pull up beside the raised platform where workers load goods, with a broken yellow line marking the edge of the lane.

[Type](examples/loading_apron/type.ae) · [Kit](examples/loading_apron/data/kits/loading_apron.aekit) · [Road](examples/loading_apron/approach.ae) · [Street](examples/loading_apron/street.ae)

Reserve four blocks on the right for a raised loading walk. The remaining
five form a lane. Put a line at `at = 1` on that lane to mark its right edge,
next to the apron. The yellow stripe runs two blocks on and two off.
Count from x = 24 through the meeting. The first full dash beyond the
street falls at x = 32 and 33, along z = 42.

## Proof terrain

Run `./gradlew --max-workers=4 proofTest` with the pinned Engine runtime. The task copies
the fixture's lock, components and libraries to a temporary world for each distinct ground.
It stores the registry and snapshot, runs `ae plan --assembly roads` and requires no findings or cells.
`check` runs this test and the terrain tests. Cases that share a snapshot share its plan.
The printed digest identifies the exact snapshot. The cases describe what later slices
will prove when their designs are ready.

[The terrain generator](../tests/proof/terrain.py) uses whole chunks with a one-chunk margin
around the assembly. Synthetic ground starts at x and z zero. Its surface is grass over dirt
and stone, with bedrock at y -64. The following sizes are in blocks inside the margin.

| Ground | Size | Source |
| --- | --- | --- |
| `level` | 160 by 160 | Flat at y 64 for meetings and street details |
| `slope` | 128 by 96 | A rise of one block every twelve along x, with two oaks and tall grass |
| `hill` | 144 by 128 | A diagonal rise from y 60 to 70 |
| `river` | 224 by 96 | A river at x 36 through 67 and a ridge at x 112 through 175 |
| `valley` | 256 by 192 | A valley sixteen blocks deep at x 128 |
| `freeway` | 320 by 320 | Flat at y 64 with room for the diamond and both freeway positions |
| `grid` | 224 by 224 | Flat at y 64 for six streets each way |
| `rolling` | 224 by 224 | Low hills rising from y 60 to 68 |
| `canal` | 128 by 96 | Water at y 63 beside a level bank |
| `city` | 480 by 384 | The river and ridge with space for a grid and an interchange |
| `route-3` | 352 by 336 | Private terrain around a road crossing, not in the repository |
| `ridge` | 192 by 288 | Private terrain around a ridge, not in the repository |
| `water-ridge` | 240 by 288 | Private terrain farther east, with water below the ridge, not in the repository |

### Private terrain

Set `AE_ROADWAYS_TERRAIN` to the directory holding the three private JSON cuts. Keep it
outside the checkout. With the variable unset or a cut missing, the test prints which
case it skipped. A nonexistent named directory or a changed cut fails the test.
[The reader](../tests/proof/real.py) checks size and SHA-256 before loading.

The cuts come from offline copies of the region files. Each gives the highest natural
ground and any higher water level in each column, measured from the stored blocks.
The snapshot uses those heights with the same soil and rock layers as the synthetic
terrain. It excludes builds, plants, underground cavities, entities and block entity
data. Coordinates start at zero in the capture, including its margin. This preserves
the slopes and water for route trials. It does not reproduce the finished world.

### Cases

| Case | Snapshot | What it must show |
| --- | --- | --- |
| `crossing` | `level` | A crossing in two files has one owner per column and connected lanes. |
| `tee` | `level` | A lane opens the raised curb at a T. |
| `slant` | `level` | A slanted crossing and a slanted T connect in either solve order. |
| `wrong-height` | `level` | A three-block difference stops the solve and names the change needed. |
| `three-roads` | `level` | Three roads settle one meeting in every order. |
| `ramp` | `level` | A ramp matches its parent road until their decks part. |
| `taper` | `level` | The wider road tapers into the narrower one. |
| `signals` | `level` | Taking signals out restores the meeting before and after building. |
| `roundabout` | `level` | The ring and island fit the four approaches. |
| `crosswalk` | `level` | A crossing fits in the middle of a block. |
| `lamps` | `level` | Lamps stand by sidewalk slot clear of lanes. |
| `moved-lane` | `slope` | A lane on fill moves six blocks, then leaves, restoring the ground. |
| `climbing-bend` | `hill` | Slab steps around a bend leave no gaps or double steps. |
| `river-ridge` | `river` | A bridge and a tunnel carry one road, with railings on the bridge. |
| `viaduct` | `valley` | A merging ramp shares its deck edge and both bridges solve again. |
| `diamond` | `freeway` | Moving a freeway twenty blocks moves followers and leaves a detached ramp. |
| `grid` | `grid` | Six streets each way make 36 crossings without junctions. |
| `rolling-grid` | `rolling` | The same grid settles on rolling ground. |
| `route-valley` | `valley` | A found line keeps its limits and costs less than a straight line. |
| `towpath` | `canal` | A towpath meets a street beside water. |
| `parade` | `level` | A planted middle strip works as type data. |
| `walkway` | `valley` | A carried walkway has railings and no lanes. |
| `city` | `city` | The shared assembly solves twice with the same bytes. |
| `route-3` | `route-3` | Route 3 and its interchange fit the real ground. |
| `ridge` | `ridge` | A found route crosses the real ridge within its limits. |
| `water-ridge` | `water-ridge` | A second route deals with a ridge and water. |

## Draw a road in Studio

Use Road in the Roadways toolbar or command palette. Place corners in order or enter
each point as x, y, z. Finish the drawing, then choose a road type and set the width
in the Inspector. The new road starts with the lane preset in
`authoring/road-preset.properties`. It uses a seven-block deck and four-block radii at
inner corners. The build checks the preset type against `library/roads.ae` and compiles
the values into the authoring worker.

A point on a captured road takes the deck height there. Enter a height to override it.
The preview reports the limiting contact, giving a clash priority over a clear column.
After Finish, check the written heights at the top of Roadways in the Inspector.
For a single overlap between straight, level decks, it shows the gap and whether
the decks join, clash or pass over each other. Bends, slopes, possible tapers and
incomplete designs can leave the result uncertain. Use Undo to take back the drawing.
The solve checks the finished structures and their clearance.

Select a road and click a written meeting in Top, or use its action in the Inspector
with Space. A saved meeting in the key or profile can also open the question when it
matches the current design. The question fills in the roads and point. Choose the
junction or interchange type, then click Review. An interchange also needs a road type
for its ramps. Save open files before reviewing, then accept the proposed changes
separately. A stale or uncertain saved mark can still frame the road.

Open the Inspector for the selected road, then use Type to edit its current type
or choose another local or library road type. Save all design files before reviewing
a type edit or copy. For a locked library type, enter a new
name and review the copy and the change to this road together. Kit opens the road's
kit in Studio, where a locked kit offers a local copy. Solve previews the command
for the selected road. Review the proposed changes before accepting them. Solve stale
asks Studio to solve every out-of-date element. Use Show stop to locate a refusal.

A Type draft survives changes to the road width and surrounding text. If you change
the type block itself or switch to a different type, copy the draft before closing
the editor. Studio blocks review until the original type returns or you reopen Type.

Use ordinary design files for local types. Studio omits symbolic links from the
assembly's file list and refuses direct reads through them, even when the target
is inside the assembly. Locked definitions take precedence.

Studio 2.3.0 checks the file type before opening a directory to avoid a JDK-8392711
double close that can interrupt a save. Roadways also checks each directory candidate
with a zero-byte read before listing it. The catalog skips unreadable designs and
directories when Studio gives an ambiguous read error. Replacing a directory with a
file between Studio's own check and open can still trigger the bug.

The Inspector shows the strips from left to right, the effective limits and the
accepted road's length and stretches. The last solve stays labeled when the road
changes. Current results show the tightest curve and steepest climb. If the saved
detail is damaged or unreadable, the Inspector offers recovery steps and keeps Type
and Solve available.

## Add a junction in Studio

Use Junction in the Roadways toolbar or command palette. Add roads by name or
choose Pick from view. Studio starts with any active roads you selected. Pick
one road for a midblock crossing or several for a meeting. Studio suggests
a single meeting at a common height. For level roads running along X or Z,
it also checks where their widths bring them into contact.
Enter or adjust X, Y and Z for a different place, an ambiguous crossing or a
single road. The solver checks the actual deck and finds the fitted center.

Name the junction and choose a type from the pictures. The pictures show the
settings of local and locked types. Save your designs and review the new
`<name>.ae` file. Close the design tabs for the junction and its roads before
accepting the Solve stale review. Studio runs that batch from the saved files.
Select the junction in World or use Go to element. To change the crossing,
choose Type and review the new choice, then solve again. For example, replace
`std_signals` with `std_roundabout` on a crossing with room for the ring.

Use the Roadways Type action to see only junction types. Studio 2.3.0 also
lists roads, bridges and other elements in the Inspector's Junction type
field. If you save a road type there, such as `std_lane`, the solve stops.
Choose a junction type, save and solve again.

The Inspector shows the type, the meeting point and each arm with its road.
Design preview shows the written approaches until Studio can read a current
junction core and verify each written corner against the saved road walks.
Rounded roads and older walks without corner stations keep the design preview.
Solve a selected junction to
see its stop reasons and use Show stop to locate a reported box. If the report
is no longer available, rerun Solve for the selected junction.

## Take out a road or junction in Studio

Select a road or junction and choose Take out. Review the change to
`remove = yes`. Before solving, edit each active junction that names a departing
road to drop it, or mark that junction for removal. Removing a junction gives
the roads back the plain meeting. Remaining roads take over shared columns
and ground returns where nothing else covers it.

Keep the element under its current name. Use Solve stale, review the results
and apply the removal. Recapture and solve again with the name still present.
Check the restored ground, the successor's claims and a plan with no further
writes. Remove remaining references, including any `fits` entry. Only then delete
the element and archive its solution files outside `data/solved/`. Keep the
shared ground store, receipts and ownership index. See the
[road removal steps](types.md#road) and
[junction removal steps](types.md#junction) for the files and the order
of a rename.

## Survey a grid in Studio

Choose Street grid in the Roadways toolbar or command palette. Enter the names of
road types in the design or a locked library. The initial values match the six by
six example above. Choose Draw box and mark an empty area. For the example, type
`11, 50, 11` as the first corner and enter 113, 113 and 31 for the width, length
and height. Run the survey and compare the proposed streets with the assembly in Review.
Use Top at the reported road level to see the full widths. If the survey stops,
use Show to locate the problem. Studio offers the last confirmed settings again
until you close the world. Accept the roads, then use Solve stale to solve them
together and review the results.

## Check Studio

Run the headless checks with `./gradlew --max-workers=4 :studio:check`. To test the
installed host, build `:installDist` in the Studio checkout at
`bcaa64e61799d1008414e87e7265fdcd2f2c5712`. The same checkout supplies the
Engine installer. With that runtime and the dependencies above, run these checks from Roadways.

```sh
./gradlew --max-workers=4 -PstudioCheckout=../assembly-studio :studio:studioDiscoveryTest :studio:studioHostTest :studio:studioGuardedRouteTest :studio:studioScreenshots :studio:studioGuardedRouteScreenshots
```

Run `:studio:studioGuardedRouteTest` to exercise guarded acceptance and rejection,
including adding a required point with the pointer and keyboard. Run
`:studio:studioGuardedRouteScreenshots` after `:studio:studioScreenshots` to capture
placement, the Inspector and both sides of the route review on the map and profile.
The general screenshot task clears the shared output folder before it starts.

The tests use the installed Studio API and open private copies of `fixtureSite` off
screen. Inspect the three themes in `studio/build/screenshots`. The host tasks report
a skip if the installed Studio jars are missing.

To check that Studio 2.2.0 rejects Roadways before asking for consent, build
`:installDist` in a separate Studio checkout at `b6c818cc4692bb92b006a80e530fb9311e8fb680`
and point the rejection test at that checkout.

```sh
./gradlew --max-workers=4 -PstudioCheckout=../studio-22 :studio:studioRejectionTest
```

## Manual sandbox gate

Run gates locally. CI runs the offline tests and leaves live gates to a manual run.
Use the pinned runtime and the build dependencies above, a local Docker socket and a
clean Engine checkout at the revision in `gradle/engine-runtime.json`. Run the gate
from Roadways. Each run builds the Minecraft 1.20.1 sync mod with the Engine wrapper
from a private archive of the pinned commit. Ignored jars in the source checkout stay out.

```sh
engine=/absolute/path/to/assembly-engine
python3 -B tests/gate.py run --engine "$engine" --case markers
python3 -B tests/gate.py run --engine "$engine" --case roads --leave-up --walk
```

The gate rebuilds `fixtureSite` and uses a private copy with a fresh registry, snapshots
and real Engine receipts. Docker starts a fresh world in `roadways-gate`.
The [marker world](../tests/gate_cases/markers.json) declares its seed and terrain, including
a layer of water. The gate compares all captured cells to this source before planning.
The server uses the pinned image in `tests/gate_sandbox.py` and publishes only
`127.0.0.1:25610` for the game and `127.0.0.1:25611` for sync. A name, port or sandbox
directory collision stops the run. Only Engine apply and rollback edit blocks.

Run one case at a time. The marker case's first plan places two stones. Each survey must
then report its own stone through `ownBlocks` and its neighbor through `Problem.builders`.
The next plan clears the first
stone and places it on the other side of the second. After each apply and rollback the
gate waits for game ticks and compares every cell of the captured chunk, including
water and waterlogged blocks. It rolls back the receipts in reverse order and checks the
whole area against the start.

After every road, meeting or junction apply, the gate checks the final capture for
open drops. It uses the plan's surface and edge owners, including confirmations, to
find the paving. The gate verifies the complete cell pages and block registry against
each plan manifest. The saved junction solution identifies fittings above the deck.
The gate looks up to three blocks outward in each cardinal direction.
A wall or paving within one block of the starting height closes the edge.
The check follows level shoulders and half steps. A drop of three blocks or more
from the last walkable surface fails the gate. The check uses the actual slab
tops and the registry's sturdy faces. Water and grass give no support.
The result records the paving counts by owner and every open direction under
`edges`. To repeat the check on a saved capture, pass the applied plan directories
in order from the world with its final solutions to
`python3 -B tests/gate_edges.py "$snapshot" "$plan"`.

With the pinned runtime and `fixtureSite` ready, run `python3 -B tests/gate_offline.py`
to rehearse the road, handover and junction cases on private captures. Use `--case roads`,
`--case handover` or `--case handover-cut` for a single walk. Each step reports the
write count, open edges and repeat writes.

The [roads case](../tests/gate_cases/roads.json) starts on flat ground at y = 64. It
captures 36 chunks, x = 0 through 143 and z = 0 through 63. The first plan builds a
13-wide `std_street` around a radius 12 bend, a fitting earthwork and five straight
examples. The second moves the street 46 blocks east. Each solve runs twice on the
same capture and design before the gate accepts the second offer. It checks the
offers' fingerprints and compares the staged files byte for byte, including the stores.

The street rises from y = 62 in the cut to y = 67 on the fill. The grade extends
to x = 0 and z = 0 to leave six columns for the cut to meet the level ground.
With `fill_slope = 1/2`, the first bank column at the high end reaches y = 66,
two blocks below the raised sidewalk. The bank steps down to y = 65 for the
next two columns, then meets the original grass at y = 64.

After each apply the gate checks the receipt, the full capture and the water diff. It
measures the street's lane continuity, slab steps, cut and fill, and checks the five
level surfaces. Every lane must have four clear blocks above its top, including
above slabs. Fill must reach the original ground. On the move the gate compares
every height of the old street and its earthwork, including the slopes beyond the
deck, with the initial capture. It solves twice again against the built world and requires
a plan with no writes. The formations and host projections must stay stable across
the first apply. The moved street can retire restored ground claims on the second.
The only allowed findings are `AE5007 nothing_written` for the five unchanged examples
on the move and all seven elements on the settled plans.

### Road meetings

The [meeting designs](../tests/gate_cases/) use the same level world and a 96 by 96
capture. Each road has its own design file. Run one case at a time. For a walk,
disconnect and run `python3 -B tests/gate.py down` before starting the next case.

```sh
python3 -B tests/gate.py run --engine "$engine" --case crossing --leave-up --walk
python3 -B tests/gate.py run --engine "$engine" --case tee --leave-up --walk
python3 -B tests/gate.py run --engine "$engine" --case slant --leave-up --walk
python3 -B tests/gate.py run --engine "$engine" --case ramp --leave-up --walk
python3 -B tests/gate.py run --engine "$engine" --case taper --leave-up --walk
python3 -B tests/gate.py run --engine "$engine" --case wrong-height
python3 -B tests/gate.py run --engine "$engine" --case handover
python3 -B tests/gate.py run --engine "$engine" --case handover-cut
```

Omit `--leave-up --walk` for an automatic rollback. Use `--leave-up` alone to
inspect from above. Each retained case prints camera positions and a route.

| Case | What to inspect |
| --- | --- |
| `crossing` | Walk south from `40 66 20` to `40 66 60`. Cross both mouths at road height. Follow the street east through the break in its markings. |
| `tee` | Turn east at `40 66 40`. Check the open north curb and the continuous raised walk on the south side at z = 46. |
| `slant` | Follow the street southeast from `24 66 26` and the lane northeast from `24 66 54`. Check the diagonal edges and both openings. |
| `ramp` | Leave the freeway at `24 66 40` and walk southeast to `72 66 72`. Look for a continuous surface through the shoulder. |
| `taper` | Walk east from `20 66 40` to `60 66 40`. Check how the raised walk at `32 67 34` ends at the low curb by `40 66 37`. |
| `handover`, `handover-cut` | Inspect the final sidewalk at x = 40 and x = 46, z = 34. Look south from the short lane at z = 22 toward the restored ground at z = 26. |

The gate runs each stale solve twice on the same inputs. It checks each offer,
including the shared store left by the preceding road, and compares the staged
bytes before accepting the second set. It compares the saved decisions with the
[strip maps](../tests/gate_layouts.py) and the plan's actual writers. It checks every
deck layer, the original ground records, support down to bedrock and four clear
blocks above the surface. It walks the measured lanes by shared faces and verifies
the Engine ownership index against the receipt and the fresh capture. The gate
compares `index verify` with the full record count and `index diff` with the live
records. It checks the indexed owner of each shared deck write.

The two handover cases put both roads in one earthwork. They build at y = 67 on
fill or y = 63 in a cut. The lane moves six blocks east, then shortens to z = 22.
The gate checks the old and new mouths at every step. After withdrawal it requires
two separate surfaces. It checks every height of each vacated column. In the fill
case the first three columns by face distance from the deck have grass at y = 66,
65 and 65. In the cut case only the first column changes, to y = 63. Beyond these
banks the ground must match the initial capture, including at z = 26 in the gap.
Each occupied layer keeps its first road's claim through the move, withdrawal
and settled solves. A road that first covers an existing slope records the
block observed there before the solve. The earthwork still owes the initial
terrain when the road leaves. The result records each keeper, the original
state and the number of layers continuously occupied since the preceding solve.

Each successful build requires a landed receipt, an exact comparison of the full
capture and a fresh set of solves with no further writes. Only `AE5007 nothing_written`
for the named elements is allowed on the settled plan. The result records shared
votes, actual plan writers, the keeper and writer of transferred cells, measured surfaces and
the settled job IDs. Rollback checks each prior capture and the initial world.

The `wrong-height` case expects both solves to stop at the three-block difference.
It checks the advice to raise west or lower east by two blocks to join, verifies
that the outputs and the world stayed untouched and records both stops. There is
no plan or apply for this case. It cannot retain a world for a walk.

Each run prints the path to `build/gate/runs/<id>/result.json`. The file records pins,
component digests, plans, receipts, snapshot IDs, surveys, cell differences and water
changes. Add `--wrong` to markers or roads to expect water in a dry corner outside the plan. This run must
fail with a difference at `[15, -59, 15]` for markers or `[143, 65, 63]` for roads
and still restore the world. The road result also records both job IDs and file hashes
for each repeated solve, the measured surfaces and the settled plans.

Use `--leave-up` to visit the final build in spectator mode. Add `--walk` to join
in adventure mode instead. The gate checks the server's visitor mode before the
first plan and records it in the result. A walk needs a retained build and cannot
be combined with `--wrong`. The command prints the address and camera positions.
Disconnect before cleanup. The result stays `rollback_pending` until you finish
from the same checkout with the same runtime.

For the road walk, start at the low end near `52 62 13` and follow the white line
east and around the bend to `82 67 43`. Look at the slab transitions, the sidewalk
and the earthwork where the street leaves the cut. Visit the five level strips to
the east, from the brick path in the north to the avenue with its green median in
the south.

```sh
python3 -B tests/gate.py down
```

The gate checkpoints its plans and receipts before and after each apply. The `down`
command refuses an active run. After an interruption it checks ownership, uses the
Engine's receipt store to recover any outstanding applies, verifies rollback and
removes the sandbox. An interrupted run stays failed. If rollback cannot be verified,
the sandbox and private world stay available for recovery.

## License

Apache License 2.0. See [LICENSE](../LICENSE).
