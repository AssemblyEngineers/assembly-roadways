"""Check the geometry and the stored form of the proof terrain."""

import contextlib
import io
import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from proof import real, terrain


def block(snapshot, x, y, z):
    box = snapshot["box"]
    chunk = snapshot["chunks"][(z // 16 - box["cz"]) * box["count_x"] + x // 16 - box["cx"]]
    offset = (y - terrain.MIN_Y) * 256 + z % 16 * 16 + x % 16
    runs = iter(chunk["runs"])
    for index, count in zip(runs, runs):
        if offset < count:
            return chunk["palette"][index]
        offset -= count
    raise ValueError("Missing cell")


class TerrainTest(unittest.TestCase):
    def test_each_case_names_its_ground_and_expected_result(self):
        self.assertEqual({case.ground for case in terrain.CASES.values()},
                         set(terrain.SIZES) | set(real.CUTS))
        for name, case in terrain.CASES.items():
            self.assertTrue(case.meant_for.strip(), name)

    def test_chunks_have_a_margin_and_canonical_runs(self):
        blocks = terrain.registry()["blocks"]
        for name, (width, depth) in terrain.SIZES.items():
            with self.subTest(name=name):
                snapshot = terrain.capture(name)
                self.assertEqual(terrain.bounds(snapshot), ((0, -64, 0), (width - 1, 319, depth - 1)))
                self.assertEqual(snapshot, terrain.capture(name))
                expected = [[cx, cz] for cz in range(-1, depth // 16 + 1)
                            for cx in range(-1, width // 16 + 1)]
                self.assertEqual([c["chunk"] for c in snapshot["chunks"]], expected)
                for chunk in snapshot["chunks"]:
                    runs = chunk["runs"]
                    self.assertEqual(sum(runs[1::2]), 256 * terrain.HEIGHT)
                    self.assertTrue(all(length > 0 for length in runs[1::2]))
                    self.assertEqual(list(dict.fromkeys(runs[::2])), list(range(len(chunk["palette"]))))
                    for content in chunk["palette"]:
                        self.assertIn(content["block"], blocks)

    def test_city_window_preserves_the_origin_and_chunk_margin(self):
        city = terrain.capture("city", (192, 128))
        self.assertEqual(terrain.bounds(city), ((0, -64, 0), (191, 319, 127)))
        self.assertEqual(city["box"], {"cx": -1, "cz": -1, "count_x": 14, "count_z": 10})
        for size in ((0, 128), (192, 127), (496, 128), (192, 400)):
            with self.assertRaises(ValueError):
                terrain.capture("city", size)

    def test_slope_has_fill_cut_and_both_halves_of_each_plant(self):
        slope = terrain.capture("slope")
        self.assertEqual(block(slope, 36, 62, 32)["block"], "minecraft:grass_block")
        self.assertEqual(block(slope, 36, 63, 32)["block"], "minecraft:oak_log")
        self.assertEqual(block(slope, 36, 67, 32)["block"], "minecraft:oak_leaves")
        self.assertEqual(block(slope, 36, 63, 40)["properties"]["half"], "lower")
        self.assertEqual(block(slope, 36, 64, 40)["properties"]["half"], "upper")
        self.assertEqual(block(slope, 96, 67, 40)["block"], "minecraft:grass_block")

    def test_river_and_ridge_leave_a_bank_between_them(self):
        for name in ("river", "city"):
            world = terrain.capture(name)
            self.assertEqual(block(world, 48, 62, 48)["block"], "minecraft:water")
            self.assertEqual(block(world, 96, 64, 48)["block"], "minecraft:grass_block")
            self.assertEqual(block(world, 144, 88, 48)["block"], "minecraft:grass_block")
            self.assertEqual(block(world, 144, 64, 48)["block"], "minecraft:stone")
            self.assertEqual(block(world, 48, 62, 7)["block"], "minecraft:dirt")

    def test_private_cuts_skip_missing_and_refuse_changed_bytes(self):
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, AE_ROADWAYS_TERRAIN=folder):
            messages = io.StringIO()
            with contextlib.redirect_stdout(messages):
                self.assertIsNone(real.capture("ridge"))
            self.assertIn("Skipped ridge", messages.getvalue())
            Path(folder, "ridge.json").write_bytes(b"{}")
            with self.assertRaisesRegex(ValueError, "differs from the recorded cut"):
                real.capture("ridge")
