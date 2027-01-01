"""Reject missing or displaced street stripes even when the repaint count is right."""

import unittest
from unittest.mock import Mock

from carried_street import repaint_targets


class CarriedPaintTest(unittest.TestCase):
    def test_repaint_requires_the_original_stripe_phase(self):
        gray = {"block": "minecraft:gray_concrete", "properties": {}}
        white = {"block": "minecraft:white_concrete", "properties": {}}
        stripes = {(x, 65, 40) for start in range(12, 148, 6) for x in range(start, start + 3)
                   if x < 148 and not 86 <= x <= 114}
        before = Mock()
        before.at.side_effect = lambda at: white if at in stripes else gray
        targets = repaint_targets(before)
        self.assertEqual({at for at, state in targets.items() if state["block"] == "minecraft:yellow_concrete"},
                         stripes)
        self.assertEqual(len(stripes), 55)
        self.assertEqual(len(targets) - len(stripes), 694)
        self.assertFalse(any(86 <= x <= 114 for x, _, _ in targets))

        stripes.remove((115, 65, 40))
        with self.assertRaisesRegex(AssertionError, r"Wrong baseline paint at \(115, 65, 40\)"):
            repaint_targets(before)
        stripes.add((115, 65, 40))
        stripes.add((117, 65, 40))
        with self.assertRaisesRegex(AssertionError, r"Wrong baseline paint at \(117, 65, 40\)"):
            repaint_targets(before)
