# Version 3 road detail

The [detail](detail.hex) uses the [version 2 lane](../../v2/road/README.md)
with the same companions. Set the version byte to 3 and the solver revision
to 11. The strip named curb is a walk in this example. Change the use bytes at
offsets 313 and 396 to 2. The two winning walk columns have open faces.
Append three big-endian words before the checksum, giving the count 2 and the
zero-based indices 0 and 3. Recompute the CRC-32.

Only those two columns need sidewalk headroom. Check the indices in the
reader and the exact positions in the finished rule. Reject duplicates,
out-of-order indices, non-walk columns and indices outside the table.
