"""Check the underside against finished cells rather than support labels."""

import unittest

from bridge_underside import check_underside
from gate_diff import Capture, MIN_Y


class BridgeUndersideTest(unittest.TestCase):
    def setUp(self):
        self.deck = [(x, 65, z) for x in range(3) for z in range(2)]
        self.snapshot = Capture("built", 1, {(0, 0): [None] * (256 * (66 - MIN_Y))})
        for x, y, z in self.deck:
            self.put((x, y, z), "minecraft:gray_concrete")
            self.put((x, y - 1, z), "minecraft:stone_bricks" if x == 1 else "minecraft:smooth_stone")

    def put(self, at, block):
        x, y, z = at
        self.snapshot.chunks[0, 0][(y - MIN_Y) * 256 + z * 16 + x] = {"block": block, "properties": {}}

    def check(self):
        return check_underside(self.snapshot, self.deck,
                               cover={"minecraft:smooth_stone", "minecraft:stone_bricks"},
                               surface={"minecraft:gray_concrete"})

    def test_checks_every_column_including_supports(self):
        self.assertEqual(self.check(), 6)

    def test_rejects_a_gap_or_paving_at_the_edge_between_supports(self):
        for block in ("minecraft:air", "minecraft:water", "minecraft:gray_concrete"):
            with self.subTest(block=block):
                self.put((2, 64, 1), block)
                with self.assertRaisesRegex(AssertionError, r"Exposed road at \(2, 65, 1\)"):
                    self.check()

    def test_rejects_an_empty_or_repeated_footprint(self):
        self.deck.append(self.deck[0])
        with self.assertRaisesRegex(AssertionError, "Repeated deck column"):
            self.check()
        self.deck.clear()
        with self.assertRaisesRegex(AssertionError, "No bridge columns"):
            self.check()

    def test_rejects_missing_or_ambiguous_paving(self):
        self.put((1, 65, 0), "minecraft:air")
        with self.assertRaisesRegex(AssertionError, "Missing road surface"):
            self.check()
        with self.assertRaisesRegex(AssertionError, "distinct"):
            check_underside(self.snapshot, self.deck, cover={"minecraft:gray_concrete"},
                            surface={"minecraft:gray_concrete"})
