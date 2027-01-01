# Junction ground fixture

Decode each hex file after removing whitespace. The anchor is the exact
[standing junction solution](../junction/solved.hex) with its
[formation](../junction/formation.hex). Use the same stand-in inputs as
the [junction fixture](../junction/README.md). This example tests the
store during a handover. Only the junction's files are available.

| File | Bytes | CRC-32 |
| --- | --- | --- |
| [Ground catalog](ground.aer.hex) | 3,268 | `1c907943` |
| [Ground history](ground.aeground.hex) | 642 | `37c2dbd9` |

The assembly spans heights -1 through 2. Every saved column has dirt at -1
and 0, then air at 1 and 2. AEGS 5 uses the palette dirt, air, bricks,
stone and smooth stone in that order. Record the twelve outline layers
and the pending return at [3, 0, 0]. Each witness equals its original
except that [-1, 0, 0] and [3, 0, 0] witness stone. The leaves clear
at [0, 2, -1] has no saved write.

In AERG 4, `meeting` has kind 1, the twelve placements and the clear
in its footprint, nine dry surveys of height 0 and no supersession.
Its own type digest repeats byte 06. The peer `west` has kind 0,
an own digest of repeated byte 04, a stand-in detail digest of repeated
byte 05 and an own type digest of repeated byte 07. Its single accepted
footprint position is [-1, 0, 0] and its station column is [-1, 0].
The peer row tests the catalog without requiring the peer's private files.

At [-1, 0, 0] the current keeper is west and the writer is meeting.
The unchanged adoption binds west, meeting, the digest of the anchor
and stone. West's supersession retains its former stone placement and
dirt claim. There is no separate observed builder. Meeting keeps the
other eleven placements and the giving-back record at [3, 0, 0].
The latter has no writer and is outside the current outline.

Read and re-encode both files. Verify the exact anchor footprint, survey
and claims. With a repaired CRC, refuse an unknown kind, an anchor
marked as a road, a junction with unknown columns, a wrong bearing or
water flag, or a transfer bound to another digest.
