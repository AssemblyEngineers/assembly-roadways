# The shared city

The normal `./gradlew --max-workers=4 check` runs `cityTest` once, even when
`-x roadTest` excludes the road suites. Run `./gradlew --max-workers=4 cityTest`
on its own with the pinned runtime and component repository. Local runs use
fresh Java processes by default. Set `ROAD_JAVA_HOST=warm` to reuse a host or
`ROAD_JAVA_HOST=cold` to repeat the default run explicitly.

The task starts two private copies of the installed fixture. The city uses
`world.ae` and `roads/assembly.ae`. The files below are inside `roads/`. Both copies use the first
192 by 128 blocks of the city terrain, with a one-chunk margin and the full capture height.

* `streets.ae` puts the market and cross streets through the same square and raises
  Orchard Lane two blocks above its bearing. `lights.ae` puts lamps on the market
  sidewalk, leaving the crossing open.
* `river.ae` carries the artery from west to east. The bridge spans x 36 through 67
  and the covered tunnel spans x 123 through 164. The tunnel gives the earthwork an
  opening to keep clear through the ridge. A second bridge carries the 15-block
  `std_bridge_street` named `bank_street` across the same river.
* `ground.ae` fits the approaches, the tunnel cover and the fill under Orchard Lane.
* `bridges.ae` supplies local copies of the bridge types. The city uses
  `lined_river` with a one-block cap to keep the supports above the water
  except for the legs and footings. The artery uses a smooth stone underside.
  The street bridge uses polished andesite from the installed plain stone kit.

Each fresh world must solve in one `ae solve --assembly roads --stale` run. The five roads must come
before the bridges, tunnel and lamps, followed by the earthwork. The check approves
the complete review before accepting any offer. Each plan must have no blocking
findings and every element must own at least one planned write. The check compares
all solved files and the `.ae-world/bindings/roads.json` table byte for byte
between the two worlds.

The check replays the first plan on the snapshot. It reads all 704 deck
columns from the finished cells, including both edges and the supports.
Each paved block at y 65 must have its bridge's lining immediately below it at y 64.
Both sidewalks on `bank_street` have two clear blocks beside the railings.
The check records the receipt and ownership with the Engine. The receipt
must report `landed` and the index must agree with the built snapshot. One
stale run on that snapshot must leave a plan with no writes or clears.

The check then sets `remove = yes` on both roads, their bridges and the tunnel, keeps the
earthwork fit and applies the removal. It compares the river crossing, including
the footings and approaches, with the original capture and checks that another
solve leaves no writes or clears.

The explicit bridge and tunnel exercise the current structure solvers. The later
structure gates also check the proposals and the sandbox build and rollback.

## The township grid

Set `AE_RUNTIME` to the pinned runtime and use the same component repository
as for `cityTest`. Run from the repository root.

```sh
./gradlew --max-workers=4 fixtureSite
AE_PLAN_MAX_HEAP=2g ROAD_JAVA_HOST=warm python3 -E -B tests/city_check.py "$AE_RUNTIME" build/fixture --grid
```

The two fresh worlds extend to 192 by 256 blocks. The level survey's twelve
roads move 128 blocks south onto flat ground. Every third road in each direction
is a 13-block street. The others are 7-block lanes. Run this case separately
from `--junctions` and `--route` because the school crossing and plaza overlap
the grid. Adding `--diamond` also includes the interchange to the east.

The check matches each saved deck owner to the plan and compares both plans
and all solved files. On the replayed snapshot, it finds all 36 shared centers
in the two roads' drive columns, follows every center line from end to end and
checks four blocks of headroom over the connected driving surface. It also
checks the receipt, ownership, empty repeat and river withdrawal.

## The four-turn interchange

On a fresh fixture, run the expanded case separately.

```sh
python3 -E -B tests/city_check.py "$AE_RUNTIME" build/fixture --diamond
```

This uses the full 480 by 384 capture. The freeway and avenue solve on
the flat ground east of the city before the standard diamond offers its
four ramps in one review. The check compares both fresh plans and all saved
files. It checks every drive column on the six roads for a level surface
and four clear blocks above it, then verifies an empty repeat and the
same river crossing removal as the smaller case.

## Junctions on the same assembly

```sh
AE_PLAN_MAX_HEAP=2g ROAD_JAVA_HOST=warm python3 -E -B tests/city_check.py "$AE_RUNTIME" build/fixture --junctions
```

The full capture needs more than the warm host's default 256 MiB heap.
This includes the four-turn interchange. The first review adds five roads
and three junctions on the flat ground south of the township. The
crossing at x 88, z 216 has four signals and stop lines. The roundabout at
x 88, z 312 has a trimmed island, four divided mouths and four sign posts.
The school lane at x 88, z 144 has three bars across three stations.

The check reads the saved formations and matches the paint, fittings and
street handovers to the plan. Both worlds must produce the same plan and
solved files. The first replay checks the built cells and lane clearance,
then verifies the receipt, ownership and empty repeat. After the river
withdrawal, it withdraws all three junctions and checks the restored
streets, original ground and another empty repeat.

## The eastern route and its follower

```sh
AE_PLAN_MAX_HEAP=2g ROAD_JAVA_HOST=warm python3 -E -B tests/city_check.py "$AE_RUNTIME" build/fixture --route
```

This includes the diamond and all three junctions. On each copy, check and
accept the guarded [three-point route](roads/east.ae) offer first. This declares
exactly one follower, `east_road`, before the shared solve takes its dependency
snapshot. The follower must join the first complete review. Check for an
empty stale run after each review and compare both plans and all solved files.

The replay checks the lane from z 150 through 230 and four blocks of
headroom. The route must solve before its follower on the built capture,
keep its saved bytes and propose no further design edit. The stale run and
plan must then be empty before the river and junction withdrawals.
