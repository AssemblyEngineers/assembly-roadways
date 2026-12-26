"""Offline checks for the manual gate. No Docker daemon or world is needed."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from gate import down, finish
from gate_cases import CASES
from gate_engine import Session
from gate_mod import build_mod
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

    def test_start_propagates_interruption_without_retrying(self):
        with patch("gate_sandbox.local_socket", return_value="unix:///test"):
            sandbox = Sandbox()
        sandbox.docker = Mock()
        sandbox.inspect = Mock()
        sandbox.info = Mock(side_effect=[InterruptedError("SIGTERM"), {}])
        with patch("gate_sandbox.time.sleep") as sleep, self.assertRaisesRegex(InterruptedError, "SIGTERM"):
            sandbox.start(BOX)
        sandbox.info.assert_called_once_with()
        sleep.assert_not_called()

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

    def test_failed_rollback_keeps_sandbox_for_recovery(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "result.json"
            session = Mock()
            session.restore.side_effect = ValueError("Rollback left cells behind")
            with self.assertRaises(ValueError):
                finish(session, path, {"status": "failed"}, completed=True)
            session.server.stop.assert_not_called()
            self.assertEqual("failed", json.loads(path.read_bytes())["status"])

    def test_retry_after_prepared_apply_settles_as_failed(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder)
            first = "r-000000000001"
            second = "r-000000000002"
            result = {"start": "start", "steps": [
                {"plan": "p-first", "before": "start", "after": "built", "receipt": first},
                {"plan": "p-second", "before": "built"},
            ]}
            for identity, plan, state in ((first, "p-first", "done"), (second, "p-second", "prepared")):
                path = site / "receipts" / identity / "receipt.json"
                path.parent.mkdir(parents=True)
                path.write_text(json.dumps({"receipt_id": identity, "plan_id": plan,
                                            "kind": "apply", "state": state}))
            checkpoint = site / "result.json"
            server = Mock()
            server.target.return_value = ()

            def session_for(data):
                session = Session(Path("/runtime"), server, CASES["markers"], data,
                                  lambda: checkpoint.write_text(json.dumps(data)))
                session.site = site
                session.capture = Mock(return_value=capture())
                session.settled = Mock(return_value=capture())
                session.snapshot = Mock(return_value=capture())
                return session

            def refuse(*args):
                self.assertEqual(("rollback", second), args)
                path = site / "receipts" / second / "receipt.json"
                receipt = json.loads(path.read_bytes())
                receipt["state"] = "failed"
                path.write_text(json.dumps(receipt))
                raise ValueError("The prepared transaction failed")

            session = session_for(result)
            session.finished = refuse
            with self.assertRaisesRegex(ValueError, "prepared transaction failed"):
                session.restore()
            saved = json.loads(checkpoint.read_bytes())
            self.assertEqual([{"apply": second}], saved["rollbacks"])
            retry = session_for(saved)
            retry.finished = Mock(return_value={"rolls_back": first, "receipt_id": "r-000000000003"})
            retry.restore()
            retry.finished.assert_called_once_with("rollback", first)
            record, = saved["rollbacks"]
            self.assertEqual(first, record["apply"])
            self.assertEqual([], record["comparison"]["differences"])
            self.assertEqual([], saved["restored"]["differences"])

    def test_capture_failure_preserves_error_and_allows_cleanup(self):
        with tempfile.TemporaryDirectory() as folder:
            result = {"status": "failed", "failure": "TimeoutError", "steps": []}
            server = Mock()
            session = Session(Path("/runtime"), server, CASES["markers"], result, Mock())
            session.site = Path(folder)
            finish(session, session.site / "result.json", result, completed=False)
            server.stop.assert_called_once_with()
            self.assertEqual("TimeoutError", result["failure"])
            self.assertEqual("failed", result["status"])

    def test_no_start_with_receipts_refuses_cleanup(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            receipt = root / "site/receipts/r-000000000001/receipt.json"
            receipt.parent.mkdir(parents=True)
            receipt.write_text("{}")
            result = root / "run/result.json"
            result.parent.mkdir()
            result.write_text(json.dumps({"status": "failed", "steps": []}))
            sandbox = Mock()
            with patch("gate.RUNS", root), patch("gate.PRIVATE", root), \
                    patch("gate.reopen", return_value=(sandbox, "run")):
                with self.assertRaisesRegex(ValueError, "initial capture"):
                    down()
            sandbox.stop.assert_not_called()

    def test_source_mismatch_blocks_planning(self):
        case = CASES["markers"]
        result = {"world": json.loads(case.world.read_bytes()), "steps": []}
        server = Mock()
        server.target.return_value = ()
        session = Session(Path("/runtime"), server, case, result, Mock())
        session.finished = Mock(return_value={"path": "registry.json"})
        session.capture = Mock(return_value=Capture("start", 0, {(0, 0): [AIR] * (256 * HEIGHT)}))
        session.build = Mock()
        with self.assertRaisesRegex(ValueError, "case source"):
            session.exercise()
        session.build.assert_not_called()
        self.assertTrue(result["initial"]["differences"])

    def test_stale_jar_is_excluded_from_the_private_build(self):
        with tempfile.TemporaryDirectory() as folder:
            source = Path(folder) / "source"
            products = Path("engine/sync-mod-1.20.1/build/libs")
            stale = source / products / "assembly-sync-mc1.20.1-old.jar"
            stale.parent.mkdir(parents=True)
            stale.write_bytes(b"stale")
            target = Path(folder) / "built.jar"

            def run(args, **options):
                if args[0] != "tar":
                    output = options["cwd"].parent / products
                    output.mkdir(parents=True)
                    (output / stale.name).write_bytes(b"new")

            with patch("gate_mod.subprocess.check_output", side_effect=["pin", "", ""]), \
                    patch("gate_mod.PIN", {"revision": "pin"}), \
                    patch("gate_mod.subprocess.run", side_effect=run):
                build_mod(source, target)
            self.assertEqual(b"new", target.read_bytes())
            self.assertEqual(b"stale", stale.read_bytes())
