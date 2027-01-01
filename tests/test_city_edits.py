"""Guard the shared city edit checker against false positives."""

import copy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from ae import fingerprint
from city_edits import (check_footprint, check_landmarks, check_legs, check_stop, check_writes,
                        lane_paint, ownership_transfers, solve_edit, stale_plan, street_paint, verify_replay)
from gate_diff import AIR, Capture
from gate_index import RECORD, live_index


class EditTest(unittest.TestCase):
    def test_carried_street_extends_only_the_east_index_bound(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder).resolve()
            index = site / ".ae-world/ownership"
            path = "minecraft/overworld/r.0.0/c.9.5.own"
            chunk = index / path
            chunk.parent.mkdir(parents=True)
            at = (159, 65, 95)
            data = b"AEO1" + (1).to_bytes(4, "big") + RECORD.pack(*at, 1, 1, 1, 0, 0)
            chunk.write_bytes(data)
            manifest = {"receipt": "r", "files": {path: fingerprint(data)}, "elements": {"roads.main": 1},
                        "roles": {"roadways:surface": {"id": 1, "scoped": False}}}
            (index / "manifest.json").write_text(json.dumps(manifest))
            verified = {"receipt": "r", "files": 1, "records": 1}
            with self.assertRaisesRegex(ValueError, "ownership chunk path"):
                live_index(site, verified, {"main"})
            self.assertEqual(live_index(site, verified, {"main"}, max_chunk_x=9), {at: "main"})
            manifest["files"] = {path.replace("9.5", "9.6"): fingerprint(data)}
            (index / "manifest.json").write_text(json.dumps(manifest))
            with self.assertRaisesRegex(ValueError, "ownership chunk path"):
                live_index(site, verified, {"main"}, max_chunk_x=9)

    def test_full_replay_must_match_before_settling(self):
        target = Capture("fresh", 1, {(0, 0): [AIR] * 256})
        after = copy.deepcopy(target)
        with patch("city_edits.replay_checked", return_value=("built",)), \
                patch("city_edits.snapshot"), patch("city_edits.Capture.read", return_value=after), \
                patch("city_edits.settle") as settle:
            verify_replay(Path("runtime"), "site", (), "plan", {}, target)
            settle.assert_called_once_with(Path("runtime/ae"), "site", ("built",))
            after.chunks[0, 0][255] = {"block": "minecraft:bricks", "properties": {}}
            with self.assertRaisesRegex(AssertionError, "Replay differs"):
                verify_replay(Path("runtime"), "site", (), "plan", {}, target)
            settle.assert_called_once()

    def test_pending_jobs_require_a_guarded_second_batch(self):
        def batch(job, pending):
            return [{"event": "job", "element": "roads." + job},
                    {"event": "finished", "pending": ["roads." + name for name in pending], "review": [{"job": job}]}]

        first = batch("market", ["streetlights"])
        second = batch("streetlights", [])
        stale = {"market", "streetlights"}
        with patch("city_edits.run", side_effect=[first, second]), patch("city_edits.accept_review") as accept, \
                patch("city_edits.city.plan", return_value="plan"):
            self.assertEqual(solve_edit("ae", "site", (), "market", stale), "plan")
            self.assertEqual([list(call.args[1]) for call in accept.call_args_list], [["market"], ["streetlights"]])
        for wrong in (batch("market", []), batch("streetlights", ["market"])):
            with patch("city_edits.run", side_effect=[first, wrong]), patch("city_edits.accept_review") as accept:
                with self.assertRaises(AssertionError):
                    solve_edit("ae", "site", (), "market", stale)
                accept.assert_called_once()

    def test_stale_must_name_the_edited_element(self):
        event = {"event": "refused", "reason": "needs_solve",
                 "findings": [{"name": "roads.span", "code": "AE3005", "cause": "stale"}]}
        with patch("city_edits.run", return_value=[event]), patch("city_edits.outputs", return_value={}):
            self.assertEqual(stale_plan("ae", "site", (), "kit"), {"span"})
            for name in ("road-kit", "rail", "lane", "deck", "orchard-down"):
                with self.assertRaises(AssertionError):
                    stale_plan("ae", "site", (), name)
            event["findings"][0]["name"] = "roads.artery"
            with self.assertRaises(AssertionError):
                stale_plan("ae", "site", (), "rail")
            event["findings"].append({"name": "roads.span", "code": "AE3005", "cause": "stale"})
            self.assertEqual(stale_plan("ae", "site", (), "rail"), {"artery", "span"})

    def test_all_legs_and_only_legs(self):
        before = Capture("before", 1, {(2, 2): [AIR] * 256})
        brick = {"block": "minecraft:stone_bricks", "properties": {}}
        plank = {"block": "minecraft:oak_planks", "properties": {}}
        original = {(x, -64, 37): {"owner": {"element": "roads." + name}}
                    for x, name in enumerate(("span", "span", "ridge_bore"), 36)}
        before.chunks[2, 2][84:87] = [brick] * 3
        target = copy.deepcopy(before)
        target.chunks[2, 2][84:86] = [plank] * 2
        check_legs(before, target, original)
        for index in (84, 85, 87):
            wrong = copy.deepcopy(target)
            wrong.chunks[2, 2][index] = before.chunks[2, 2][index] if index != 87 else plank
            with self.assertRaisesRegex(AssertionError, "original bridge legs"):
                check_legs(before, wrong, original)

    def test_complete_paint_and_dashes(self):
        paint = dict(lane_paint("type"))
        self.assertEqual(len(paint), 176 * 7 + 64)
        self.assertEqual([paint[x, 65, 40] for x in range(12, 22)],
                         ["white_concrete"] * 4 + ["gray_concrete"] * 6)
        self.assertEqual(paint[187, 65, 43], "light_gray_concrete")
        street = dict(street_paint(96, 6))
        self.assertEqual(street[104, 65, 96], "gray_concrete")
        self.assertEqual(street[76, 65, 96], "white_concrete")
        self.assertEqual(street[76, 66, 102], "smooth_stone_slab")
        target = unittest.mock.Mock()
        target.at.side_effect = lambda at: {"block": "minecraft:" + paint[at]}
        check_landmarks("type", None, target, {})
        for at in ((13, 65, 40), (183, 65, 41), (122, 65, 37)):
            with patch.dict(paint, {at: "air"}), self.assertRaises(AssertionError):
                check_landmarks("type", None, target, {})

    def test_market_changes_cannot_regrade_the_ridge(self):
        check_footprint("market", {(76, 71, 93), (132, 71, 101)})
        with self.assertRaisesRegex(AssertionError, "outside market"):
            check_footprint("market", {(76, 71, 93), (165, 68, 31)})

    def test_complete_state_and_footprint(self):
        # Two adjacent cells straddle the origin. Keep the wall's shape in the comparison.
        wall = {"block": "minecraft:stone_brick_wall", "properties": {"east": "low"}}
        stale = {"block": "minecraft:stone_brick_wall", "properties": {"east": "none"}}
        before = Capture("before", 1, {(-1, 0): [AIR] * 256, (0, 0): [AIR] * 256})
        before.chunks[-1, 0][15] = wall
        target = Capture("fresh", 1, {(-1, 0): [AIR] * 256, (0, 0): [AIR] * 256})
        target.chunks[0, 0][0] = wall
        old, new = (-1, -64, 0), (0, -64, 0)
        writes = {old: AIR, new: wall}
        check_writes(before, target, writes)
        for wrong in ({new: wall}, {**writes, new: stale}, {**writes, (1, -64, 0): wall},
                      {**writes, (1, -64, 0): AIR}):
            with self.assertRaisesRegex(AssertionError, "1 differences"):
                check_writes(before, target, wrong)

    def test_only_a_proved_crossing_transfer_can_write_the_same_state(self):
        at = (104, 65, 96)
        paint = {"block": "minecraft:gray_concrete", "properties": {}}
        state = paint["block"], paint["properties"]
        cells = [AIR] * (130 * 256)
        cells[129 * 256 + 8] = paint
        before = Capture("before", 1, {(6, 6): cells})
        target = copy.deepcopy(before)
        target.chunks[6, 6][129 * 256 + 9] = paint
        writes = {at: paint, (105, 65, 96): paint}
        cell = {"kind": "write", "owner": {"element": "roads.cross"}, "from": paint, "to": paint, "at": list(at)}
        first = {**cell, "owner": {"element": "roads.market"}, "from": AIR}
        intended = {**cell, "from": AIR}
        placement = (0, state, state)
        claim = (0, ("minecraft:air", {}))
        history = {"cross": ({at: placement}, {}), "market": ({}, {at: claim}),
                   "orchard": ({}, {}), "artery": ({}, {}), "bank_street": ({}, {})}
        with patch("city_edits.planned_cells", return_value=[cell]), \
                patch("city_edits.solved_payload", side_effect=lambda site, road, member: road), \
                patch("city_edits.handover", side_effect=history.get):
            def transfer():
                return ownership_transfers("site", "plan", before, {at: first}, {at: intended})

            transfers = transfer()
            check_writes(before, target, writes, transfers)
            for changes in ({"market": ({}, {})}, {"market": ({at: placement}, {at: claim})},
                            {"cross": ({at: placement}, {at: claim})}, {"orchard": ({}, {at: claim})},
                            {"market": ({}, {at: (0, state)})},
                            {"market": ({}, {at: (0, ("minecraft:air", {"extra": "true"}))})}):
                with patch.dict(history, changes):
                    self.assertFalse(transfer())
            for changes in ({"owner": {"element": "roads.market"}}, {"co_owners": ["roads.market"]},
                            {"from": paint}, {"to": AIR}):
                with patch.dict(intended, changes):
                    self.assertFalse(transfer())
            for owner in ("cross", "span", "artery", "bank_street", "street_span"):
                with patch.dict(first, {"owner": {"element": "roads." + owner}}):
                    self.assertFalse(transfer())
            self.assertFalse(ownership_transfers("site", "plan", before, {at: first}, {}))
        with self.assertRaises(AssertionError):
            check_writes(before, target, writes)

    def test_a_stop_needs_the_exact_place_and_remedy(self):
        reason = ("minecraft:stone blocks the lane within clear_over_road. "
                  "Move the obstruction or adjust the line and strips to leave room.")
        at = (45, 66, 38)
        stop = {"subject": {"element": "roads.artery", "member": "type"},
                "box": {"min": list(at), "max": list(at)}, "reason": reason}
        event = {"event": "refused", "findings": [{"name": "roads.artery", "code": "AE8026", "cause": "stopped"}],
                 "result": {"outcome": "stopped", "edit": None, "refused": None, "files": [],
                            "report": {"stops": [stop], "summary": reason}}}
        check_stop(event, "artery", "type", at, reason)
        with self.assertRaises(AssertionError):
            check_stop(event, "artery", "line", at, reason)
        with self.assertRaises(AssertionError):
            check_stop(event, "artery", "type", (45, 66, 40), reason)
        with self.assertRaises(AssertionError):
            check_stop(event, "artery", "type", at, "Blocked.")
        for field, value in (("outcome", "finished"), ("refused", {}), ("files", ["offer"])):
            changed = copy.deepcopy(event)
            changed["result"][field] = value
            with self.assertRaises(AssertionError):
                check_stop(changed, "artery", "type", at, reason)
        changed = copy.deepcopy(event)
        changed["result"]["report"]["summary"] = "Blocked."
        with self.assertRaises(AssertionError):
            check_stop(changed, "artery", "type", at, reason)
        extra = copy.deepcopy(event)
        extra["result"]["report"]["stops"].append(stop)
        with self.assertRaises(AssertionError):
            check_stop(extra, "artery", "type", at, reason)
        event["result"]["edit"] = {}
        with self.assertRaises(AssertionError):
            check_stop(event, "artery", "type", at, reason)
