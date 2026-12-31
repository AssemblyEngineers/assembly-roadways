# Road host, AEUI 5

Use the [two-station lane](../../v1/README.md) and its unchanged
[formation](../../v1/formation.hex). The [detail](detail.hex) is AERD 2,
revision 8, with corner stations 0 and 1, the new host digest and zero points
for `curb`. The [solved](solved.hex) file is AEUI 5, revision 1. These are
payloads without envelopes or private stores.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| Detail | 1,030 | `ae30b434` |
| Solved | 465 | `3afd2837` |

Read the host through `HostSlots.read`. The walked sweep has an empty key at
station 0 and no slots. The line declares `curb` with across 0, up 1, spacing 1,
no followed section and no places. Its six explicit stone cells cover the two
edge blocks at z = -1 and the four drive blocks at z = 0 and 1. The two lane
runs each span x = 0 through 1 at y = 0. There are no clears, carried boxes
or supports. Lower the six guarded placements from the detail, each over dirt.
The host must reproduce the same parts without adding any cells.

For a lost curb, keep the declaration and both lane runs, dropping the two
edge placements and their pins. When another road wins every column, keep the
line and `curb` but declare zero lane runs and no placements or pins. A road
with only walks also declares zero runs. Withdrawal removes the line entirely
and leaves no lane declaration. The [version 4 host](../../v1/solved.hex) is
stale for lowering and slot reads. Use its bound detail and formation for
history only.

The current road solver writes revision 16. The historical [revision 10 pair](slots/README.md)
shows the same lane with curb places.
