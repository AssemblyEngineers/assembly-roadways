"""Build a hand-written feeder and its ramps on flat ground with the offline Engine."""

from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from ae import run, solved_payload
from gate_diff import Capture
from gate_edges import DIRECTIONS, checked_plan, paving
from gate_roads import LANES, check_clearance
from proof import terrain
from roads import Roads, columns


class Feeder(Roads):
    def check_drive(self, capture, deck, name):
        """Walk only this road's finished drive so another road cannot bridge a break."""
        detail = solved_payload(self.site, name, "detail")
        lanes = {(x, y, z) for (x, z), (_, y, use, _) in columns(detail) if use == 0}
        self.assertTrue(lanes, name)
        for at in lanes:
            self.assertIn(at, deck)
            self.assertIn(capture.at(at)["block"], LANES, at)
            check_clearance(capture, *at)

        unseen = lanes.copy()
        pending = [unseen.pop()]
        while pending:
            x, y, z = pending.pop()
            for dx, dz in DIRECTIONS:
                neighbor = (x + dx, y, z + dz)
                if neighbor in unseen:
                    unseen.remove(neighbor)
                    pending.append(neighbor)
        self.assertFalse(unseen, (name, min(unseen, default=None)))
        return lanes

    def check_merges(self, lanes):
        """Take both ends of the feeder separately and each ramp at its own mouth."""
        for x in range(16, 305):
            for z in range(27, 38):
                self.assertIn((x, 65, z), lanes["freeway"])
        for x in range(96, 225):
            for z in range(57, 64):
                self.assertIn((x, 65, z), lanes["feeder"])

        shared = lanes["freeway"] & lanes["feeder"]
        self.assertIn((32, 65, 37), shared)
        self.assertIn((288, 65, 37), shared)
        self.assertIn((96, 65, 63), lanes["exit_ramp"] & lanes["feeder"])
        self.assertIn((224, 65, 63), lanes["entry_ramp"] & lanes["feeder"])
        self.assertIn((148, 65, 96), lanes["exit_ramp"])
        self.assertIn((172, 65, 96), lanes["entry_ramp"])
        self.assertFalse(lanes["freeway"] & (lanes["exit_ramp"] | lanes["entry_ramp"]))
        self.assertFalse(lanes["exit_ramp"] & lanes["entry_ramp"])

    def runTest(self):
        ground = terrain.capture("level", (160, 128))
        ground["box"]["count_x"] = 22
        ground["chunks"] = [terrain.chunk(x, z, lambda *_: (64, None))
                            for z in range(-1, 9) for x in range(-1, 21)]
        self.save(ground)
        assembly = self.site / "roads/assembly.ae"
        assembly.write_text(assembly.read_text().replace("95, 120, 95", "319, 120, 127"))
        (self.site / "roads/feeder.ae").write_bytes(Path(__file__).with_suffix(".ae").read_bytes())
        names = ["entry_ramp", "exit_ramp", "feeder", "freeway"]
        self.stale(names)
        self.stale([])
        plan = self.plan()
        self.build(plan)
        data = self.capture()
        capture = Capture.read(self.snapshot, data, data["box"])
        cells, _ = checked_plan(plan)
        deck = paving(capture, cells)
        self.assertFalse(self.rails_on(names))
        for cell in cells:
            self.assertNotEqual((cell.get("owner") or {}).get("role"), "roadways:body", cell)
        for x, y, z in deck:
            self.assertEqual(capture.at((x, y + 1, z))["block"], "minecraft:air", (x, y, z))
        lanes = {name: self.check_drive(capture, deck, name) for name in names}
        self.check_merges(lanes)
        diff = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
        self.assertEqual(diff["verdict"], "agrees")
        self.stale(names)
        self.stale([])
        self.settled(names)


if __name__ == "__main__":
    Feeder.runtime, Feeder.fixture = (Path(arg).resolve() for arg in sys.argv[1:])
    result = unittest.TextTestRunner().run(Feeder())
    sys.exit(0 if result.wasSuccessful() else 1)
