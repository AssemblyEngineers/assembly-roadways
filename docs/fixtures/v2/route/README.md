# Route trace

[trace.plan.hex](trace.plan.hex) is an [AERP 2](../../../formats.md#route-trace-aerp-2)
payload of 329 bytes, including CRC-32 `b84ea9d9`. The owner, type, settings,
digest placeholders and proposal history match the [editable route](../../v1/README.md#road-plans).
The main line has three exact corners, `[0, 65, 0]`, `[1, 65, 0]` and `[2, 65, 0]`,
with a zero inner radius. All three stations are held. The two outer stations
have bearing height 64. The middle station has no bearing. All water heights
are absent.

To test the reader, recompute the CRC after changing a station to a nonadjacent
column, changing a height beyond the range, repeating a held index or moving
the first station away from its endpoint. The reader must reject each change.
