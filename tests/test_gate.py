"""Offline checks for the manual gate. No Docker daemon or world is needed."""

import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, call, patch

from gate import down, finish, main
from gate_cases import CASES
from gate_engine import Session
from gate_mod import build_mod
from gate_diff import AIR, DIMENSION, HEIGHT, MIN_Y, Capture, compare, expected_writes
from gate_sandbox import HOST, LABEL, NAME, PORTS, Sandbox, check_owner, local_socket, reopen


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

    def test_inspect_distinguishes_absence_from_daemon_failure(self):
        with patch("gate_sandbox.local_socket", return_value="unix:///test"):
            sandbox = Sandbox()
        missing = f"Error response from daemon: No such container: {NAME}"
        with patch("gate_sandbox.subprocess.run", return_value=Mock(returncode=1, stderr=missing)) as run:
            self.assertIsNone(sandbox.lookup())
            run.return_value.stderr = "Docker daemon unavailable"
            with self.assertRaisesRegex(RuntimeError, "unavailable"):
                sandbox.lookup()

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


class OwnershipRecoveryTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.private = self.root / "sandbox"
        self.run_id = "c" * 32
        for name, value in (("gate_sandbox.PRIVATE", self.private), ("gate.PRIVATE", self.private),
                            ("gate.RUNS", self.root), ("gate_sandbox.local_socket", lambda: "unix:///test")):
            context = patch(name, value)
            context.start()
            self.addCleanup(context.stop)
        self.sandbox = Sandbox()
        self.docker = Mock()
        context = patch.object(Sandbox, "docker", self.docker)
        context.start()
        self.addCleanup(context.stop)
        self.info = {"Id": "a" * 64, "Name": "/" + NAME,
                     "Config": {"Labels": {LABEL: self.sandbox.token}}, "State": {"Running": False}}

    def test_walk_needs_a_retained_gate_without_a_deliberate_failure(self):
        for flags in ([], ["--leave-up", "--wrong"]):
            args = ["gate.py", "run", "--engine", str(self.root), "--walk", *flags]
            with self.subTest(flags=flags), patch("sys.argv", args), patch("sys.stderr"), \
                    patch("gate.run_gate") as run_gate, self.assertRaises(SystemExit) as error:
                main()
            self.assertEqual(2, error.exception.code)
            run_gate.assert_not_called()

    def test_walking_visitors_use_adventure_without_changing_the_default(self):
        self.lose_create_reply(walk=True)
        self.assertEqual("adventure", self.sandbox.mode)
        self.assertEqual("spectator", Sandbox().mode)

    def test_read_back_the_visitor_mode_on_the_reserved_server(self):
        self.sandbox.inspect = Mock()
        self.sandbox.identity = self.info["Id"]
        self.sandbox.mode = "adventure"
        self.docker.return_value = "gamemode=adventure\nforce-gamemode=true"
        self.assertEqual("adventure", self.sandbox.visitor_mode())
        self.sandbox.inspect.assert_called_once_with()
        self.assertEqual(("exec", self.info["Id"]), self.docker.call_args.args[:2])
        for actual in ("gamemode=spectator\nforce-gamemode=true", "gamemode=adventure",
                       "gamemode=adventure\nforce-gamemode=false"):
            self.docker.return_value = actual
            with self.assertRaisesRegex(ValueError, "visitor mode"):
                self.sandbox.visitor_mode()

    def lose_create_reply(self, walk=False):
        mod = self.root / "mod.jar"
        mod.write_bytes(b"fixture")
        world = json.loads(CASES["markers"].world.read_bytes())

        def lost(*args):
            self.assertEqual("create", args[0])
            self.assertIn(LABEL + "=" + self.sandbox.token, args)
            self.assertIn("MODE=adventure" if walk else "MODE=spectator", args)
            self.assertIn("FORCE_GAMEMODE=true", args)
            self.assertEqual([None, self.sandbox.token, self.run_id],
                             json.loads((self.private / "owner.json").read_bytes()))
            raise InterruptedError("Lost create reply")

        self.docker.side_effect = lost
        with patch("gate_sandbox.socket.socket"), patch("gate_sandbox.subprocess.run"), \
                self.assertRaises(InterruptedError):
            self.sandbox.create(self.root, mod, world, self.run_id, walk=walk)
        self.docker.reset_mock(side_effect=True)
        self.docker.return_value = json.dumps([self.info])

    def test_lost_create_reply_recovers_owned_id_before_removal(self):
        self.lose_create_reply()
        recovered, run_id = reopen()
        self.assertEqual(self.run_id, run_id)
        self.assertEqual(self.info["Id"], recovered.identity)
        self.assertEqual([recovered.identity, recovered.token, run_id],
                         json.loads((self.private / "owner.json").read_bytes()))
        recovered.stop()
        self.assertEqual([call("inspect", NAME), call("inspect", recovered.identity),
                          call("rm", "--force", "--volumes", recovered.identity)],
                         self.docker.call_args_list)
        self.assertFalse(self.private.exists())

    def test_lost_create_reply_refuses_a_foreign_name(self):
        self.lose_create_reply()
        self.info["Config"]["Labels"][LABEL] = "d" * 64
        self.docker.return_value = json.dumps([self.info])
        with self.assertRaisesRegex(ValueError, "outside this run"):
            self.sandbox.stop()
        self.docker.assert_called_once_with("inspect", NAME)
        self.assertIsNone(self.sandbox.identity)
        self.assertEqual([None, self.sandbox.token, self.run_id],
                         json.loads((self.private / "owner.json").read_bytes()))

    def test_uncertain_create_keeps_reservation_until_explicit_down(self):
        self.lose_create_reply()
        self.docker.side_effect = RuntimeError("Daemon unavailable")
        with self.assertRaisesRegex(RuntimeError, "unavailable"):
            self.sandbox.stop()
        self.assertTrue((self.private / "owner.json").is_file())
        self.docker.side_effect = None
        self.docker.return_value = None
        self.sandbox.stop()
        self.assertTrue((self.private / "owner.json").is_file())
        path = self.root / self.run_id / "result.json"
        path.parent.mkdir()
        path.write_text(json.dumps({"status": "failed", "steps": []}))
        down()
        self.assertFalse(self.private.exists())
        self.assertTrue(all(item.args == ("inspect", NAME) for item in self.docker.call_args_list))

    def test_retained_junction_requires_zero_writes_after_settlement_and_deletion(self):
        from runtime import PIN

        path = self.root / self.run_id / "result.json"
        path.parent.mkdir()
        steps = [{"step": step.name, "check": "landed", "comparison": {"differences": []},
                  "edges": {"paving": {"lane": 1}, "open": []},
                  "verified": {"settled": {"writes": 0}}} for step in CASES["signals"].steps]
        result = {"start": "start", "status": "rollback_pending", "pin": PIN,
                  "case": "signals", "steps": steps, "wrong": False}
        for key in ("settled", "deleted"):
            for value in (None, {"writes": 1}):
                verified = {"settled": {"writes": 0}, "deleted": {"writes": 0}}
                if value is None:
                    del verified[key]
                else:
                    verified[key] = value
                steps[-1]["verified"] = verified
                path.write_text(json.dumps(result))
                with self.subTest(key=key, value=value), patch("gate.reopen", return_value=(
                        self.sandbox, self.run_id)), patch("gate.finish") as finish_gate:
                    with self.assertRaisesRegex(ValueError, "retained junction"):
                        down()
                    finish_gate.assert_not_called()

    def test_retained_road_needs_edge_evidence_for_every_apply(self):
        from runtime import PIN

        path = self.root / self.run_id / "result.json"
        path.parent.mkdir()
        steps = [{"step": step.name, "check": "landed", "comparison": {"differences": []},
                  "edges": {"paving": {"hill": 1}, "open": []}} for step in CASES["roads"].steps]
        result = {"start": "start", "status": "rollback_pending", "pin": PIN,
                  "case": "roads", "steps": steps, "wrong": False}
        with patch("gate.reopen", return_value=(self.sandbox, self.run_id)), \
                patch("gate.finish") as finish_gate:
            for evidence in ({}, {"paving": {"hill": 1}, "open": [{"road": "hill"}]}):
                steps[0]["edges"] = evidence
                path.write_text(json.dumps(result))
                with self.assertRaisesRegex(ValueError, "passing road edge check"):
                    down()
            finish_gate.assert_not_called()

    def test_missing_server_does_not_erase_an_unverified_rollback(self):
        self.lose_create_reply()
        server, run_id = reopen()
        path = self.root / run_id / "result.json"
        path.parent.mkdir()
        path.write_text(json.dumps({"start": "start", "status": "failed", "cleanup_pending": True,
                                    "restored": {"differences": [{"at": [1, 2, 3]}]}}))
        self.docker.reset_mock()
        self.docker.return_value = None
        with self.assertRaisesRegex(ValueError, "unverified rollback"):
            down()
        self.docker.assert_called_once_with("inspect", server.identity)
        self.assertTrue(self.private.exists())

    def test_lost_removal_reply_allows_cleanup_only_after_verified_restoration(self):
        self.lose_create_reply()
        server, run_id = reopen()
        path = self.root / run_id / "result.json"
        path.parent.mkdir()
        session = Mock()
        session.server = server
        result = {"start": "start", "status": "failed", "restored": {"differences": []}}
        self.docker.side_effect = [json.dumps([self.info]), InterruptedError("Lost removal reply")]
        with self.assertRaises(InterruptedError):
            finish(session, path, result, completed=True)
        self.assertTrue(self.private.exists())
        self.assertTrue(json.loads(path.read_bytes())["cleanup_pending"])
        self.docker.reset_mock(side_effect=True)
        self.docker.return_value = None
        down()
        self.assertEqual([call("inspect", server.identity), call("inspect", server.identity)],
                         self.docker.call_args_list)
        self.assertFalse(self.private.exists())
        self.assertNotIn("cleanup_pending", json.loads(path.read_bytes()))


class CompletionTest(unittest.TestCase):
    def test_interrupted_start_cleanup_stays_failed(self):
        with tempfile.TemporaryDirectory() as folder:
            result = Path(folder) / "run/result.json"
            result.parent.mkdir()
            result.write_text(json.dumps({"status": "failed", "steps": []}))
            sandbox = Mock()
            with patch("gate.RUNS", result.parent.parent), patch("gate.PRIVATE", Path(folder)), \
                    patch("gate.reopen", return_value=(sandbox, "run")):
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
                path = site / ".ae-world/history/entries" / identity / "receipt.json"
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
                path = site / ".ae-world/history/entries" / second / "receipt.json"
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
            receipt = root / "site/.ae-world/history/entries/r-000000000001/receipt.json"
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
