# Build your first street

Build a street with a bridge, a marked crossing and two rows of lamps. Use
a fresh sandbox. The example needs no source checkout, Gradle or package
account.

## Get the downloads

- [Assembly Engine 0.7.0](https://github.com/AssemblyEngineers/assembly-engine/releases/tag/ae-0.7.0).
  Extract the archive for your machine. Keep its `ae`, runtime and packs together.
  For the sandbox, get `assembly-sync-mc1.20.1-0.7.0.jar` from the same release.
- [Studio 0.7.0](https://github.com/AssemblyEngineers/assembly-studio/releases/tag/studio-0.7.0).
  Install the Mac app from the disk image.
- [Earthworks 0.1.9](https://github.com/AssemblyEngineers/assembly-earthworks/releases/tag/v0.1.9)
  and [Urban Infrastructure 0.2.1](https://github.com/AssemblyEngineers/assembly-urban-infrastructure/releases/tag/v0.2.1).
  Download `earthworks-0.1.9.jar` and `urban-infrastructure-0.2.1.jar`.
- [Roadways 0.1.0](https://github.com/AssemblyEngineers/assembly-roadways/releases/tag/v0.1.0). Download `roadways-0.1.0.jar`.
  It includes the types and the plain kit.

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

Use a fresh local Minecraft 1.20.1 server with Fabric Loader 0.20.0 and the sync jar
in its `mods` folder. Before generating its world, set these lines in
`server.properties`. They give you a level plain with grass at y 64.

```properties
level-type=minecraft:flat
generate-structures=false
generator-settings={"biome":"minecraft:plains","layers":[{"height":1,"block":"minecraft:bedrock"},{"height":125,"block":"minecraft:stone"},{"height":2,"block":"minecraft:dirt"},{"height":1,"block":"minecraft:grass_block"}]}
```

Create `config/assembly-sync.properties` in the server folder before you
start the server. Replace the placeholder with a new private key without
spaces. The sync mod requires a backup schedule. For this disposable sandbox,
use the following settings.

```properties
key=YOUR_PRIVATE_KEY
backup_schedule=none
```

Start the server and keep it local. In the world root, make a private
`servers.json` with the same key and the absolute path of the world folder.
The sync mod listens on loopback port 28741 by default. If you use a
container, forward the listener inside the container to a local port and
use that local port in `servers.json`.

At the server console, load the capture area and keep the grass stable.

```text
gamerule randomTickSpeed 0
gamerule doMobSpawning false
forceload add -16 -16 160 96
```

The capture spans x -16 through 175 and z -16 through 111. Keep the first
snapshot for comparison.

```json
{
  "trial": {
    "port": 28741,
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

Open the snapshot file under `.ae-world/snapshots`. Check that all 96
chunks have `"status":"ok"`. Set `REGISTRY_ID` and `SNAPSHOT_ID` to the
filename stems printed by the two fetch commands, without `.json`.

## Draw the street

Save this design as `roads/street.ae`.

```ae
road main {
  line = [[12, 65, 40], [36, 67, 40], [67, 67, 40], [83, 65, 40], [147, 65, 40]]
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
  from = 0
  to = 71
  kit = "kits/bents.aekit"
}
fixtures lights { carries = main slot = fixtures part = lamp_single faces = road every = 35 }
```

The bridge carries the climb, level span and descent. Its last station is
at x 83. The street stays level through the crossing at x 100.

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
   crossing at x 100, z 40 and the raised span. Resolve any stops
   before accepting the review. The road report asks for an earthwork under
   the raised span. Check that the bridge carries that stretch and the plan
   has no blocking findings.
2. Plan against the same capture. Inspect the planned changes and resolve
   any blocking findings before applying. Set `PLAN_ID` to the returned plan ID.

   ```sh
   "$AE_RUNTIME/ae" plan --assembly roads --registry "$REGISTRY_ID" --snapshot "$SNAPSHOT_ID"
   ```

   The live flat sandbox changed 4,714 cells. Check the plan against your
   capture, since the actual count depends on the terrain. The plan folder's
   `manifest.json` should have `"blocking":false`. Its `cells` folder lists the
   individual changes.

3. Apply the reviewed plan to the sandbox. Save the returned receipt ID
   as `RECEIPT_ID`.

   ```sh
   "$AE_RUNTIME/ae" apply "$PLAN_ID" --servers "$SERVERS" --server "$SERVER"
   ```

   Fetch a fresh snapshot as above and update
   `SNAPSHOT_ID` before checking the receipt.

   ```sh
   "$AE_RUNTIME/ae" check "$RECEIPT_ID" --snapshot "$SNAPSHOT_ID"
   ```

4. Look for `landed`. Check the crosswalks, eight lanterns, bridge railings
   and supports. Select the fresh snapshot in Studio and repeat the solve,
   review and plan. Expect no writes or clears. The plan can report
   `AE5007` when all the blocks are already in place.

## Withdraw the street

1. Keep the declarations and add `remove = yes` inside the braces of
   `lights`. Solve stale, review and plan. Check that the plan removes only
   the lamps. Apply it, fetch a new snapshot and check the new receipt.
   The example clears eight lanterns and 40 fence blocks. Check that the bridge
   and crossing remain. Solve stale, review the offers and check that the
   next plan has no writes or clears.
2. Add `remove = yes` to `main`, `cross`, `meeting` and `span` together.
   Solve stale, review and plan again. Check that the plan removes the
   crossing, the two roads and the bridge. Apply, fetch and check the
   receipt for this plan. Compare the restored ground, including the
   footings and approaches, with the first snapshot. The example changed
   another 4,666 cells. Compare the blocks and their properties, since
   snapshot IDs and ticks change even when the ground matches.
3. Solve stale on the restored ground and check for a plan with no writes
   or clears. Keep the receipts and the saved ground records.
