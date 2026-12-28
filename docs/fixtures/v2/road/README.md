# Version 2 road detail

The [detail](detail.hex) is the [version 1 lane](../../v1/README.md) with its two
corner stations saved. Use the same solved and formation payloads. The version byte
at offset 4 is 2 and the solver revision remains 1. The new list starts at byte
277 counting from zero. Its three big-endian words are 2, 0 and 1. The steps and
all later records move forward 12 bytes. Recompute the CRC-32 over all preceding
bytes. The private stores in the version 1 example bind the original detail, so
this fixture tests the road payload and companions alone.

Read the exact indices, compare the forms with version 1 and verify the companions.
With a repaired checksum, refuse a negative or excessive count, a missing end,
a repeated index or an index beyond the walk. A removed road has no corner stations.

## Ordinary meetings and held clears

The two-station fixture also exercises revisions 9 and 10. Replace the word at byte 5
with 9 or 10 and recompute the CRC32. The road has no meeting or clear, so its projection is
identical. The original revision remains readable for history and drawings.

## Hanging stations in revision 8

The engine's `RoadFormsTest` uses the same two-station fixture for a controlled
reader test. Write revision 8 at byte 5, the missing bearing sentinel at byte
253, and support 1 at byte 257 and 2 at byte 275. Recompute the CRC-32. This
tests only the detail and its forms. The three winning bases at x = 0 take
`station 0` and the three at x = 1 take `station 1`. Changing the first support
to 2 makes all six take `stations 0 to 1`. Restoring the second support to 0
removes its three spans. The private river captures in `tests/roads.py` exercise
the corresponding formation, host and store files together.
