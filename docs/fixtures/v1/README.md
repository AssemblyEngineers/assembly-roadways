# Version 1 fixtures

Each file is hexadecimal, with whitespace between lines. Decode it to bytes before
reading it. These are payloads and private files for one accepted solve, without
the Engine's solved-file envelopes.

The road `lane` runs east from (0, 0, 0) to (1, 0, 0) in design x, y, z order.
Its width is 3. The type has one drive strip named `lanes` with the role `paving`.
The kit supplies stone. The site has x from 0 to 1, z from -1 to 1 and y from -1
to 1. All six columns hold dirt at -1 and 0 and air at 1. Use the default settings
and no plan to follow. The road, type and kit digest inputs are respectively 32
copies of byte 01, 02 and 03. These stand in for the Engine's answers in a format
test. Compute the other digests from the bytes in this fixture.

| File | Expected result |
| --- | --- |
| [detail](detail.hex) | AERD 1, two standing stations, six winning columns and six guarded placements, six held dirt claims, no steps or slots |
| [solved](solved.hex) | AEUI 4, two stations, one empty key, six explicit surface cells, no slots or clears |
| [formation](formation.hex) | AEFM 3, six pins at -1 with clearance 5, six held dirt claims at 0, no openings |
| [ground.aeground](ground.aeground.hex) | AEGS 4, no grading survey, six original columns of two runs each, each with one stone write at 0 |
| [ground.aer](ground.aer.hex) | AERG 1, the exact detail as anchor, one active member, two dry survey columns and six records kept and written by lane |

Read the host with `HostSlots.read`. Its forms are the walked sweep and the individual
cells. The empty sweep adds no blocks. Read the formation with `Formation.decode`.
For the ground, give `GroundHistory.open` the detail and the saved AEGS file at the
stated bounds. Each deck position must return `minecraft:dirt` from `originalBlock`.
To reproduce the file, begin with neither payload nor store. Write the six stone
cells over the capture, finish and encode against the detail. Compare every byte.

For a transfer, use the same capture dimensions. Start with this accepted pair,
then show stone on the deck. Keep the history and replace the six targets with
bricks. On the next capture show bricks, then replace them with smooth stone.
Repeat with smooth stone and replace it with bricks again. Each pass has six guards
and no restorations. With bricks in the capture, omit the writes and finish. All
six restorations have dirt as the original. This checks the history itself. The
road and junction integration tests also need the ownership index and the keeper
and writer decisions in the catalog.

For damage cases restore the positive set between mutations. Swap the two first
column records in the detail and update its CRC. For a structural test also update
the bound digests and CRCs in both stores so the reader reaches the invalid order.
For missing-file tests remove each of the five files separately. The expected
refusals are in [the formats](../../formats.md#refusals-and-fixtures).
