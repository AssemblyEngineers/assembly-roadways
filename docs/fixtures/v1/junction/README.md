# Junction fixtures

Decode the hexadecimal bytes after removing whitespace. These are independent
[AERJ 1](../../../formats.md#junction-solution-aerj-1-and-2) examples, without Engine
envelopes or private stores. The digests stand in for Engine inputs. Repeat byte
01 for the junction's own digest, 02 for the named junction type, 03 for the
junction kit and 04 for the named road. In the removal example replace 01 with
05. Use the [default road settings](../README.md) with clearance 4. Compute
the settings and formation digests from their actual bytes.

| File | Bytes | Meaning |
| --- | --- | --- |
| [solved](solved.hex) | 1,792 | Standing meeting, CRC-32 `df701255` |
| [formation](formation.hex) | 490 | Nine pins and twelve claims |
| [removed](removed.hex) | 542 | Withdrawal, CRC-32 `ce8237e6` |
| [removed formation](removed.formation.hex) | 118 | No pins and two claims |

The junction `meeting` names one road, `west`, with a straight line from
[-2, 0, 0] to [2, 0, 0] and width 3. Use `at = [0, 0, 0]` and a type with
corner 0 and no marks, parts or ring. The center is [0, 0, 0] and the radius
is 1. The road's strips from left to right are `walk`, `lane` and `curb`.
Each has width 1. Only the walk rises, by one block. Use the junction kit
roles `walk` for bricks, `paving` for stone and `curb` for smooth stone.

The three included stations each supply all three columns. The original dry
bearing height is 0 for each. The pins are at -1 with clearance 6 for the
raised walks and 5 for the rest. There are twelve placements, guarded by
dirt at the base and air above, except at [-1, 0, 0] where the road already
built stone and keeps the original. The junction takes over that placement
with a stone guard and no claim. Clear oak leaves with `distance=1` at
[0, 2, -1]. Return dirt over stone at [3, 0, 0] where an earlier footprint
ended. The eleven held claims and one giving-back claim include no claim
for the vegetation clear.

The withdrawal keeps a clear at [0, 2, 0], gives back dirt at [3, 0, 0] and
removes bricks at [1, 1, 0] while still owing oak leaves with `distance=1`.
Neither the meeting nor its columns survive. The dirt restoration is yielding
ground and the other two forms are guarded removals.

For refusal cases pair either payload with the other's formation, drop either
member, truncate the payload or change its checksum. Recompute the CRC after
swapping the first two columns, changing the road index, removing one raised
layer or repeating a claim. In the standing file the column, cell and claim
counts begin at byte offsets 268, 551 and 1403 respectively.
