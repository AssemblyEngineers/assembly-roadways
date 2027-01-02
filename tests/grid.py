"""Survey ordinary roads through the pinned worker and build them on offline captures."""

import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from threading import Timer
import unittest

from ae import ROAD_MEMBERS, check_path, checked_review, run, solve_stale, solved_payload
from capture import save_capture
from fixture import reset_uses, build_snapshot
from fixture_java import engine_environment, separate_processes
from gate_diff import Capture
from gate_engine import accept_offer, accept_review
from gate_roads import LANES
from proof import terrain
from roads import columns


def send(pipe, method, params, request_id=None):
    message = {"jsonrpc": "2.0", "method": method, "params": params}
    if request_id is not None:
        message["id"] = request_id
    data = json.dumps(message).encode()
    pipe.write(f"Content-Length: {len(data)}\r\n\r\n".encode() + data)
    pipe.flush()


def receive(pipe, request_id=None):
    while True:
        header = pipe.readline()
        if not header.startswith(b"Content-Length: "):
            raise AssertionError(f"Unexpected server header {header!r}")
        size = int(header.split(b":")[1])
        if pipe.readline() != b"\r\n":
            raise AssertionError("Expected an empty line before the server message")
        message = json.loads(pipe.read(size))
        if request_id is None and message.get("method") == "ae/status":
            return message["params"]
        if request_id is not None and message.get("id") == request_id:
            if "error" in message:
                raise AssertionError(message["error"])
            return message["result"]


