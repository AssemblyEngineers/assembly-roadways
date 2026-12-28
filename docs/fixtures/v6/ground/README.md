# Completed plant return

Decode the hex files after removing whitespace. Use the [version 1 road
detail](../../v1/detail.hex) and the same six held dirt cells, road digests
and stations. The catalog also remembers a completed return at (0, 1, -1).
Its original is grass above dirt. Its target, witness and applied state are
all air. The road keeps that record without a claim, writer, transfer or
observed builder. The fitting list is empty.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| [Catalog](ground.aer.hex) | 1,658 | `e6a5a187` |
| [Ground history](ground.aeground.hex) | 442 | `3afddb55` |

The holding at byte 1417 is 5. Replacing it with 4 and repairing the checksum
leaves a noncanonical version 6 catalog. Changing the keeper to a missing road
or placing the same holding on a stone write must fail validation.
