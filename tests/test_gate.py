"""Offline checks for the manual gate. No Docker daemon or world is needed."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from gate import down, finish
from gate_diff import AIR, DIMENSION, HEIGHT, MIN_Y, Capture, compare, expected_writes
from gate_sandbox import HOST, LABEL, NAME, PORTS, Sandbox, check_owner, local_socket


BOX = {"cx": -1, "cz": 1, "count_x": 2, "count_z": 1}
STONE = {"block": "minecraft:stone", "properties": {}}
WATER = {"block": "minecraft:water", "properties": {"level": "0"}}


def snapshot():
    return {
        "box": BOX, "dimension": DIMENSION, "tick": 0, "min_y": MIN_Y, "height": HEIGHT,
        "chunks": [{"chunk": [x, 1], "status": "ok", "palette": [AIR],
                    "runs": [0, 256 * HEIGHT]} for x in (-1, 0)],
    }


def capture():
    return Capture.read("snapshot", snapshot(), BOX)


class DiffTest(unittest.TestCase):
    def test_water_outside_plan_and_wrong_expected_cell(self):
        before, after = capture(), capture()
        # The highest cell of the other chunk gains flowing water.
        after.chunks[-1, 1][-1] = {"block": "minecraft:water", "properties": {"level": "3"}}
        after.chunks[0, 1][0] = STONE
        writes = {(0, MIN_Y, 16): STONE, (15, MIN_Y, 31): WATER}
        result = compare(before, after, writes)
        self.assertEqual(2 * 256 * HEIGHT, result["cells"])
        self.assertEqual([(-1, 319, 31), (15, MIN_Y, 31)],
                         [item["at"] for item in result["differences"]])
        self.assertEqual(result["differences"], result["water"]["changes"])
        self.assertEqual(1, result["water"]["after"])

    def test_planned_water_and_waterlogged_property_change(self):
        before, after = capture(), capture()
        slab = {"block": "minecraft:stone_slab", "properties": {"waterlogged": "true"}}
        before.chunks[-1, 1][0] = slab
        after.chunks[-1, 1][0] = {"block": slab["block"], "properties": {"waterlogged": "false"}}
        after.chunks[0, 1][0] = WATER
        result = compare(before, after, {(0, MIN_Y, 16): WATER})
        self.assertEqual(1, len(result["differences"]))
        self.assertEqual(2, len(result["water"]["changes"]))
        self.assertEqual((1, 1), (result["water"]["before"], result["water"]["after"]))

    def test_rollback_compares_the_previous_capture_and_reports_water_removed(self):
        original, built, restored = capture(), capture(), capture()
        built.chunks[0, 1][0] = WATER
        result = compare(built, restored, {}, target=original)
        self.assertEqual([], result["differences"])
        self.assertEqual((1, 0), (result["water"]["before"], result["water"]["after"]))
        self.assertEqual((0, MIN_Y, 16), result["water"]["changes"][0]["at"])

    def test_incomplete_capture_refused(self):
        for change in ("missing", "duplicate", "failed", "short"):
            data = snapshot()
            chunks = data["chunks"]
            if change == "missing":
                chunks.pop()
            elif change == "duplicate":
                chunks.append(chunks[0])
            elif change == "failed":
                chunks[0]["status"] = "unloaded"
            else:
                chunks[0]["runs"][-1] -= 1
            with self.subTest(change=change), self.assertRaises(ValueError):
                Capture.read("snapshot", data, BOX)

    def test_write_clear_confirm_and_predecessor(self):
        before = capture()
        before.chunks[0, 1][0] = STONE
        cells = [
            {"at": [0, MIN_Y, 16], "kind": "clear", "from": STONE},
            {"at": [1, MIN_Y, 16], "kind": "write", "from": AIR, "to": STONE},
            {"at": [2, MIN_Y, 16], "kind": "confirm", "from": AIR},
        ]
        with tempfile.TemporaryDirectory() as folder:
            plan = Path(folder)
            page = plan / "cells/0.json"
            page.parent.mkdir()
            page.write_text(json.dumps(cells))
            self.assertEqual({(0, MIN_Y, 16): AIR, (1, MIN_Y, 16): STONE},
                             expected_writes(before, plan))
            cells[0]["from"] = AIR
            page.write_text(json.dumps(cells))
            with self.assertRaisesRegex(ValueError, "predecessor"):
                expected_writes(before, plan)


class SandboxTest(unittest.TestCase):
    def info(self):
        return {"Id": "a" * 64, "Name": "/" + NAME, "Config": {"Labels": {LABEL: "b" * 64}},
                "State": {"Running": True},
                "NetworkSettings": {"Ports": {
                    port: [{"HostIp": HOST, "HostPort": str(number)}]
                    for port, number in PORTS.items()}}}

    def test_refuse_foreign_or_public_server(self):
        info = self.info()
        check_owner(info, "a" * 64, "b" * 64, True)
        for field in ("id", "name", "label", "port", "host", "extra"):
            info = self.info()
            ports = info["NetworkSettings"]["Ports"]
            if field == "id":
                info["Id"] = "c" * 64
            elif field == "name":
                info["Name"] = "/roadways-other"
            elif field == "label":
                info["Config"]["Labels"].clear()
            elif field == "port":
                ports["25565/tcp"][0]["HostPort"] = "25565"
            elif field == "host":
                ports["25565/tcp"][0]["HostIp"] = "0.0.0.0"
            else:
                ports["25575/tcp"] = ports["25565/tcp"]
            with self.subTest(field=field), self.assertRaises(ValueError):
                check_owner(info, "a" * 64, "b" * 64, True)

    def test_stop_checks_ownership_before_removal(self):
        with patch("gate_sandbox.local_socket", return_value="unix:///test"):
            sandbox = Sandbox()
        sandbox.identity = "a" * 64
        with patch.object(sandbox, "docker", return_value=json.dumps([self.info()])) as docker:
            with self.assertRaises(ValueError):
                sandbox.stop()
            docker.assert_called_once_with("inspect", sandbox.identity)

    def test_nonlocal_socket_refused(self):
        with patch.dict("os.environ", {"DOCKER_HOST": "tcp://example.invalid:2375"}, clear=True):
            with self.assertRaises(ValueError):
                local_socket()


class CompletionTest(unittest.TestCase):
    def test_interrupted_start_cleanup_stays_failed(self):
        with tempfile.TemporaryDirectory() as folder:
            result = Path(folder) / "run/result.json"
            result.parent.mkdir()
            result.write_text(json.dumps({"status": "failed", "steps": []}))
            sandbox = Mock()
            with patch("gate.RUNS", result.parent.parent), patch("gate.reopen", return_value=(sandbox, "run")):
                down()
            sandbox.stop.assert_called_once_with()
            self.assertEqual("failed", json.loads(result.read_bytes())["status"])

    def test_failed_rollback_cannot_pass_or_skip_cleanup(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "result.json"
            session = Mock()
            session.restore.side_effect = ValueError("Rollback left cells behind")
            with self.assertRaises(ValueError):
                finish(session, path, {"status": "failed"}, completed=True)
            session.server.stop.assert_called_once_with()
            self.assertEqual("failed", json.loads(path.read_bytes())["status"])