def survey(ae, site, inputs, params):
    """Ask the real authoring worker for a closed-file offer, with no editor buffers."""
    with subprocess.Popen([ae, "serve", *inputs], cwd=site, env=engine_environment(),
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as server:
        deadline = Timer(120, server.kill)
        deadline.start()
        try:
            send(server.stdin, "initialize", {
                "rootUri": site.as_uri() + "/",
                "initializationOptions": {"ae": {"worldFormat": 2, "world": "roadways_fixture",
                                                 "assembly": "roads"}},
                "capabilities": {"experimental": {"ae": {"status": True}}},
            }, 1)
            receive(server.stdout, 1)
            send(server.stdin, "initialized", {})
            receive(server.stdout)
            send(server.stdin, "ae/job/start", params, 2)
            directory = receive(server.stdout, 2)["directory"]
            send(server.stdin, "ae/job/result", {"job": Path(directory).name}, 3)
            result = receive(server.stdout, 3)
            if result["outcome"] == "done":
                checked_review(ae, site, inputs, [result], guard_kind="surveyGuard")
            send(server.stdin, "shutdown", {}, 4)
            receive(server.stdout, 4)
            send(server.stdin, "exit", {})
            if server.wait(timeout=30):
                raise AssertionError("The survey worker did not shut down cleanly")
            return result
        finally:
            deadline.cancel()
            if server.poll() is None:
                server.kill()


class Grid(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory(prefix="roadways-grid-")
        self.addCleanup(folder.cleanup)
        self.site = Path(folder.name).resolve()
        shutil.copytree(self.fixture, self.site, dirs_exist_ok=True)
        reset_uses(self.site)
        for name in ("first.ae", "second.ae"):
            (self.site / "roads" / name).unlink()
        (self.site / "roads/assembly.ae").write_text(
            'assembly roads { dimension = "minecraft:overworld" bounds = { min = [0, -64, 0] max = [127, 120, 127] } }\n')
        self.ae = self.runtime / "ae"
        self.design = self.site / "roads" / "streets.ae"

    def request(self, ground, box=None, **settings):
        capture = terrain.capture("grid" if ground in ("water", "partial") else ground)
        if ground == "partial":
            capture["box"].update(cx=0, count_x=1)
            capture["chunks"] = [c for c in capture["chunks"] if c["chunk"][0] == 0]
        if ground == "water":
            def river(x, z):
                return (58, 64) if 40 <= x < 68 and 8 <= z < 88 else (64, None)

            capture["chunks"] = [terrain.chunk(*chunk["chunk"], river) for chunk in capture["chunks"]]
        self.registry, self.snapshot = save_capture(self.site, terrain.registry(), capture)
        local = "std_lane"
        if ground == "rolling":
            local = "level_only"
            (self.site / "roads" / "type.ae").write_text(
                "road_type level_only { max_grade = 0 strips = ["
                "{ name = left use = edge width = 1 paint = edge }, "
                "{ name = lanes use = drive paint = asphalt }, "
                "{ name = right use = edge width = 1 paint = edge }] }\n")
        params = {
            "assembly": "roads",
            "component": "roadways", "survey": "street_grid", "path": "roads/" + self.design.name,
            "boxes": [box or {"min": [11, 50, 11], "max": [123, 80, 123]}],
            "settings": {"spacing_x": 20, "spacing_z": 20, "type": local, "width": 7,
                         "main_type": "std_street", "main_width": 13, "main_every": 3,
                         "prefix": "township"},
        }
        params["settings"].update(settings)
        return survey(self.ae, self.site, self.inputs, params)

    def propose(self, ground, **settings):
        result = self.request(ground, **settings)
        self.assertEqual(result["outcome"], "done", result)
        self.assertIsNone(result.get("refused"))
        self.assertIn("empty box", result["report"]["summary"])
        self.assertFalse(result["report"]["stops"])
        self.assertFalse(self.design.exists())
        change, guard = result["edit"]["documentChanges"]
        self.assertEqual(change["kind"], "designFile")
        self.assertEqual(guard["kind"], "surveyGuard")
        check_path(change["uri"], self.design)
        self.assertIsNone(change["fingerprint"])
        edit, = change["edits"]
        self.assertEqual(edit["range"], {"start": {"line": 0, "character": 0},
                                         "end": {"line": 0, "character": 0}})
        self.design.write_text(edit["newText"])
        before = self.design.read_bytes()
        run(self.ae, self.site, "fmt", self.design.name)
        self.assertEqual(self.design.read_bytes(), before)
        return self.design.read_text()

    @property
    def inputs(self):
        return ("--registry", self.registry, "--snapshot", self.snapshot)

    def build(self, names, rolling=False):
        if rolling:
            (self.site / "roads" / "grade.ae").write_text(
                "earthwork grade { areas = [{ box = { min = [0, 48, 0] max = [127, 84, 127] } }] "
                "cut_slope = 1 fill_slope = 1 replant = none fits = [" + ", ".join(names) + "] }\n")
        offers = solve_stale(self.ae, self.site, self.inputs)
        self.assertEqual(set(offers), set(names) | ({"grade"} if rolling else set()))
        accept_review(self.site, offers)
        event = run(self.ae, self.site, "plan", *self.inputs)[-1]
        self.assertEqual(event["event"], "finished", event)
        self.snapshot, receipt = build_snapshot(
            self.runtime, self.site, self.snapshot, self.site / event["path"])
        check = run(self.ae, self.site, "check", receipt, "--snapshot", self.snapshot)[-1]
        self.assertEqual(check["verdict"], "landed")
        data = json.loads((self.site / ".ae-world/snapshots" / (self.snapshot + ".json")).read_bytes())
        return Capture.read(self.snapshot, data, data["box"])

    def check_grid(self, ground, height):
        text = self.propose(ground)
        expected = []
        for axis in ("x", "z"):
            for number, center in enumerate(range(14, 115, 20), 1):
                local = number % 3 != 0
                minor = "level_only" if ground == "rolling" else "std_lane"
                kind, width = (minor, 7) if local else ("std_street", 13)
                ends = [[x, height, center] if axis == "x" else [center, height, x] for x in (11, 123)]
                expected.append(f"road township_{axis}_{number} {{\n  line = {ends}\n"
                                f"  type = {kind}\n  width = {width}\n}}\n")
        self.assertEqual(text, "\n".join(expected))
        names = [block.split()[1] for block in expected]
        built = self.build(names, ground == "rolling")
        lanes = {}
        for name in names:
            votes = columns(solved_payload(self.site, name, "detail"))
            lanes[name] = {place for place, (_, y, use, _) in votes if use == 0 and y == height}
            self.assertTrue(lanes[name])

        # Compare each shared center and all four approaches with the actual built deck.
        for i, x in enumerate(range(14, 115, 20), 1):
            for j, z in enumerate(range(14, 115, 20), 1):
                self.assertIn((x, z), lanes[f"township_x_{j}"] & lanes[f"township_z_{i}"])
                for offset in range(-8, 9):
                    if x + offset >= 11:
                        self.assertIn(built.at((x + offset, height, z))["block"], LANES)
                    if z + offset >= 11:
                        self.assertIn(built.at((x, height, z + offset))["block"], LANES)

    @separate_processes
    def test_level(self):
        self.check_grid("grid", 65)

    @separate_processes
    def test_rolling(self):
        self.check_grid("rolling", 64)

    def test_tenth_street_writes_all_solved_files_at_the_limit(self):
        prefix = "a" * 240
        name = prefix + "_x_10"
        self.assertIn(f"road {name} ", self.propose("grid", prefix=prefix, spacing_z=11))
        event = run(self.ae, self.site, "solve", name, "--component", "roadways",
                    "--solver", "road", *self.inputs)[-1]
        accept_offer(self.site, name, event["result"], guard=(self.ae, self.inputs))
        solved = self.site / "roads" / "data/solved"
        self.assertEqual(len((name + ".formation").encode()), 255)
        for member in ROAD_MEMBERS:
            self.assertTrue((solved / f"{name}.{member}").is_file())

    def test_tenth_street_stops_an_overlong_prefix_before_an_edit(self):
        result = self.request("grid", prefix="a" * 241, spacing_z=11)
        self.assertEqual(result["outcome"], "stopped", result)
        self.assertIn("Shorten the prefix", result["report"]["summary"])
        self.assertIsNone(result.get("edit"))
        self.assertFalse(self.design.exists())

    def test_steep_ground_stops_the_whole_offer(self):
        (self.site / "roads" / "settings.ae").write_text("settings roadways { max_cut = 0 max_fill = 0 }\n")
        result = self.request("rolling")
        self.assertEqual(result["outcome"], "stopped", result)
        self.assertIsNone(result.get("edit"))
        self.assertIn("too steep", result["report"]["summary"])
        self.assertIn("low ground at (13, 65, 11)", result["report"]["summary"])
        self.assertIn("high ground at (11, 66, 11)", result["report"]["summary"])
        self.assertFalse(self.design.exists())

    def test_flat_ground_below_the_box_names_the_fill_limit(self):
        result = self.request("grid", box={"min": [11, 71, 11], "max": [123, 80, 123]})
        self.assertEqual(result["outcome"], "stopped", result)
        self.assertIn("Lower the bottom of the box to y 70 or below", result["report"]["summary"])
        self.assertIn("ground at (11, 64, 11)", result["report"]["summary"])
        self.assertIsNone(result.get("edit"))
        self.assertFalse(self.design.exists())

    def test_partial_capture_names_the_missing_cell(self):
        result = self.request("partial")
        self.assertEqual(result["outcome"], "stopped", result)
        self.assertIn("The capture misses ground at (16, 120, 11).", result["report"]["summary"])
        self.assertIsNone(result.get("edit"))
        self.assertFalse(self.design.exists())

    def test_overlapping_streets_name_the_spacing_question_and_key(self):
        result = self.request("grid", spacing_z=6)
        self.assertEqual(result["outcome"], "stopped", result)
        self.assertIn("Increase Spacing along Z (spacing_z)", result["report"]["summary"])
        self.assertIsNone(result.get("edit"))
        self.assertFalse(self.design.exists())

    def test_water_names_each_hanging_street(self):
        result = self.request("water")
        self.assertEqual(result["outcome"], "done", result)
        warnings = result["report"]["stops"]
        self.assertEqual(len(warnings), 5)
        for warning, suffix in zip(warnings, ("x_1", "x_2", "x_3", "x_4", "z_3"), strict=True):
            self.assertIn("township_" + suffix, warning["reason"])
            self.assertIn("bridge", warning["reason"])

    @separate_processes
    def test_edit_before_build(self):
        text = self.propose("grid")
        blocks = text.split("\n\n")
        blocks[0] = blocks[0].replace("[123, 65, 14]]", "[68, 65, 14], [123, 65, 22]]\n  radius = [6]")
        blocks[1] = blocks[1].replace("std_lane", "std_street").replace("width = 7", "width = 13")
        self.assertTrue(blocks.pop().startswith("road township_z_6 "))
        self.design.write_text("\n\n".join(blocks) + "\n")
        built = self.build([block.split()[1] for block in blocks])
        self.assertIn(built.at((123, 65, 22))["block"], LANES)
        self.assertEqual(built.at((123, 65, 14))["block"], "minecraft:air")
        self.assertEqual(built.at((84, 66, 28))["block"], "minecraft:smooth_stone_slab")
        self.assertEqual(built.at((84, 65, 30))["block"], "minecraft:polished_andesite")
        self.assertEqual(built.at((114, 65, 44))["block"], "minecraft:air")
        self.assertIn(built.at((94, 65, 94))["block"], LANES)


if __name__ == "__main__":
    from road_runner import run_fixtures

    run_fixtures(sys.argv, "grid")
