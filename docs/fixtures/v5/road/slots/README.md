# Road slots, AERD 2 revision 10 and AEUI 5

Use the [two-station lane](../../../v1/README.md) and its unchanged
[formation](../../../v1/formation.hex). The [revision 8 pair](../README.md)
has the same six guarded placements and two lane runs. The new
[detail](detail.hex) and [host](solved.hex) add the two places of
`curb`, in station order, with the corresponding host digest in the detail.
The host keeps revision 1 and has no sweep sections or sweep slots.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| Detail | 1,064 | `9cb6cd3a` |
| Solved | 499 | `e26d2363` |

Each file gives the points below in x, y, z order. The wire order is x, z, y.

| Station | Place | Facing |
| --- | --- | --- |
| 0 | (0, 1, -1) | East, 1 |
| 1 | (1, 1, -1) | East, 1 |

Read the host through `HostSlots.read`. Re-encode it with `SolvedWriter`
and compare every byte. Lower the six guarded placements and the empty
sweep for the generic part binding. It gives exactly those two places.
A change to a single point in either file fails the comparison even with
repaired checksums and host digest. A point at y = 2 fails the height
check even if both files agree. The revision 8 pair remains readable
for history, with its original empty list.

### Reserved places

To test the detail reader, change the use byte of each column to 2 at offsets
313, 340, 368, 396, 423 and 451. Add an empty `lanes` slot after `curb`.
This leaves no winning drive. The reader must refuse the two `curb` points
until both lists are empty.

For a guarded clear, insert a seventh cell immediately before byte 524 and
change the count at byte 463 to 7. Its position is (0, 1, -1), action 1,
role `clear`, predecessor `minecraft:grass` and target `minecraft:air`.
The original first point is now invalid. A restoration of air at that same
cell is also incompatible with the point. For that case, change the claim
count at byte 817 to 7 and insert a giving-back claim for the original air
at (0, 1, -1) before byte 853. These offsets refer to the unmodified file.
Recompute the checksum in each
case. These mutations test AERD alone.
