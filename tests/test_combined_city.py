"""Regression checks for the custom walks, relocated township and four turns."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import city_check as city
import combined_city as combined


class CombinedCityTest(unittest.TestCase):
    def test_span_follows_its_walk_but_can_precede_independent_streets(self):
        order = [*sorted(city.ROADS), "canal_walk", "garden_walk", "hall_walk", "parade_street",
                 "skywalk_span", "skywalk_street", *sorted(city.CARRIERS), "towpath_street", "works"]
        with patch("city_check.solve_stale") as stale, patch("city_check.accept_review") as accept:
            stale.return_value = dict.fromkeys(order)
            city.solve("ae", "site", (), fresh=True, layout=combined.LAYOUT)
            accept.assert_called_once_with("site", stale.return_value)
            accept.reset_mock()

            for missing in ("hall_walk", "skywalk_span", "towpath_street"):
                stale.return_value = dict.fromkeys(order)
                del stale.return_value[missing]
                with self.assertRaisesRegex(AssertionError, "Wrong solve order"):
                    city.solve("ae", "site", (), fresh=True, layout=combined.LAYOUT)
            stale.return_value = dict.fromkeys(["skywalk_span", *order])
            with self.assertRaisesRegex(AssertionError, "Carrier before its road"):
                city.solve("ae", "site", (), fresh=True, layout=combined.LAYOUT)
            accept.assert_not_called()

    def test_walks_and_types_have_distinct_names_in_the_prepared_site(self):
        with TemporaryDirectory() as folder:
            site = Path(folder)
            roads = site / "roads"
            (roads / "data/kits").mkdir(parents=True)
            combined.prepare(site)
            declarations = [line.split()[:2] for file in roads.glob("*.ae")
                            for line in file.read_text().splitlines()
                            if line.startswith(("road ", "road_type ", "bridge "))]
            names = [name for _, name in declarations]
            self.assertEqual(len(names), len(set(names)))
            self.assertEqual({name for kind, name in declarations if kind == "road"},
                             combined.WALK_ROADS | combined.STREETS)
            self.assertEqual({name for kind, name in declarations if kind == "road_type"},
                             {"towpath", "parade", "skywalk"})
            for name in combined.WALK_TYPES:
                kit = Path("data/kits") / (name + ".aekit")
                self.assertEqual((roads / kit).read_bytes(), (combined.EXAMPLES / name / kit).read_bytes())
            walks = (roads / "walks.ae").read_text()
            self.assertIn("bridge skywalk_span {\n  carries = hall_walk\n", walks)

    def test_walk_terrain_leaves_the_western_turns_on_level_ground(self):
        # The two diagonal runs of the standard diamond approach the avenue
        # from x=220 at z=138 and z=182, gaining 44 blocks over 126 rows.
        for offset in range(127):
            x = 220 + round(44 * offset / 126)
            for z in (138 - offset, 182 + offset):
                for column in range(x - 4, x + 5):
                    self.assertEqual(combined.profile(column, z), (64, None), (column, z))
        self.assertEqual(combined.profile(152, 269), (58, 63))
        self.assertEqual(combined.profile(235, 250), (58, 63))
        self.assertEqual(combined.profile(159, 338), (54, None))
        self.assertEqual(combined.profile(200, 342), (54, None))
        self.assertEqual(combined.profile(158, 340), (65, None))

    def test_missing_complete_skywalk_bent_fails(self):
        def write(owner, block):
            return {"kind": "write", "owner": {"element": owner}, "to": {"block": "minecraft:" + block}}

        cells = {(x, 71, 100): write("roads.streetlights", "lantern") for x in (76, 84, 92, 116, 124, 132)}
        for x in (159, 200):
            for z in range(338, 343):
                cells[x, 60, z] = write("roads.skywalk_span", "stone_bricks")
        for x in (172, 173, 186, 187):
            for z in (338, 339, 341, 342):
                cells[x, 60, z] = write("roads.skywalk_span", "stone_bricks")
        combined.verify_owners(cells)
        for at, reason in [((76, 71, 100), "Wrong market lamps"), ((159, 60, 338), "Wrong skywalk supports")]:
            owner = cells[at]["owner"]
            original = owner["element"]
            owner["element"] = original.replace("roads.", "other.")
            with self.assertRaisesRegex(AssertionError, reason):
                combined.verify_owners(cells)
            owner["element"] = original
        for x in (172, 173):
            for z in (338, 339, 341, 342):
                del cells[x, 60, z]
        with self.assertRaisesRegex(AssertionError, "Wrong skywalk supports"):
            combined.verify_owners(cells)

    def test_grid_checks_the_translated_crossings_and_both_ends(self):
        lanes = {}
        for number, center in enumerate(range(14, 115, 20), 1):
            lanes[f"township_x_{number}"] = {(x, 245 + center) for x in range(480, 593)}
            lanes[f"township_z_{number}"] = {(469 + center, z) for z in range(256, 369)}
        with TemporaryDirectory() as folder, patch("city_check.verify_lanes", return_value=lanes):
            site = Path(folder)
            roads = site / "roads"
            roads.mkdir()
            bounds = roads / "assembly.ae"
            bounds.write_bytes((city.DESIGN / "roads/assembly.ae").read_bytes())
            city.add_mains(site, combined.LAYOUT.width)
            self.assertIn("[607, 95, 383]", bounds.read_text())
            self.assertTrue((roads / "diamond.ae").is_file())
            city.add_grid(site, combined.GRID_ORIGIN)
            design = (roads / "grid.ae").read_text()
            self.assertIn("[[480, 65, 259], [592, 65, 259]]", design)
            self.assertIn("[[583, 65, 256], [583, 65, 368]]", design)
            city.verify_grid(site, None, combined.GRID_ORIGIN)
            for at, reason in [((583, 359), "Missing crossing"), ((592, 359), "Broken grid center line")]:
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
