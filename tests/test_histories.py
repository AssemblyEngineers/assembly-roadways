"""Check the history generator and the offline comparison without launching the Engine."""

from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from gate_diff import Capture
from histories import MARKER, Road, Site, check_design, check_diff, compare, compare_fresh, exercise, history, rotate, surface
from proof import terrain


class Histories(unittest.TestCase):
    def test_each_seed_is_independent_and_edits_are_single_changes(self):
        samples = [history(seed) for seed in range(300)]
        self.assertEqual(len({tuple(steps) for steps in samples}), 300)
        self.assertEqual(samples, [history(seed) for seed in reversed(range(300))][::-1])
        changes = set()
        for steps in samples:
            current = {}
            for road in steps:
                if road.name in current:
                    old = current[road.name]
                    fields = [name for name in ("width", "kit", "kind")
                              if getattr(road, name) != getattr(old, name)]
                    if road.start != old.start:
                        fields.append("height" if road.start[1] != old.start[1] else "move")
                    self.assertEqual(len(fields), 1, steps)
                    changes.update(fields)
                current[road.name] = road
            if len(current) == 2:
                changes.add("handover")
        self.assertEqual(changes, {"handover", "move", "width", "height", "kit", "kind"})

    def test_all_layers_including_margin_and_block_properties(self):
        ground = terrain.capture("level", (16, 16))
        before = Capture.read("first", ground, ground["box"])
        chunk = ground["chunks"][0]
        chunk["palette"].reverse()
        for index in range(0, len(chunk["runs"]), 2):
            chunk["runs"][index] = len(chunk["palette"]) - 1 - chunk["runs"][index]
        ground["tick"] = 19
        after = Capture.read("later", ground, ground["box"])
        compare(before, after)

        at = (-16, 64, -16)
        snowy = {"block": "minecraft:grass_block", "properties": {"snowy": "true"}}
        after.chunks[-1, -1][128 * 256] = snowy
        check_diff(before, after, {at: snowy})
        with self.assertRaisesRegex(AssertionError, r"At \(-16, 64, -16\)"):
            check_diff(before, after, {})
        with self.assertRaisesRegex(AssertionError, r"At \(-16, 64, -16\)"):
            check_diff(before, before, {at: snowy})
        self.assertEqual(before.at(at)["properties"], {"snowy": "false"})
        del after.chunks[-1, -1]
        with self.assertRaisesRegex(AssertionError, "extent"):
            compare(before, after)

    def test_edit_requires_the_named_road_to_be_stale(self):
        road, moved = history(1)[:2]
        with tempfile.TemporaryDirectory() as tmp, patch("histories.run") as run:
            site = Site.__new__(Site)
            site.site = Path(tmp)
            (site.site / "roads").mkdir()
            site.ae = Path("ae")
            site.registry = "registry"
            site.active = {}
            site.world = Capture("snapshot", 0, {})
            finding = {"code": "AE3005", "cause": "absent", "name": "roads." + road.name}
            run.return_value = [{"reason": "needs_solve", "findings": [finding]}]
            site.edit(road)
            with self.assertRaises(AssertionError):
                site.edit(moved)
            finding["cause"] = "stale"
            site.edit(moved)
            finding["name"] = "roads.other"
            with self.assertRaises(AssertionError):
                site.edit(road)

    def test_faulty_plan_and_replay_agree_but_write_outside_both_designs(self):
        ground = terrain.capture("level", (16, 16))
        original = Capture.read("original", ground, ground["box"])
        later = Capture.read("later", ground, ground["box"])
        road = Road("lane", (3, 65, 8), (11, 65, 8), 5)
        state = {"block": "minecraft:bricks", "properties": {}}
        deck = surface([road])
        writes = {}
        for (x, y, z), allowed in deck.items():
            paint = {"block": next(iter(allowed)), "properties": {}}
            writes[x, y, z] = paint
            later.chunks[0, 0][129 * 256 + z * 16 + x] = paint
        check_design(original, later, writes, {}, deck)
        writes[12, 65, 8] = state
        later.chunks[0, 0][129 * 256 + 8 * 16 + 12] = state
        check_diff(original, later, writes)
        with self.assertRaisesRegex(AssertionError, "outside both footprints"):
            check_design(original, later, writes, {}, deck)

    def test_missed_restoration_and_wrong_material_fail_before_the_next_edit(self):
        ground = terrain.capture("level", (16, 16))
        original = Capture.read("original", ground, ground["box"])
        later = Capture.read("later", ground, ground["box"])
        road = Road("lane", (3, 64, 8), (11, 64, 8), 5)
        prior = surface([road])
        at = (3, 64, 6)
        state = {"block": "minecraft:gray_concrete", "properties": {}}
        later.chunks[0, 0][128 * 256 + 6 * 16 + 3] = state
        check_diff(later, later, {})
        with self.assertRaisesRegex(AssertionError, "Unrestored cell"):
            check_design(original, later, {}, prior, {})
        check_diff(original, later, {at: state})
        with self.assertRaisesRegex(AssertionError, "Wrong deck"):
            check_design(original, later, {at: state}, {}, {at: prior[at]})

    def test_covered_grass_is_dirt_only_until_the_raised_deck_leaves(self):
        data = terrain.capture("level", (16, 16))
        original = Capture.read("original", data, data["box"])
        later = Capture.read("later", data, data["box"])
        soil, deck = (8, 64, 8), (8, 65, 8)
        prior = {soil: {"minecraft:gray_concrete"}}
        current = {deck: prior[soil]}
        dirt = {"block": "minecraft:dirt", "properties": {}}
        paint = {"block": "minecraft:gray_concrete", "properties": {}}
        cells = later.chunks[0, 0]
        offset = 128 * 256 + 8 * 16 + 8
        cells[offset] = dirt
        cells[offset + 256] = paint
        held = check_design(original, later, {soil: dirt, deck: paint}, prior, current)
        self.assertEqual(held, {soil})
        fresh = Capture.read("fresh", data, data["box"])
        fresh.chunks[0, 0][offset + 256] = paint
        compare_fresh(original, fresh, later, held)
        with self.assertRaisesRegex(AssertionError, "At "):
            compare_fresh(original, fresh, later, set())
        fresh.chunks[0, 0][offset + 256] = original.at(deck)
        with self.assertRaisesRegex(AssertionError, "Invalid covered original"):
            compare_fresh(original, fresh, later, held)
        self.assertEqual(check_design(original, later, {}, current, current, held), held)
        cells[offset + 256] = original.at(deck)
        with self.assertRaisesRegex(AssertionError, "Unrestored cell"):
            check_design(original, later, {}, current, {}, held)
        cells[offset] = original.at(soil)
        self.assertFalse(check_design(original, later, {soil: cells[offset]}, current, {}, held))
        with self.assertRaisesRegex(AssertionError, "outside both footprints"):
            check_design(original, later, {soil: dirt}, {}, current)

    def test_street_keeps_both_sidewalk_layers_except_at_the_lane_mouth(self):
        street = Road("west", (27, 65, 18), (4, 65, 18), 13, "std_street")
        lane = Road("lane", (12, 65, 3), (12, 65, 18), 7)
        deck = surface([street, lane])
        self.assertEqual(deck[4, 66, 12], {"minecraft:smooth_stone_slab"})
        self.assertEqual(deck[27, 65, 24], {"minecraft:smooth_stone"})
        self.assertEqual(deck[9, 65, 12], {"minecraft:light_gray_concrete"})
        self.assertNotIn((9, 66, 12), deck)
        self.assertNotIn((12, 66, 13), deck)
        self.assertEqual(deck[12, 65, 18], {"minecraft:gray_concrete"})
        self.assertEqual(deck[9, 65, 18], {"minecraft:white_concrete"})
        self.assertEqual(deck[9, 65, 14], {"minecraft:polished_andesite"})

    def test_street_stripes_follow_the_written_start_across_a_mouth(self):
        street = Road("west", (27, 65, 18), (4, 65, 18), 13, "std_street")
        lane = Road("lane", (12, 65, 3), (12, 65, 18), 7)
        deck = surface([street, lane])
        white = "minecraft:white_concrete"
        self.assertEqual({x for x in range(4, 28) if white in deck[x, 65, 18]},
                         {27, 26, 25, 21, 20, 19, 15, 9, 8, 7})
        self.assertEqual(deck[27, 65, 17], {"minecraft:gray_concrete"})
        self.assertEqual(deck[12, 65, 18], {"minecraft:gray_concrete"})
        for turns in range(4):
            rotated = surface(rotate([street, lane], 32, turns))
            self.assertEqual(sum(white in blocks for blocks in rotated.values()), 10)

        def misplaced(at):
            return {"block": "minecraft:gray_concrete" if at == (27, 65, 18) else next(iter(deck[at])),
                    "properties": {}}

        with patch("histories.Capture.at", side_effect=misplaced):
            after = Capture("built", 1, {})
            with self.assertRaisesRegex(AssertionError, "Wrong deck at"):
                check_design(None, after, {}, {}, deck)

    def test_fixture_refuses_saved_data_but_allows_empty_directories(self):
        with tempfile.TemporaryDirectory() as tmp:
            fixture = Path(tmp) / "fixture"
            fixture.mkdir()
            (fixture / MARKER).touch()
            (fixture / "roads").mkdir()
            for name in ("first.ae", "second.ae"):
                (fixture / "roads" / name).touch()
            folders = [fixture / "roads/data/solved", fixture / "roads/data/stores/roadways",
                       fixture / ".ae-world/ownership", fixture / ".ae-world/bindings"]
            for folder in folders:
                folder.mkdir(parents=True)
            lock = fixture / ".ae-world/ownership/lock"
            lock.touch()
            Site(Path("runtime"), fixture, Path(tmp) / "clean", 16)
            lock.write_bytes(b"unexpected")
            with self.assertRaisesRegex(ValueError, "fresh fixtureSite"):
                Site(Path("runtime"), fixture, Path(tmp) / "used", 16)
            lock.unlink()
            for folder in folders:
                saved = folder / "saved"
                saved.touch()
                with self.assertRaisesRegex(ValueError, "fresh fixtureSite"):
                    Site(Path("runtime"), fixture, Path(tmp) / "used", 16)
                saved.unlink()

    def test_failure_reports_seed_and_designs_through_the_failed_edit(self):
        with patch("histories.Site") as site:
            site.return_value.build.side_effect = [None, ValueError("Failed solve")]
            with self.assertRaises(AssertionError) as error:
                exercise(None, None, 21)
        steps = history(21)
        self.assertEqual(str(error.exception).splitlines(),
                         ["Seed 21", steps[0].design().strip(), steps[1].design().strip()])
        self.assertEqual(str(error.exception.__cause__), "Failed solve")
