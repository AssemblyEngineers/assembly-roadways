"""Regression checks for the relocated township and the four turns."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import city_check as city
import combined_city as combined


class CombinedCityTest(unittest.TestCase):
    def test_grid_checks_the_translated_crossings_and_both_ends(self):
        lanes = {}
        for number, center in enumerate(range(14, 115, 20), 1):
            lanes[f"township_x_{number}"] = {(x, 245 + center) for x in range(352, 465)}
            lanes[f"township_z_{number}"] = {(341 + center, z) for z in range(256, 369)}
        with TemporaryDirectory() as folder, patch("city_check.verify_lanes", return_value=lanes):
            site = Path(folder)
            city.add_grid(site, combined.GRID_ORIGIN)
            design = (site / "grid.ae").read_text()
            self.assertIn("[[352, 65, 259], [464, 65, 259]]", design)
            self.assertIn("[[455, 65, 256], [455, 65, 368]]", design)
            city.verify_grid(site, None, combined.GRID_ORIGIN)
            for at, reason in [((455, 359), "Missing crossing"), ((464, 359), "Broken grid center line")]:
                lanes["township_x_6"].remove(at)
                with self.assertRaisesRegex(AssertionError, reason):
                    city.verify_grid(site, None, combined.GRID_ORIGIN)
                lanes["township_x_6"].add(at)

    def test_each_ramp_has_to_reach_both_mains_without_a_gap(self):
        mains = {"west": {(x, 1) for x in range(5)}, "north": {(0, z) for z in range(5)}}
        lanes = {name: {(x, 3) for x in range(4)} | {(3, 1), (3, 2)} for name in city.RAMPS}
        lanes.update(mains)

        def columns(name):
            return [(at, (name, 65, 0, name)) for at in lanes[name]]

        with patch("combined_city.solved_payload", side_effect=lambda site, name, member: name), \
                patch("combined_city.columns", side_effect=columns):
            combined.verify_ramps("site")
            ramp = sorted(city.RAMPS)[0]
            lanes[ramp].remove((0, 3))
            with self.assertRaisesRegex(AssertionError, "does not meet both mains"):
                combined.verify_ramps("site")
            lanes[ramp].add((0, 3))
            lanes[ramp].remove((3, 2))
            with self.assertRaisesRegex(ValueError, "Disconnected"):
                combined.verify_ramps("site")
