"""Exercise the final road check without a server or material-specific assumptions."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from ae import fingerprint
from gate_diff import AIR, Capture, HEIGHT, MIN_Y
from gate_edges import check_edges, check_plans
from proof.terrain import registry


def state(block):
    return {"block": "minecraft:" + block, "properties": {}}


def road(at, name="lane", role="surface", kind="write"):
    return {"at": at, "owner": {"element": "roads." + name, "role": "roadways:" + role},
            "kind": kind, "from": state("bricks"), "to": state("bricks")}


class EdgeTest(unittest.TestCase):
    def setUp(self):
        self.blocks = registry()["blocks"]
        self.capture = Capture("after", 0, {(0, 0): [AIR] * (HEIGHT * 256)})
        self.cells = [road((6, 65, 6))]
        self.put((6, 65, 6), "bricks")
        for x, z in ((5, 6), (6, 5), (6, 7)):
            self.put((x, 66, z), "stone_brick_wall")
        self.put((7, 62, 6), "stone")

    def put(self, at, block):
        x, y, z = at
        index = (y - MIN_Y) * 256 + z * 16 + x
        self.capture.chunks[0, 0][index] = state(block) if isinstance(block, str) else block

    def check(self, record, site=None):
        check_edges(self.capture, self.cells, record, self.blocks, site)

    def test_removing_one_wall_exposes_a_three_block_drop(self):
        self.put((7, 66, 6), "stone_brick_wall")
        record = {}
        self.check(record)
        self.assertEqual(record["edges"], {"paving": {"lane": 1}, "open": []})

        self.put((7, 66, 6), "air")
        with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
            self.check(record)
        self.assertEqual(record["edges"]["open"], [
            {"road": "lane", "at": (6, 65, 6), "direction": (1, 0), "drop": (7, 65, 6)}])

    def test_ground_within_two_blocks_closes_the_drop(self):
        self.put((7, 63, 6), "dirt")
        self.put((8, 62, 6), "dirt")
        self.check({})

    def test_vegetation_neither_supports_a_landing_nor_blocks_a_drop(self):
        self.blocks["minecraft:grass"] = {"traits": {"replaceable": True, "support": [
            {"direction": "down", "when": {}}]}}
        self.put((7, 62, 6), "dirt")
        self.put((7, 63, 6), "grass")
        self.put((6, 66, 6), "grass")
        with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
            self.check({})

    def test_slab_top_measures_both_sides_of_the_drop_threshold(self):
        slab = {"block": "minecraft:polished_andesite_slab",
                "properties": {"type": "bottom", "waterlogged": "false"}}
        self.put((6, 66, 6), slab)
        step = road((6, 66, 6))
        step["to"] = slab
        self.cells.append(step)
        for x, z in ((5, 6), (6, 5), (6, 7)):
            self.put((x, 67, z), "stone_brick_wall")
        self.put((7, 63, 6), "dirt")
        self.check({})
        self.put((7, 63, 6), slab)
        with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
            self.check({})

    def test_rising_half_step_exposes_drop_beyond_shoulder(self):
        self.put((7, 65, 6), "stone")
        self.put((7, 66, 6), {"block": "minecraft:stone_brick_slab", "properties": {"type": "bottom"}})
        self.put((8, 63, 6), "dirt")
        self.check({})
        self.put((8, 63, 6), "air")
        self.put((8, 62, 6), "dirt")
        record = {}
        with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
            self.check(record)
        self.assertEqual(record["edges"]["open"][0]["drop"], (8, 65, 6))

    def test_falling_half_step_measures_drop_from_lower_shoulder(self):
        slab = {"block": "minecraft:stone_brick_slab", "properties": {"type": "bottom"}}
        self.put((7, 65, 6), slab)
        self.put((8, 62, 6), "dirt")
        self.check({})
        self.put((8, 62, 6), slab)
        record = {}
        with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
            self.check(record)
        self.assertEqual(record["edges"]["open"][0]["drop"], (8, 65, 6))

    def test_missing_first_plan_cannot_hide_its_road(self):
        with tempfile.TemporaryDirectory() as root:
            first, second = Path(root) / "first", Path(root) / "second"
            self.put((7, 66, 6), "stone_brick_wall")
            self.put((11, 65, 11), "bricks")
            for x, z in ((10, 11), (12, 11), (11, 10), (11, 12)):
                self.put((x, 66, z), "stone_brick_wall")
            for plan, cell in ((first, self.cells[0]), (second, road((11, 65, 11), "other"))):
                (plan / "cells").mkdir(parents=True)
                files = {}
                for name, value in (("registry.json", registry()), ("cells/c.0.0.json", [cell])):
                    data = json.dumps(value).encode()
                    (plan / name).write_bytes(data)
                    files[name] = fingerprint(data)
                (plan / "manifest.json").write_text(json.dumps({"files": files}))

            with patch("gate_edges.solved_payload", return_value=b"AEUI"):
                record = {}
                check_plans(self.capture, [first, second], record, Path(root))
                self.assertEqual(record["edges"]["paving"], {"lane": 1, "other": 1})
                self.put((7, 66, 6), "air")
                with self.assertRaisesRegex(ValueError, "Open road edges: 1"):
                    check_plans(self.capture, [first, second], {}, Path(root))
                page = first / "cells/c.0.0.json"
                page.write_text("[]")
                with self.assertRaisesRegex(ValueError, "Changed plan file"):
                    check_plans(self.capture, [first, second], {}, Path(root))
                page.unlink()
                with self.assertRaisesRegex(ValueError, "Incomplete cell pages"):
                    check_plans(self.capture, [first, second], {}, Path(root))
                with self.assertRaises(FileNotFoundError):
                    check_plans(self.capture, [first.with_name("missing"), second], {}, Path(root))

    def test_neighbor_paving_one_block_lower_closes_the_drop(self):
        self.put((7, 64, 6), "bricks")
        self.cells.append(road((7, 64, 6), "neighbor", "edge", "confirm"))
        for x, z in ((7, 5), (7, 7), (8, 6)):
            self.put((x, 65, z), "stone_brick_wall")
        record = {}
        self.check(record)
        self.assertEqual(record["edges"]["paving"], {"lane": 1, "neighbor": 1})

    def test_water_and_air_count_as_open_beyond_a_solid_shoulder(self):
        self.put((7, 65, 6), "stone")
        self.put((8, 65, 6), "water")
        self.put((8, 64, 6), "cave_air")
        self.put((8, 63, 6), "void_air")
        record = {}
        with self.assertRaisesRegex(ValueError, "Open road edges"):
            self.check(record)
        self.assertEqual(record["edges"]["open"][0]["drop"], (8, 65, 6))

    def test_unrelated_blocks_and_old_paving_do_not_count(self):
        self.put((7, 66, 6), "stone_brick_wall")
        self.put((3, 65, 3), "bricks")
        self.cells += [road((3, 65, 3), role="body"), road((12, 65, 12)),
                       road((12, 65, 12), kind="clear")]
        record = {}
        self.check(record)
        self.assertEqual(record["edges"]["paving"], {"lane": 1})

    def test_missing_final_paving_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "No road paving"):
            check_edges(self.capture, [], {}, self.blocks)
        self.put((6, 65, 6), "air")
        with self.assertRaisesRegex(ValueError, "Missing final paving"):
            self.check({})

    def test_missing_neighbor_chunk_is_not_evidence_of_safe_ground(self):
        self.put((15, 65, 6), "bricks")
        with self.assertRaisesRegex(ValueError, "Uncaptured road edge"):
            check_edges(self.capture, [road((15, 65, 6))], {}, self.blocks)

    def test_a_junction_fitting_is_not_walkable_paving(self):
        fitting = (6, 71, 6)
        self.put(fitting, "bricks")
        self.put((7, 66, 6), "stone_brick_wall")
        self.cells.append(road(fitting, "meeting", "edge"))
        record = {}
        with patch("gate_edges.solved_payload", side_effect=[b"AEUI", b"AERJ", b"AEFM"]), \
                patch("junctions.read_junction") as read:
            read.return_value.fittings = {fitting: object()}
            self.check(record, site="site")
        self.assertEqual(record["edges"]["paving"], {"lane": 1})
