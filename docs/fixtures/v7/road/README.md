# Version 5 road detail

The [detail](detail.hex) starts from the [version 4 bridge](../../v6/road/bridge.md).
Set the version byte to 5 and the solver revision to 14. Insert a one-byte bridge
flag of 1 at offset 237 after the formation digest. Preserve the connected walks
and bridge inputs. Append bytes 64 through 95 for the tunnel type and 96 through
127 for the tunnel kit before recomputing the checksum. For a tunnel alone set
the flag to 0 and omit the two bridge digests.

Revision 15 retains this layout and supplies the places described in [Slots and lanes](../../../formats.md#slots-and-lanes).
