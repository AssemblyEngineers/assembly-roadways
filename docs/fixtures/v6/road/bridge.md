# Version 4 road detail

The [bridge detail](bridge.hex) uses the [version 3 lane](../../v3/road/README.md).
Set the version byte to 4 and the solver revision to 13. Preserve the connected
walk indices. Append the 32-byte digest of the bridge type followed by the
32-byte kit digest before recomputing the checksum. This wire fixture uses
the bytes 0 through 31 and 32 through 63 for the two digests.
The lowerer checks both digests even when no bridge was proposed.
