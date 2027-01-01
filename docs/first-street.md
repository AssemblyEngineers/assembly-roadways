# Build your first street

This draft uses public downloads. The Roadways jar is forthcoming. Use
`ae` and Studio 0.6.0, Urban Infrastructure 0.2.0 and Earthworks 0.1.8.
The Earthworks 0.1.9 pin is pending.

## Create the world

In an empty folder, set `AE_RUNTIME` to the installed Engine directory.
Set `EARTHWORKS_JAR`, `URBAN_INFRASTRUCTURE_JAR` and `ROADWAYS_JAR` to
the absolute paths of the three component jars. Run these commands from
the world root.

```sh
"$AE_RUNTIME/ae" world create town --assembly roads --dimension minecraft:overworld \
  --min 0,-64,0 --max 159,120,95
"$AE_RUNTIME/ae" component add \
  --file "$AE_RUNTIME/packs/vanilla-1.20.1/vanilla-1.20.1.jar" \
  --file "$EARTHWORKS_JAR" --file "$URBAN_INFRASTRUCTURE_JAR" --file "$ROADWAYS_JAR"
```

In `world.ae`, set `uses = ["earthworks", "urban_infrastructure", "roadways"]`.
Check that `world.lock` lists all three components and the vanilla pack.

## Capture the site

Use an isolated Minecraft 1.20.1 sandbox with Engine sync. Set `SERVERS`
to the absolute path of your servers file and `SERVER` to the sandbox entry. The
[street example](../tests/carried_street.py) uses flat ground at y 64
except for a river from x 36 through 67 with a bed at y 54 and water
through y 62. Use this terrain throughout the capture, including the
one-chunk margin. Use bedrock at y -64, stone above it, then two blocks
of dirt and a grass block at the surface or riverbed. Keep the original
snapshot for comparison.

```sh
"$AE_RUNTIME/ae" fetch registry --servers "$SERVERS" --server "$SERVER"
"$AE_RUNTIME/ae" fetch snapshot --servers "$SERVERS" --server "$SERVER" \
  --dimension minecraft:overworld --cx -1 --cz -1 --count-x 12 --count-z 8
```

Check that every chunk reports `ok`. Use the filename stems of the
returned registry and snapshot as `REGISTRY_ID` and `SNAPSHOT_ID`.

## Draw the street

Save this design as `roads/street.ae`.

```ae
settings urban_infrastructure { clear_over_water = 0 }

road main {
  line = [[12, 65, 40], [147, 65, 40]]
  width = 17
  type = std_fixture_bridge_street
}
road cross {
  line = [[100, 65, 12], [100, 65, 75]]
  width = 13
  type = std_street
}
junction meeting { roads = [main, cross] at = [100, 65, 40] type = std_crossing }
bridge span {
  carries = main
  type = std_bents
  from = 24
  to = 55
  in_water = yes
  kit = "kits/bents.aekit"
}
fixtures lights { carries = main slot = fixtures part = lamp_single faces = road every = 35 }
earthwork grade {
  areas = [{ box = { min = [112,48,23] max = [154,84,56] } }]
  cut_slope = 1
  fill_slope = 1
  replant = none
  fits = [main]
}
```

Create `roads/data/kits/bents.aekit` with these materials.

```ae
kit bents {
  version = 1
  roles = {
    leg = "minecraft:stone_bricks"
    cap = "minecraft:polished_andesite"
    footing = "minecraft:bricks"
  }
  legend = { l = leg c = cap f = footing }
}
```

## Build and check

1. Open the world root in Studio. Select the registry and snapshot, save
   the design and choose Solve stale. Review the whole batch. Check the
   crossing at x 100, z 40 and the span over the river. Resolve any stops
   before accepting the review.
2. Plan against the same capture. Inspect the planned changes and resolve
   any blocking findings before applying. Use the returned plan ID as `PLAN_ID`.

   ```sh
   "$AE_RUNTIME/ae" plan --assembly roads --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
   ```

3. Apply the reviewed plan to the sandbox. Save the returned receipt ID
   as `RECEIPT_ID`. Let the water settle, fetch a fresh snapshot as above
   and update `SNAPSHOT_ID` before checking the receipt.

   ```sh
   "$AE_RUNTIME/ae" apply "$PLAN_ID" --servers "$SERVERS" --server "$SERVER"
   "$AE_RUNTIME/ae" check "$RECEIPT_ID" --snapshot "$SNAPSHOT_ID"
   ```

4. Look for `landed`. Check the crosswalks, eight lanterns, bridge railings
   and supports. Select the fresh snapshot in Studio and repeat the solve,
   review and plan. Expect no writes or clears.

## Withdraw the street

1. Keep the declarations and add `remove = yes` to `lights`. Repeat the
   build and check steps with the new plan and receipt IDs.
2. Add `remove = yes` to `main`, `cross`, `meeting` and `span` together.
   Keep `grade` fitted to `main` through the withdrawal. Repeat the build
   and check steps.
3. Compare the restored ground and riverbed, including the footings and
   approaches, with the first snapshot. After a repeat plan shows no
   writes or clears, drop `fits = [main]` from `grade`.
