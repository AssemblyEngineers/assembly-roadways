"""Build the hand-written clover on flat ground with the pinned offline Engine."""

from pathlib import Path
import shutil
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ae import run, solve_stale, solved_payload
from bridge_underside import check_underside
from gate_diff import Capture
from gate_edges import DIRECTIONS, checked_plan, open_edges, paving
from gate_engine import accept_review
from gate_roads import GROUND, LANES, SLAB, check_clearance
from proof import terrain
from roads import Roads, columns


class Clover(Roads):
    def check_traffic(self, capture, names):
        """Walk each ramp between its two through lanes, keeping the height of each cell."""
        lanes = {}
        for name in names:
            detail = solved_payload(self.site, name, "detail")
            lanes[name] = {(x, y, z) for (x, z), (_, y, use, _) in columns(detail) if use == 0}
            self.assertTrue(lanes[name], name)
            for x, y, z in lanes[name]:
                self.assertIn(capture.at((x, y, z))["block"], LANES, (name, x, y, z))
                step = capture.at((x, y + 1, z))["block"] == SLAB
                check_clearance(capture, x, y + step, z)

        mains = ("east_west", "north_south")
        for axis, name in enumerate(mains):
            for station in range(140, 629):
                for offset in range(-8, 9):
                    x, z = station, 384 + offset
                    if axis:
                        x, z = z, x
                    self.assertIn((x, 73 if not axis else 65, z), lanes[name])

        for name in sorted(set(names) - set(mains)):
            number = int(name[-1])
            start, end = mains if number % 2 == 0 else reversed(mains)
            ramp = lanes[name]
            # At the high end the freeway carries the shared deck. At the low end
            # the last raised paving rests on the lining over ground or footing.
            for x, y, z in ramp:
                if y == 66:
                    self.assertIn(capture.at((x, 64, z))["block"],
                                  GROUND | {"minecraft:stone_bricks", "minecraft:cobblestone"})
            for main in (start, end):
                shared = ramp & lanes[main]
                self.assertGreaterEqual(len(shared), 20, (name, main))
            pending = [next(iter(ramp & lanes[start]))]
            unseen = ramp - set(pending)
            while pending:
                x, y, z = pending.pop()
                for dx, dz in DIRECTIONS:
                    for height in (y - 1, y, y + 1):
                        adjacent = (x + dx, height, z + dz)
                        if adjacent in unseen:
                            unseen.remove(adjacent)
                            pending.append(adjacent)
            self.assertFalse(unseen, name)

    def runTest(self):
        ground = terrain.capture("level")
        ground["box"].update(count_x=50, count_z=50)
        ground["chunks"] = [terrain.chunk(x, z, lambda *_: (64, None))
                            for z in range(-1, 49) for x in range(-1, 49)]
        self.save(ground)
        site = self.site / "roads/assembly.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "767, 120, 767"))
        shutil.copyfile(Path(__file__).parents[1] / "city/roads/bridges.ae", self.site / "roads" / "bridges.ae")
        design = Path(__file__).with_suffix(".ae").read_text()
        (self.site / "roads" / "clover.ae").write_text(design)
        names = [line.split()[1] for line in design.splitlines() if line.startswith("road ")]
        self.assertCountEqual(names, ["east_west", "north_south",
                                      *(f"loop_{i}" for i in range(4)),
                                      *(f"direct_{i}" for i in range(4))])
        elements = [line.split()[1] for line in design.splitlines()
                    if line.startswith(("road ", "bridge "))]
        review = solve_stale(self.ae, self.site, self.inputs)
        self.assertCountEqual(review, elements)
        accept_review(self.site, review)
        self.stale([])
        plan = self.plan()
        self.build(plan)
        data = self.capture()
        capture = Capture.read(self.snapshot, data, data["box"])
        cells, blocks = checked_plan(plan)
        deck = paving(capture, cells)
        # The Engine connects adjacent walls when lowering the plan.
        walls = {tuple(cell["at"]): cell for cell in cells
                 if cell["kind"] != "clear" and (cell.get("owner") or {}).get("role") == "roadways:body"}
        self.assertEqual(set(walls), self.rails_on(names))
        for at, cell in walls.items():
            expected = cell["from"] if cell["kind"] == "confirm" else cell["to"]
            self.assertEqual(capture.at(at), expected, at)
        gaps = list(open_edges(capture, deck, blocks))
        self.assertFalse(gaps[:1])
        self.check_traffic(capture, names)
        # Climbing slabs sit on the paving. Check the cover below the full block.
        raised = {at for at in deck if at[1] >= 66 and capture.at(at)["block"] != SLAB}
        for x, y, z in deck:
            if capture.at((x, y, z))["block"] == SLAB:
                self.assertIn((x, y - 1, z), deck)
        count = check_underside(capture, raised,
                                cover={"minecraft:polished_andesite"},
                                surface=LANES | {"minecraft:light_gray_concrete"})
        print(f"{count} covered columns, {len(deck)} paving blocks, {len(walls)} walls, no open edges",
              flush=True)
        diff = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
        self.assertEqual(diff["verdict"], "agrees")
        review = solve_stale(self.ae, self.site, self.inputs)
        accept_review(self.site, review)
        self.settled(elements)


if __name__ == "__main__":
    Clover.runtime, Clover.fixture = (Path(arg).resolve() for arg in sys.argv[1:])
    result = unittest.TextTestRunner().run(Clover())
    sys.exit(0 if result.wasSuccessful() else 1)
