# Junction fixtures

The [AERJ 3](../../../formats.md#junction-solution-aerj-1-to-3) files use the
same inputs, layers, claims and formations as the [version 2 fixtures](../../v2/junction/README.md).
Decode the hexadecimal bytes after removing whitespace.

The [standing meeting](solved.hex) adds one byte after the use of each of its
nine columns. In signed x, z order the walk, drive and curb at each x have
headroom codes 0, 1 and 0. The [withdrawal](removed.hex) has no columns.
The [signal example](post.hex) has 15 columns and retains the two turned
parts, including the gaps below their overhangs. Only the drives have code 1.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| Standing meeting | 1,805 | `6b4da470` |
| Withdrawal | 546 | `8bc8f9c7` |
| Signals | 4,485 | `a3cf265a` |
