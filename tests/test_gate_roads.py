"""Exercise road assertions, rejected offers and the approved findings without a server."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from gate_cases import CASES
from gate_diff import AIR, HEIGHT, MIN_Y, Capture, compare, source_capture
from gate_engine import Session, prepare_site
from gate_offline import CASES_TO_RUN, level_ground
from gate_roads import (ASPHALT, LINE, SLAB, check_lanes, check_restoration, solve_roads,
                        street_columns, verify_examples)
from runtime import sha


class StreetTest(unittest.TestCase):
    def test_offline_walks_cover_the_full_source_ground(self):
        for name in ("roads", "handover", "handover-cut"):
            with self.subTest(case=name):
                self.assertIn(name, CASES_TO_RUN)
                case = CASES[name]
                source = source_capture(json.loads(case.world.read_bytes()), case.box)
                offline = Capture.read("offline", level_ground(case.box), case.box)
                self.assertEqual(compare(source, offline, {})["differences"], [])

    def ground(self):
        case = CASES["roads"]
        start = source_capture(json.loads(case.world.read_bytes()), case.box)
        return Capture("ground", 0, {key: cells.copy() for key, cells in start.chunks.items()})

    def columns(self):
        # A short seven-wide bend with five blocks of total rise.
        columns = {}
        for x in range(6, 40):
            for z in range(10, 17):
                columns[x, z] = (62 + min(2, (x - 6) // 6), ASPHALT, x in (11, 17))
        for z in range(17, 44):
            for x in range(33, 40):
                columns[x, z] = (64 + (z - 17) // 8, ASPHALT, z in (24, 32, 40))
        return columns

    def test_lane_checks_see_a_hole_even_when_the_road_remains_connected(self):
        columns = self.columns()
        self.assertEqual(1, check_lanes(columns, 6)["max_step_half_blocks"])
        del columns[36, 25]
        with self.assertRaisesRegex(ValueError, "Gap"):
            check_lanes(columns, 6)

    def test_missing_slab_and_high_step(self):
        columns = self.columns()
        columns[11, 13] = (62, ASPHALT, False)
        with self.assertRaisesRegex(ValueError, "Missing slab"):
            check_lanes(columns, 6)
        columns[11, 13] = (59, ASPHALT, True)
        with self.assertRaisesRegex(ValueError, "exceeds one block"):
            check_lanes(columns, 6)

    def test_both_positions_require_the_cut_and_the_raised_end(self):
        for start in (6, 52):
            columns = {(x + start - 6, z): value for (x, z), value in self.columns().items()}
            check_lanes(columns, start)
            for at in ((start, 13), (start + 30, 43)):
                with self.subTest(at=at):
                    y, paint, slab = columns[at]
                    columns[at] = y - 1, paint, slab
                    with self.assertRaisesRegex(ValueError, "street endpoint"):
                        check_lanes(columns, start)
                    columns[at] = y, paint, slab

    def test_live_states_require_solid_ground_and_bottom_slabs(self):
        start, built, moved = self.ground(), self.ground(), self.ground()
        slab = {"block": SLAB, "properties": {"type": "bottom", "waterlogged": "false"}}
        for capture, x in ((built, 6), (moved, 52)):
            cells = capture.chunks[x // 16, 0]
            slot = (65 - MIN_Y) * 256 + 13 * 16 + x % 16
            cells[slot] = {"block": ASPHALT, "properties": {}}
            cells[slot + 256] = slab
        columns = street_columns(moved)
        session = Mock(result={"start": "source", "steps": [{"after": "built"}]})
        session.snapshot.side_effect = {"source": start, "built": built}.__getitem__
        restored = check_restoration(session, moved, columns)
        self.assertEqual((1, 2), (restored["columns"], restored["changed_back"]))
        self.assertEqual(47 * 64 * HEIGHT, restored["cells_checked"])
        moved.chunks[0, 0][13 * 16 + 6] = AIR
        with self.assertRaisesRegex(ValueError, "Old ground differs"):
            check_restoration(session, moved, columns)
        cells[slot + 256] = {"block": SLAB, "properties": {"type": "top", "waterlogged": "false"}}
        with self.assertRaisesRegex(ValueError, "Unexpected slab"):
            street_columns(moved)
        cells[slot + 256] = slab
        cells[slot - 256] = AIR
        with self.assertRaisesRegex(ValueError, "ground"):
            street_columns(moved)

    def test_moved_street_must_restore_the_cut_outside_the_paint(self):
        start, built, moved = self.ground(), self.ground(), self.ground()
        for capture, x in ((built, 6), (moved, 52)):
            slot = (65 - MIN_Y) * 256 + 13 * 16 + x % 16
            capture.chunks[x // 16, 0][slot] = {"block": LINE, "properties": {}}
        cut = (64 - MIN_Y) * 256 + 6 * 16 + 6
        built.chunks[0, 0][cut] = AIR
        session = Mock(result={"start": "source", "steps": [{"after": "built"}]})
        session.snapshot.side_effect = {"source": start, "built": built}.__getitem__
        columns = street_columns(moved)
        result = check_restoration(session, moved, columns)
        self.assertEqual((2, 2), (result["columns"], result["changed_back"]))
        moved.chunks[0, 0][cut] = AIR
        with self.assertRaisesRegex(ValueError, r"Old ground differs at \(6, 64, 6\)"):
            check_restoration(session, moved, columns)

    def test_dirt_above_a_lane_or_in_the_fourth_block_above_a_slab(self):
        for x, slab, obstruction in ((6, False, 62), (52, True, 66)):
            with self.subTest(x=x):
                capture = self.ground()
                cells = capture.chunks[x // 16, 0]
                slot = (61 - MIN_Y) * 256 + 13 * 16 + x % 16
                for i in range(1, 5):
                    cells[slot + i * 256] = AIR
                cells[slot] = {"block": LINE, "properties": {}}
                if slab:
                    cells[slot + 256] = {"block": SLAB, "properties": {
                        "type": "bottom", "waterlogged": "false"}}
                self.assertEqual((61, LINE, slab), street_columns(capture)[x, 13])
                cells[slot + (obstruction - 61) * 256] = {"block": "minecraft:dirt", "properties": {}}
                with self.assertRaisesRegex(ValueError, "Blocked lane clearance"):
                    street_columns(capture)

    def test_fill_cannot_float_on_a_single_support_block(self):
        capture = self.ground()
        cells = capture.chunks[2, 2]
        slot = (67 - MIN_Y) * 256 + 11 * 16 + 4
        cells[slot] = {"block": ASPHALT, "properties": {}}
        cells[slot - 256] = {"block": "minecraft:dirt", "properties": {}}
        with self.assertRaisesRegex(ValueError, "Missing street ground"):
            street_columns(capture)
        cells[slot - 512] = cells[slot - 256]
        self.assertEqual((67, ASPHALT, False), street_columns(capture)[36, 43])

    def test_level_example_requires_ground_and_clear_air(self):
        capture = self.ground()
        cells = capture.chunks[6, 0]
        slot = (65 - MIN_Y) * 256 + 4 * 16 + 9
        cells[slot] = {"block": "minecraft:bricks", "properties": {}}
        original = cells[slot - 256]
        cells[slot - 256] = AIR
        with self.assertRaisesRegex(ValueError, "Missing street ground"):
            verify_examples(capture)
        cells[slot - 256] = original
        cells[slot + 256] = original
        with self.assertRaisesRegex(ValueError, "Blocked lane clearance"):
            verify_examples(capture)


class GateTest(unittest.TestCase):
    def test_two_distinct_jobs_must_match_before_publication(self):
        first = {"job": "first", "design": "a"}
        second = {"job": "second", "design": "a"}
        data = {"detail": b"d", "formation": b"f", "solved": b"s", "ground": b"g"}
        for key in data:
            changed = {**data, key: b"changed"}
            with (self.subTest(key=key),
                  patch("gate_roads.solve_once", side_effect=[(first, data, [], {}), (second, changed, [], {})]),
                  patch("ae.publish", create=True) as publish):
                with self.assertRaisesRegex(ValueError, "Changed staged bytes"):
                    solve_roads(Mock(), Mock(), ("hill",))
                publish.assert_not_called()
        with (patch("gate_roads.solve_once", return_value=(first, data, [], {})),
              patch("ae.publish", create=True) as publish):
            with self.assertRaisesRegex(ValueError, "fresh jobs"):
                solve_roads(Mock(), Mock(), ("hill",))
            publish.assert_not_called()

    def test_only_expected_no_op_findings_are_allowed(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder)
            session = Session(site, None, CASES["roads"], {"registry": "registry"}, Mock())
            session.site = site
            (site / "manifest.json").write_text('{"blocking":false}')
            warning = {"name": "roads.lane", "code": "AE5007", "cause": "nothing_written"}
            event = {"path": ".", "findings": [warning]}
            session.finished = Mock(return_value=event)
            session.plan(Mock(), ("lane",))
            for findings in ([], [warning, warning], [{**warning, "name": "roads.hill"}],
                             [{**warning, "cause": "sets_no_cells"}], [{**warning, "code": "AE4091"}]):
                with self.subTest(findings=findings), self.assertRaisesRegex(ValueError, "findings"):
                    event["findings"] = findings
                    session.plan(Mock(), ("lane",))

    def test_only_roads_replace_marker_designs_and_bounds(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            fixture = root / "build/fixture"
            for directory in ("components", "plans", "registry", "snapshots"):
                (fixture / ".ae-world" / directory).mkdir(parents=True)
            (fixture / ".ae-world/ownership").mkdir()
            (fixture / ".ae-world/ownership/lock").touch()
            jar = fixture / ".ae-world/components/fixture.jar"
            jar.write_bytes(b"test")
            digest = sha(jar)
            jar.rename(jar.with_name(digest + ".jar"))
            (fixture / "world.lock").write_text(json.dumps({"components": {"fixture": "sha256:" + digest}}))
            (fixture / "roads").mkdir()
            for name in ("roads/first.ae", "roads/second.ae", "roads/assembly.ae", ".roadways-fixture"):
                (fixture / name).write_text("marker")
            for name, case in CASES.items():
                private = root / name
                with patch("gate_engine.ROOT", root), patch("gate_engine.PRIVATE", private):
                    prepare_site(case)
                site = private / "site"
                self.assertEqual(name == "markers", (site / "roads/first.ae").exists())
                self.assertEqual(name == "markers", (site / "roads/second.ae").exists())
                expected = case.site.read_text() if case.site else "marker"
                self.assertEqual(expected, (site / "roads/assembly.ae").read_text())
