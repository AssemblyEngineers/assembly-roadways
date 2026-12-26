# Ground catalog during a handover

Start with the [version 1 lane](../../v1/README.md) after its six stone blocks stand.
The design now marks lane for removal and gives west the same line, type and kit.
The ownership query still names lane for all six blocks. West solves first and adopts
the stone unchanged. These are payloads without Engine envelopes.

* [detail](detail.hex) is west's accepted detail. Replace the element name and the
  six winner names in the original detail, change each predecessor from dirt to
  stone and recompute the CRC. Use the same stand-in digests, solved and formation
  payloads as in version 1. The new keeper publishes all six original dirt claims.
* [ground.aeground](ground.aeground.hex) is AEGS 5, bound to west's detail. Its first
  column introduces dirt, air and stone in that order. Each write has target and
  witness stone. All six originals remain dirt.
* [ground.aer](ground.aer.hex) is AERG 3, anchored at west. Both members still
  list the six positions. Lane's supersession list has six entries with keeper
  and writer lane, target stone, holding 0 and original dirt. West's list is
  empty. Each current record names west as keeper and writer. Its transfer flag
  introduces lane, west, the digest of west's detail and the exact captured stone.
  The optional observed builder also names lane, corresponding to the positive
  answer for the witnessed stone.

Check both accepted details against their respective rows. The current record
has only one writer. The overlap does not prove who built the stone. Solve lane
again to withdraw its old writes and claims before planning. With a repaired CRC,
reject an out-of-order supersession, a mismatched original and a transfer that
disagrees with west's digest or the captured state.
