# Interchange geometry

## Layout sketches

Here x grows to the right and z grows down. The first road travels east, the
second south. The diagrams show right-hand traffic. The small circles mark
mouths on a parent. The raised first road passes over the second.

```text
Diamond                   Trumpet                   Clover
                            o         o               .--.     |     .--.
        o   o           .---|         |---.          /   /     |     \   \
       /  |  \         /    |         |    \        o   /      |      \   o
------o---+---o--     o-----+---------+-----o      ----o-------+-------o----
------o---+---o--     ------+---------+------      ----o-------+-------o----
       \  |  /              |        /              o   \      |      /   o
        o   o               |     .-o                \   \     |     /   /
                            |    /                    '--'     |     '--'
                            |    \____/
```

For the diamond, put the mouths on the outside of the through road and
stagger the meetings along the crossroad. The four ramps serve near-side
turns. At the crossroad, each arm reaches the traffic lane for its turn.

For a loop, leave the first road after the crossing. A right-hand loop
turns clockwise through the quadrant and joins the other road before the
crossing. Keep the direct ramp outside the loop. At a trumpet, the stem
ends at the crossing. Continue the loop across the through road to reach
the stem. The flyover takes the opposite turn.

```text
Climb between decks, looking along the ramp

   y 72    o----o----o
                      \
                       o
                        \
   y 64                  o----o----o
           parent    free run   parent

           First and last shared columns stay at the parent's height.
           The o marks a written corner, even when the walk rounds it.
```

## Inputs and directions

Call `InterchangeGeometry.plan` with the main roads' bare `RoadDeck`s in
`roads` order, the crossing position, the interchange and ramp types,
the resolved width, a right-hand traffic flag, `clear_over_road` and the
assembly bounds. The caller supplies active roads and checks references. The
planner reads the written geometry and type members. Each result carries
the turn name, corners, inner radii, tightest turn and steepest grade.
The order is the order of `moves`. A refusal gives the move and a position
for the stop.

| Roads | First forward | First backward | Second forward | Second backward |
| --- | --- | --- | --- | --- |
| east, avenue | east | east reversed | avenue | avenue reversed |
| east, avenue, west | east | west | avenue | avenue reversed |
| east, south, west, north | east | west | south | north |

Both carriageways of a divided road are written in travel order. The
reverse carriageway is the third entry for the first road and the fourth
for the second. A backward turn on an undivided road reverses the travel
direction. A backward turn on a divided road selects the reverse carriageway
as written. The planner uses the signed drive offset in that direction,
so changing `drive_on` changes the departure and arrival sides.

With `arrive = near`, use the local chord at the crossing to choose a
physical departure. Point it toward increasing x, or increasing z when
x is constant. The signed cross product of the two travel directions
must be positive for right-hand traffic and negative for left-hand traffic.
Use the departure and traffic side to choose the arrival. Fit in the
order of the declared arms so writing a road backwards cannot change
the order of the staggered mouths. For a saved turn, use the old lead
to recover its departure during migration and require the full fitted line
to agree. A perpendicular lead alone cannot tell a near-side junction from
a turn across traffic. Later solves use the saved physical arms.

Select the shared column nearest `at` for each pair of carriageways.
For undivided roads the column must be at the given x and z. For divided
roads the reference can lie in the median. Use the lower deck's height
there. Check the two carriageways of each divided road for clearance
at every shared column, including beyond the crossing. A third road
joining both of two decks two blocks apart would make a group too tall
to join. Check for the intervening height at the shared column even
when the clearance setting would allow the outer pair to pass.
The approaches
use the crossing stations and walk the actual road
to the mouth. A chord over several stations gives the local direction
without swinging between the two faces of a diagonal walk. Follow the
ramp center from both mouths through the shared lead. Read the local
parent offset at each column in the direction of traffic. This catches
a bend that would take the ramp into an opposing lane. An ordinary
crossroad meeting can cross those lanes to reach its chosen mouth.

## Fitting a quadrant

Use the traffic directions at the crossing to find the angle of the turn.
On a direct connection, the two leads leave the parent decks before the
straight middle run. Stagger the mouths when another turn uses the opposite
side of the same arm. If the stagger exceeds the available approach,
check the shorter layout against all the decks. A direct turn with
`meeting = junction` approaches the second road across its width.
This leaves a separate arm for an ordinary junction.
With the default `auto`, a turn across traffic uses the same lead.
Other direct turns merge along the road. A turn across traffic uses
the arm beside the through lane. A departure from this junction uses
the downstream arm of the second road and an arrival uses its
upstream arm.

A loop starts after passing the crossing and usually finishes on the
other road before its crossing. Offset the two travel tangents outside
the parent bands. A circle touches both of these lines. Follow its long
arc with a sequence of corners at the intersections of successive
tangents. Round the inner corners more generously than the bends at
the ends, allowing room for the approach legs. Test the shorter lead
first. If the fitted deck cannot use it, try a longer approach. A grade
shortfall can enlarge the circuit while keeping it to one turn. A terminal stem takes
the exit tangent across the other parent before the ramp joins the stem.

