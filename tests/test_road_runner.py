"""Check the offline launcher and road selection without running a real Engine."""

from collections import Counter
from concurrent.futures import wait
from contextlib import ExitStack, redirect_stderr, redirect_stdout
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
from fixture_java import CLEAR, OPTIONS, fixture_runtime, offline_host, separate_processes
import grid
from interchanges.draw import Page
import junctions
import marked
import roads
from road_runner import RoadLoader, RoadRunner, cases, fixture_suites, run, run_fixtures, split
import roundabouts
import routes
import tapers


class Launcher(unittest.TestCase):
    def test_one_private_runtime_and_one_host_per_worker_across_suites(self):
        for workers in (1, 2):
            with self.subTest(workers=workers), tempfile.TemporaryDirectory() as folder:
                runtime = Path(folder).resolve()
                (runtime / "ae").write_text("#!/bin/sh\n" + CLEAR)
                barrier = Barrier(workers)
                hosts = []

                def visit(case):
                    hosts.append((type(case), offline_host(case.runtime / "ae")))
                    barrier.wait(timeout=5)

                class First(unittest.TestCase):
                    test_first = visit
                    test_second = visit

                class Second(First):
                    test_third = visit
                    test_fourth = visit

                with patch.dict(os.environ, GITHUB_ACTIONS="true", GITHUB_REF="refs/heads/feature"), \
                        patch("fixture_java.prepare_host") as prepare, \
                        patch("road_runner.fixture_suites", return_value={First: None, Second: None}), \
                        redirect_stderr(StringIO()), self.assertRaises(SystemExit) as status:
                    run_fixtures(["roads.py", str(runtime), folder, "--workers", str(workers)])
                self.assertEqual(status.exception.code, 0)
                prepare.assert_called_once()
                self.assertIs(First.runtime, Second.runtime)
                self.assertFalse(First.runtime.exists())
                self.assertEqual(len(hosts), 4)
                self.assertEqual(len({host for _, host in hosts}), workers)
                for cls in (First, Second):
                    self.assertEqual(len({host for owner, host in hosts if owner is cls}), workers)
                self.assertIsNone(offline_host(First.runtime / "ae"))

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
                                                       GITHUB_ACTIONS="false", ROAD_JAVA_HOST="cold",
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
                build_snapshot(site, site, "snapshot", site / ".ae-world/plans/plan")
            self.assertTrue(set(OPTIONS).isdisjoint(java.call_args.kwargs["env"]))

    def test_changed_launcher_is_refused(self):
        with tempfile.TemporaryDirectory() as folder:
            runtime = Path(folder)
            (runtime / "ae").write_text("#!/bin/sh\n")
            with patch.dict(os.environ, GITHUB_REF=""), self.assertRaisesRegex(ValueError, "reset"):
                with fixture_runtime(runtime):
                    self.fail("Unexpected launcher")


class Drawings(unittest.TestCase):
    def test_each_drawing_is_written_once_in_its_standalone_directory(self):
        """Use a one-column deck to exercise the real drawing calls without solving."""
        expected = [Path("junctions", name + ".pdf") for name in
                    ("std_crossing", "std_signals", "std_crosswalk")]
        expected += [Path("roundabouts", name + ".pdf") for name in
                     ("lane", "std_roundabout", "avenue", "fountain_square")]
        names = ["Marked.test_marked_library", "Roundabouts.test_roundabout_lane",
                 "Roundabouts.test_roundabout_library", "Roundabouts.test_roundabout_avenue",
                 "Roundabouts.test_roundabout_square"]
        files = []
        save = Page.save

        def write(page, path):
            files.append(path.relative_to(root))
            save(page, path)

        def answer(case, *args):
            at = marked.BASE
            column = SimpleNamespace(top=at[1], strip="ring_drive", use=0)
            return SimpleNamespace(center=at, radius=9, drive_on=case.side, fittings={},
                                   columns={at: column}, roles={at: "asphalt"})

        def setup(case):
            case.site = root
            case.side = 0

        def crossing(case, *args, **kwargs):
            case.side = marked.SIDES.index((root / "roads/settings.ae").read_text().split(" = ")[1].split()[0])

        with tempfile.TemporaryDirectory() as folder, ExitStack() as stack:
            root = Path(folder).resolve()
            (root / "roads").mkdir()
            stack.enter_context(patch.dict(os.environ, GITHUB_REF="refs/heads/main"))
            stack.enter_context(patch.object(Page, "save", write))
            stack.enter_context(patch("marked.crossing", crossing))
            stack.enter_context(patch("roundabouts.VECTORS", ()))
            for cls in (marked.Marked, roundabouts.Roundabouts):
                stack.enter_context(patch.object(cls, "setUp", setup))
                for attribute in ("fixture", "runtime", "output"):
                    stack.enter_context(patch.object(cls, attribute, None, create=True))
            for method in ("design", "stale", "solve_junction", "land"):
                stack.enter_context(patch.object(marked.Marked, method))
            stack.enter_context(patch.object(marked.Marked, "answer", answer))
            stack.enter_context(patch.object(marked.Marked, "check_arms", return_value=[]))
            for method in ("lane_tee", "crossing_streets", "custom", "check_column"):
                stack.enter_context(patch.object(roundabouts.Roundabouts, method))
            stack.enter_context(patch.object(roundabouts.Roundabouts, "plaza", return_value={}))
            stack.enter_context(patch.object(roundabouts.Roundabouts, "solve_ring", answer))
            for workers in ("1", "3"):
                files.clear()
                output = StringIO()
                with redirect_stdout(StringIO()), redirect_stderr(output), self.assertRaises(SystemExit) as status:
                    run_fixtures(["roads.py", folder, str(root / "fixture"), "--workers", workers,
                                  *names, "marked.Marked.test_marked_library", "test_roundabout_lane"])
                self.assertEqual(status.exception.code, 0, output.getvalue())
                self.assertCountEqual(files, expected)
                self.assertCountEqual([path.relative_to(root) for path in root.rglob("*.pdf")], expected)
                contents = {path: (root / path).read_bytes() for path in expected}
                self.assertEqual(len(set(contents.values())), len(expected))
                if workers == "1":
                    serial = contents
                else:
                    self.assertEqual(contents, serial)


