# Offline edits to the shared city

Use the pinned runtime and packages described in the
[reference](../docs/reference.md#provision-the-engine-runtime). From the repository root run

```sh
./gradlew --max-workers=4 fixtureSite
python3 -E -B tests/city_edits.py "$AE_RUNTIME" build/fixture
```

Repeat `--case NAME` to select cases. The script always builds the city, checks the
receipt and index, and checks that solving stale on the built capture leaves no writes.
Each case gets a separate copy of that built world. The design files live in
`roads/` beside `assembly.ae`. The guarded review publishes the solved files in
`roads/data/solved/` with the matching `.ae-world/bindings/roads.json` table. If the control plan has unexpected
writes, the script reports the error, leaves those writes unapplied, and continues on
the same built capture to diagnose the edits. Any failure makes the run exit nonzero.

Market Street has lamps and a crossing. The artery has a bridge and a tunnel. Orchard
Lane has fitted fill. These are three separate roads.

* `market` moves the street from z 96 to z 88. `market-post` moves it to z 100,
  where a built post obstructs a new lane. Both ask for a plan before solving and
  require the stale refusal. The latter requires the two-step remedy at the post.
* `artery` moves the carried road from z 40 to z 44. `raise` and `lower` move
  its deck up and down one block. The rise requires the tunnel's specific stop
  and instructions for clearing old ground before taking the final line.
  The move meets the built tunnel in the new lane's clearance. The descent
  meets the bridge underside where the new edge would go.
* `width` and `market-width` widen the artery and Market Street respectively.
  The wider street meets the same built post as the move to z 100.
  The widened artery meets the built tunnel at its new edge.
  `type` changes the artery from a lane to a freeway. `road-kit` points the artery
  at a kit with red lanes, yellow edges and iron bars. `kit` changes the bridge legs
  from stone bricks to oak planks.
* `orchard-up`, `orchard-down` and `orchard-type` exercise the same height and
  type changes on the fitted lane.
* `deck`, `lane` and `rail` each add one block to the offline capture. They run
  separately with bricks and stone. Bricks stop at the road's `line` with advice
  to move the bricks or the road. Stone stops at `type` with advice to clear the
  lane or adjust the line and strips. Both stops must identify the exact block.

Every case asks for a plan before solving. The refusal must identify the edited
element as stale, including the span for the bridge kit and the artery and span
for the block beside the rail. The script accepts each guarded review as a whole.
Any pending jobs from the first batch must finish in the second.

For the three carrier stops, the script checks the original plan's owner and
predecessor against the built capture. It repeats each solve with a brick in
the same cell and requires the ordinary block refusal. With world protection,
the clearance stop names the tunnel and omits the carrier instructions.
The rise stops at (123, 75, 29). The script also tries the three carrier
edits on untouched ground. The moved and widened road both solve there. The lowered
road still fails because the bridge caps at stations 35 and 44 would sit too
low over the water.

The script checks the plan's predecessors and footprint. A separate solve on the
original terrain gives the target for each edit. It derives the lanes, edges,
dashes and crossing from the road lines and strip widths. The bridge kit must
replace exactly the stone bricks owned by the original span. It compares every
write and clear, including properties. A same-state write needs evidence that
the other street took over the cell and the first street kept its original.
Only then does the script replay offline and check the whole capture against
the target, the receipt, the index and a settled plan.

## Other offline sequences

Run these checks on the same fresh fixture. Each uses its own temporary worlds.

```sh
python3 -E -B tests/carried_street.py "$AE_RUNTIME" build/fixture
python3 -E -B tests/road_ownership_edits.py "$AE_RUNTIME" build/fixture
python3 -E -B tests/interrupted_apply.py "$AE_RUNTIME" build/fixture
python3 -E -B tests/histories.py "$AE_RUNTIME" build/fixture --workers 4
```

The carried street has a bridge, lamps and a marked crossing. The checker
makes five copies of the same built street. Moving it sideways meets a post.
Widening it would leave a lamp unsupported. Changing to an avenue at width 13
needs a wider road.
Changing the kit repaints exactly 706 drive cells and 57 marking cells.

Raising or lowering the street alone stops at the junction's `at` member.
The message gives the meeting height but leaves the repair implicit. Restore
the street's original height of 65 to meet the cross street again. The
checker restores the declaration after the descent and requires an empty
stale run and a plan with no writes.

The withdrawal cases use a flat approach and one with a real earthwork fill.
Withdraw the lamps first.
Solve, check and build their removal, then check an empty repeat. Mark both
roads, the bridge and the junction for removal together, keeping the fit
through that build. Check the ground and repeat plan before dropping the
fit. The script checks every restored cell and the retained index entries.

The ownership sequence splits a lane, joins it again, then transfers its
originals to a new name. The interrupted apply checks the builders of both
paths before and after settling the same receipt. The histories compare each
edit with the previous and current footprints, check the final design against
a fresh build and verify the original capture after withdrawal. At each step
they check the exact stripe positions. A raised deck can hold an original grass
block as dirt while a fresh build leaves that grass in place. The script checks
the saved original and the identical block above it, reports the count of
those differences and requires the grass back when the deck leaves. Use
`--seed N --count 1` to repeat one of the 300 histories.
