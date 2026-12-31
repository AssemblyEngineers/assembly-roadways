"""Exercise the shared city's acceptance checks without an Engine installation."""

from pathlib import Path
import unittest
from unittest.mock import patch

import city_check as city


class CityCheckTest(unittest.TestCase):
    def test_fresh_review_must_cover_every_phase_in_one_pass(self):
        roads = ["market", "cross", "orchard", "artery"]
        carriers = ["span", "ridge_bore", "streetlights"]
        order = roads + carriers + ["works"]
        invalid_orders = (roads + carriers, carriers + roads + ["works"], roads + ["works"] + carriers)
        with patch("city_check.solve_stale") as stale, patch("city_check.accept_review") as accept:
            for invalid in invalid_orders:
                stale.return_value = dict.fromkeys(invalid)
                with self.assertRaisesRegex(AssertionError, "Wrong solve order"):
                    city.solve("ae", "site", (), fresh=True)
                stale.assert_called_once_with("ae", "site", ())
                stale.reset_mock()
            accept.assert_not_called()

            stale.return_value = dict.fromkeys(order)
            city.solve("ae", "site", (), fresh=True)
            stale.assert_called_once_with("ae", "site", ())
            accept.assert_called_once_with("site", stale.return_value)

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
