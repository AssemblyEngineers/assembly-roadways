# Ground shared by roads and junctions

Use the [ground catalog](formats.md#ground-aerg-1-to-3) for both kinds. A road
uses AERD in `detail` as its primary payload. A junction uses AERJ in
`solved`. The last participant to save supplies the anchor and its exact
payload binds the complete AEGS file. Each participant still checks its own
accepted files before using the store. A junction checks `solved` and
`formation`, including the settings digest, pins and keeper claims.

## Ground catalog, AERG 4

Write revision 4 for a catalog with one or more junctions and no fitting
evidence, including one awaiting completion of its removal. For road-only
catalogs use the existing choice
between revisions 2 and 3. Read revisions 1 through 3 as road members.
Revision 4 uses the complete revision 3 layout with one extra byte immediately
after each member name and before its primary payload digest. Write 0 for
a road and 1 for a junction. Refuse any other code, a revision 4 file with
only roads or an anchor whose kind disagrees with its member.

For a junction write the SHA-256 digest of the complete AERJ payload,
the junction's own digest from AERJ, the junction type's own digest,
the removal flag and the footprint in the same order as for a road. Include
every placement and clear in the footprint, including a vegetation clear
without a ground write. Exclude restorations. Write the known stations
flag as 1 and use the following list for every actual outline column in
signed x, z order, once per column regardless of the number of layers.
The list is empty on removal. A road keeps its station list and can still
carry unknown stations from revision 1.

Keep one first survey per horizontal column used by either kind. Match
the bearing height and water flag of every AERJ column to that survey.
For a new junction column without a survey, use the original AEGS runs
if a previous road covered the column. These include the bearing layer
below an old road edge even after a fitted earthwork changes it. Use the
capture for an untouched corner. Keep the survey while any member still uses the
column. A junction replacing a road's upper layer does not create a second
survey. A road retaining a claim at a corner keeps its original even when
the junction supplies the current target.

Apply the revision 3 supersession, observation and transfer rules to both
kinds. A transfer digest binds the successor's primary payload. Keep one
record per affected elevation. The first keeper publishes the claim and
the current writer supplies the guard. The winner alone supplies a pin
for an occupied column. Keep the original through changes of writer,
including the upper half of a plant cleared by the lower placement.
When the last participant leaves, the keeper alone restores or records
the debt. AEGS remains unchanged.

See the [junction ground fixture](fixtures/v1/junction-ground/README.md).


## Ground catalog, AERG 5

Use revision 5 when at least one active junction has accepted fitting
cells. Keep the complete revision 4 layout. After the last
position and before the checksum, write a nonempty list in ascending junction
name order. Each entry holds the junction name and one blob containing its
complete accepted AERJ, including at least one fitting. The member's primary
digest must match these exact bytes. Read the entire payload and verify the member's kind, name, digest,
footprint, survey and claims, including any supersession, as for the anchor.
Reject an unknown name, duplicate, withdrawal, road, mismatched digest or
broken payload. Keep the previous evidence across every other solve. Replace
it on that junction's own solve and drop it on withdrawal or when the last
fitting goes away. Write revision 4 when there is still a junction but the
evidence list is empty.

An earlier junction without an entry has no such position evidence unless
it supplies the anchor. If a keeper needs to distinguish an old deck from
a fitting and lacks evidence, solve the junction first. Its worker can read
its own saved members. A road never reads another participant's kit. The named
origin comes from the support and must be occupied in every valid model. The
evidence proves only what that junction last proposed. Its current outline
and actual support positions come from the design. Keep a prior fitting
only where its part, origin and turn agree with a current request and the
saved guard and writer agree with the catalog. The junction's own solve
checks the current kit and every occupied offset. A gap has no placement.
An earlier raised walk that is now flat needs its keeper's restoration.
When a road restores the bottom of a removed fitting, its earlier change
can strand an upper block until the junction restores that layer. Require
the accepted fitting record, original air, the exact standing target and
a positive builder answer for the junction. Its own guarded restoration
must be in the same plan.

Use the [version 5 fixture](fixtures/v5/junction-ground/README.md) for
the additional list. The file limit still includes every copy and the checksum.

## Ground catalog, AERG 6

Use version 6 only while at least one completed plant return is recorded.
Keep the complete version 5 layout, allowing its final fitting list to be
empty. The record holding byte adds value 5 for a completed return. This
value belongs only to current catalog records. Write a superseded record
with the ordinary dormant holding 4 because neither has a public claim.
When the last completed return leaves, use the earliest applicable version
under the earlier rules. Versions 1 through 5 retain their original meanings.
In particular, a dormant debt can still become due when an obstruction leaves.

A completed return has an active road keeper, no writer, no transfer and
no observed builder. Its cell is absent from all member footprints and claims.
The matching AEGS row contains a single rooted plant as the original, with
exact air as target, witness and applied state. Reject a mismatch, a withdrawn
keeper, a junction keeper or an entry with any outstanding supersession.

Use holding 5 only after Earthworks has released the owed write and the
capture shows the exact plant returned by a named following fit. Check the
original soil, or require that the same fit returned the soil when the stored
support was air. Omit this row from the writable selection. Recheck the
standing plant and its support on every solve of the keeper. If the plant
disappears, its evidence expires. Never revive the debt, claim the cell or
write the plant back. Release the evidence on withdrawal. A fresh clear or
placement needs the usual exact guard, builder, support, claim and pin checks.
The completed return supplies no permission to write.

The [version 6 fixture](fixtures/v6/ground/README.md) shows one completed
return beside a road with no junctions.
