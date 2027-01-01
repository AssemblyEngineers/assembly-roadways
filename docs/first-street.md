# Build your first street

Build a street with a bridge, a marked crossing and two rows of lamps. Use
a fresh sandbox. The example needs no source checkout, Gradle or package
account. The Roadways jar will be available with the first release.

## Get the downloads

- [Assembly Engine 0.6.0](https://github.com/AssemblyEngineers/assembly-engine/releases/tag/ae-0.6.0).
  Extract the archive for your machine. Keep its `ae`, runtime and packs together.
  For the sandbox, get `assembly-sync-mc1.20.1-0.6.0.jar` from the same release.
- [Studio 0.6.0](https://github.com/AssemblyEngineers/assembly-studio/releases/tag/studio-0.6.0).
  Install the Mac app from the disk image.
- [Earthworks 0.1.8](https://github.com/AssemblyEngineers/assembly-earthworks/releases/tag/v0.1.8)
  and [Urban Infrastructure 0.2.0](https://github.com/AssemblyEngineers/assembly-urban-infrastructure/releases/tag/v0.2.0).
  Download `earthworks-0.1.8.jar` and `urban-infrastructure-0.2.0.jar`.
- Get `roadways.jar` from the Roadways release. It includes the types and the plain kit.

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

In `world.ae`, add the `uses` line inside the existing braces.

```ae
world town {
  format = 2
  language = 1
  uses = ["earthworks", "urban_infrastructure", "roadways"]
}
```

Check that `world.lock` lists all three components and the vanilla pack.

## Capture the site

Use a local Minecraft 1.20.1 sandbox with Fabric Loader and the sync jar
in its `mods` folder. Prepare the terrain before you capture it. The example
uses flat ground at y 64
except for a river from x 36 through 67 with a bed at y 54 and water
through y 62. Use this terrain throughout the capture, including the
one-chunk margin. Use bedrock at y -64, stone above it, then two blocks
of dirt and a grass block at the surface or riverbed. The capture spans
x -16 through 175 and z -16 through 111. Keep the original snapshot for
comparison.

In the server's `config/assembly-sync.properties`, set `key` to a new private
value for this server. Start the server and keep it local. In the world root,
make a private `servers.json` with the same key and the absolute path of the
world folder. Use the sync port, which defaults to 28742.

```json
{
  "trial": {
    "port": 28742,
    "key": "YOUR_PRIVATE_KEY",
    "sandbox": true,
    "sites": ["/absolute/path/to/the/world"]
  }
}
```

Keep this file out of version control. From the world root, use the filename
relative to that root.

```sh
SERVERS=servers.json
SERVER=trial
"$AE_RUNTIME/ae" fetch registry --servers "$SERVERS" --server "$SERVER"
"$AE_RUNTIME/ae" fetch snapshot --servers "$SERVERS" --server "$SERVER" \
  --dimension minecraft:overworld --cx -1 --cz -1 --count-x 12 --count-z 8
```

Check that every chunk reports `ok`. Set `REGISTRY_ID` and `SNAPSHOT_ID`
to the filename stems of the returned registry and snapshot.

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
   any blocking findings before applying. Set `PLAN_ID` to the returned plan ID.

   ```sh
   "$AE_RUNTIME/ae" plan --assembly roads --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
   ```

   The offline example changed 4,735 cells. Check the plan against your
   capture, since the actual count depends on the terrain.

3. Apply the reviewed plan to the sandbox. Save the returned receipt ID
   as `RECEIPT_ID`.

   ```sh
   "$AE_RUNTIME/ae" apply "$PLAN_ID" --servers "$SERVERS" --server "$SERVER"
   ```

   Let the water settle, fetch a fresh snapshot as above and update
   `SNAPSHOT_ID` before checking the receipt.

   ```sh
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
