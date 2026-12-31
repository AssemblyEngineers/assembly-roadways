# The shared city

The normal `./gradlew --max-workers=4 check` runs `cityTest` once, even when
`-x roadTest` excludes the road suites. Run `./gradlew --max-workers=4 cityTest`
on its own with the pinned runtime and component repository. Local runs use
fresh Java processes by default. Set `ROAD_JAVA_HOST=warm` to reuse a host or
`ROAD_JAVA_HOST=cold` to repeat the default run explicitly.

The task starts two private copies of the installed fixture. Both use the first 192 by
128 blocks of the city terrain, with a one-chunk margin and the full capture height.

* `streets.ae` puts the market and cross streets through the same square and raises
  Orchard Lane two blocks above its bearing. `lights.ae` puts lamps on the market
  sidewalk, leaving the crossing open.
* `river.ae` carries the artery from west to east. The bridge spans x 36 through 67
  and the covered tunnel spans x 123 through 164. The tunnel gives the earthwork an
  opening to keep clear through the ridge.
* `ground.ae` fits the approaches, the tunnel cover and the fill under Orchard Lane.

Each fresh site must solve in one `ae solve --stale` run. The four roads must come
before the bridge, tunnel and lamps, followed by the earthwork. The check approves
the complete review before accepting any offer. Each plan must have no blocking
findings and every element must own at least one planned write. The check compares
all solved files byte for byte between the two sites.

The check replays the first plan on the snapshot and records the receipt and
ownership with the Engine. The receipt must report `landed` and the index must
agree with the built snapshot. One stale run on that snapshot must leave a plan
with no writes or clears.

The explicit bridge and tunnel exercise the current structure solvers. The later
structure gates also check the proposals and the sandbox build and rollback.
