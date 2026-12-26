# Version 1 fixtures

Each file is hexadecimal, with whitespace between lines. Decode it to bytes before
reading it. These are payloads and private files for one accepted solve, without
the Engine's solved-file envelopes.

The road `lane` runs east from (0, 0, 0) to (1, 0, 0) in design x, y, z order.
Its width is 3. From left to right the type has a one-block edge strip named `curb`
with the role `curb` and a drive strip named `lanes` with the role `paving` taking
the remaining two blocks. Both roles supply stone. The site has x from 0 to 1,
z from -1 to 1 and y from -1
to 1. All six columns hold dirt at -1 and 0 and air at 1. Use the default settings
and no plan to follow. The road, named type and kit digest inputs are respectively
32 copies of byte 01, 02 and 03. The type's own digest in the catalog is 32 copies
of byte 04. These stand in for the Engine's answers in a format test. Compute
the other digests from the bytes in this fixture. A peer lookup must match 04
and the AERD and AEUI input checks must match 02.

| File | Expected result |
| --- | --- |
| [detail](detail.hex) | AERD 1, two standing stations, six winning columns and six guarded placements, six held dirt claims, no steps and one slot |
| [solved](solved.hex) | AEUI 4, two stations, one key with a named edge section, four explicit surface cells, one slot and no clears |
| [formation](formation.hex) | AEFM 3, six pins at -1 with clearance 5, six held dirt claims at 0, no openings |
| [ground.aeground](ground.aeground.hex) | AEGS 4, no grading survey, six original columns of two runs each, each with one stone write at 0 |
| [ground.aer](ground.aer.hex) | AERG 1, the exact detail as anchor, one active member with a six-cell footprint, two dry survey columns and six records kept and written by lane, with no transfer evidence |

The settings bytes are `00000000 0000000000000006 0000000000000008 00000004`.
Test both limits above the signed four-byte range and at 9223372036854775807.
Each value must round-trip without narrowing. A negative limit must be refused.

Read the host with `HostSlots.read`. Its forms are the walked sweep and the individual
cells. The sweep's `curb` section is at offset -1 and height 0. It supplies the two
edge blocks. The slot named `curb` follows this section, with across 0, up 1 and
spacing 1. Its points are (0, 1, -1) and (1, 1, -1) in x, y, z order, facing east
at stations 0 and 1. The other four blocks are explicit. Read the formation with
`Formation.decode`.
For the ground, give `GroundHistory.open` the detail and the saved AEGS file at the
stated bounds. Each deck position must return `minecraft:dirt` from `originalBlock`.
To reproduce the file, begin with neither payload nor store. Write the six stone
cells over the capture, finish and encode against the detail. Compare every byte
of the AEGS file. The current writer saves the [version 2 catalog](../v2/ground/README.md)
with the same anchor and history. Use the version 1 catalog to test reading and migration.

### Slot cases on paper

Use the same two-station road and vary only the meeting. A fixture names `curb`
exactly and there are no side variants.

| Meeting | AERD `curb` | AEUI 4 and expected fixture result |
| --- | --- | --- |
| Both curb blocks survive | Stations 0 and 1 | One named section and two points. Both places are available. |
| A crossing takes the curb at station 0 | Station 1 | An empty key at 0 and a named section at 1. Only station 1 has a place. |
| Both curb blocks survive but neither offers a place | Empty | Keep the real section and a zero-point slot. The fixture finds the name and stops for lack of places. |
| Another road wins both curb blocks | Empty | No curb section or slot. Only the four lane cells remain. The fixture stops for a missing slot. |
| Another road wins every column | Empty | Keep the walked line with an empty key. No slot, sections or deck cells. The fixture stops for a missing slot. |

In the last two cases an invented curb section would set a lost cell. Keeping
the slot without its section causes the host reader to refuse the file.
In both cases the road solve succeeds and its review summary names `lane` and
`curb` and explains that AEUI 4 requires a surviving section. Verify that AERD
retains `curb` with zero points. The first three cases need no omission notice.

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
