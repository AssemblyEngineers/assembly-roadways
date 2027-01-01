"""Exercise one carried street on a private copy of the offline fixture."""

import json
from pathlib import Path
import shutil
import sys
import tempfile
import unittest

from ae import local, run, solve_stale
from capture import planned_cells
from fixture import build_snapshot
from fixture_java import fixture_runtime
from gate_diff import AIR, Capture, expected_writes
from gate_engine import accept_review
from gate_index import live_index
from gate_stop import outputs
from histories import check_diff
from proof import terrain
from runtime import ROOT
from junctions import Junctions


def surface(x, z, low):
    """A river under the span and a low bank well beyond the junction."""
    if 36 <= x <= 67:
        return 54, 62
    if 125 <= x <= 133 and 38 <= z <= 42:
        return (63 if low else 65), None
    return 64, None


def repaint_targets(before):
    """The marked junction owns x 87 through 113. The stripe keeps its phase through it."""
    targets = {}
    for x in range(12, 148):
        if 87 <= x <= 113:
            continue
        for z in range(37, 44):
            at = (x, 65, z)
            stripe = z == 40 and (x - 12) % 6 < 3
            old = "white_concrete" if stripe else "gray_concrete"
            new = "yellow_concrete" if stripe else "red_concrete"
            expected = {"block": "minecraft:" + old, "properties": {}}
            if before.at(at) != expected:
                raise AssertionError(f"Wrong baseline paint at {at}: {before.at(at)}")
            targets[at] = {"block": "minecraft:" + new, "properties": {}}
    return targets


