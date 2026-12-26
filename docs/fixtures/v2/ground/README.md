# Ground catalog with known stations

Use the same road, capture, detail and history as the [version 1 fixture](../../v1/README.md).
The [version 2 catalog](ground.aer.hex) changes the version byte to 2 and inserts
a flag of 1 and a list of two columns, (0, 0) and (1, 0), after the six footprint
positions. The final CRC covers the new bytes. The anchor is still the earlier
detail. The two station columns are the only surveys. A road that loses a station
keeps the station column even when it has no write there.
