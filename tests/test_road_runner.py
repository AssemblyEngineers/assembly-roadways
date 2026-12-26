"""Check the offline launcher and road selection without running a real Engine."""

from collections import Counter
from concurrent.futures import wait
from contextlib import redirect_stderr
from io import StringIO
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from threading import Barrier
from types import SimpleNamespace
import unittest
from unittest.mock import patch

from fixture import build_snapshot
from fixture_java import CLEAR, OPTIONS, fixture_runtime
from road_runner import RoadRunner, run


class Launcher(unittest.TestCase):
    def test_only_the_private_launcher_sets_tier_one_for_child_processes(self):
        with tempfile.TemporaryDirectory() as folder:
            runtime = Path(folder).resolve()
            launcher = runtime / "ae"
            probe = " ".join(f'"${{{name}-unset}}"' for name in OPTIONS)
            launcher.write_text("#!/bin/sh\n" + CLEAR + f"""exec /bin/sh -c 'printf "%s\\n" {probe}'\n""")
            launcher.chmod(0o700)
            for name in ("jdk", "lib"):
                (runtime / name).mkdir()
            original = launcher.read_bytes()
            options = dict.fromkeys(OPTIONS, "inherited")
            for ref in ("refs/heads/main", "refs/heads/feature", ""):
                with self.subTest(ref=ref), patch.dict(os.environ, options, GITHUB_REF=ref,
                                                       ROAD_JAVA_OPTIONS="arbitrary"):
                    with fixture_runtime(runtime) as private:
                        child = subprocess.check_output([private / "ae"], text=True)
                        expected = dict.fromkeys(OPTIONS, "unset")
                        if ref != "refs/heads/main":
                            expected["JDK_JAVA_OPTIONS"] = "-XX:TieredStopAtLevel=1"
                        self.assertEqual(child.splitlines(), list(expected.values()))
                        for name in ("jdk", "lib"):
                            self.assertTrue((private / name).samefile(runtime / name))
                        self.assertEqual(private == runtime, ref == "refs/heads/main")
                    if private != runtime:
                        self.assertFalse(private.exists())
                    self.assertEqual(launcher.read_bytes(), original)

    def test_receipt_java_drops_inherited_options(self):
        with tempfile.TemporaryDirectory() as folder:
            site = Path(folder)
            (site / ".roadways-fixture").touch()
            with patch.dict(os.environ, dict.fromkeys(OPTIONS, "inherited")), \
                    patch("fixture.replay_with_tick", return_value=("later", 1)), \
                    patch("fixture.subprocess.run") as java:
                build_snapshot(site, site, "snapshot", site / ".ae/plans/plan")
            self.assertTrue(set(OPTIONS).isdisjoint(java.call_args.kwargs["env"]))

    def test_changed_launcher_is_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            runtime = Path(folder)
            (runtime / "ae").write_text("#!/bin/sh\n")
            with patch.dict(os.environ, GITHUB_REF=""), self.assertRaisesRegex(ValueError, "reset"):
                with fixture_runtime(runtime):
                    self.fail("Unexpected launcher")


