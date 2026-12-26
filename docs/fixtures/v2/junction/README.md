# Junction fixtures

Decode the hexadecimal bytes after removing whitespace. These
[AERJ 2](../../../formats.md#junction-solution-aerj-1-and-2) payloads use
the same digest placeholders as the [version 1 fixtures](../../v1/junction/README.md).

| File | Bytes | Meaning |
| --- | --- | --- |
| [solved](solved.hex) | 1,796 | Same standing meeting and formation as version 1, CRC-32 `de02bc29` |
| [removed](removed.hex) | 546 | Same withdrawal and formation as version 1, CRC-32 `8d2216ed` |
| [post](post.hex) | 4,470 | Two turned signals, CRC-32 `7fbceeaf` |
| [post formation](post.formation.hex) | 841 | Fifteen pins and 23 claim runs |

The post file is a synthetic lowerer fixture. It exercises a turn and an
overhang on the version 1 road extended from [-3, 0, 0] to [3, 0, 0].
It deliberately uses the opposite turns from the solver's outward headings
on this road and a west-facing unturned head. These are wire examples only.
The solver takes the outward heading from each arm's preceding station.
The kit part has a column of `post` stone, with a `head` observer facing west
one column to its left at the top. The observer's resolved state includes
`powered=false`. The two instances illustrate different base heights.

At x = -2, the curb at z = 1 gives origin [-2, 1, 1]. The post rises to
y = 6 with turn 0. At x = 2 the walk at z = -1 gives origin [2, 2, -1].
The post rises to y = 7 with turn 2. Both heads overhang z = 0 with air
from y = 1 through 5 or 6. The second faces east. Both lane columns keep deck
top 0 and have formation clearance 11 or 12 from their pins at -1. Every occupied
layer has its own claim, dirt at the base and air above. The fitting count
starts at byte 3846. Refuse a missing head, duplicate record, wrong turn,
offset or origin even with a corrected checksum.
