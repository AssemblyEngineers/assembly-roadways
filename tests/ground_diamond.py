"""Serial offline proof for the full-size diamond. Use the normal Engine launcher."""

import json
from pathlib import Path
import sys
import unittest

from ae import solve_stale, solved_payload
from capture import replay
from gate_engine import accept_review
from gate_roads import LANES
from junctions import Junctions
from proof import terrain
from roads import columns, read


class GroundDiamond(Junctions):
    def mains(self):
        capture = terrain.capture("freeway")
        capture["box"].update(count_x=34, count_z=34)
        capture["chunks"] = [terrain.chunk(x, z, lambda *_: (64, None))
                             for z in range(-1, 33) for x in range(-1, 33)]
        self.save(capture)
        site = self.site / "site.ae"
        site.write_text(site.read_text().replace("95, 120, 95", "511, 120, 511"))
        self.road([[8, 65, 256], [503, 65, 256]], 13, "std_freeway", name="west")
        self.road([[256, 65, 8], [256, 65, 503]], 21, "std_avenue", name="north")
        self.solve("west")
        self.solve("north")

    def check_drives(self, names, plan):
        """Check every drive column against the ground plan before adding signals."""
        built = replay(self.site, self.snapshot, plan)
        snapshot = json.loads((self.site / ".ae/snapshots" / (built + ".json")).read_bytes())
        for name in names:
            detail = solved_payload(self.site, name, "detail")
            drive = [(x, y, z) for (x, z), (_, y, use, _) in columns(detail) if use == 0]
            self.assertTrue(drive, name)
            for x, height, z in drive:
                self.assertEqual(height, 65, f"Wrong {name} lane height at {x, height, z}")
                self.assertIn(read(snapshot, (x, height, z))["block"], LANES,
                              f"Broken {name} lane at {x, height, z}")
                for y in range(66, 70):
                    self.assertEqual(read(snapshot, (x, y, z))["block"], "minecraft:air",
                                     f"Blocked {name} lane at {x, y, z}")

    def runTest(self):
        self.mains()
        (self.site / "valley.ae").write_text(
            "interchange valley { roads = [west, north] at = [256, 65, 256] "
            "type = std_diamond ramp = std_ramp }\n")
        self.interchange()
        ramps = ["valley_" + name for name in ("first_left", "first_right", "second_left", "second_right")]
        self.stale(["north", "west", "valley", *ramps])
        self.stale([])
        self.check_drives(["north", "west", *ramps], self.plan())
        (self.site / "meeting.ae").write_text(
            "junction meeting { roads = [north, valley_first_right] at = [248, 65, 420] "
            "type = std_signals }\n")
        offers = solve_stale(self.ae, self.site, self.inputs)
        self.assertTrue({"meeting", "north", "valley_first_right"}.issubset(offers))
        accept_review(self.site, offers)
        self.stale([])
        answer = self.answer()
        self.assertEqual(len({part.origin for part in answer.fittings.values()}), 3)
        self.plan()


if __name__ == "__main__":
    GroundDiamond.runtime, GroundDiamond.fixture = (Path(arg).resolve() for arg in sys.argv[1:])
    result = unittest.TextTestRunner().run(GroundDiamond())
    sys.exit(0 if result.wasSuccessful() else 1)
