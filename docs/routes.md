# Routes

A `route` finds one road through a set of points. It owns no blocks. The
builder can compare a longer way around a hill with a shorter way through it
before saving the line. The [road plan](formats.md#road-plans-aerp-1) holds
one line, `main`. The ordinary road that follows it handles construction.

## Design example, version 1

This example uses the `market` type from [the street example](types.md#a-street).
The points are in x, y, z order. The box keeps the road out of a garden.

```ae
route orchard {
  through = [[24, 65, 32], [144, 68, 32], [224, 65, 96]]
  type = market
  width = 13
  avoid = [
    { box = { min = [72, 60, 24] max = [88, 82, 40] } }
  ]
}
```

| Member | Meaning |
| --- | --- |
| `through` | Required positions in travel order. Give 2 to 64 distinct columns inside the assembly. Each y is the exact deck height. |
| `type` | Required `road_type`. Use its strips, markings, `min_radius` and `max_grade`, including their defaults. |
| `width` | Required positive odd integer in blocks. The full width must fit the type and assembly as for a [road](types.md#road). |
| `avoid` | Optional list of up to 64 records, each with one required `box`. Omission means no extra exclusions. |
| `start_road`, `end_road` | Optional direct references to active roads at the first and last points respectively. |
| `choice` | Optional choice of `follow_ground` or `favor_shorter`. Leave it out for the first search. |
| `road` | Optional unused local name for the first road proposal. Defaults to the route name followed by `_road`. |
| `solved` | Implicit AERP 2 plan. The Engine supplies the file. |

Name a road at an end to join it or pass over or under it. The point must
share a deck column in plan with that road. Check the actual heights and
clearance across the overlap under the [meeting rules](types.md#where-roads-meet).
Keep the written point exact. Reject a missing, removed, unsolved or mismatched
road, including a road following this route. Only named roads contribute
solved inputs. Ordinary road solves check other meetings when the road
follows the plan.

At a shared written end with the same height and opposite terminal legs,
apply the [ordinary taper rules](types.md#where-roads-meet) if the proposed
road is wider. Use its type's taper length and keep the taper on standing
ground. Check the actual narrowed band, with its shifted strips and steps,
against the boxes, protections and named roads. The full band must first fit
the assembly and host ranges.

For the same type, use its strips at the named road's written width. For
another type, check the saved band against the full written walk. Each offset
must show a consistent strip so the solver can recover the widths and uses
without reading another type. If the saved band is clipped or ambiguous,
stop only when a fit needs that continuation. A crossing still uses the saved
deck. A wider named road checks its own taper when it solves again.

Check each connected overlap separately. A lane ending on a sidewalk must
reach a drive surface, and each drive strip in a taper must have an opening
to the continuation. A walk-only continuation can open a drive strip at a
clear face between the lane and the path. Check that face even on standing
ground and when the proposed road is the path. The drive wins the shared
column, so the walk must reach it from outside the lane's footprint. A raised
border or a step of more than one block can close the opening. Check the
drive approaches on both sides of a meeting,
including the adjacent stations where the grades diverge or a drive takes
over an edge. Use the saved walking height of each named drive surface,
including a slab. A hanging walk on either road
needs a usable crossing. Use the named road's saved blocks to check bearing
and walking height. A hanging station anywhere on a named road brings its
standing approaches into the check. Compare every open face with the surface
that remains there after the crossing, including the path beyond the last
shared column. A proposed road has no kit yet, so use the nominal top of
each strip and the occupied layer of a step. The following road checks the actual paint, any rail
openings and the finished surfaces. A separate crossing above or below another
deck needs clearance.

## Choosing a line

Run both searches on every solve. Compare the best valid line for each
preference. When the lines differ in the way they travel or the structures
they need, give both descriptions in the same order. Under each description,
show the `line` and `radius` members for that road, even in the first preview.
For example, a search across a lake can offer a 152-block detour with no
bridges or an 88-block crossing with 50 blocks on bridges.

The detour goes around the lake.

```ae
line = [[72, 66, 140], [64, 67, 132], [40, 67, 108], [40, 67, 84], [56, 65, 68], [72, 67, 52]]
radius = [0, 24, 24, 0]
```

The crossing runs straight between the same ends.

```ae
line = [[72, 66, 140], [72, 67, 52]]
radius = []
```

To adjust a line by hand, copy both members into a `road` with the route's
`type` and `width`. The positions are the fitted corners in travel order.
There is one radius per inner corner, including zero for a sharp corner.
A line with just two ends has `radius = []`.

Set `choice = follow_ground` for the first road or `choice = favor_shorter`
for the second, then solve again.

Use the actual differences. If length and structures tie, show the
estimated cut and fill or the first place where the lines differ. A shorter line may cross a valley on a bridge.
Report length, estimated cut, fill, tunnel and bridge distances, tightest
curve and steepest grade even when the estimates are zero. Show the fitted
score and that of the direct line through the same points under each
preference. If the direct line fails, give the reason instead. The road and
structure solves check the real spans, supports, portals and clearance before
building.

If both lines are distinct and `choice` is absent, stop with the comparison
and instructions to set `choice` and solve again. This preview writes nothing.
With a choice, show both results and identify the selected line in the normal
review. The builder can refuse the offer, change the member and solve again.
The Engine returns one stopped report or one solution. It has no selector
for competing proposals.

If both searches give the same walked deck and support runs, show one line.
For example, “The road is 304 blocks long, with an estimated 0 blocks in
tunnel and 0 blocks on bridges. Estimated cut is 0 blocks and fill is 0 blocks.
There are no turns. Its steepest grade is 0.00%. Its cost is 6080.00 with
follow_ground. The straight line costs 6080.00.”
Either choice can use it. If just one preference yields a valid line, offer
it without requiring a choice. If the written choice is unavailable, stop
with the reason and the other line's figures and members. The builder can
change or remove `choice` and solve again. Never substitute the other line
silently.
If neither works, identify the first unreachable point and the limiting
condition. A bounded search can fail even where a different line would fit.

## Drawing a route in Studio

Open a design file and choose Route in the Roadways toolbar or command
palette. Click points in travel order or use Enter drawing coordinates and
type x, y and z in blocks. Finish the drawing with 2 to 64 distinct columns.
A new route starts with the same road type and width as a new road. Choose a
road type and set the width in the Inspector. For a list limited to road
types, save the design and choose Type in Roadways. Select a type, choose
Use type and review the change. Studio's general element tiles also list
other kinds.

With the route selected, choose Avoid box. Draw opposite corners and check
the bottom and top before finishing. Repeat to add another box. Use Route
again to redraw the required points, including any new points in order.
This changes only `through`. The chosen type, width, preference, endpoint
roads and boxes stay in the design.

Cancel drawing discards the open draft. Solve starts a separate search.
The Inspector shows completed work while it runs. Cancel search requests a
stop without accepting a result. If the search finishes before cancellation,
use Reject changes to keep the saved line.

## Studio Inspector

Select one route and use Solve. The Inspector shows the written preference,
required points, exclusions and named endpoint roads. The saved line lists
its corners and radii in travel order. An exact point can hold a corner in
place. A rounded control corner at the same coordinates does not hold it.

A stopped search shows its comparison separately from the saved line, even
when it has no blocked cells. Change Preferred line and solve again to
request a different fit. A rejection keeps the accepted line. After an edit,
the previous line stays visible while Studio marks it stale.

The Inspector displays the accepted solve report while its complete saved
file matches the current result. The report supplies the figures and
alternatives. After reopening the assembly or solving elsewhere, solve again
to review those figures. Accepting a first road proposal requires a Studio
host that supports guarded reviews.

## Reviewing the walk

In Review, read the length, tunnel and bridge estimates, steepest grade and
comparison supplied by the solver. Use Before and Proposed to switch sides.
The map follows the measured stations around each bend. The through shape
still describes the current design. The labels on the earlier walk number the
points held by that solve.

Choose Route profile in the palette or open the Profile tab. Distances count
horizontal blocks from the start. Heights are block coordinates for the deck,
original bearing and water. Missing ground or water leaves a gap. The chart
and map switch together. Leaving review closes the comparison. Reject changes
to keep the earlier saved line.

An older plan may have only written corners and radii. Its Before side has
no measured walk. Solve again to obtain one. The previous proposal history
still applies.

## Ground and exclusions

Use the stored snapshot and the [road settings](types.md#settings). Read
tracked block states, including waterlogging. Find the first rock or soil
from above using Earthworks' natural ground rules. Record water above that
bearing, including water in plants. Keep the original ground for the whole
search, including candidates away from the last line.

Read the shared `ground.aer` and `ground.aeground` files together. Verify their
binding, checksums, height interval and [ground records](formats.md#saved-roads-junctions-and-ground).
Use the first survey at a recorded station and the verified original runs
in a recorded column. Check captured changes against saved evidence and
ownership where needed. A road's deck, fill or cut must never become a new
hill or valley. On unrecorded columns check ownership of the bearing, the layer immediately
above it and each observed non-air state above the bearing. Check every cell in each occupied and clearance interval for downstream
ownership, including air and stone under the bearing. Batch these queries
and check at most 524,288 distinct positions. A downstream owner without
a matching original stops the search. On untouched columns
use the capture. Stop on missing or contradictory evidence for changed ground.

A built bridge can stand below the saved deck, including at a standing
abutment. Use the original run there only when the Engine identifies the
live builder and its `firstBlocks` answer matches the saved state with all
properties. Check that the bridge carries a road following this route, that
the road and type match the accepted record, and that the bridge's written
stretch includes the road's winning deck column. The bridge cannot explain
an unrelated placement, a missing original or a block the builder no longer
owns. For a railing that has connected after placement, require the saved
writer's live block and verify the captured predecessor through Earthworks.

A tunnel cut can leave air above the deck with no builder or first block.
Use the original run only where a written tunnel carries the matching
following road, above a winning deck column within its travel clearance.
The Engine's `originalBlocks` answer must match the saved block and all
its properties. A crossing, a missing original, an outstanding road write
or a different standing block cannot use this exception. The answer
confirms the original state of the clear and gives no authority to write.

A downstream earthwork can explain a fill or a cut only if it lists the
following road in `fits` and the changed cell lies inside a written area.
A bridge that only crosses the road cannot use this rule, even if the assembly
lists its material as natural ground.

When fitting the approaches, list the road and each bridge whose supports
reach the areas in `fits`. A held bridge block can take the place of a guarded
fill. The repeat plan reports AE5008 for those skipped fills.

If a required cell is missing, stop the whole search and give the inclusive
box to fetch, at least the missing column over the needed height range.
Unknown ground cannot be priced as air or treated as a reason to choose the
other route. Cache observations for this solve only.

Keep each candidate inside the inclusive assembly bounds. Check all three axes
against every `avoid` box and the protections returned for the route.
Reserve the full deck, including edges, raised strips, steps, the standing
pin and required clearance. Include the cut or fill between a standing pin
and its bearing surface. A blocked edge rules out the line even when the
center is clear. Check again after fitting. The Engine supplies protections
for the target alone. The road and later construction plans must check their
own exclusions, including any protection that allows the route alone.

## Grading a bridge approach

The road's fill estimate covers its own width. Check the ground outside
both edges for each standing row. A narrow area with `fill_slope = 56`
can leave three blocks of exposed dirt directly under a sidewalk.

For a grass bank, start with `fill_slope = 1` and leave room for the slope
to meet the old ground. For a three-block drop on level ground, allow
three columns beyond the edge for the steps and another for unchanged
ground. Measure again down the bank and beyond the ends. Falling ground
can take much more room. Include the full height of the work. A fitted
surface at the area boundary must already match the ground there.

If the bank would run into water, a bridge support or the assembly boundary,
try a retaining wall. Solve the wall beside the standing stretch and add
it to the same `fits` list as the road and bridge. For example, on a straight
approach, use `type = std_retaining` and place the path two columns out
from the road edge, with `top = line`, `faces = back` and `returns = 0`.
Run the paths in opposite directions so both backs face the road. Follow
the climb and check the wall's fitted heights against the road pins.
Leave room for the whole footing and an unchanged border. In one fit,
the path ran two blocks below the deck and the last wall row met the
first stone row of the abutment. The work needed five columns beyond
each road edge and one beyond each end.

Inspect a cross section at the highest fill and at both bridge ends.
Check the grass steps or masonry all the way down, the shoreline where
fill reaches water and the clear space beneath the deck. Read the plan
for water changes before building. After building, capture again, solve
stale and check for further writes.

## Search and fitting

Search successive pairs of points in order. Start with a forward grid along
the larger horizontal displacement, using x on a tie. Use steps of about
eight blocks, 25 lateral slots at eight-block spacing and a height range
from 16 below the lower end to 16 above the higher end, clipped to the assembly.
Allow the last step to reach the exact destination. Follow the direct
course with the grid when the lateral displacement exceeds its reach.
Keep heading and previous rise in the state. Price changes of heading and
grade, vertical travel, standing cut and fill, and hanging spans. Use the
type's grade to restrict rises. Check every transition against the limits
and sample across the width. Apply the bridge water clearance to every
sampled column. The grid estimates the cost of a bend.
Use longer steps for gentler grades. For routes over 256 blocks, sample
the center at each advance and the sides at the end of each step.
Beyond 512 blocks, sample the center just before the end of each step
and the center and sides at its end. Check every fitted column regardless of the sampling interval.

Keep the first equal-cost arrival in fixed order by layer, lateral slot,
height, heading and rise, with increasing values within each. Use checked
integer or exact rational arithmetic for the search, comparisons and ties.
Keep the same order across machines. Time and memory availability never
decide which line wins.

Fit the longest viable chord from each anchor, with at most three blocks
of lateral error and 1.25 blocks of height error at intermediate samples.
Also try keeping the changes in heading and grade. Preserve each `through`
point as an exact anchor. A turn at such a point must still meet the radius
limit. On a right-angle turn between axis-aligned legs, try a diagonal
through the exact point with rounded approaches on both sides. The
point itself stays on a straight run. A valid rounded approach remains
available even if the grid misses it. Use radius zero for a straight
change of grade. Try common turn
radii 24, 16, 12, 8 and 6 in descending order, skipping values below the
type minimum. Include the minimum itself, even when it exceeds 24.

Lay the complete [walk and deck](types.md#corners-and-heights) for each fit.
Check the actual station heights, grades, steps, width, corner radii,
clearance, water, boundaries and exclusions. Keep the center at least
two blocks above water and the outer columns above water. On a bridge,
leave at least `clear_over_water` clear blocks between the water surface
and the lowest deck layer in each column. The default in
`settings urban_infrastructure` is six clear blocks. Over water at Y62,
the deck must start at Y69 or higher. A setting of zero keeps the road's
minimum heights at the center and edges. Report the smallest gap
across all wet columns and the smallest under the bridge deck.
The bridge solve checks the room for its carrier and supports.
Count standing columns with water below the pin separately. Their fill
can reach water, so check the earthwork and shoreline before building.
Leave room for a layer below every deck base inside the assembly, including a
hanging deck. Check the actual deck, pin and clearance for water and waterlogging
even when a rock layer hides a wet cell below the surface. For a standing
column, verify every cell between the bearing and pin, including air
above open water. The pin itself must stay dry. A hanging column has no
standing pin. Verify that the
walk reaches every required x, y, z in order. Reject a bridge wider than 33 blocks.
Measure clearance above the highest occupied layer, including a railing.
A bridge has no standing pin or tunnel cut to clear rock in that space.
Apply the road's exposed railing and walking checks. Include the railing
in the height of the lower deck at a crossing. On a hanging road with no
drive strip, all usable cells of each adjacent group of walk strips must
connect to one another and reach both ends, even in an unrailed tunnel.
A hanging edge needs
room for the rail and a usable travel surface. Tunnels use the type's
`tunnel_railings` setting. A narrow path can still stand on dry ground.
Keep the widest passing radius for each fit. Compare the two fits with
the direct line between successive points when it passes the same checks.
Use the lowest fitted cost for each preference. Prefer a gentler chord
or a simpler fit with equally gentle curves over a run fit when its cost
is within 1% of the run. A cheaper direct line still wins. Break ties by the
largest minimum turn radius, then fewer corners, then chord fit,
run fit and direct line in that order. A line with no turns ranks ahead of
a curved line when comparing radii.

## Costs and limits

The weights are fixed. Designers choose a line and can adjust the points,
type and exclusions. Compare scores only within one preference.

| Preference | Length | Cut | Fill | Vertical travel | Bridge | Tunnel | Turn | Grade change | Span start |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| `follow_ground` | 20 | 5 | 5 | 12 | 80 | 100 | 65 | 24 | 180 |
| `favor_shorter` | 20 | 1 | 1 | 20 | 2 | 3 | 90 | 40 | 40 |

Length counts walked intervals, including the individual axis steps on a
diagonal. Classify each interval at its destination using the road's
standing limits. Water or low ground calls for a bridge. High ground calls
for a tunnel. Count the starts of contiguous runs of each kind. Measure cut
and fill in standing columns to one block below the deck, and divide each
volume by the road width for scoring. Count side columns that need
separate support for the later road review. Count turns, sum the absolute rises and
falls, and count changes between adjacent signed grades. Multiply
each quantity by its weight and add. Use the steepest absolute grade between
corner stations, displayed as a percentage rounded to two decimal places.

Bound each solve before allocating. Allow at most 4,096 blocks of total
horizontal travel between requested points, 8,388,608 grid states across
the legs per preference, 67,108,864 attempted transitions from individual predecessor states per preference,
524,288 surveyed columns and 16,777,216 block-state reads. Bound the
fitted walk to 8,192 stations and the deck to 262,144 columns, within
the ordinary road and Engine limits. Check width against the assembly's
horizontal span before fitting. Limit each fit to 268,435,456 units of
work, measured as the corner leg sum plus one, times the width cubed.
Stop on exhaustion with the point,
the limit and a suggestion to split the route. For a terrain limit, report
the full column where the search stopped and the destination of the leg
under study. At a required point, report that point itself. Never return a partial
answer or call exhaustion an impossible grade.

Report completed work during ground reads, search layers, fitting and
deck checks. Poll for cancellation between these units and within long
loops. A canceled solve leaves no proposal. For an unreachable point,
give the destination of the failed leg, or the exact blocked point.
Report its index and coordinates, the blocking constraint and the place
where it applied. Distinguish a failed fit from a blocked search.

## Saving and review

Declare digest reads through `type`, `start_road` and `end_road`. Check the
named roads' saved decks against their members, type digests, settings and
companion files. On a repeat solve, a changed cell can require an incoming
`follows` query, the follower's design and its incoming bridge or earthwork
references. These checks use written designs without waiting for downstream
solutions.

Write [AERP 2](formats.md#route-trace-aerp-2) at solver revision 3
with the route's design digest,
settings, type and distinct named road inputs in name order. Save only
the selected corners, radii, width and type under `main`. Record that walk, its observations and held stations for review. Validate the
previous plan before retaining its proposal history. The checked route
lowerer supplies no cells. A shared ground read adds a store fingerprint to
the Engine's review, with no files to replace.

On the first solve with a selected line, offer one ordinary road in the
route's design file. For `orchard`, use `orchard_road` unless the designer
writes a different name in `road`. Write `line`, `radius`, `width`, `type`
and `follows = orchard`. The Engine checks the name across the assembly and
requires no existing follower. Review the entire guarded offer, including
the new road and its history entry, together. If the name is taken, choose
another in `road` and solve again. If a road already follows the route,
resolve that link first.

After acceptance, run `ae solve --assembly roads --stale` until all inputs and followers are
current. The road copies the plan's line and radii in a single reviewed edit.
A new ground record or changed capture can require another solve. Reuse the
original ground for that search. The route compares the new fit with the
previous plan and explains changes on legs between retained points. Add a
point to `through` to hold that position exactly.

The route never repeats a proposal after a rename, deletion or detachment.
It reports the last proposed name and asks the Engine about its current link.
A missing link alone cannot distinguish deletion from detachment. Keep the
solved plan even when the road leaves. To take over a road, remove `follows`
and edit its corners by hand. A change to `road` after acceptance cannot
redirect a proposal. The road's own solve handles later edits.

Solve the named roads first. Check the plan and its dependencies against
the same capture before accepting a change. A readable saved payload alone
cannot establish freshness. Follow the [plan freshness rules](formats.md#when-a-follower-may-use-a-line)
before using the line on a road.
