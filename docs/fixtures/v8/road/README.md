# Version 6 road detail

The [detail](detail.hex) starts from the [version 5 example](../../v7/road/README.md).
Set the version byte to 6 and the solver revision to 15. Keep the bridge flag at
offset 237. Insert a tunnel flag of 1 at offset 238, the count 2 as a four-byte
integer and the bytes 128 through 191 for the two adjoining bridge digests in
written order. Preserve the remaining fields and recompute the checksum.

The first digest starts at offset 243. The second starts at offset 275. Changing
either bridge's solved files makes the road stale. An edit that introduces a new
name leaves the captured digest list shorter than the written list until the next solve.