At a slant, two of the quadrants are wider. In a 120-degree quadrant the
tangent distance from the intersection to the contact point is only
about 0.58 times the circle radius. In a 60-degree quadrant it is about
1.73 times the radius. The wider quadrant needs a larger circle to leave
room for the same approach. The chord outside it has a second effect.
A point a given distance out on each arm puts the chord only half that
distance from the crossing in the wider quadrant. In the narrower
quadrant it puts the chord about 0.87 times that distance away. Project
the actual outer edge of the loop in that quadrant onto the bisector to
size the direct connection.

A flyover holds its crossing height between two corners. Its approaches
carry the climb and descent. Where adjacent flyovers have the same
level, stagger their mouths and sweep through different quadrants. Give
lower turns their space before fitting the higher turns. Restore the
order of `moves` in the output.

## Checking a line

A corner's radius is attached to the written corner. The road's rounded
walk may cut it off. Lay the line level first to find the corner stations.
Hold the end runs at the parents' heights. Each climbing run of length L
can carry at most the whole part of L times `max_grade`, capped at L for
one-block steps. Add the capacities of the separate runs. For example, at
2 in 25, two runs of 12 stations each carry zero blocks, although one
run of 24 stations could carry one. Measure the extra stations needed on
a run before allowing the turn.

The planned line goes through the ordinary road checks for radius, grade,
station order, footprint, steps, returns and assembly bounds. Compare every
shared column of each ramp with each parent and earlier ramp. Joining
columns must agree in height at the mouth. Walk the shared columns from
the endpoint to catch a second contact after the decks have parted.
If a corner lacks tangent length or a climbing parent misses the lead
height, try farther mouths and recheck the fitted walk. At a crossing count the empty
blocks above the lower column's highest layer, including any step. The decks
need at least two blocks of height difference even with zero clearance,
since a one-block difference makes an ordinary meeting. A higher
`level` passes above a lower one. Two ramps at the same level need disjoint
decks. A second circuit would bring the road back over itself.

## Write a clover by hand

Use [this example](../tests/interchanges/clover.ae) on flat ground at
y 64. The east-west freeway passes over the north-south freeway at
x 384, z 384. Each has a 17-block drive between two one-block edges.
Set width to 19 along the whole road when you want that space through
the crossing and on the approaches. This avoids two width changes on
each freeway.

Write each ramp as an ordinary road in travel order. For example,
`loop_0` leaves the eastbound drive 8 blocks south of its center.
Place the first written corner 20 blocks along the parallel lead.
The radius-16 bend starts about 14 blocks from the ramp's start.
The loop takes three quarter turns of radius 38 and returns alongside
the northbound drive.
The first and last bends ease the change of offset. The height changes
on the turn, clear of both shared leads. `direct_0` leaves eastbound
before the crossing and takes the outside route to southbound. Rotate
the two lines a quarter turn at a time, exchanging the high and low ends
on alternate turns.

Use this layout when all four loops need the same radius and long
parallel leads at both ends. `std_clover` fits each turn to its own
approaches and can use tighter loops with shorter leads. For a street
with separate junctions, see the diamond above.

Copy the example and the [bridge types](../tests/city/roads/bridges.ae) into
the assembly. The upper freeway climbs eight blocks in 128 stations at
each end. With `max_fill = 1`, the spans cover the pavement at y 66
and above. Use `lined_piers` on that bridge and `ramp_piers` on the raised
stretch of each ramp. The freeway bridge crosses the lower freeway.
Each ramp bridge names the upper bridge in `beside` so its supports can
fit alongside it. At the elevated end the ramp meets the freeway deck.
At the low end its lining rests on ground or a footing. Here the ramps
need no end walls, so `ramp_piers` uses `abutments = none` and keeps the
piers and underside. Check what bears each end before using this type.

Run `./gradlew --max-workers=4 fixtureSite` and
`python3 -B tests/interchanges/clover.py "$AE_RUNTIME" build/fixture`
from the repository root. The checker uses a private 768 by 768 assembly,
accepts the guarded solves and replays the plan. It checks the receipt,
the ownership index, the bridge lining, the railings, the edges and the drive
columns, then confirms that a repeat plan has no writes or clears.

## Write a feeder by hand

A feeder is a road that runs beside a through road and collects ramps. In
[the flat example](../tests/interchanges/feeder.ae), eastbound traffic can
leave the freeway for the feeder, take the exit ramp or continue along the
feeder and rejoin the freeway. Traffic from the entry ramp joins the feeder
before reaching the freeway. The two outer ramp ends are open for further
connections. The lines describe the layout in travel order.

Start with the continuing road. Use a lower rank for each road ending on it
and keep that road no wider than the continuing road. Give both roads one
level edge strip of width one on each side of the drive. For each merge,
place the ending center inside the continuing deck at the same height. Run
it parallel to the continuing line before bending away. Leave enough
straight, shared length for the shoulder to taper into the continuing rim.
Check the [merge rules](types.md) when changing a width, offset or type.

