# Junction catalog with position evidence

Decode the hex files after removing whitespace. The anchor is the synthetic
[post fixture](../../v2/junction/README.md) with the same stand-in digests,
except that the junction type's own digest repeats byte 06. The junction
is the only member. It keeps and writes all 34 occupied layers, including
the two overhangs. The assembly spans -1 through 8. Original ground is dirt
at -1 and 0, with air above. All witnesses match the original.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| [Catalog](ground.aer.hex) | 11,726 | `4ab4ccce` |
| [Ground history](ground.aeground.hex) | 1,152 | `e75feb05` |

The list at byte 7236 has one entry, `meeting`, with its full accepted
[standing payload](../../v2/junction/post.hex). The blob starts at byte
7252. A changed blob, wrong name or repeated entry must fail even
with a repaired catalog checksum.
