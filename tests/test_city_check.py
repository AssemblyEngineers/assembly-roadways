"""Exercise the shared city's acceptance checks without an Engine installation."""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

import city_check as city


class CityCheckTest(unittest.TestCase):
    def test_grid_requires_all_twelve_roads_in_the_shared_review(self):
        order = sorted(city.GRID) + [name for phase in city.PHASES for name in sorted(phase)]
        with TemporaryDirectory() as folder, patch("city_check.solve_stale") as stale, \
                patch("city_check.accept_review") as accept:
            site = Path(folder)
            (site / "roads").mkdir()
            city.add_grid(site)
            stale.return_value = dict.fromkeys(order[1:])
            with self.assertRaisesRegex(AssertionError, "Wrong solve order"):
                city.solve("ae", site, (), fresh=True)
            accept.assert_not_called()
            stale.return_value = dict.fromkeys(order)
            city.solve("ae", site, (), fresh=True)
            accept.assert_called_once_with(site, stale.return_value)

    def test_grid_rejects_a_missing_shared_center_or_broken_approach(self):
        lanes = {}
        for number, center in enumerate(city.CENTERS, 1):
            lanes[f"township_x_{number}"] = {(p, center + 128) for p in range(11, 124)}
            lanes[f"township_z_{number}"] = {(center, p + 128) for p in range(11, 124)}
        with patch("city_check.verify_lanes", return_value=lanes):
            for at, reason in [((114, 242), "Missing crossing"), ((123, 242), "Broken grid center line")]:
                lanes["township_x_6"].remove(at)
                with self.assertRaisesRegex(AssertionError, reason):
                    city.verify_grid("site", None)
                lanes["township_x_6"].add(at)

    def test_grid_rejects_a_wrong_deck_owner(self):
        at = (14, 65, 142)
        cell = {"kind": "write", "owner": {"element": "roads.township_z_1"}}
        with patch("city_check.solved_payload"), patch("city_check.columns") as columns:
            columns.return_value = [((14, 142), ("township_x_1", 65, 0, "township_x_1"))]
            with self.assertRaisesRegex(AssertionError, "Wrong deck"):
                city.verify_grid_owners("site", {at: cell})

    def test_junctions_require_each_road_before_its_junction(self):
        order = sorted(city.MAINS | city.STREETS) + [name for phase in city.PHASES for name in sorted(phase)]
        order += list(city.JUNCTIONS)
        with patch("city_check.solve_stale") as stale, patch("city_check.accept_review") as accept:
            stale.return_value = dict.fromkeys(order[:-1])
            with self.assertRaisesRegex(AssertionError, "Wrong solve order"):
                city.solve("ae", "site", (), fresh=True, diamond=True, junctions=True)
            accept.assert_not_called()

            early = order.copy()
            early.remove("signals")
            early.insert(early.index("plaza_north"), "signals")
            stale.return_value = dict.fromkeys(early)
            with self.assertRaisesRegex(AssertionError, "Junction before its streets"):
                city.solve("ae", "site", (), fresh=True, diamond=True, junctions=True)
            accept.assert_not_called()

            stale.return_value = dict.fromkeys(order)
            city.solve("ae", "site", (), fresh=True, diamond=True, junctions=True)
            accept.assert_called_once_with("site", stale.return_value)

    def test_junction_rejects_a_changed_plan_state(self):
        at = (88, 66, 216)
        before = ("minecraft:air", {})
        target = ("minecraft:observer", {"facing": "east"})
        answer = unittest.mock.Mock(cells={at: (0, before, target)}, claims={at: (0, before)})
        cell = {"kind": "write", "owner": {"element": "roads.signals"}, "from": city.AIR,
                "to": {"block": "minecraft:observer", "properties": {"facing": "west"}}}
        with patch("city_check.junction", return_value=answer), patch("city_check.check_arms"):
            with self.assertRaisesRegex(ValueError, "Wrong or missing owner for signals"):
                city.verify_junctions("site", {at: cell})

    def test_route_requires_one_guarded_design_edit_only_on_the_first_offer(self):
        kinds = ("solvedFile", "solverStore", "designFile", "solutionBindings", "solveGuard")
        changes = [{"kind": kind} for kind in kinds]
        offer = {"edit": {"documentChanges": changes}, "report": {"summary": "east"}}
        city.check_route_offer(offer, first=True)
        with self.assertRaisesRegex(AssertionError, "Wrong route proposal"):
            city.check_route_offer(offer, first=False)
        changes.pop(2)
        city.check_route_offer(offer, first=False)
        with self.assertRaisesRegex(AssertionError, "Wrong route proposal"):
            city.check_route_offer(offer, first=True)
        for missing in ("solutionBindings", "solveGuard"):
            offer["edit"]["documentChanges"] = [change for change in changes if change["kind"] != missing]
            with self.assertRaisesRegex(AssertionError, "Wrong route proposal"):
                city.check_route_offer(offer, first=False)

    def test_route_replay_requires_the_follower_after_the_route_and_no_stale_work(self):
        with TemporaryDirectory() as folder, patch("city_check.solve_stale") as stale, \
                patch("city_check.accept_review") as accept, patch("city_check.verify_route"):
            site = Path(folder)
            (site / "roads").mkdir()
            (site / "roads" / "east.ae").touch()
            changes = [{"kind": kind} for kind in ("solvedFile", "solverStore", "solutionBindings", "solveGuard")]
            offer = {"edit": {"documentChanges": changes}, "report": {"summary": "east"}}
            for order in (["east_road"], ["east"], ["east_road", "east"]):
                stale.return_value = dict.fromkeys(order, offer)
                with self.assertRaisesRegex(AssertionError, "Expected route then follower"):
                    city.solve("ae", site, (), fresh=False, diamond=True, replaying=True)
                accept.assert_not_called()

            review = dict.fromkeys(["east", "east_road"], offer)
            stale.side_effect = [review, {"east_road": offer}]
            with self.assertRaisesRegex(AssertionError, "Still stale"):
                city.solve("ae", site, (), fresh=False, diamond=True, replaying=True)
            accept.assert_called_once_with(site, review)

    def test_route_checks_the_last_lane_block_and_fourth_block_of_headroom(self):
        lane = {"block": city.ASPHALT}
        for at, message in (((158, 65, 230), "Broken"), ((158, 69, 230), "Blocked")):
            snapshot = unittest.mock.Mock(at=lambda p: city.AIR if p[1] > 65 else lane)
            city.verify_route_lane(snapshot)
            snapshot.at = lambda p: {"block": "minecraft:stone"} if p == at else city.AIR if p[1] > 65 else lane
            with self.assertRaisesRegex(AssertionError, message + " eastern lane"):
                city.verify_route_lane(snapshot)

    def test_diamond_rejects_one_displaced_drive_column(self):
        with patch("city_check.solved_payload"), patch("city_check.columns") as columns:
            columns.return_value = [((320, 160), ("north", 65, 0, "north")),
                                    ((320, 161), ("north", 66, 0, "north"))]
            with self.assertRaisesRegex(AssertionError, r"lane height at \(320, 66, 161\)"):
                city.verify_diamond_lanes("site", unittest.mock.Mock(
                    at=lambda p: city.AIR if p[1] > 65 else {"block": city.ASPHALT}))

    def test_diamond_requires_one_follower_for_each_turn(self):
        with TemporaryDirectory() as folder:
            site = Path(folder)
            (site / "roads").mkdir()
            design = site / "roads" / "diamond.ae"
            turns = [f"road {name} {{ follows = interchange_1 move = {name.removeprefix('interchange_1_')} }}"
                     for name in sorted(city.RAMPS)]
            self.assertEqual(len(turns), 4)
            design.write_text("\n".join(turns))
            city.verify_diamond(site)
            other = [turn.replace("follows = interchange_1", "follows = other") for turn in turns]
            for changed in (turns[:-1], turns + turns[:1], other):
                design.write_text("\n".join(changed))
                with self.assertRaises(AssertionError):
                    city.verify_diamond(site)

    def test_diamond_requires_all_ramps_before_accepting_a_review(self):
        with patch("city_check.solve_stale") as stale, patch("city_check.accept_review") as accept:
            stale.return_value = dict.fromkeys(sorted(city.RAMPS)[1:])
            with self.assertRaisesRegex(AssertionError, "Missing ramp solves"):
                city.solve("ae", "site", (), fresh=False, diamond=True, adding=True)
            accept.assert_not_called()

    def test_fresh_review_must_cover_every_phase_in_one_pass(self):
        roads = ["market", "cross", "orchard", "artery", "bank_street"]
        carriers = ["span", "ridge_bore", "streetlights", "street_span"]
        order = roads + carriers + ["works"]
        invalid_orders = (roads + carriers, carriers + roads + ["works"], roads + ["works"] + carriers,
                          [name for name in order if name != "bank_street"],
                          [name for name in order if name != "street_span"])
        with patch("city_check.solve_stale") as stale, patch("city_check.accept_review") as accept:
            for invalid in invalid_orders:
                stale.return_value = dict.fromkeys(invalid)
                with self.assertRaisesRegex(AssertionError, "Wrong solve order"):
                    city.solve("ae", "site", (), fresh=True)
                stale.assert_called_once_with("ae", "site", (), timeout=600)
                stale.reset_mock()
            accept.assert_not_called()

            stale.return_value = dict.fromkeys(order)
            city.solve("ae", "site", (), fresh=True)
            stale.assert_called_once_with("ae", "site", (), timeout=600)
            accept.assert_called_once_with("site", stale.return_value)

    def test_fresh_worlds_must_match_solved_bytes_and_bindings(self):
        with TemporaryDirectory() as folder:
            first, second = Path(folder) / "first", Path(folder) / "second"
            solved = "roads/data/solved/market.detail"
            bindings = ".ae-world/bindings/roads.json"
            for site in (first, second):
                for path in (solved, bindings):
                    (site / path).parent.mkdir(parents=True)
                    (site / path).write_bytes(b"original")
            city.compare_solutions(first, second)
            for path, reason in [(solved, "Different solved files"), (bindings, "Different solution bindings")]:
                (second / path).write_bytes(b"changed")
                with self.assertRaisesRegex(AssertionError, reason):
                    city.compare_solutions(first, second)
                (second / path).write_bytes(b"original")

    def test_replay_must_settle_after_one_stale_pass(self):
        runtime = Path("runtime")
        with patch("city_check.build_snapshot", return_value=("built", "receipt")), \
                patch("city_check.verify_built"), patch("city_check.run") as run, \
                patch("city_check.solve") as solve, patch("city_check.plan", return_value="settled"), \
                patch("city_check.planned_cells") as cells:
            for kind in ("write", "clear"):
                run.side_effect = [[{"verdict": "landed"}], [{"verdict": "agrees"}]]
                cells.return_value = [{"kind": "confirm"}, {"kind": kind, "owner": {"element": "works"}}]
                with self.assertRaisesRegex(AssertionError, "1 remaining writes"):
                    city.replay(runtime, "site", ("--snapshot", "original"), "plan")
                solve.assert_called_once_with(runtime / "ae", "site", ("--snapshot", "built"), fresh=False)
                solve.reset_mock()