In this layout the 13-wide freeway runs along z 32 at y 65. The 9-wide
feeder uses `std_ramp` and meets the freeway at x 32 and x 288, both at
z 37. Its center is five blocks from the freeway center, so the two
drives overlap while the feeder's outside shoulder projects three blocks
past the freeway rim. The first corner is 24 blocks from each mouth.
Two radius-16 bends at each end take the feeder out to z 60 and back.
Rounding leaves about 17.6 straight blocks at each mouth before the
line is laid on the grid.

Leave room for both ramp mouths on the straight middle stretch. The
7-wide ramps use the example's rank-2 `feeder_link` type below the
rank-3 feeder and rank-4 freeway. Their centers meet the feeder at
z 63, three blocks from its center. The exit starts at x 96 and the
entry ends at x 224. Here too the written corner is 24 blocks from
the mouth. Rounding leaves about 16.6 straight blocks before grid
rounding. Both lengths give the default eight-block taper room. If
you increase the radius or shorten a lead, check the remaining straight
length. Write the lead first on
the exit ramp and last on the entry ramp.

Use these four ordinary roads together in one design. Check the finished
drive at each mouth, including both ends of the feeder, and follow the
feeder all the way between them. For an interchange that would use the
feeder as one of its two roads, check that its turns fit the straight
stretch and leave room for both freeway merges. This example tests only
the hand-written ramps.

From the repository root, run `./gradlew --max-workers=4 fixtureSite` and
`python3 -B tests/interchanges/feeder.py "$AE_RUNTIME" build/fixture`.
The check builds on a private 320 by 128 flat site with ground at y 64.
It walks each drive separately by face steps, checks shared drive cells
at all four mouths, and verifies paving, four clear blocks above the
drive and open shoulders with no walls. It checks the receipt and
ownership index and confirms that the repeat plan has no writes or clears.

## Reproduce the drawings

Run `./gradlew --max-workers=4 :authoring:test --tests '*InterchangeGeometryTest'`
and then `python3 tests/interchanges/draw.py` from the repository root.
The 14 PDFs in `build/interchanges` show the
tested station walks and heights. The tests re-lay each output with the
ordinary road reader and compare all pairs of road and ramp decks. The
drawing script uses those measured walks and the actual corner stations.

To reproduce the seven plan images and measurements in the
[reference](reference.md#interchanges), run
`python3 tests/interchanges/draw.py --pictures docs/interchanges` with
`pdftoppm` installed. The drawings include the seven library types, the
three-turn example and the six cases below. For each library pattern
and the three-turn example, the tests also walk the winning drive
columns from twelve stations before the mouth to twelve stations after
the other end. Each step shares a side and changes the finished height
by at most one block. The plan must agree when the type is renamed.
Each of the four diamond mouths also fits the three arms of `std_signals`.
The radius is 10 blocks,
with five stations for marks and fittings. The first station beyond the
extension is 16 blocks from the mouth on the ramp.

For the library drawings, the freeway and avenue are at 64. The two-freeway
cases use 72 and 64. The stack has flyovers at 78 and 84, with five clear
blocks at the tightest crossing. The turbine sweeps at 80 and leaves four
clear blocks at its tightest crossing. The room measurements include
every ramp column. The drawings show the station walks and the main
roads extending beyond them. The room is a measured span for these
layouts, with the crossing at the origin. A stem or a half diamond can
use more space on one side than the other.

For a full-size ground build, run `./gradlew --max-workers=4 fixtureSite`
and then `python3 -B tests/ground_diamond.py "$AE_RUNTIME" build/fixture`
with the pinned Engine runtime. This serial trial uses the installed launcher
on a private 512 by 512 assembly. It checks the guarded proposals, all four
followers and the signal junction. Before adding the signals, it replays
the ground plan and checks the surface at height 65 and four clear blocks
above every drive column on both main roads and all four ramps. The warm
test host's 256 MB heap is too small for this assembly.

Run `python3 -B tests/ground_diamond.py "$AE_RUNTIME" build/fixture --history`
on a separate private assembly. It accepts a directed diamond, switches to the
near-side type and checks the old names and lines. It also checks missing
and renamed ramps, then moves the crossing and verifies the first guarded
follower update and the remaining pending roads.

The six examples below use width 7, minimum radius 16, grade 2 in 25 and four
clear blocks. The first road is at 72 and the second at 64. Each station
count below is the difference between the last and first station numbers.
The 60-degree cases use the integer bearing 600 east and 1,039 south.

| Example | Turns | Longest ramp, stations | Highest deck |
| --- | --- | --- | --- |
| Diamond, 90 degrees | 4 | 464 | 72 |
| Diamond, 60 degrees | 4 | 384 | 72 |
| Trumpet, 90 degrees | 4 | 872 | 78 |
| Trumpet, 60 degrees | 4 | 900 | 78 |
| Clover, 90 degrees | 8 | 668 | 72 |
| Clover, 60 degrees | 8 | 1,056 | 72 |

The 60-degree clover has loops of 230 and 233 stations in the narrow
quadrants and 582 stations in each wider quadrant. Their direct
connections run outside the loops. The longest direct connection
therefore needs more space than a diamond with the same main roads.
