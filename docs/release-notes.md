# Roadways 0.1.0

Roadways adds roads, junctions, interchanges and street grids to Assembly
Engine. Draw a line through the corners of a road, choose its width and type,
then review the blocks before you build. You can also ask for a route between
points and edit the proposed line before accepting it.

## What you need

Use Assembly Engine 0.7.0 with a world in format 2. Use Studio 0.7.0 for
drawing and reviewing the design. Install Earthworks 0.1.9, Urban Infrastructure
0.2.1 and `roadways-0.1.0.jar` in the same world. The jar includes the type
library, the plain kit, the solvers and the Studio tools. For a Minecraft 1.20.1
sandbox, use the sync mod from the Engine release.

Start with [a street, crossing and bridge](first-street.md). See the
[reference](reference.md) for the other tools and the [type guide](types.md)
for the members and examples.

## What you can build

- Choose one of nine road types or write your own strips and markings. The
  standard sidewalks rise half a block. A kit can offer finer heights. The
  review reports the height the kit can build when it rounds the request.
  On a climb, a marked crossing meets a half-height walk in half-block
  treads. A full-height walk keeps its approach step and may meet a curb
  one block lower.
- Use a junction for marked crossings, T junctions and roundabouts. Use an
  interchange to propose ramps. Review each bridge or tunnel proposal before
  accepting it. The carrier's own solve checks whether it fits.
- On a straight street with lamps, choose `std_fixture_street` at width 15 and
  use the `fixtures_left` or `fixtures_right` slot. The 17-wide bridge form
  adds railing edges outside the same two-block walks.
- After an edit, solve stale elements together. Check for another plan after
  building. An earthwork fitted to a bridge can change its supports on the
  next solve.
- Use `widen` and `widen_by` to add an auxiliary lane along part of a road. The
  [type guide](types.md) has an example and the rules for the tapers.

## If you already tried a build from source

If your folder has a `site.ae`, it is from before worlds. Finish any open apply
or rollback with the `ae` and Studio you used so far, close both and copy the
whole folder. Then [convert the site](https://github.com/AssemblyEngineers/assembly-urban-infrastructure/blob/v0.2.1/docs/reference.md#convert-a-site-first)
to a world.

In a world, keep a copy of the folder too. Put the new jars beside it and replace
all three extensions in one command from the world's folder:

```sh
ae component add --file ../earthworks-0.1.9.jar \
  --file ../urban-infrastructure-0.2.1.jar --file ../roadways-0.1.0.jar --replace
```

Solves saved by an earlier build can be out of date. `ae plan` then reports
`AE3005`. Run this command with the name of your assembly:

```sh
ae solve --assembly roads --stale
```

Review and accept the new results, then read the next plan before you build.
It can differ from what stands in the world.

## Limits to check before building

The width of a road is fixed apart from an auxiliary lane. Change its grade at
corners and use separate roads where one line would pass over itself. Keep
junctions off bridges. A bridge can carry at most 33 blocks of width. Signs use
kit parts without text.

On a bend a railing can narrow a walk. Check the width in the solve report.
A street cuts the leaves that hang into its clearance and fells only the trees
with a trunk there. Moving or removing the street gives a standing tree its leaves
back. A felled tree does not come back.

Natural grass covered by a street can turn to dirt. If no build claimed or
saved that ground, the dirt can remain when you take the street out.

Before moving a built road, save the design and its `data/` directory together.
If you roll back the move, restore both from that same copy before solving
again. If you restore only the design, a later move can leave the old paving
in place without a warning.

Keep built elements in the design until you have withdrawn them. For a road
with fixtures, first take out the fixtures with `remove = yes` and build.
Check the next plan before removing the road and its carriers. See
[the reference](reference.md) for sequences that also involve a fitted grade.
