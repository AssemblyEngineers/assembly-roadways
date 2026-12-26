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