class CarriedStreet(Junctions):
    names = ["cross", "main", "grade", "lights", "meeting", "span"]

    def design(self, low):
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [159, 120, 95] } }\n')
        ground = self.capture()
        ground["box"] = {"cx": -1, "cz": -1, "count_x": 12, "count_z": 8}
        ground["chunks"] = [terrain.chunk(x, z, lambda a, b: surface(a, b, low)) for z in range(-1, 7) for x in range(-1, 11)]
        self.save(ground)
        self.bents_kit()
        self.road([[12, 65, 40], [147, 65, 40]], 15, "std_bridge_street", name="main")
        self.road([[100, 65, 12], [100, 65, 75]], 13, "std_street", name="cross")
        (self.site / "roads" / "settings.ae").write_text("settings urban_infrastructure { clear_over_water = 0 }\n")
        (self.site / "roads" / "span.ae").write_text(
            'bridge span { carries = main type = std_bents from = 24 to = 55 '
            'in_water = yes kit = "kits/bents.aekit" }\n')
        (self.site / "roads" / "lights.ae").write_text(
            "fixtures lights { carries = main side = both offset = 5 part = lamp_single faces = road every = 35 }\n")
        (self.site / "roads" / "meeting.ae").write_text(
            "junction meeting { roads = [main, cross] at = [100, 65, 40] type = std_crossing }\n")
        (self.site / "roads" / "grade.ae").write_text(
            "earthwork grade { areas = [{ box = { min = [112,48,23] max = [154,84,56] } }] "
            "cut_slope = 1 fill_slope = 1 replant = none fits = [main] }\n")

    def stale_plan(self, *stale, dependencies=()):
        """Require each edit to block planning before the stale solve."""
        before = outputs(self.site)
        event = run(self.ae, self.site, "plan", *self.inputs, expect=1)[-1]
        self.assertEqual(event["event"], "refused")
        self.assertEqual(event["reason"], "needs_solve")
        self.assertNotIn("path", event)
        self.assertNotIn("plan_id", event)
        findings = {(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]}
        for name in stale:
            self.assertIn((name, "AE3005", "stale"), findings, event)
        for name in dependencies:
            self.assertIn((name, "AE3003", "dependency"), findings, event)
        allowed = {("AE3005", "stale"), ("AE3003", "dependency"),
                   ("AE5007", "nothing_written"), ("AE5007", "sets_no_cells")}
        for name, code, cause in findings:
            self.assertIn(name, self.names)
            self.assertIn((code, cause), allowed, event)
        self.assertEqual(outputs(self.site), before)

    def solve_plan(self, names, idle=(), empty=()):
        offers = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(list(offers), names)
        accept_review(self.site, offers)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        findings = sorted((local(f["name"]), f["code"], f["cause"]) for f in event["findings"])
        expected = [(name, "AE5007", "nothing_written") for name in idle]
        expected.extend((name, "AE5007", "sets_no_cells") for name in empty)
        self.assertEqual(findings, sorted(expected), event)
        path = self.site / event["path"]
        self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"])
        return path

    def settle(self, empty, names=None):
        idle = set(self.names) - set(empty)
        plan = self.solve_plan(names or self.names, idle, empty)
        self.assertFalse([c for c in planned_cells(plan) if c["kind"] != "confirm"])
        print("Settled", plan.name, flush=True)

    def replay(self, plan, count, indexed, original=None, lamp_targets=None):
        """Check each guard and every captured block, including the margins."""
        before = self.world()
        writes = expected_writes(before, plan)
        self.assertEqual(len(writes), count)
        if lamp_targets is not None:
            self.assertEqual(writes, lamp_targets)
        if original is None:
            self.writers.update(local(c["owner"]["element"]) for c in planned_cells(plan) if c["kind"] == "write")
        if original is not None:
            self.assertEqual({at: original.at(at) for at in writes}, writes)
            self.assertEqual(sum(state["block"] != "minecraft:air" for state in writes.values()), indexed)
        self.snapshot, receipt = build_snapshot(self.runtime, self.site, self.snapshot, plan)
        check = run(self.ae, self.site, "check", receipt, "--snapshot", self.snapshot)[-1]
        self.assertEqual(check["verdict"], "landed")
        index = run(self.ae, self.site, "index", "diff", "--snapshot", self.snapshot)[-1]
        print("Applied", plan.name, receipt, self.snapshot, len(writes), index, flush=True)
        self.assertEqual(index["verdict"], "agrees")
        self.assertEqual(index["read"], indexed)
        if original is not None:
            verified = run(self.ae, self.site, "index", "verify")[-1]
            self.assertEqual(verified["receipt"], receipt)
            restored = {tuple(cell["at"]): local(cell["owner"]["element"])
                        for cell in planned_cells(plan) if cell["kind"] == "write"}
            owners = live_index(self.site, verified, self.writers, max_chunk_x=9)
            self.assertEqual(owners, restored)
        for (x, y, z), state in writes.items():
            offset = (y - terrain.MIN_Y) * 256 + z % 16 * 16 + x % 16
            before.chunks[x // 16, z // 16][offset] = state
        self.check_world(before)

    def world(self):
        data = self.capture()
        return Capture.read(self.snapshot, data, data["box"])

    def check_world(self, expected):
        actual = self.world()
        self.assertEqual(actual.chunks.keys(), expected.chunks.keys())
        for chunk, cells in expected.chunks.items():
            if cells != actual.chunks[chunk]:
                for offset, (wanted, found) in enumerate(zip(cells, actual.chunks[chunk], strict=True)):
                    self.assertEqual(found, wanted, (chunk, offset))

    def check_initial(self, plan, low):
        """Pin the bridge, the two rows of lamps and the junction to their actual writers."""
        cells = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        lamps = {(x, 71, z) for x in (12, 47, 82, 117) for z in (36, 44)}
        self.assertEqual({at for at, cell in cells.items()
                          if cell.get("to", {}).get("block") == "minecraft:lantern"}, lamps)
        for at in lamps:
            self.assertEqual(local(cells[at]["owner"]["element"]), "lights")
        for at, name, block in (
                ((36, 64, 33), "span", "stone_bricks"),
                ((47, 67, 33), "main", "stone_brick_wall"),
                ((87, 65, 37), "meeting", "white_concrete"),
                ((100, 65, 40), "meeting", "gray_concrete"),
                ((125, 65, 40), "main", "gray_concrete")):
            self.assertEqual(local(cells[at]["owner"]["element"]), name)
            self.assertEqual(cells[at]["to"]["block"], "minecraft:" + block)
        if low:
            fill = {(x, y, z): "minecraft:" + block
                    for x in range(125, 134) for z in range(38, 43)
                    for y, block in ((61, "stone"), (64, "dirt"))}
            actual = {at: cell["to"]["block"] for at, cell in cells.items()
                      if cell["kind"] == "write" and local(cell["owner"]["element"]) == "grade"}
            self.assertEqual(actual, fill)
            return
        self.assertEqual(cells[125, 65, 40]["from"],
                         {"block": "minecraft:grass_block", "properties": {"snowy": "false"}})

    def check_railings(self):
        """The two walls beside the posts already have no connection to either post."""
        built = self.world()
        for x in range(36, 68):
            for z in (34, 35, 45, 46):
                self.assertEqual(built.at((x, 66, z))["block"], "minecraft:smooth_stone_slab")
                if x != 47 or z not in (35, 45):
                    self.assertEqual(built.at((x, 67, z)), AIR)
        for z in (33, 47):
            self.assertEqual(built.at((47, 67, z)), {
                "block": "minecraft:stone_brick_wall",
                "properties": {"east": "low", "west": "low", "north": "none", "south": "none",
                               "up": "false", "waterlogged": "false"}})

    def lamp_targets(self, plan, original):
        """Restore only the lamp footprint, leaving both adjacent railings intact."""
        targets = {tuple(cell["at"]): original.at(tuple(cell["at"]))
                   for cell in planned_cells(plan)
                   if cell["kind"] == "write" and local(cell["owner"]["element"]) == "lights"}
        self.assertEqual(len(targets), 48)
        return targets

    def stop(self, name, element, member, at, reason, *, fixture=False):
        """Require the exact refusal and an unchanged published site."""
        before = outputs(self.site)
        event = run(self.ae, self.site, "solve", "--stale", *self.inputs, expect=1)[-1]
        self.assertEqual(event["event"], "refused")
        self.assertEqual([(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]],
                         [(name, "AE8026", "stopped")])
        result = event["result"]
        self.assertEqual(result["outcome"], "stopped")
        self.assertIsNone(result["edit"])
        self.assertIsNone(result["refused"])
        self.assertEqual(result["files"], [])
        if fixture:
            summary = result["report"]["summary"]
            self.assertTrue(summary.startswith(reason), summary)
            self.assertTrue(summary.endswith(
                "If lights is a fixtures element, try a keep box over the fixtures. "
                "Solve and build, then remove the box and move the road in the same edit."), summary)
            reason = summary
        self.assertEqual(result["report"]["summary"], reason)
        self.assertEqual(result["report"]["stops"], [
            {"box": {"min": at, "max": at}, "subject": {"element": "roads." + element, "member": member},
             "reason": reason}])
        self.assertEqual(outputs(self.site), before)
        print("Stopped", at, reason, flush=True)

    def check_restored(self):
        """The saved solution should still match when the edited declaration is restored."""
        self.assertFalse(solve_stale(self.ae, self.site, self.inputs))
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished")
        path = self.site / event["path"]
        self.assertFalse(json.loads((path / "manifest.json").read_bytes())["blocking"])
        self.assertFalse([cell for cell in planned_cells(path) if cell["kind"] != "confirm"])

    def withdraw(self, *names):
        for name in names:
            path = self.site / "roads" / (name + ".ae")
            path.write_text(path.read_text().replace("{", "{ remove = yes", 1))

    def test_edit_carried_street(self):
        """Isolate the five edits on copies of the same settled, lit crossing."""
        original, _ = self.build_baseline(low=False)
        self.check_posts(original)
        baseline = self.site
        built = self.snapshot
        with tempfile.TemporaryDirectory(prefix="roadways-carried-") as folder:
            for name, z, y, width, kind in (
                    ("side", 44, 65, 15, "std_bridge_street"),
                    ("raise", 40, 66, 15, "std_bridge_street"),
                    ("width", 40, 65, 17, "std_bridge_street"),
                    ("type", 40, 65, 13, "std_avenue"),
                    ("kit", 40, 65, 15, "std_bridge_street")):
                with self.subTest(name=name):
                    self.site = Path(folder).resolve() / name
                    self.snapshot = built
                    shutil.copytree(baseline, self.site)
                    extra = ""
                    if name == "kit":
                        plain = (ROOT / "library/data/kits/plain.aekit").read_text()
                        blue = plain.replace("kit plain", "kit blue")
                        blue = blue.replace("minecraft:gray_concrete", "minecraft:red_concrete")
                        blue = blue.replace("white_concrete", "yellow_concrete")
                        (self.site / "roads" / "data/kits/blue.aekit").write_text(blue)
                        extra = 'kit = "kits/blue.aekit"'
                    self.road([[12, y, z], [147, y, z]], width, kind, name="main", extra=extra)
                    self.stale_plan("main")
                    self.check_edit(name)

    def check_posts(self, original):
        """Both stops must meet a post written and still held by the lamps."""
        verified = run(self.ae, self.site, "index", "verify")[-1]
        owners = live_index(self.site, verified, self.writers, max_chunk_x=9)
        built = self.world()
        for z in (35, 45):
            at = (12, 67, z)
            cell = self.initial_cells[at]
            self.assertEqual(cell["kind"], "write")
            self.assertEqual(local(cell["owner"]["element"]), "lights")
            self.assertEqual(owners[at], "lights")
            self.assertEqual(original.at(at), AIR)
            self.assertEqual(cell["from"], original.at(at))
            self.assertEqual(cell["to"]["block"], "minecraft:dark_oak_fence")
            self.assertEqual(built.at(at), cell["to"])

    def check_edit(self, name):
        before = self.world()
        if name == "width":
            at = (12, 67, 35)
            self.assertEqual(before.at(at)["block"], "minecraft:dark_oak_fence")
            self.stop("main", "main", "line", list(at),
                      f"The road would leave lights unsupported at {at}. "
                      "Move lights off this support and build before shortening the road.", fixture=True)
        elif name == "side":
            at = (12, 67, 45)
            self.assertEqual(before.at(at)["block"], "minecraft:dark_oak_fence")
            self.stop("main", "main", "line", list(at),
                      f"Road main needs clear space at {at}. Move lights or the road. "
                      "The indexed builder lights carries main. Check its declaration.", fixture=True)
        elif name == "raise":
            self.stop("cross", "meeting", "at", [100, 65, 40],
                      "No meeting of roads cross, main at height 65 for junction meeting.")
        elif name == "type":
            self.stop("cross", "main", "width", [12, 65, 40],
                      "Road main has width 13. The fixed strips take 14 blocks and the remaining "
                      "strip needs at least 1. Set width to an odd number of at least 15 or choose "
                      "a different type.")
        else:
            self.repaint(before)
            return
        self.check_world(before)

    def repaint(self, before):
        """Only the original street's drive and dash cells may change color."""
        expected = repaint_targets(before)
        for at in expected:
            cell = self.initial_cells[at]
            self.assertEqual(cell["kind"], "write")
            self.assertEqual(local(cell["owner"]["element"]), "main")
            self.assertEqual(cell["to"], before.at(at))
        self.assertEqual(sum(state["block"] == "minecraft:red_concrete" for state in expected.values()), 706)
        self.assertEqual(sum(state["block"] == "minecraft:yellow_concrete" for state in expected.values()), 57)
        jobs = self.names[1:]
        plan = self.solve_plan(jobs, {"cross", "lights", "meeting", "span"}, ["grade"])
        self.assertFalse(solve_stale(self.ae, self.site, self.inputs))
        self.assertEqual(expected_writes(before, plan), expected)
        self.replay(plan, len(expected), 4421)
        check_diff(before, self.world(), expected)
        self.settle(["grade"], jobs)

    def test_carried_street(self):
        self.exercise(low=False)

    def test_fitted_carried_street(self):
        self.exercise(low=True)

    def build_baseline(self, low):
        self.design(low)
        self.writers = set()
        fill = 90 if low else 0
        empty = [] if low else ["grade"]
        original = self.world()
        plan = self.solve_plan(self.names)
        self.check_initial(plan, low)
        self.initial_cells = {tuple(cell["at"]): cell for cell in planned_cells(plan)}
        lamp_targets = self.lamp_targets(plan, original)
        self.replay(plan, 4421 + fill, 4421 + fill)
        self.check_railings()
        self.settle(empty)
        return original, lamp_targets

    def exercise(self, low):
        original, lamp_targets = self.build_baseline(low)
        fill = 90 if low else 0
        empty = [] if low else ["grade"]
        main = self.site / "roads" / "main.ae"
        line = main.read_bytes()
        self.road([[12, 64, 40], [147, 64, 40]], 15, "std_bridge_street", name="main")
        self.stale_plan("main")
        self.stop("cross", "meeting", "at", [100, 65, 40],
                  "No meeting of roads cross, main at height 65 for junction meeting.")
        main.write_bytes(line)
        # A height mismatch cannot be repaired by moving the junction alone.
        # Restore the road's original height and require the already settled plan.
        self.check_restored()

        meeting = self.site / "roads" / "meeting.ae"
        junction = meeting.read_bytes()
        self.withdraw("meeting")
        self.stale_plan("cross", "main", dependencies=("meeting",))
        self.stop("cross", "cross", "line", [94, 66, 34],
                  "The walk cannot meet main here. Check the paint and headroom.")
        meeting.write_bytes(junction)

        self.withdraw("lights")
        self.stale_plan("lights")
        plan = self.solve_plan(["lights"], set(self.names) - {"lights"} - set(empty), empty)
        self.replay(plan, 48, 4373 + fill, lamp_targets=lamp_targets)
        self.check_railings()
        self.settle([*empty, "lights"], self.names[1:])

        # Keep the fit through the removal of the last roads and their bridge.
        self.withdraw("main", "span", "cross", "meeting")
        self.stale_plan("main", "cross", dependencies=("span", "meeting"))
        plan = self.solve_plan(self.names, empty=[*empty, "lights"])
        # The final index covers the original non-air states written back by the plan.
        self.replay(plan, 4373 + fill, 599, original)
        self.settle(self.names)
        grade = self.site / "roads" / "grade.ae"
        grade.write_text(grade.read_text().replace(" fits = [main]", ""))
        self.stale_plan("grade")
        plan = self.solve_plan(["grade", "main", "lights", "meeting", "span"], empty=self.names)
        self.assertFalse([c for c in planned_cells(plan) if c["kind"] != "confirm"])
        self.check_world(original)
        print("Restored", len(original.chunks) * 256 * terrain.HEIGHT, "cells", flush=True)


if __name__ == "__main__":
    with fixture_runtime(Path(sys.argv[1]).resolve()) as runtime:
        CarriedStreet.runtime = runtime
        CarriedStreet.fixture = Path(sys.argv[2]).resolve()
        cases = unittest.TestSuite([
            CarriedStreet("test_edit_carried_street"),
            CarriedStreet("test_carried_street"),
            CarriedStreet("test_fitted_carried_street"),
        ])
        result = unittest.TextTestRunner().run(cases)
        sys.exit(not result.wasSuccessful())
