# Ground shared by roads and junctions

Use the [ground catalog](formats.md#ground-aerg-1-to-3) for both kinds. A road
uses AERD in `detail` as its primary payload. A junction uses AERJ in
`solved`. The last participant to save supplies the anchor and its exact
payload binds the complete AEGS file. Each participant still checks its own
accepted files before using the store. A junction checks `solved` and
`formation`, including the settings digest, pins and keeper claims.

## Ground catalog, AERG 4

Write revision 4 whenever the member list contains a junction, including
one awaiting completion of its removal. Otherwise use the existing choice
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
