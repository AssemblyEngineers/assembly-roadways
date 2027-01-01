"""Small gate regressions for model clearance, receipt matching and deletion evidence."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

from ae import fingerprint
from gate_cases import CASES
from gate_diff import AIR, DIMENSION
from gate_junctions import check_receipt, check_street_surface
from gate_roads import LINE


class JunctionGateTest(unittest.TestCase):
    def test_signal_view_uses_the_built_crossing_and_the_same_signal_design(self):
        steps = CASES["signals"].steps
        self.assertEqual(CASES["signals-walk"].steps, steps[:2])
        self.assertEqual([step.name for step in steps], ["plain", "signals", "withdraw"])
        self.assertEqual(steps[-1].designs["meeting.ae"].read_text(),
                         steps[1].designs["meeting.ae"].read_text().replace(" }", " remove = yes }"))
        self.assertEqual(CASES["roundabout"].steps[0].designs["lane.ae"], steps[0].designs["lane.ae"])
        self.assertEqual(CASES["roundabout"].steps[0].designs["west.ae"], steps[0].designs["west.ae"])

    def test_a_line_pauses_at_the_second_drive_strip(self):
        at = (48, 65, 46)
        line = {"block": LINE, "properties": {}}
        check_street_surface(at, "lane", 0, {"lane": (0, "lane")}, line)
        with self.assertRaisesRegex(ValueError, "street surface"):
            check_street_surface(at, "lane", 0, {"lane": (0, "lane"), "west": (0, "lane")}, line)

    def test_receipt_binds_the_exact_cells_and_predecessors(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder)
            directory = site / ".ae-world/history/entries/r"
            directory.mkdir(parents=True)
            at = [48, 71, 48]
            target = {"block": "minecraft:observer", "properties": {"facing": "north", "powered": "false"}}
            record = {"receipt": "r", "plan": "p", "writes": [{"at": at, "to": target}]}
            before = Mock()
            before.at.return_value = AIR
            cell = {"at": at, "expect": AIR, "write": target}
            request = {"dimension": DIMENSION, "key": "p:r", "units": [[cell]]}

            def save():
                data = json.dumps(request).encode()
                (directory / "request.json").write_bytes(data)
                receipt = {"kind": "apply", "receipt_id": "r", "plan_id": "p", "state": "done",
                           "request": fingerprint(data), "result": {"key": "p:r", "state": "done",
                           "request": fingerprint(data), "cells": 1, "written": 1}}
                (directory / "receipt.json").write_text(json.dumps(receipt))

            save()
            self.assertEqual(check_receipt(site, record, before)["cells"], 1)
            for changed in ({"at": [48, 70, 48]}, {"expect": target}, {"write": AIR}):
                request["units"] = [[{**cell, **changed}]]
                save()
                with self.assertRaisesRegex(ValueError, "request cell"):
                    check_receipt(site, record, before)
            request["units"] = [[cell, cell]]
            save()
            with self.assertRaisesRegex(ValueError, "request cell"):
                check_receipt(site, record, before)