class Selection(unittest.TestCase):
    def test_stopping_drains_active_cases_without_starting_pending_ones(self):
        for interrupt in (False, True):
            with self.subTest(interrupt=interrupt):
                started = []
                cleaned = []
                active = Barrier(3)
                runner = RoadRunner(stream=StringIO())
                runner.workers = 2

                class Sample(unittest.TestCase):
                    def setUp(self):
                        started.append(self.id())
                        self.addCleanup(cleaned.append, self.id())

                    def test_stop(self):
                        active.wait(timeout=5)

                    def test_active(self):
                        active.wait(timeout=5)

                    def test_pending(self):
                        self.fail("started after stop")

                def stop_once(*args, **kwargs):
                    if waiting.call_count == 1:
                        active.wait(timeout=5)
                        if interrupt:
                            raise KeyboardInterrupt
                        registered.call_args.args[0].stop()
                    return wait(*args, **kwargs)

                suite = unittest.TestSuite(Sample(name) for name in (
                    "test_stop", "test_active", "test_pending"))
                with patch("unittest.runner.registerResult") as registered, \
                        patch("road_runner.wait", side_effect=stop_once) as waiting:
                    if interrupt:
                        with self.assertRaises(KeyboardInterrupt):
                            runner.run(suite)
                    else:
                        result = runner.run(suite)
                        self.assertTrue(result.shouldStop)
                        self.assertEqual(result.testsRun, 2)
                        self.assertTrue(result.wasSuccessful())
                self.assertCountEqual(started, [Sample("test_stop").id(), Sample("test_active").id()])
                self.assertCountEqual(cleaned, started)

    @unittest.skipUnless(sys.version_info >= (3, 12), "unittest durations require Python 3.12")
    def test_zero_durations_reports_every_case(self):
        class Sample(unittest.TestCase):
            def test_first(self):
                pass

            def test_second(self):
                pass

        output = StringIO()
        with redirect_stderr(output), self.assertRaises(SystemExit) as exit_status:
            run(["roads.py", "--workers", "2", "-v", "--durations", "0"], module=SimpleNamespace(Sample=Sample))
        self.assertEqual(exit_status.exception.code, 0)
        _, timings = output.getvalue().split("Slowest test durations")
        self.assertIn("test_first", timings)
        self.assertIn("test_second", timings)

    def test_discovery_and_name_filter(self):
        calls = []

        class Sample(unittest.TestCase):
            def test_first(self):
                calls.append("first")

            def test_second(self):
                calls.append("second")

        for args, expected in (([], ["first", "second"]), (["-k", "second"], ["second"])):
            calls.clear()
            with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as exit_status:
                run(["roads.py", "--workers", "2", *args], module=SimpleNamespace(Sample=Sample))
            self.assertEqual(exit_status.exception.code, 0)
            self.assertCountEqual(calls, expected)

    def test_each_selected_case_runs_once_even_on_failure(self):
        for workers in (1, 2):
            with self.subTest(workers=workers):
                cwd = Path.cwd()
                calls = []
                cleaned = []
                sites = []
                barrier = Barrier(2)

                class Sample(unittest.TestCase):
                    def setUp(self):
                        calls.append(self.id())
                        folder = tempfile.TemporaryDirectory()
                        sites.append(Path(folder.name))
                        self.addCleanup(folder.cleanup)
                        self.addCleanup(cleaned.append, self.id())

                    def test_failure(self):
                        if workers == 2:
                            barrier.wait(timeout=5)
                        with self.subTest(station=7):
                            self.fail("missing edge")

                    def test_error(self):
                        if workers == 2:
                            barrier.wait(timeout=5)
                        raise ValueError("bad offer")

                    def test_skip(self):
                        self.skipTest("no capture")

                    def test_success(self):
                        pass

                    def test_other(self):
                        self.fail("unselected case")

                names = ["test_failure", "test_error", "test_skip", "test_success"]
                selected = ["Sample." + name for name in names]
                output = StringIO()
                with redirect_stderr(output), self.assertRaises(SystemExit) as exit_status:
                    run(["roads.py", "--workers", str(workers), "-v", *selected, selected[0]],
                        module=SimpleNamespace(Sample=Sample))
                self.assertEqual(exit_status.exception.code, 1)
                self.assertEqual(Path.cwd(), cwd)
                self.assertEqual(Counter(calls), Counter(Sample(name).id() for name in names))
                self.assertCountEqual(cleaned, calls)
                self.assertEqual(len(set(sites)), 4)
                self.assertFalse(any(site.exists() for site in sites))
                for detail in ("Ran 4 tests", "failures=1", "errors=1", "skipped=1",
                               "station=7", "missing edge", "bad offer", "skipped 'no capture'"):
                    self.assertIn(detail, output.getvalue())

    def test_expected_failures_and_unexpected_successes(self):
        class Sample(unittest.TestCase):
            @unittest.expectedFailure
            def test_expected_failure(self):
                self.fail()

            @unittest.expectedFailure
            def test_unexpected_success(self):
                pass

        output = StringIO()
        with redirect_stderr(output), self.assertRaises(SystemExit) as exit_status:
            run(["roads.py", "--workers", "2", "-v"], module=SimpleNamespace(Sample=Sample))
        self.assertEqual(exit_status.exception.code, 1)
        self.assertIn("expected failures=1", output.getvalue())
        self.assertIn("unexpected successes=1", output.getvalue())

    def test_unknown_selection_fails_and_reports_the_name(self):
        output = StringIO()
        with redirect_stderr(output), self.assertRaises(SystemExit) as exit_status:
            run(["roads.py", "--workers", "2", "Missing.test_unknown"], module=SimpleNamespace())
        self.assertEqual(exit_status.exception.code, 1)
        self.assertIn("Missing", output.getvalue())
        self.assertIn("errors=1", output.getvalue())