class Selection(unittest.TestCase):
    def test_each_discovered_road_case_is_in_exactly_one_part(self):
        standalone = (
            (roads, roads.Roads, "test_"),
            (tapers, tapers.Tapers, "test_taper_"),
            (junctions, junctions.Junctions, "test_junction_"),
            (marked, marked.Marked, "test_marked_"),
            (roundabouts, roundabouts.Roundabouts, "test_roundabout_"),
            (grid, grid.Grid, "test_"),
            (routes, routes.Routes, "test_"),
        )
        full = []
        for module, cls, prefix in standalone:
            loader = unittest.TestLoader()
            loader.testMethodPrefix = prefix
            tests = list(cases(loader.loadTestsFromModule(module)))
            self.assertEqual({type(test) for test in tests}, {cls})
            full.extend(test.id() for test in tests)

        def ids(part):
            suite = RoadLoader(part, fixture_suites()).loadTestsFromModule(roads)
            return [case.id() for case in cases(suite)]

        self.assertEqual(ids(None), full)
        first, second = ids("1/2"), ids("2/2")
        self.assertTrue(first and second)
        self.assertEqual(len(full), len(set(full)))
        self.assertCountEqual(first + second, full)
        self.assertEqual(first, ids("1/2"))
        self.assertEqual(second, ids("2/2"))

    def test_new_methods_and_ambiguous_names(self):
        class Base(unittest.TestCase):
            def test_same(self):
                pass

            def test_inherited(self):
                pass

        class Child(Base):
            def test_same(self):
                pass

            def test_new(self):
                pass

        loader = RoadLoader(suites=(Base, Child))
        full = loader.loadTestsFromModule(None)
        self.assertCountEqual(cases(full), [Base("test_same"), Base("test_inherited"),
                                            Child("test_same"), Child("test_new")])
        with self.assertRaisesRegex(ValueError, "Ambiguous.*test_same"):
            loader.loadTestsFromName("test_same")
        with self.assertRaisesRegex(ValueError, "Unknown.*test_inherited"):
            loader.loadTestsFromName("Child.test_inherited")
        for cls in (Base, Child):
            case = cls("test_same")
            self.assertEqual(list(cases(loader.loadTestsFromName(case.id()))), [case])
        self.assertEqual(list(cases(loader.loadTestsFromName("test_new"))), [Child("test_new")])
        times = {Base("test_same").id(): 10, Child("test_same").id(): 8, "test_inherited": 2}
        first, second = split(full, times)
        self.assertEqual(first, [Base("test_same"), Base("test_inherited")])
        self.assertEqual(second, [Child("test_new"), Child("test_same")])

    def test_duplicate_inventory_is_refused_before_selection(self):
        loader = RoadLoader(suites=(roads.Roads, roads.Roads))
        with self.assertRaisesRegex(ValueError, "Duplicate"):
            loader.loadTestsFromModule(None)

    def test_pooled_aliases_and_class_selection(self):
        loader = RoadLoader(suites=fixture_suites())
        for cls, method in ((roads.Roads, "test_partial_capture"), (routes.Routes, "test_review_and_repeat")):
            case = cls(method)
            short = f"{cls.__name__}.{method}"
            for name in (method, short, case.id(), "__main__." + short):
                self.assertEqual(list(cases(loader.loadTestsFromName(name))), [case])
        self.assertEqual(list(cases(loader.loadTestsFromName("Routes"))),
                         list(cases(loader.loadTestsFromTestCase(routes.Routes))))
        self.assertEqual(list(cases(loader.loadTestsFromName("roundabouts.Roundabouts"))),
                         list(cases(loader.loadTestsFromTestCase(roundabouts.Roundabouts))))
        with self.assertRaisesRegex(ValueError, "Unknown.*test_marked_library"):
            loader.loadTestsFromName("Roundabouts.test_marked_library")
        with self.assertRaisesRegex(ValueError, "Unknown.*test_partial_capture"):
            loader.loadTestsFromName("Tapers.test_partial_capture")

    def test_long_cases_balance_and_new_cases_are_discovered(self):
        class Sample(unittest.TestCase):
            def test_long(self):
                pass

            def test_short(self):
                pass

            def test_new(self):
                pass

        suite = unittest.defaultTestLoader.loadTestsFromTestCase(Sample)
        times = {"test_long": 9, "test_short": 3}
        first, second = split(suite, times)
        self.assertEqual(first, [Sample("test_long")])
        self.assertEqual(second, [Sample("test_new"), Sample("test_short")])

    def test_part_rejects_invalid_values_and_filters(self):
        for args in ([], ["0/2"], ["3/2"], ["1/3"], ["1/2", "--part", "2/2"],
                     ["1/2", "Roads.test_partial_capture"],
                     ["2/2", "-k", "bridge"]):
            with self.subTest(args=args), redirect_stderr(StringIO()), \
                    self.assertRaises((ValueError, SystemExit)) as failure:
                run(["roads.py", "--part", *args], module=roads)
            if isinstance(failure.exception, SystemExit):
                self.assertNotEqual(failure.exception.code, 0)

    def test_named_cases_accept_short_and_qualified_names_across_parts(self):
        calls = []

        class Roads(unittest.TestCase):
            def test_first(self):
                calls.append("first")

            def test_second(self):
                calls.append("second")

        with redirect_stderr(StringIO()), self.assertRaises(SystemExit) as status:
            run(["roads.py", "test_second", "roads.Roads.test_first", "Roads.test_second",
                 "__main__.Roads.test_first"], module=SimpleNamespace(Roads=Roads))
        self.assertEqual(status.exception.code, 0)
        self.assertEqual(calls, ["second", "first"])

    def test_timing_reports_each_case_once_in_serial_and_parallel(self):
        class Sample(unittest.TestCase):
            def test_first(self):
                pass

            def test_second(self):
                self.skipTest("no capture")

        for workers in ("1", "2"):
            output = StringIO()
            with patch.dict(os.environ, ROAD_TEST_TIMINGS="1"), redirect_stderr(output), \
                    self.assertRaises(SystemExit) as status:
                run(["roads.py", "--workers", workers], module=SimpleNamespace(Sample=Sample))
            self.assertEqual(status.exception.code, 0)
            rows = [line.split("ROAD_TEST_TIME ")[1].split()
                    for line in output.getvalue().splitlines() if "ROAD_TEST_TIME " in line]
            self.assertCountEqual([name for name, _ in rows],
                                  [Sample("test_first").id(), Sample("test_second").id()])
            self.assertTrue(all(float(value) >= 0 for _, value in rows))
            self.assertIn("skipped=1", output.getvalue())

    def test_shards_always_log_their_full_case_ids(self):
        class First(unittest.TestCase):
            def test_same(self):
                pass

        class Second(First):
            def test_same(self):
                pass

        ids = []
        for part in ("1/2", "2/2"):
            output = StringIO()
            with patch.dict(os.environ, ROAD_TEST_TIMINGS="0"), redirect_stderr(output), \
                    self.assertRaises(SystemExit) as status:
                run(["roads.py", "--part", part, "--workers", "2"], suites=(First, Second))
            self.assertEqual(status.exception.code, 0)
            self.assertIn("Ran 1 test", output.getvalue())
            ids.extend(line.split("ROAD_TEST_TIME ")[1].split()[0]
                       for line in output.getvalue().splitlines() if "ROAD_TEST_TIME " in line)
        self.assertCountEqual(ids, [First("test_same").id(), Second("test_same").id()])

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

                    @separate_processes
                    def test_deferred(self):
                        self.fail("started after stop")

                def stop_once(*args, **kwargs):
                    if waiting.call_count == 1:
                        active.wait(timeout=5)
                        if interrupt:
                            raise KeyboardInterrupt
                        registered.call_args.args[0].stop()
                    return wait(*args, **kwargs)

                suite = unittest.TestSuite(Sample(name) for name in (
                    "test_deferred", "test_stop", "test_active", "test_pending"))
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
