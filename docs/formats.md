# Saved roads, junctions and ground

A road solve proposes three solved members and two private store files together. A junction
proposes two solved members and the same two store files. The Engine accepts the whole change
or none of it. The members contain payloads inside the Engine's solved-file envelopes.
All lengths and digests here refer to payloads. The Engine tracks the assembly, capture, settings,
protections, queries and declared reads separately.

Paths in this reference are relative to the assembly. For an assembly named
`roads`, the saved members live in `roads/data/solved/`. The world also keeps
`.ae-world/bindings/roads.json`. Each row names the assembly-relative file,
its complete fingerprint and the full element names and local members that
use it. Keep this table with the solved files and stores. A review publishes
the new table and its accepted files together.

| Location | Format | Reader |
| --- | --- | --- |
| `detail` | AERD 1 to 6 | Roadways lowerer, solver and Studio |
| Road's `solved` | AEUI 5 | Urban Infrastructure's `HostSlots` and Roadways |
| Junction's `solved` | [AERJ 1 to 3](#junction-solution-aerj-1-to-3) | Roadways lowerer and solver |
| `formation` | AEFM 1, 2, 3 or 4 | Earthworks |
| `data/stores/roadways/ground.aer` | AERG 1, 2, 3 or [4 through 6](ground-history.md#ground-catalog-aerg-4) | Roadways solver |
| `data/stores/roadways/ground.aeground` | AEGS 4, 5 or 6 | Earthworks' `GroundHistory` |

For a road, use `Solution` with `detail` as its primary member and `solved` and `formation`
in `others`. A junction uses `solved` as its primary member and only `formation` in `others`.
The two store names have no owner directory. An owned file can only be replaced by its own
element, and an orphan directory prevents a solve (AE8028). A component-wide file lets a
successor keep the original when an element goes away. Store files are upserts.

The three road solution members are implicit. The Engine binds `data/solved/<name>.detail`,
`data/solved/<name>.formation` and `data/solved/<name>.solved` under the design file's
data root. Writing a solved member in the design is refused (AE2341). See the Engine's
`Binder.extensionMembers`.

## Encoding

Integers are signed, four bytes, most significant byte first. Counts and lengths are
nonnegative integers. A list is a count followed by its entries. A blob is a length followed
by its exact bytes. A byte is unsigned. Flags are bytes of value 0 or 1. A digest is the
32 raw bytes of SHA-256. A position is three integers in x, z, y order. Coordinates and
heights are in blocks. A column is x, z. A station is an integer counting from 0 along
the Engine's walked path, including both ends. A token is a byte length of 1 to 255 followed
by ASCII letters a to z, digits or `_./:-`. A name is a token matching `[a-z][a-z0-9_]*`.
An optional name is a flag followed by the name only when present.

A state is a block ID token and a list of property name and value tokens in ascending name
order. States used as evidence include every property from the selected registry. Lists of
names use code point order unless otherwise stated. Cell lists use signed x, z, y order.
Every file of our own ends in an integer holding the CRC-32 of all preceding bytes, including
the magic and version. Check the size, magic, version and checksum before decoding. Check
counts against the remaining bytes and field limits before allocating. Refuse unknown codes,
duplicate keys, out-of-order entries, invalid references, arithmetic overflow and trailing
bytes. The writer reads back its answer before proposing it.

## Road detail, AERD 1 to 6

Read the fields below in order. The first four bytes are ASCII `AERD`, followed by version
byte 1 to 6 and solver revision integer 1 through 16. New solves write revision 16.
Use version 6 for a road with a nonempty captured `bridges` list. Otherwise use
version 5 for a road naming `tunnel_type`, version 4 for a road naming
`bridge_type` and version 3 for the remaining roads.
Version 2 adds the corner station list and its checksum coverage. Revision 2 settles
meetings. Revision 3 requires room above the walks of roads with no drive strip.
Revision 4 preserves the first keeper when roads exchange blocks.
Revision 5 narrows wider approaches at a shared end.
Revision 6 keeps single plants and matching dry pairs cleared immediately above a winning deck.
Revision 7 measures painted lines in blocks along the stripe and skips stair elbows.
Revision 8 saves hanging stations, omits their pins and paints the required railings.
Revision 9 protects walks across ordinary edges and places meeting steps. A meeting
step is an ordinary placement in the cell table, with its height in the host and
formation. The grade list still describes only changes between stations.
Revision 10 distinguishes held clears from placements in the Earthworks formation.
Revision 11 adds a list of connected sidewalk columns.
Revision 12 includes the written decks of followers and detached roads with
a remaining turn in the election. Version 3 carries revisions 11 through 16.
Revision 13 includes bridge proposals and railings at their banks.
Version 4 requires revision 13 through 16. After the version 3 connected walk indices and
before the checksum, write the digest of the named bridge type followed by
the digest of the bridge kit, including the installed default kit.
Compare both digests and the presence of the bridge type with the current road.
This includes refusals, covered stretches and disabled proposals. The host
still binds only its own inputs. See the [version 4 fixture](fixtures/v6/road/bridge.md).
Revision 14 checks tunnel proposals and existing tunnel ranges.
Version 5 requires revision 14 through 16. Immediately after the formation digest, write a
one-byte flag for the presence of `bridge_type`. After the connected walk indices,
write the bridge pair if the flag is set. Then write the digest of the named tunnel
type and the digest of `tunnel_kit`, including the installed default when omitted.
Compare both pairs and the presence of the types with the current road before planning.
See the [version 5 fixture](fixtures/v7/road/README.md).

Version 6 requires revision 15 or 16. Immediately after the formation digest write the
bridge and tunnel type flags in that order, then a positive count and one digest
per captured `bridges` entry in written order. Use `Element.digestOf(bridges, index)`,
including the solved files. After the connected walk indices write each flagged
type and kit pair, bridge first. A change to the count or any digest makes the
answer stale. An edit to `bridges` binds the edited road digest but records only
the original bridge inputs. The accepted road is pending once so a fresh solve
can read the new supports. See the [version 6 fixture](fixtures/v8/road/README.md). The [viaduct tests](../tests/roads.py) check both
passes and the plan after a second solve with the bridges in place.
Revision 16 moves the place on an even walk to the middle column nearer the drive.
It retains the layouts of versions 3 through 6.
Versions 1 and 2 retain revisions 1 through 10.
Read earlier revisions for history and drawings. A plan requires revision 16 and
treats older revisions as stale. Advance the revision when a solver changes its answer
for identical inputs. A different wire layout needs a new format version and a fixture.

| Field | Encoding and meaning |
| --- | --- |
| Element | Kind name, element name, flag for removal |
| Road | `Element.digest()`, or `Problem.digestWith` of the accepted edits when copying a followed line |
| Type | `Element.digestOf(type)` |
| Kit | `Element.dataFileDigest(kit)`, including the default kit |
| Settings | Digest of the setting bytes below, then those bytes |
| Follows | Flag, then `Element.digestOf(follows)` when present, including the plan files |
| Host and formation | `solved` digest followed by `formation` digest |
| Bridge flag | Versions 5 and 6. Flag for the bridge pair |
| Tunnel flag and adjoining bridges | Version 6 only. Flag for the tunnel pair, then a list of named bridge digests |
| Stations | List of station records |
| Corner stations | Versions 2 through 6. List of station indices, one integer per written corner |
| Steps | List of step records |
| Columns | List of column records |
| Cells | List of cell records |
| Claims | List of claim records |
| Slots | List of slot records |
| Connected walks | Versions 3 through 6. List of winning sidewalk column indices |
| Carrier inputs | Version 4 bridge pair or version 5 optional bridge pair and tunnel pair or version 6 flagged pairs |
| End | CRC-32 |

The settings bytes are 24 bytes in order. Use a four-byte integer, 0 for right-hand
traffic or 1 for left-hand traffic. Then write `max_fill` and `max_cut` as nonnegative
signed eight-byte integers, most significant byte first. End with the four-byte integer
for Urban Infrastructure's `clear_over_road`. Never narrow either limit to four bytes.
Resolve defaults before encoding. The lowerer compares the first three values with its own
settings and the three input digests with the Engine's answers. The solver checks the settings
digest against the bytes. It reads the other group's clearance through `Problem.setting`, so
the Engine also tracks that read. The solver and lowerer compare each companion digest with
`Element.dataFileDigest`. A type edit, a kit file edit at the same path or a new followed
plan therefore invalidates the answer. A file move with identical bytes changes no digest.

### Corner stations

In versions 2 through 4, write the station numbers the solver assigned to the corners, in written
line order, immediately after the station records. Include the two ends. A removal has
count zero. Otherwise require 2 to 1,024 entries, at most the station count, starting
at 0 and ending at the last station. Each number is strictly greater than its predecessor.
Check the count against the remaining bytes before reading the list. For a current road
the count must equal the number of corners in its line. The writer reads back the list
and checks it against the solver's own assignment before proposing the result.

Studio uses the saved indices and the written corner heights for the exact rise over
run, before rounding and steps. It never locates a corner by searching the finished
walk. For version 1, a two-corner road has known ends. For a longer line, show the
accepted stations and ask for a new solve to recover the measurements. A stale road
shows the last accepted stretches without measuring the edited line.

The [version 2 road fixture](fixtures/v2/road/README.md) gives the exact bytes.

### Records

| Record | Fields in order |
| --- | --- |
| Station | Center position at deck height, original ground height, support byte, optional carrier name |
| Step | Lower station, higher station, step role token |
| Column | Column, nearest station, deck height, use byte, strip name, winning element name |
| Cell | Position, action byte, role token, predecessor state, target state |
| Claim | Position, holding byte, original state |
| Slot | Strip name, list of points, each a station, position and facing byte |

Station order is path order. The ground height is the highest original bearing block or
`-2147483648` when none exists in the capture. Support 0 stands, 1 hangs over low ground,
2 hangs over water and 3 hangs through high ground. Only hanging stations may name a
carrier. Revision 8 leaves the carrier absent for handwritten structures. Water takes
precedence. With no water, a missing bearing or a rise greater than `max_fill` gives 1,
and a cut greater than `max_cut` gives 3. A dry dip within the limits stands even for
one station. A span is a maximal run with equal support and carrier. A standing station
between runs keeps its pin even if one bridge reaches across both.

After the guarded writes, emit a unit span box for each winning hanging column in
column order, at its station's deck height. Label each box with the run's zero-based
station numbers, for example `station 5` or `stations 31 to 33`. A losing column
contributes no box. A station keeps its support even when every column loses.

The station centers, ground heights and spans give Studio its profile. A step joins
consecutive stations differing by one in height. Sort by the earlier station, recording the lower end first even on a descent.
Use the resolved kit role placed there, `step` by default. The actual layer at
each column comes from the cells.

Include every deck column, including losses, once. Use 0 for drive, 1 for edge and 2 for
walk. The winner is the road itself for a column it builds. A lost column names the road
or junction that won. A road passing overhead has its own column at its own height.
The winner follows from members and types, independent of the kit or the store. A
lost column keeps the road's own station, height, use and strip, even if the winner's
deck height differs by one. Where a peer's drive strip crosses a winning column,
suppress the marking but keep the strip's own paint. A solver
uses `Problem.peersNear` for roads and junctions, `Problem.peersAtEnds` for bare
continuations and `Problem.peers` for types. The Engine records the questions,
peer names and member digests. A peer supplies no files.

After the slot list in versions 3 and 4, write a count and zero-based indices into
the column table in strictly increasing order. Include each winning sidewalk
on a road with drive strips where a checked walk face joins another road.
Exclude rail-guarded faces and ordinary decorative sidewalks. A path already
checks all its winning walks. A withdrawal has an empty list. Reject repeated
or out-of-range indices, non-walk columns, losing columns and entries on
roads without drives. The [version 3 road fixture](fixtures/v3/road/README.md)
shows the additional list.

For checking physical surfaces, use the accepted non-air targets grouped by the
record's writer and full position. Include only active peers with matching road
and type own digests. A missing or stale member supplies no surface evidence.
These states do not change ownership, authorize a write or replace the current
road's lowered blocks.

Cell actions are 0 place, 1 clear and 2 restore. Place uses the kit role, including markings,
steps and railings. A railing occupies one layer above the finished strip and step.
Its body role is distinct from the surface and edge roles. Clear uses `clear` and
targets air. Restore uses `restore` and requires a keeper claim at the same x, z and y.
A giving-back claim restores the exact original state, including its properties.
When a road or junction would restore grass or mycelium directly under its own
held placement, write plain dirt with the same guard and keep the exact original
in the claim. The placement one block above must have a held claim and a local
placement cell. A clear, a restoration or an open or spilling cell cannot serve
as the cover. This applies to partial placements too. Leave existing ground alone
where there was no restoration. When the cell opens, restore the saved original.
An owed claim restores `minecraft:air` with no properties. Either claim may remain
without a write while the return is deferred. Include the guarded write even
when the capture already holds its target. An omitted column contributes no deck writes.
An old raised block above a lost column can still need a restoration. The solver checks
the full set of writes against the same column decisions before returning it.

Claims expand the formation's claim runs, with 0 held, 1 giving back and 3 owed. They
include the original states and only the cells this element keeps in trust. For each
standing column the winner pins the cell immediately below the deck. Set `clearAbove`
to the distance from this pin to the highest occupied deck layer, plus
`clear_over_road`. No pin belongs under a hanging or lost column. Use `Formation.Builder` and its canonical version selection.
With claims it writes version 3, or version 4 when a held claim clears a cell.
Use `Builder.clear` for each held cell whose checked target is air and `Builder.hold`
for other held cells. When another road wins the placement, use its elected layer
even if the keeper still records the previous air target. AERD and AERJ record
both kinds of held cell as holding 0.
Use `GroundHistory.addClaimsTo` on a temporary builder
for the selected cells. Combine them with the keeper's retained claims from the catalog
and ground record as described below. Retain the Earthworks holding and state,
including properties. A claim at a placement or clear must be held. The keeper can hold
the claim without a local write when another road places the block. The writer then
publishes the placement without a claim. Vegetation clears can also lack a claim.
Clearing a cell also needs the appropriate clearance or opening.

Slot names are the edge and walk strips, including a median, in name order. Points are
in increasing station order, with 0 north, 1 east, 2 south and 3 west. Include only
the places that the road offers, omitting losses, crossing lanes, junction outlines
and tapers too narrow for the slot. AERD lists every eligible strip once, even
when its point count is zero. A taper can remove every column of a declared strip.
Keep its name and zero points. A slot with places requires winning columns of that
strip. The reader rejects duplicate names, missing observed edge or walk strips,
drive names and slots on a withdrawn road. The worker compares the complete ordered
list with the type when writing and when reopening history for the same type digest.
The station, column, step and slot lists are the drawing
data. Studio may draw the last accepted answer while it is stale. It reads the same
validated records and derives no new geometry from the current design. On removal these
four lists are empty. The cells and claims can still contain restorations and debts.
If withdrawing the deck would leave a plant unsupported, record the guarded clear
in AERD alone. The removed host stays empty. Such clears have no claim or AEGS
write, but count in the member's footprint until the next solve confirms their
removal. Solve again after the last build before dropping the member.

For example, if a lane at (63, 66, 137) clears grass at (63, 67, 137), write a
guarded clear with predecessor `minecraft:grass` and target `minecraft:air` at
the upper position. Record the same plant as held in AEFM and AERD and keep the
air write in AEGS. If a raised walk replaces the lane, its placement supersedes
the clear while the original keeper retains the grass for final withdrawal.

If an unbuilt road moves its deck farther below a held plant, the original can
still stand in the new road's clearance. Check the exact saved and captured
plant, its soil and the winning strip's room. Require a fitted earthwork and a
pin covering both soil and plant. If the finished history releases the unbuilt
write, leave the standing plant out of the road's cells and claims. The earthwork
records the plant when it cuts the soil beneath it. This release needs the same keeper
and writer and no outstanding handover or live builder.

After an applied withdrawal the fitted earthwork can be the live builder of
a rooted plant returned from a former cut. For a new placement in that cell
or a clear immediately above the new deck, require the verified withdrawal,
the named following builder, an exact plant guard and a held original.
For a clear, also hold the supporting soil under the new paving. A repeat
solve before apply requires the same keeper's exact earlier guard and original.
The current winning layers and pin must still cover the proposed change.
If the road still has a giving-back claim for air at the plant's position,
verify the keeper's action-2 guard against the exact former paving. The new
capture and fitted builder must confirm the standing plant. Only after the
history releases the air restoration may the road hold the plant's original.
When the road itself returned pink petals, verify the giving-back claim and
the withdrawal's air guard against the live patch, its keeper and the soil
below. Keep the complete facing and flower count in the new claim and clear
guard. A rise into that clear or a descent over the restored soil uses the same
indexed paving and soil checks as a single flower.
When a road moves back onto a fitted fill, the soil can become the held original
where the first deck stood over air. When the earthwork fills that cell under
a held placement, it lays dirt in place of grass or mycelium. The road records
the dirt it finds on its return. If the earthwork removes that fill during
withdrawal, a fresh capture may show air again. Require the keeper's giving-back
claim and exact action-2 paving guard for the dry soil. After the history releases
that claim, verify the unowned air, new placement guard and held air in the road's
current pin before accepting the new deck. If the earthwork instead returned
a plant at that elevation, require its live builder to be a named fit that
follows the road. Check the complete rooted plant and its new guard and hold
the plant's original in place of the released soil.

An active road can move away from a plant it still owes. When its fitted
earthwork restores the exact plant, retain the owed air record as completed
evidence without a claim or a road write. Check the original plant, the air
target, witness and applied state, and the live following builder. If the
road widened over air after the cut, the same builder must have returned
the supporting soil. Otherwise match the saved soil. Check this evidence
again on return, including the new pin, plant guard and held original.
Release the completed record on withdrawal or when that evidence no longer
matches.

For tall grass at (66, 67, 137) and (66, 68, 137) above a lane at y = 66,
record a guarded air write and a held claim for each half. When a raised walk
replaces the lane, the walk writes its paving at y = 67 and keeps y = 68 clear.
The original keeper holds both halves. Replacing the lower clear requires the
indexed deck below and an unclaimed, vacant upper cell.

For a clear from an earlier revision with no separate ground entry, solve the
clear's writer first. Recover the held plant only if the saved clear's predecessor
matches the original column run, the capture shows unclaimed air and the builder
index confirms the writer's exact deck below. Stop if those records disagree.
For a pair, verify both predecessors, both original runs and both vacant
cells against the same indexed deck before recovering either half.
If a revision 5 solve after apply dropped the clear of a single plant or both
halves of a pair from AERD, the original runs in AEGS are only column context.
They cannot establish who removed the plant.
Do not create a claim or restore a plant from that run alone.

### The host file, AEUI 5

Write the complete AEUI 5 payload in `solved` with Urban Infrastructure's public
`SolvedWriter.write` and `SolvedInputs`. Use solver revision 1, kind `road`, the road
digest and the inputs `type`, `kit` and, when present, `follows`, in that order, each
at index 0. Pass the exact formation bytes. The host binds the formation by length
and CRC-32. AERD binds both files by digest.

Use a walked line with the design's corners and radii at the first corner's height.
The line covers stations 0 through the last station. Its sweep has one empty key at
0, no sections and no slots. Write each winning placement once as an explicit cell.
Use surface for drive, edge for edge and walk, and body for railings. Give each part
its kit role as tag. Include the guarded clears with their predecessors. Restorations
belong only in AERD. The Roadways lowerer emits the guarded AERD cells once and uses
the bound host's body class to identify railings even when a strip shares their tag.
Carried boxes, supports, braces and the AEUI drawing are empty.

### Slots and lanes

Use the `SolvedLine` constructor with separate lists for slots and their points.
Copy every AERD slot in name order, including the edge and walk strips of a median.
Use across 0, up 1, spacing 1 and no followed section. Keep these declarations outside the host
sweep. A slot survives a lost section, a lost strip and even a loss of the entire
deck. The review identifies empty slots and lost strips. A fixture can find an
empty slot by name and stops for lack of places.

For revisions 15 and 16 and the historical revision 10 slot fixture, keep each walk slot empty when the road has no winning drive
column after tapering and meetings. The walks supply the travel surface on a
path. Keep them free even with a zero clearance setting. An edge can still
offer places. With at least one winning drive column, a walk can offer places
where the strip survives, including beside a lost section of the drive.

Take the middle offset of each non-driving strip in the actual cross section.
Before revision 16, choose the right middle offset for every even strip.
In revision 16, measure from the boundary between the two middle columns of an
even walk to the nearest drive boundary on each side of the current cross section.
Choose the middle column on the nearer side. For equal distances or no drive in
the section, choose the middle offset closer to zero.
An even edge still uses the right middle offset. At a station where a taper reduces
the strip below its full width, leave out the place. Among the columns assigned to
that station and offset, choose the one closest in plan to the station, breaking
ties by z then x. If there is none, leave a gap. Make the choice before checking
ownership. Omit it when the road loses that column, a peer's drive crosses it or
a junction owns it at that height. Also omit each connected sidewalk column
reserved by the seam check, even with zero clearance. An independent deck above or below can still
offer its own places. Use the facing of the walk at that station. The position is
the first cell above the highest guarded placement in that column, including any
raise, step or railing. Leave a gap outside the assembly or at any guarded write,
including a clear or restoration targeting air. The road still owns that edit.
Standing and hanging stations use the same rule.

A built fixture can stand over the finished non-driving strip and can move when
its support retires. Require an indexed builder with `followsTarget` and a direct
`carries` reference to the road. Leave its cells to that follower. Never use
this evidence to replace the block, claim it, clear it or excuse a lane obstruction.
A missing builder or a matching block without a receipt does not qualify. Check a direct slot row through the fixture link. A post with an independent
builder occupies its point. Keep the slot name and omit that point. If the point
was already offered, stop and require the post to move before solving again.

A generic part can stand at a verified prior place when the indexed builder
names this road directly in `on` and the road still places a non-driving strip
immediately below. The Engine stamps that part during planning, independently
of the stale solver order. No ownership is transferred. The builder query
gives a name and a dependency flag, with no role, class or future writes.
An indexed post still counts as an obstruction in the clearance of a new lane.
The road cannot require a follower to clear a cell in the composed plan.

The AERD reader checks the strip, station, winning column and height against its
own cells. It refuses a point over a walk without winning drives or at any
guarded cell. Compare every point in order with AEUI, including the facing. The
writer also checks the saved points against the settled deck and the walk.
The [revision 10 fixture](fixtures/v5/road/slots/README.md) gives the exact bytes.

The Engine binds generic parts through sweeps. For a straight, level run of at
least two consecutive places, all facing along the run, lower a separate walked
sweep between the first and last points with no sections, keys or braces. Give
it one slot at across 0, up 0 and spacing 1. It adds only those points and no
blocks. For other runs the saved points remain available to fixtures. A generic
binding to such a slot gets the Engine's unknown slot finding.

Pass the final winning drive columns to `SolvedWriter.withLanes`. Use the x and z of
each column and the height of its highest finished drive block, including a raise,
marking or step. Exclude edge, walk, railing, clearance, restoration and lost cells.
Use the actual post-taper strips and the winners after crossings, openings and
junctions. A shared column belongs to the winner alone. Hanging drive columns count
even without a pin. A road with only walks or with every drive column lost declares
an empty set of lanes. A road with two driven heights in one column must stop with
the location rather than choose one. Separate roads can cross at different heights.

The writer merges adjacent columns of equal height into runs along x, ordered by
z then first x. A present lane list with zero runs means no lanes. An absent list
leaves the roadway to the consumer's fallback rules. Only a withdrawn road has
no line, slots, lane declaration or host cells.

Read the result independently through `HostSlots.read`. Check the line, ordered
slots, point lists, lane presence and exact columns and heights against the accepted
road. Lower its forms and compare every block, role and tag with the guarded cells.
Compare clears and their predecessors separately. Check the bound formation and
the pins, claims and openings against AERD. See the [AEUI 5 example](fixtures/v5/road/README.md).

### Upgrading a road

AEUI 4 is stale for planning and slot reads. Re-solve from the built capture with
the saved detail, formation and both private ground files intact. For history only,
check the saved digests, the old host header and checksum, and the formation against
the detail. Recover the road and keeper evidence from AERD and the private stores.
Rebuild the entire host from the new solve. An unknown version or damaged companion
requires recovery from a matching backup before solving. Remove fixture rows that
depend on a slot before it loses its last place. A retained name alone gives no
place to build.

The [built lake_walk fixture](fixtures/v4/README.md) exercises this upgrade
with the saved index, receipt and both halves of a plant.

The AEUI writer limits the file to 16 MiB, the line to 1,048,576 stations, offsets to
4,096 blocks either way and tables to 65,536 entries. Use its coordinate and height limits.
Check all three solved members against the Engine's payload limits and the store against
the Engine's 64 MiB file and 256 MiB total limits. A size refusal names the limit and
suggests splitting the road or assembly.

## Junction solution, AERJ 1 to 3

A junction saves two implicit members. The primary member is `solved`, with
the AERJ payload. The other is `formation`, with the Earthworks AEFM payload.
Use the [encoding above](#encoding) and a maximum of 16 MiB for AERJ, including
its checksum. Check the Engine's payload limits for both members.

Read ASCII `AERJ`, a version byte from 1 to 3 and a solver revision integer.
Versions 1 and 2 use the same number for both fields. Version 3 accepts revisions
3 and 4. New solves write version 3, revision 4, which trims the four tips of each
round band. Read earlier revisions for history and drawings. Versions 1 and 2 cannot
distinguish a marked opening from an untouched curb. Earlier revisions need a fresh
solve. Advance the revision for a change in the answer on identical inputs. A layout
change requires a new version and fixtures.

| Field | Encoding and meaning |
| --- | --- |
| Element | Kind name `junction`, element name, flag for removal |
| Junction | `Element.digest()` |
| Type | `Element.digestOf(type)` |
| Kit | `Element.dataFileDigest(kit)` including the default kit |
| Settings | Digest of the 24 road settings bytes, then those bytes |
| Roads | List of road name and `Element.digestOf(roads, index)` in written order |
| Formation | Digest of the entire formation payload |
| Meeting | Center position and core radius integer, omitted on removal |
| Columns | List of column records in signed x, z order |
| Cells | List of AERD cell records in signed x, z, y order |
| Claims | List of AERD claim records in signed x, z, y order |
| Fittings | Versions 2 and 3, list of fitting cells in signed x, z, y order |
| End | CRC-32 |

Require at least one named road and distinct road names. The geometry comes
from members and types. The named digests bind the Engine's declared reads,
including the files those reads cover. The junction uses its own kit for all
placements. The lowerer compares the current name, removal, input digests,
ordered road names, traffic side, fill and cut limits, and formation digest.
The worker verifies the settings digest and reads the foreign clearance through
`Problem.setting`. The Engine tracks that read. A missing pair needs a solve.
A partial pair or changed input makes the result stale. Reject an invalid
payload before emitting any form. For history, check the saved pair against
its own bindings even when the design has since changed.

### Standing columns

Save the center selected for the meeting, which can differ from `at`.
The radius is the fitted core radius in blocks, from 0 to 33,554,432.
A column holds the following fields in order.

| Field | Encoding and meaning |
| --- | --- |
| Base | Position at the common deck height |
| Source | Integer index into Roads, starting at 0, then strip name |
| Use | Byte 0 drive, 1 edge or 2 walk |
| Headroom | Version 3 only, byte 0 ordinary border, 1 travel or 2 opened border |
| Top | Integer height of the highest placed layer, including a step |
| Survey | Integer first bearing height, then water flag |

Write 1 for every drive and for walks supplied by a road without drive strips.
Write 2 for every curb or walk opened by a crossing. Write 0 for other edges
and sidewalks. Reject other values, a drive without 1 or an edge with 1.
Compare the saved byte with the independently checked travel and crossing
surfaces. Versions 1 and 2 have no such byte. Do not infer one from paint,
height or the presence of a drive elsewhere in the junction.

Save every column of the actual outline once, including the borrowed strips
around a corner. The junction owns every column. An active outline contains
the center. All base heights equal its height. The base, pin, top, survey and
cell positions use the road limits of -33,554,432 to 33,554,432 on x and z
and -2,048 to 2,047 on y. Each column stands on dry ground within the saved
fill and cut limits measured from the base. There is no missing bearing
height. On removal the column list is empty.

Use the [road cell and claim rules](#records). Every column has a placement
at each height from its base through its top. Each placement belongs to one
such column and has a kit role name. Versions 2 and 3 also permit the separate
fitting placements described below. Save the complete state resolved by the
Engine, including default properties. Require the kit role's block and every
explicit property to match. The lowerer gives the Engine the kit role as written
so the registry supplies omitted defaults. A clear uses `clear` and targets air.
A restoration
uses `restore` and requires a keeper claim at that exact position. A giving-back
claim restores the original or temporarily returns dirt under a held placement
as described in the road cell rules. An owed claim restores air. Either claim can
remain without a write while the return is deferred. Vegetation clears and
restorations may lie outside the outline. A removal can retain clears,
restorations and giving-back or owed claims. A claim at a placement or clear
is held. Only the keeper publishes a claim. A held claim can lack a local
write when a different participant builds the cell.

### Ring columns

Versions 2 and 3 use the same column and placement records for a ring. For a
column supplied by the ring, use the named road of highest rank, breaking
ties by smallest name. Use its index in the written road list. The strip
name identifies the band. Use `ring_inner` and `ring_outer` for the two
curbs, `ring_drive` for the circulation, `ring_walk` for the sidewalk,
`ring_splitter` for an island in a mouth and `ring_island_0`,
`ring_island_1` and so on for the center strips in edge-first order.
The curbs, splitters and island strips use edge. The circulation uses drive
and the sidewalk uses walk. A continuing arm or a strip borrowed from one
for rounding keeps its own source and strip. Use the design and position
to distinguish a ring band from an identically named road strip.

For example, take roads `west` and `east` in that order with equal rank,
a center at [100, 64, 100], the round ring of radius 8 and width 5, and
two island strips of rise 1 with the first two blocks wide. At [100, 64, 100]
the source is index 1, `ring_island_1`, use 1, top 65. At [100, 64, 108]
it is index 1, `ring_inner`, use 1, top 64. At [100, 64, 113] it is
index 1, `ring_drive`, use 0, top 64. A center part with a block at its
origin adds a fitting at [100, 66, 100] with that same origin, turn 0 and
offset [0, 0, 0]. These positions use design order x, y, z.

### Fitting cells

Versions 2 and 3 include a list after the claims. Use an empty list for a withdrawal
or a junction with no fittings. Each entry describes one occupied cell.

| Field | Encoding and meaning |
| --- | --- |
| Cell | Position of the placement, strictly above the column top |
| Part | Kit part name |
| Origin | Position one block above the finished walk or edge |
| Turn | Byte 0 east, 1 south, 2 west or 3 north |
| Offset | Unturned position relative to the origin, with x forward, y up and z right |

Every placement above the deck top has exactly one such record. The cell's
role names the kit paint at that offset. The origin must itself be an occupied
cell at offset zero. The origin, part and turn identify a complete instance.
Match all offsets against the current kit, including the role at each offset.
Turn clockwise about the origin, so one turn maps (x, y, z) to (-z, y, x).
Check the turned block and every explicitly written property against the
resolved target. The lowerer supplies the turned explicit properties and the
Engine supplies defaults. The worker also lowers the kit stamp and checks the
result against the guarded blocks. Refuse unsupported directions or data.

Fittings use the Roadways edge role. Their cells must be within the outline
and assembly. Allow air gaps above the deck and between fitting layers. Each part
must stand on its finished base. Leave at least one air block above travel
under an overhang, or the recorded clearance if greater. Check each gap
against the finished blocks, including keeper restorations. Leave the same
clearance above opened walks and curbs.
Check every cell against the other parts and the actual lanes. Keep original
claims and guards at each occupied position, including overhangs, under the
same handover rules as the deck. The outline alone decides which road columns
are surrendered. Only the junction reads its kit and places these additional
layers.

Lower each saved cell once, in order, guarding with its predecessor block.
Drive uses the Roadways surface role. Edge and walk use the edge role.
A non-air restoration uses yielding ground. An air target removes the block.
The junction has no host file, station or slot.

Use `Formation.Builder` to pin every column at base minus one with
`clearAbove` equal to the highest occupied layer minus that pin height plus `clear_over_road`.
Take the maximum of the deck top and every fitting cell in the column.
Use no faces, openings, seals or spills. Check the decoded rows and expanded
claims against the saved answer before proposing it or using its history.
Read back the complete AERJ and verify its current inputs and formation.

### Finished clearance

After composition, check the world above each winning drive column or, for a road
without drives, each winning walk. Start immediately above the last placement,
including a step or a rail. Ignore restorations and clears when finding this top.
On a mixed road also check the saved connected sidewalks through the greater
of one block and the saved clearance.
For a junction use the saved deck top. Check columns with headroom code 1
through the saved clearance and code 2 through the greater of one block and
the saved clearance. Check every gap through the highest fitting in the column,
including on a border, skipping the actual fitting cells. A fitting over travel
also needs one air block at minimum. Each fitting starts a new upward range
of 64 blocks. If a gap exceeds that reach, block the plan at the first cell
beyond it. Air, cave air and void air are clear.
Report the lowest obstruction per column. A missing captured cell in the checked
space also blocks the plan. Neither finding authorizes a write or prevents a solve.
The [version 1 fixtures](fixtures/v1/junction/README.md) show a standing
answer and a withdrawal. The [version 2 fixtures](fixtures/v2/junction/README.md)
include a turned part with a gap below its overhang. The [version 3 fixtures](fixtures/v3/junction/README.md)
show the additional byte and the unchanged formation.

## Ground, AERG 1 to 3

One history covers the component. While the catalog includes a junction, use
[AERG 4 through 6](ground-history.md). The road-only versions below also define the fields it shares.

Active cells have one keeper each. A keeper remembers what was there first.
The road or junction entitled to place the current block is its writer. The two
names may differ. The keeper keeps the claim and the writer owns the guarded write. The
history covers each affected elevation, including an upper sidewalk layer or a railing.

The catalog is ASCII `AERG`, version byte 1, 2 or 3, then the following fields in order.
Read version 1 with the same layout except for the station lists described below.
Write version 2 for an ordinary catalog. Write version 3 when a member has superseded
positions, a transfer or observed builder is recorded, a keeper differs from its writer, or the last
writer has withdrawn the position from its footprint. Use the lowest of these two
versions that preserves the catalog. The [version 3 fixture](fixtures/v3/ground/README.md)
shows a handover that overlaps an earlier accepted footprint.

| Field | Encoding |
| --- | --- |
| Anchor | Blob of the last accepted `detail` payload that wrote this catalog |
| Ground | Digest of the complete AEGS bytes |
| Members | List of element name, detail digest, road digest, type's own digest, removal flag, footprint and station evidence, in name order |
| Survey | List of column, first bearing height and water flag, in x, z order |
| Records | List of position, keeper name, optional last writer name, current target state, holding byte and transfer evidence, then the optional observed builder in version 3 |
| End | CRC-32 |

The member list covers each road with an accepted solution. A footprint is a list of
positions of every place or clear in that member's accepted detail, in cell order.
Exclude restorations. Copy the road digest from the detail, including edits accepted
with it. For the type's own digest, get the target's required type name with
`problem.element().element(type)` and save `problem.named(typeName).digest()`.
`Problem.named` allows this direct reference. Keep the named digest from
`Element.digestOf(type)` in AERD and AEUI. The Engine's `Digests.own` hashes the
members alone. `Digests.named` includes the data-file map even when it is empty,
so these two digests differ for a type without files.

Replace the whole row only when that member solves. Check the footprint, road
digest and detail digest against the actual target's accepted detail before
updating it. If the named type digest still matches the current type, also check
the saved own digest against the named element's `digest()`. A changed named
digest makes the old solution stale and the new row takes the new own digest.
An empty footprint can mean a withdrawal or a road that lost every column. Use the
removal flag to distinguish them. A missing row is unknown.

In versions 2 and 3, after the footprint, write a flag for known stations. For 1, write a
list of the member's distinct station columns, sorted by signed x then z. Include
stations on losses. A removed member has an empty list. Match the list against the
accepted detail whenever it is available. Version 1 had no station evidence. For
a member carried forward from version 1, use 0 and omit the list until its next
solve. Treat its accepted footprint columns as possible station columns. Preserve
existing surveys in those columns until the member solves. Require every known
station to have a survey and every survey to belong to a known or possible station.
For a member with unknown stations, check that every station in its available detail
is inside the footprint and has a survey.

### The observed builder

In version 3 append an optional name after each record's transfer evidence. Save
a builder only after a positive ownership answer at that position matches the
full witnessed state in AEGS. This covers a third road taking a block while a
replacement or restoration is still unapplied. If the builder is already the
keeper or the writer, its name need not be repeated. Retain the observation
through unrelated solves. On a new observation drop it if the name or exact
state changes. A later replacement still requires a positive answer naming that
builder at this position and the exact witnessed state. The observation cannot
authorize a write while the index is missing. A verified transfer has its own
separate rule.

### Superseded positions

Version 3 adds a list to each member immediately after its station evidence. Write
the position, previous keeper, optional previous writer, previous complete target,
previous holding and previous original for each entry in cell order. Use the same
holding and writer rules as for a record. This list describes the member's own
last accepted detail. It has no transfer evidence. The anchor's list is empty.

A new winner can solve before the former writer or the keeper. When changing a
record, save the previous pair for each other member that published its claim or
write and whose accepted answer would now differ. Keep the first such pair until
that member solves. This includes a restoration superseded by a placement and
a claim superseded by a transfer. If the current record again agrees with the old
answer, drop the supersession. A former writer can still list the position in its
accepted footprint until its next solve. The only current writer comes from the
current record. A record without a current writer can retain an older footprint
only with this evidence. A clear with no history has one footprint owner and
cannot be superseded by this mechanism.

Always check the member's detail digest, road digest, removal flag, station
evidence and complete footprint. Compare its precise claims and writes against
the current records, using the saved pair only for the listed positions. Require
each listed position to refer to a different accepted claim or write and a current
ground record with the same original. Reject a supersession on the anchor, a
duplicate position, an orphan or an unaccounted overlap. Clear the list only on
that member's own successful solve. The list can explain a pending solve but
cannot establish an owner, a capture or a new ground record.

The anchor names one member and has that member's digest. The ground record is the complete AEGS history bound
to the anchor. Earthworks 0.1.9 chooses AEGS 4 for ordinary writes, 5
when exact witnesses are needed and 6 when applied states are needed. Its header binds
the anchor digest and the assembly height interval. Its original runs and write footprint
are authoritative. A catalog record indexes a saved write, including a waiting one.
Holding 0 has a last writer and its latest accepted complete target. The last writer
can have withdrawn. In that case keep its name and last target until the keeper settles
the cell. Holding 1 or 3 has no writer and gives the restoration target or air.
For a covered return, the AERG and AEGS targets both name dirt. The AEGS run
and the giving-back claim still name the original grass or mycelium. Keep the
same predecessor as the guarded restoration. An earlier return that still shows
grass under its placement keeps its original record without a new write.
When a peer takes over the placement, keep an already settled dirt return
without a local write. The target and witness are both plain dirt. The keeper
retains the original claim until it can restore it, including when the peer
leaves first. A new dirt write still requires the local placement and held
claim above it.
Holding 4 means dormant, with no current claim or writer. It retains the keeper and
the saved target. This code belongs only to AERG. Never write it into a formation
or AERD claim. The anchor is always
the new target's detail, so a later solve can drop a retired member even if it wrote
the previous anchor.

The survey remembers the ground first seen under each occupied station. Keep the first
height and whether the station was over water while any participant uses that column.
The height uses the same sentinel as AERD. A new column is surveyed from the capture
with original blocks substituted for earlier writes. Keep one row per station column
across roads, including a lost station. Drop a row when no station uses it or could use
it during an upgrade. This preserves the first ground even where an earthwork has filled
a gap below the deck.
The AEGS write footprint alone cannot recover an unmodified bearing cell. The prototype
kept this evidence separately in `FoundGround`.

### Selecting the history for a solve

Use a checked AEGS 4 to 6 reader and writer in Roadways authoring for the subset and
merge below. The format is the pinned Earthworks `IntactGround` wire layout. Use the
public `GroundHistory.open` to validate the full accepted store against its anchor
and bounds before selecting anything. The reader also checks lengths, palette
references, run coverage, ordering, checksum and the exact set of saved positions
against AERG. A missing or extra position stops the solve. Refuse an unknown version
or a nonempty grading survey. GroundHistory for a dependent writes an empty survey.

Index the actual saved write positions, including waiting entries. After the header,
height interval, survey and state palette, each column has x, z, its original runs
and a list of writes. Runs give length and palette index and cover the full height
interval from the minimum Y. Each write has Y, then a target block token in version 4.
In version 5 it has target and witnessed state indices instead. Version 6 adds an
applied state index, with -1 for absence. Version 4 implies the original as witness
and uses Earthworks' legacy target state, including source water. Keep the complete
original, target, witness and optional applied state for every saved position.

For a solve select the target's own writes and clears, including any cells it will
take over, and the cells it keeps that have no continuing writer and are ready for
restoration. Include its pending and dormant records unless a continuing writer
needs the cell. Omit completed plant returns from the temporary history even
when a new write selects the cell. Use the same withdrawal test below for every elevation. Preserve
all other entries untouched, including the target's records held for another writer.
Sort by x, z, y. A position belongs to one selection only. For a transfer, change
the keeper independently of the original and the writer. A transfer alone needs
no new write.

For the selected positions, build a temporary AEGS with the same anchor and heights.
On the first solve, use the absent pair directly. On later solves an empty selection
has a valid empty history bound to the accepted anchor.
Keep the full original runs of each selected column and only its selected writes.
New cells have no old write. Omit empty columns. Rebuild the palette in first-use
order, by column, original runs first and then target, witness and applied states
in ascending Y for exact writes. Write the checksum last. Expose this temporary
file only through the forwarding view below. It is never proposed separately.

After `finish`, encode the selection against the new detail with `GroundHistory.encode`.
Merge its saved positions with the untouched entries, replacing only the selection.
For a shared column retain its old original runs and update only the elevations
of selected writes from the new runs. Keep the original of every untouched write.
Use the new runs for a new column. Join adjacent equal runs, drop empty columns,
rebuild the palette and bind the result to the new detail. Use version 6 if any
applied state is present, otherwise 5 if any witness differs from the original or
a target cannot be represented by its legacy ID, otherwise 4. Reopen the merged
bytes with `GroundHistory.open` against the new anchor before proposing them.
With no other entries the result is the exact output of `GroundHistory.encode`.

### Opening and finishing a solve

1. Read both store files from the captured store and validate the catalog, its anchor and
   the ground digest. Check the target's own three members as a unit against its catalog
   entry, even on removal. A new road has no entry or solved members. If the component
   has never solved, both store files are absent. Do not infer an original from the
   current deck when evidence is missing.
2. Open the accepted history with a forwarding view of `Problem`
   whose element exposes the verified anchor as its saved `detail` for `has` and
   `dataFile`. For the first solve both are absent. Delegate the target name, capture,
   bounds, protections, settings and every other operation to the actual problem.
   For the selected history only, substitute the temporary bytes for the ground
   store lookup. The full store read and all other lookups use the real problem.
   This gives Earthworks the exact payload it bound, even when the current road did not
   write the last catalog. The view is private to history. Check the real target against
   its own digest before opening it. Never bypass the digest comparison.
3. Work out the winner and its occupied elevations from the current design. Use the
   original ground through the history. For every changed block query `ownBlocks` and
   `builders`. A foreign built block can be replaced only with matching history and
   a named road or junction in the meeting, verified against the captured state.
   For connections that settle after placement, such as the faces of a wall, require
   a positive answer for the accepted writer and `GroundHistory.verifyPredecessor`
   on that exact captured block. Give the independent check the full settled state
   and the live writer's name alongside the saved states. Never use this allowance
   for an absent builder or a transfer. A
   missing builder answer alone grants no permission. An exact target already there
   needs no replacement. An earlier clear leaves air without a builder. When the
   capture and the saved target both show that exact air, the keeper may restore
   its saved original at the vacated elevation, or keep an owed cell clear. Check the transfer evidence below when an earlier name has
   gone away. Use Earthworks' ordinary natural-ground and protection checks for new
   writes. A block holding data is refused.
4. Open the selected history. Feed it only the actual writes of this road. For a
   cell this road wins, use its new target. For a loss, retain the
   last target until the winner supplies its own. Never guess a peer's paint from its
   members. Retain foreign entries by the merge alone. Never call `write` for
   bookkeeping, emit a form for an untouched entry or use it as authority to change
   a block. A protection that allows A can still exclude B. The Engine's
   `Problem.protections()` returns the exclusions for this target only.
   When no participant covers an elevation, only the keeper omits it and emits the
   restoration. Keep an upper plant half clear while its lower half remains covered.
   Check a retired layer against the winning lane's clearance, or the walking
   surface on a road without a drive strip. If restoring the original would block
   that space, require a fitted cut for dry ground or change the line. If a peer's changed height or kit could affect an upper layer, keep
   that layer until the peer has solved its actual footprint. If the winning road
   drops a layer it formerly wrote, and the keeper is another road, name that keeper
   for a final solve. The writer's new footprint excludes the layer. Every later job
   preserves this row until that writer solves again.
5. Call `finish` once on the selected history. Check every final placement, clear
   and restoration independently against the actual target's `Problem.bounds()`
   and unmodified `Problem.protections()`. Open a fresh view of the full accepted
   history for this check, with the real protections and capture. Use
   `verifyPermission` and `requireGuard` on each actual target, including air,
   and compare its predecessor with the guard or restoration returned by `finish`.
   Refuse a mismatch, a foreign restoration or any protected change before proposing
   bytes. Use the same check for a clear added after history processing.
   Require a capture covering the target's outstanding history, its new writes and
   the cells needed to check their surroundings. Report missing capture or a size
   limit without dropping another road's history.
6. Determine the resulting holdings and originals before writing the formation.
   `GroundHistory.encode` can first produce a temporary footprint bound to the
   accepted anchor, or to an empty buffer on the first solve. Use only its
   validated write positions and original states at this stage. Build the claims,
   write AEFM and AEUI, then AERD. Encode the same finished history against the
   exact new AERD and merge it. Verify that the positions and originals agree with
   the temporary footprint. Update the member row and affected records. Write the
   catalog with the new anchor and digest. Submit the whole answer together.

### Waiting cells and separate keepers

For each selected write in the encoded AEGS, find the claim from
`GroundHistory.addClaimsTo` by position. Use the claim's holding and original if
present. Otherwise keep the existing keeper and mark the entry dormant. A new
write has its first keeper. A keeper survives until its saved write disappears
from the encoded history or an explicit handover succeeds. A claim disappearing
alone never releases the keeper. If the original is already visible but a different
member still lists an unapplied placement, keep the exact write dormant and record
the superseded footprint. Solve that writer to withdraw the placement, then solve
the keeper again to release the record.

Rebuild the current keeper's claims from the resulting records, including cells
outside its selection. For each position whose keeper is this road, take the
current AERG holding and the original state at that Y in the corresponding AEGS
run. Use the new holding and original for a selected position and the latest
accepted pair for a retained position. Publish 0 as held, 1 as giving back and
3 as owed. A dormant entry publishes no claim. A different writer publishes no
claim for the keeper's cell. A previous claim is a consistency check only where
the same holding still applies. It cannot supply a new holding or prevent one.
Check the resulting claims against the rules for both AERD and AEFM.

### A new writer before restoration

A kept dirt under its stone deck. It moved and accepted a restoration to dirt,
but the plan has not run. The cell still shows A's stone. AERG has keeper A and
holding 1. AEGS has original dirt, target dirt and witnessed stone. B now wins
the cell and selects it for a brick placement. Earthworks retains the pending
record because the capture still shows the witness. B checks the guard against
stone and records brick. The new entry has keeper A, writer B and holding 0,
with dirt still original. B emits the placement and no claim for that cell.

Solve A again before planning. B's footprint now covers the position, so A
excludes it from the selection. A withdraws its old restoration and replaces
the giving-back claim with a held dirt claim in both detail and formation.
Only B writes the cell. If A solved first, explicitly solve A again after B.
An accepted store change alone need not stale A's earlier restoration. Check
that no competing write or old restoration remains before planning.

For a dormant example, A kept an owed leaf which fill covered. The accepted
record has holding 4 and no claim. The fill clears and B covers the empty cell
before A restores the leaf. Earthworks reactivates the owed record over air,
and B's placement yields holding 0 with the original leaf. On A's next solve
the cell stays outside its selection. A publishes a held leaf claim from the
new record, even though it had no previous claim. B alone places the block.
If a new write would discard an original that still waits under fill, stop
before accepting it and name the cell. Preserve the waiting record until the
capture lets Earthworks account for the original.

These cases follow Earthworks' `SolveHistory.judgePendingRestorations` and
`GroundHistory.addClaimsTo`. An accepted restoration is a proposed change,
so the current capture decides whether the old block still stands.

### Dormant originals and restoration order

In Earthworks' `GroundHistoryExportTest`, a leaf that would decay is owed. Dirt
fills the cell. The next solve leaves it alone and publishes no claim there.
`SolveHistory.encodeProposal` puts the waiting record back into the encoded
column. A retains that position as dormant. C replaces the anchor on another
road and preserves A's entry. Later the capture shows air and a supporting log.
A selects its own dormant entry. Earthworks returns the leaf restoration and
the giving-back claim. A alone checks its permission and emits the guarded
restoration. A later capture showing the restored leaf lets Earthworks drop
the write and A drops the keeper. With a protection preventing the restoration,
Earthworks can leave an owed leaf waiting without emitting any change. In that
case retain its keeper and the returned holding.

Suppose the same capture also makes B's separate owed leaf restorable. Stage
the two solves by keeper name when choosing the order, and within each solve
by cell order. A restores its leaf and preserves B's pending entry. B reads
that staged store, restores its own leaf and preserves A's pending restoration.
The reverse solve order has the same two guarded changes. An unrelated debt
never stops a keeper's solve just because its own restoration is ready. If
only A may enter a protected box over A's leaf, B never writes there. The
keeper with an actual forbidden change stops at that position. A protected
unchanged cell has no effect on a different road's permission.

For a placement test, let A keep stone inside a box whose `allows` names only A.
B places bricks outside it. B's selected history contains only the brick cell,
even if both cells share a column. After the merge the stone entry, original and
keeper are unchanged, and B's answer has no stone guard or form. If B instead
tries to replace the stone, its actual protections include the box and the
placement fails. A can still replace the stone through its own guarded solve.

### A withdrawal before the keeper solves

For each held cell, first use the current design to decide who can cover that elevation.
The current target uses its newly calculated footprint. For another road, compare
the accepted row's road digest with the road peer's `digest()`. Read the type name
with `peer.element(type)`. Find that name in `problem.peers(road_type)` and compare
the row's type digest with that type peer's `digest()`. An absent type is a missing
input. Never call `digestOf` on a peer. `Problem.peers` withholds file-dependent
reads and `WorkerElement.digestOf` throws `IllegalStateException` there.
For a removed road check its removal flag too. A missing or mismatched row cannot
prove withdrawal. Keep the earlier target and request that road's solve. A matching
row that excludes the cell proves the last accepted answer withdrew it. If the road
can still win there, use its accepted footprint only after its own solve has checked
its kit and other inputs. A peer's member digest excludes kit bytes. Require a fresh
solve of the winner before the keeper whenever the kit or another file may have
changed. In particular, run the keeper explicitly after a kit-only edit even when
`ae solve --assembly roads --stale` reports no further jobs.

Suppose A keeps the original air at a railing cell and B last wrote the railing.
B removes the railing and solves. B omits the cell from its footprint, retains the
old target in history and tells A to solve. C solves an unrelated road next. C
replaces the anchor but preserves B's new row, the last writer B and A's claim.
A checks B's row against the current peer and sees the withdrawal. With no other
participant covering that elevation, A omits the cell from `GroundHistory.write`.
`finish` returns the guarded restoration to air. Only A emits it. If A had run
before B, it would have retained the recorded target and needed another solve.
If C instead wins the cell, C supplies its target and becomes the last writer.
A then retains the original and emits no restoration.

### Transfers and solve order

The first writer to cover a new cell keeps its original. A loss, a move or a change of
paint leaves custody with that road while the cell remains covered. The road that wins
the cell updates the actual target in the common history. It writes no duplicate
formation claim. When the keeper goes away, transfer the record to the winning road
without changing the original. For each covered cell whose keeper has `remove = yes`,
both the departing keeper and the winner choose the same successor from the current
members and types. If the winner has no accepted row, solve it first. Otherwise
whichever solves first updates the keeper in the catalog. The winner
publishes the claim on its solve, and the departing road excludes it on its solve.
Keep the departing element in the design during this exchange.

For a rename, add the replacement under its new name and set `remove = yes` on the old
one. Solve the new name first so its accepted row can receive the original. Solve the
old name while it is still present, then solve the successor again and any affected
earthworks. For removal alone set the same flag and solve the departing road. The old name still answers ownership
queries until the plan is applied. A new name has no `ownBlocks` evidence. Verify the
successor's claim, apply the reviewed plan and check the result before deleting the old
element. Keep the old name while any restoration or debt waits. Once the old name has
no records and its removal has settled, a later solve can drop its removed member row.
When deleting the element, archive all three files for its old name outside
`data/solved` at the same time. A leftover file is an orphan and prevents the next
bind (AE2342). Preserve both shared store files. Keep the old name until every cell
that still lists it as last writer has settled or has a verified successor.
A missing active name stops the solve with the name and the instruction to restore the
element and use removal first. A direct rename or deletion cannot establish that the old
blocks are safe to replace.

Roadways declares `remove = yes` to the Engine for the `roadways:surface`,
`roadways:edge` and `roadways:body` roles. Roads and junctions both use the same
lowerer for placements and restorations. Restored blocks use `roadways:ground`
and may remain under the departing name without counting as standing work.
The Engine reports `AE5009` for a missing name with standing blocks of a listed
role. A fresh capture can show that a recorded block is gone. A surviving
element with an ownership record can also take over that cell. A new name that
only confirms blocks has no such record. The plan checks the ownership index
and receipts. The solver separately checks the shared history and still requires
the departing member's row to be retired before it can drop the name.

### An unchanged block under a new name

Transfer evidence is a flag. Only version 3 can set it. When set it is followed by the verified builder name,
the successor name, the successor's detail digest and the complete captured state.
It belongs to one position only. Retain it independently of the anchor and of the
departing member's row. The successor records it only while the departing name is
still in the design, on a handover of a held cell whose target equals the capture.
Require a positive `builders` answer naming that departing road, its prior accepted
write in the history, and an exact state match. Use `ownBlocks` for a named builder
that is the solving target. The evidence describes an observed block and its accepted
handover. It does not assert that the successor wrote the block.

For example, D takes C's slab unchanged. D records C, D, the digest of D's accepted
detail and the full slab state. C leaves the design after the reviewed handover.
The Engine may now answer neither C nor D. The `solver-builders` fixtures
`R-BUILDER-1` and `R-BUILDER-8` explain why. A plan that adopts an unchanged block
records no write for D, and an absent name cannot be returned by `builders`.

When B later takes the cell, require the evidence for that position, the original
in AEGS and the exact recorded slab in the new capture. Require D to be a participant
in the meeting. If D still lists the position, its accepted detail digest must match
the evidence. If D already withdrew, retain the digest from the last handover and
check D's new row for the withdrawal. The evidence itself preserves the fact that
D accepted the cell at that earlier revision. A live answer
naming a different builder takes precedence and must pass the ordinary ownership
checks. If the observed block differs, stop and name the cell and block. A missing
answer with no verified handover stops a replacement of a foreign built block.
An unavailable index and a missing entry are indistinguishable through the public
query. Only the earlier positive answer and the continuous matching history support
this exceptional case. A player who replaces a block with an identical state cannot
be distinguished even by the Engine. A changed block or properties cannot pass this
test. The Engine still judges the plan's contested cells under `R-BUILDER-6`.

Preserve the evidence through unrelated solves. Refresh the successor digest only
on that successor's own solve, with an unchanged footprint at the cell and the
same exact state. Drop the evidence when the capture confirms restoration or a new
positive ownership answer verifies the successor's own write. When a different
target is proposed, keep the evidence for its predecessor until the new capture
confirms the change. A failed or unapplied plan can leave that predecessor standing.
If there is no verified transfer, keep the old name in the design until the block has a
verified new builder or has been restored.

The order of the first solve matters for custody, never for which road wins. Before
planning, require the accepted footprints, writer and keeper to agree for every affected
cell. Each solver checks its proposed claims and writes against the resulting catalog.
An earlier accepted claim or restoration can be superseded by another road's solve.
An interchange turn may win a cell after a main or a different turn of the same
checked interchange has proposed to restore original air there. Require the active
keeper's current design and type, the exact standing dry paving in AEGS and a live
builder answer naming that keeper. Refuse an outstanding supersession, an owed
cell, an applied state, an observed builder or a transfer on the pending return.
The winning turn supplies its own target with the standing block as predecessor.
The original and keeper stay in the ground record. Keep the old return as the
keeper's superseded claim until its next solve. Before planning, solve the keeper
again and check that it holds the original and has dropped the restoration.

A road cannot inspect another road's solution through peers. Where the winner has yet to supply
its target, or the new keeper has yet to publish its claim,
solve the named roads again in that order and inspect their resulting members before
planning. The catalog is private to the solver. A plan does not establish this agreement
by reading the store.

### Ground records and capture reads

Every solve checks both complete files. The digest binds all of AEGS to the
anchor, and a missing member anywhere can strand a claim, a writer or a transfer.
Check these links, prior claims, original states, saved fitting evidence and the
target's companions before using any part of the history. The solver checks
assembly membership by name and reads geometry near current and former columns.
It asks for keepers, writers and transfer parties by name. The Engine checks
the saved questions again when a distant road moves into a crossing.

Opening the history requires a captured state at each position that still
names the target as keeper, writer, observed builder, transfer builder or
successor, or has a superseded record for it. These positions can lie far
from the new line. A covered claim, a pending return or a dormant original
still needs this check. A row held only for a disjoint participant is carried
forward from the verified files.

The pinned Earthworks reader also judges pending restorations when it opens
the full accepted and merged histories. It reads owed cells and writes that
return the original over a different witness, even for a distant keeper.
This happens before the caller can select positions. Retain the full opens
so Earthworks can check both anchors and decide which originals and guards
are still available. A change at one of these cells can still stale a
disjoint solution. Once the keeper releases the record, that read ends.

Read the other cells needed by the actual meeting, including current building
evidence, support, clearance, restoration, connected vegetation and adjacent
layers. For a passing plant clear or a repeated clear over a former walk,
check the vacant cells and the live deck below. A marked junction may also
need an approach just outside its outline. The independent check still reads
the guards and checks for missing layers. A capture missing a required cell
stops the solve.

`Problem.storeNames` and `storeFile` put the entire captured component store under
the proposal's acceptance guard, even for one lookup or a miss. Accepting after another
proposal has changed that store requires a new solve. In `ae solve --assembly roads --stale` each job sees
the earlier jobs' staged files. The guard does not enter the saved solve's replay context.
Changing just a store file does not make the earlier jobs stale, and the command is
not a fixed-point iteration. The Engine's `WorkerProblem.captureStore`, `storeFor` and
`context` and the `solver-private-store` conformance case `planning-isolation`
establish this distinction. That case changes a store file and preserves the envelope,
element digest, editor snapshot identity and plan.
Run a second stale pass after member edits, including followed lines. Explicitly solve
any named keeper or winner that still needs a handover, even if the stale pass is empty.
Recheck after apply with a new capture and the ownership index.

### Two and three roads on one cell

The cell starts as dirt. A builds stone there, B beats A and lays brick, and C beats B
and lays a slab. Each row shows the settled answer after the affected solves. `A holds`
means A alone publishes the original dirt in its formation.

| Change | Keeper | Writer | History target | Formation |
| --- | --- | --- | --- | --- |
| A builds | A | A | Stone | A holds |
| B joins | A | B | Brick | A holds |
| A moves aside, B stays | A | B | Brick | A holds |
| B moves away | A | None | Dirt | A gives back |
| Capture shows dirt | None | None | None | No claim |

In the second case start again at the second row. The new winner has a guarded write
over the previous block. A loss never emits a second write at that same position.

| Change | Keeper | Writer | History target | Formation |
| --- | --- | --- | --- | --- |
| C joins | A | C | Slab | A holds |
| A is removed | C | C | Slab | C holds after handover |
| C is renamed D | D | D | Slab | D holds after handover |
| D moves away, B stays | D | B | Brick | D holds |
| B is removed | D | None | Dirt | D gives back |

If the slab has a railing one cell higher, give that position its own record and
restore its original when no one covers that elevation. A plant that cannot stand
yet is owed. Earthworks keeps the original until a later solve can put it back.

## Refusals and fixtures

An ordinary input change makes a solution stale. A broken payload, mismatched companion,
damaged catalog or ground file stops with the element and the file. For example, report
“The saved road for lane is damaged. Restore its matching solution and ground record.”
For a missing store say “lane has a saved road but its ground record is missing.”
For a missing solution say “The ground record for lane has no saved road.” A partial
set names the missing member. Restore the set accepted for the latest applied plan
from a backup or version-control revision containing the design, all solved files
and both private store files. Private stores are excluded from plans. Keep a copy
of the complete set before applying each plan. If only an older set is available,
roll back every intervening applied plan before restoring it. An older set can
match every digest yet omit later writes and their original ground. After rolling
back a plan, put back the files from when that plan was made if any later solve
changed them. For a road move, restore the design and its `data/` directory
together from the copy before the move. Keeping the newer saved files can leave
old paving standing without a warning when the road moves to a separate location.
Never use `openWithoutDigestCheck` or silently start over. A solver that receives a
damaged payload refuses it before using any history. A lowerer reports stale input
through the Engine's stale-solution path and refuses malformed bytes before making forms.

The [version 1 fixtures](fixtures/v1/README.md) give the exact payloads and store bytes.
The [version 2 catalog fixture](fixtures/v2/ground/README.md) shows the station evidence.
Read the positive set, swap either companion with different bytes, truncate each file,
flip a bit in each checksum and remove each member and store file in turn. For a
structurally invalid file with a correct checksum, reverse two column records and
recompute the CRC. Every damaged set must stop before a write.

## Road plans, AERP 1

A route and an interchange each save one `solved` member. A plan describes
lines to follow and remembers the roads it proposed. It owns no blocks. The
Engine binds `data/solved/<name>.solved` under the design's data root, just
as for a road. The plan is a Roadways payload, separate from the AEUI host
solution of each following road. Use the [encoding above](#encoding).
Check the total length before allocating the payload. The bytes, including
the envelope, must fit the Engine's file and buffer limits.

Read the fields in order. Begin with ASCII `AERP`, version byte 1 and solver
revision integer 1 for interchanges without near-side history. Routes use
version byte 1 and solver revision 2 for the first road proposal and editable
fit. Version 2, revision 3 adds the [route trace](#route-trace-aerp-2).
Read revision 1 routes for history and require a fresh solve before
using their lines. Revision 2 routes remain valid without a trace. An empty history from the earlier preview-only solver
still needs its first proposal.
For an interchange with a near-side turn or a retained near-side identity,
use version byte 2 and solver revision integer 2. Advance the revision for a change to the solver's answer
on identical inputs. A wire change needs a new version and fixtures.

| Field | Encoding and meaning |
| --- | --- |
| Owner | Kind name `interchange` or `route`, then element name |
| Design | Owner's own digest after the proposed member edits |
| Settings | SHA-256 digest of the 24 road settings bytes, followed by those bytes |
| Pattern | Flag, then interchange type name and digest when present. Present exactly for an interchange. |
| Road type | Name and digest of the type for new roads, from `ramp` on an interchange or `type` on a route |
| Inputs | List of main road names and digests, in `roads` order for an interchange. For a route, any named road inputs in name order. |
| Lines | List of line records in ascending line name order |
| Proposals | List of proposal records in acceptance order, as described below |
| Arms | Version 2 interchanges only. Nonempty list of near-side identities in ascending turn name order |
| Trace | Version 2 routes only. The walk and held points |
| End | CRC-32 |

An arm record contains the turn name followed by four unsigned bytes.
The first selects the source road, zero for first or one for second.
The second stores the declared departure, zero for forward or one for backward.
The third and fourth store the physical departure and arrival directions,
zero along the local chord toward increasing x or, for a constant x,
increasing z, and one in the opposite direction. Each name must occur in
the proposal history. Keep records for omitted turns, including when all
active turns are directed. Refuse duplicate or unordered keys, unknown
codes and missing proposals. See the
[version 2 fixture](fixtures/v2/interchange/README.md).

A pattern, road type or input digest is `Element.digestOf` through the
corresponding reference, using the index for an element list. Record the
exact type inputs. A changed type or named road makes the plan stale.
Use the [road settings encoding](#road-detail-aerd-1-to-6) for both kinds.
Resolve `drive_on`, `max_fill` and `max_cut` from Roadways and read
`clear_over_road` through `Problem.setting` in `urban_infrastructure`.
Check the digest and compare the bytes with the current values. A change
to traffic side or clearance can change the line even when the design and
road digests match. Save the settings with the plan so a follower can
check them directly.

### Route trace, AERP 2

Use version byte 2 and revision integer 3 only for a route. Keep all fields
through the proposal list in the same order as AERP 1. Before the final
CRC-32, write the following two lists. Each list starts with its integer count.

| List | Fields in order |
| --- | --- |
| Walk | Station position in x, z, y order, then bearing height and water height as signed integers |
| Held points | Zero-based station index for each required point in travel order |

Write the selected `main` walk only. The walk has 2 to 8,192 stations,
including both endpoints. Its length in blocks is the station count minus
one. Each step changes x or z by one block and y by at most one block.
Use the original bearing and water observations used for measuring the deck.
Heights are block coordinates. Use the minimum signed 32-bit integer for
each absent height. A reported water surface must be at least two blocks
below the deck. Never substitute the assembly floor for absent bearing.

Write 2 to 64 strictly increasing held indices, beginning at zero and ending
at the last station. Each held station must coincide with an endpoint or a
zero-radius corner in order. When checking the current design, require the
held positions to match `through` exactly. Do not move a required point to
a nearby rounded corner.

The trace is evidence for review. The search and following road must use
their own current ground and geometry. No unselected walk, additional
proposal or independent result is stored. Read earlier versions as written.
A route saved before the trace has only corners and radii. Re-solve it to
obtain measured geometry for review.

### When a follower may use a line

Before reading a line, verify the plan owner and its full dependency chain
against the follower's exact capture before its own edits. Include all
earlier staged design edits, solved files and store changes. Check the
owner's kind, name, design digest, input names and digests, settings and
payload integrity. The plan's lowerer can compare its declared input
digests during planning. A follower can read its named plan and the plan's
declared digests, but `Problem.named` does not extend to the plan's own
references.

The host must also validate the plan's solved envelope against that capture.
Check the assembly constraints and replay the recorded observations, including
settings, protections, terrain and ownership queries. For a route this
includes the ground and any evidence used to recover the ground beneath its
own road. A changed observation can invalidate the route with identical
design, settings and file bytes. Require the plan's dependencies to be
current too. A matching digest of `follows` binds the answer to the file
the follower read. It cannot establish that the file still answers those
inputs.

The road declares a read of the plan's `solved` file through `follows`.
The Engine checks the full chain before starting the worker. The worker
checks the plan owner, type, settings and named inputs before selecting a
line. A missing or stale plan makes the road wait. Refuse a damaged payload.

Before acceptance, verify the original check against the same pre-edit
inputs. For a batch, check each job against the assembly with exactly the
earlier reviewed proposals staged in order. Reject the offer and solve
again if an input changed unexpectedly or the original check cannot be
verified. Judge the road's own result against its edited members.

An authorized line edit can make a peer stale and in turn make the plan
owner stale. Accept an otherwise valid edit in that case. The plan was
current when the road read it. Solve the affected peers and owner again
on the next pass.

Run `ae check-solve` on the whole review with the same registry and snapshot.
The Engine checks each job against earlier proposals in order. If the review
passes, publish the changes in that order. Restore earlier replacements if
a later write fails. An edit can make a later follower's plan stale before
that follower starts. It must wait for a fresh solve of the plan and its
inputs.

### Line and proposal records

| Record | Fields in order |
| --- | --- |
| Line | Line name, width integer, road type name, list of corner positions, list of radius integers |
| Proposal | Line name at the time of the proposal, proposed road name |

An interchange has 1 to 8 lines, one for each current `moves.name`, and
two to four distinct road inputs. A route has exactly one line, `main`. Its
ordered corners hold the fitted line and its heights. Its walk visits every
required point in `through`. A route may have an empty input list. A route
follower omits `move` and takes `main`. An interchange follower must name a
turn in `move`. Never use the index of a turn or the name of a road to select
a line. The plan stays the same when a follower is renamed.

Each width is the full odd deck width in blocks. For an interchange use its
`width` with the default resolved. Each line names the road type used to
design it, matching the header. The width and type set the requirements for
a new road. An existing road can use a different kit and a compatible type.
Check that its actual width agrees and its own limits, strips and clearance
work with the line. Stop with the road, plan, turn and failing requirement
if they do not fit. Never overwrite the follower's style or limits.

Write 2 to 1,024 corners in travel order. Positions use x, z, y in the file
and x, y, z in the design. The y coordinate is the deck height. Write exactly
one radius per inner corner, including zero for a sharp corner or a straight
grade change. Two corners take an empty list. Check the assembly's bounds, the
road's full width, the 33,554,432 radius limit, the 1,048,575 horizontal leg
sum limit and the [road walk and grade rules](types.md#corners-and-heights).
Do height and distance arithmetic before narrowing to the wire limits.

### Proposal history

Keep each accepted proposal as a pair of line name and original road name.
On the first solve write the proposals in ascending line name order. On later
solves retain the exact previous list and append new proposals in that same
order within the solve. A line can occur again after an explicit request.
A historical turn may be absent from the current lines. The history records
proposals, never a claim that a road still exists. It cannot authorize a
road edit or identify a renamed or detached road.

Each proposal takes at least four bytes. Check the count against the
remaining bytes before allocating. Plan names take 1 to 255 ASCII bytes.
Check generated road names before proposing. If a proposed road name is too
long, give a shorter name in `requests` on an interchange or `road` on a route.
Stop before overflowing a count or the payload.
Never discard a proposal to make room. Reject repeated current keys, repeated
input names and duplicate proposals in a single solve. An explicit request
may reuse an earlier name only after the previous road and its files are gone
and the assembly passes the fresh-name check.

A solver can read its own previous `solved` payload through
`Problem.element().dataFile` even when the envelope is stale. The Engine
unwraps a structurally valid file for the worker. Validate the entire payload
and its owner before recovering history. Check historical geometry against
its format, independent of changed design inputs. Use that history to decide additions
and recompute the current lines from scratch. The route can compare the old
and new lines for its review. An unreadable or wrong-owner file stops the
solve. Restore the last accepted file before continuing. An absent file
means a first solve, so keep it even when moving or deleting roads. If it was
lost, recover it before accepting any proposals. A new plan name starts a new
history.

### Reviewed changes

1. Read the named inputs and compute the plan from them. Never read road peers
   or derive the new line from a follower. Validate the whole result before
   proposing edits. Match each explicit request to a current turn. Reject
   duplicate names, duplicate turn requests and unknown turns. For unrequested
   turns, propose only those without a history entry. If the type has no new
   turns and there are no requests, make no road additions.
2. If consuming requests, put one `DesignEdit.Members` first, setting
   `requests` to `[]`. Save `Problem.digestWith` for exactly those edits.
   Otherwise use the owner's own digest. Append one `DesignEdit.NewElement`
   per proposal, in ascending line name order, to the plan's design file.
   Write the road's `line`, `radius`, `width`, `type`, `follows` and, for
   an interchange, `move`. A route proposes its one road once in the same
   way. Use the optional local name in `road` or the route name followed by
   `_road`. Check the unused name and absence of any road following this route.
   A route has no requests. Ignore changes to `road` after the first proposal.
3. Review the complete change, including [the name and follower checks](types.md#before-accepting-a-proposal).
   Require an actual new road for every history entry appended. Offer the
   plan, consumed requests and all roads together as one `Solution`. Accept
   or refuse them together. A rejected proposal cannot suppress a later one.
   For each turn show the road proposed now or the last proposal, the tightest
   curve and the steepest climb. For retained turns, ask the Engine to report
   on the last proposal by `follows` and `move`. For a route use `follows`
   alone for the report and the creation condition. The report and the keyed
   creation condition leave no continuing read of the followers.
4. Solve the follower after its plan. Read the plan at the start, before
   checking neighbors. Apply the [freshness check](#when-a-follower-may-use-a-line)
   before selecting a line. Stop with the missing turn's name only if a
   current plan dropped its line. If the line or radii differ, put both
   `line` and `radius` in one reviewed member edit.
   Use `Problem.digestWith` for that exact edit and solve on those corners
   in the same pass. State which plan moved the road and how far. If the
   geometry already matches, including omitted all-sharp radii, propose no
   edit. With no `follows`, solve the written road alone.
5. Accept the road's edits with its three solved files and ground store
   replacements. The design now shows the actual corners. Run a second
   `ae solve --assembly roads --stale` pass for the roads and plans made stale by the move.
   Resolve any remaining dependencies before planning the build.

### Example of a moved ramp

1. Move `route_3` and solve it before `valley`. The new plan moves
   `first_right`. Verify the staged plan and its inputs before
   `valley_first_right` copies the line.
2. The ramp's edit changes the road members that `route_3` read through
   peers. This makes `route_3` stale and leaves `valley` waiting on it.
   Accept the reviewed move if the pre-edit inputs still match. If the
   snapshot changed during review, refuse the offer and start again.
3. On the second pass, solve `route_3` against the new ramp, then refresh
   `valley` against the new road solution. The main road's written line
   has stayed put. The ramp reads the current plan again and proposes no
   member edit when the corners and radii match. Check for any remaining
   stale results before building.

The [version 1 fixtures](fixtures/v1/README.md#road-plans) show both kinds.
They are format examples, with no Engine envelope or claim of a solved assembly.
