"""Check offline host selection, framing, worker isolation and failure recovery."""

from concurrent.futures import ThreadPoolExecutor
from contextlib import ExitStack, redirect_stderr
import fcntl
from io import StringIO
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from threading import Barrier
from time import monotonic, sleep
import unittest
from unittest.mock import patch

from ae import run
from fixture import build_snapshot
from fixture_java import (CLEAR, MAIN, engine_environment, fixture_runtime, java_environment, offline_host,
                          reuse_host, separate_processes)
from road_runner import run_fixtures


class Selection(unittest.TestCase):
    def test_test_runs_of_the_engine_write_no_log(self):
        with tempfile.TemporaryDirectory() as folder:
            launcher = Path(folder) / "ae"
            launcher.write_text('#!/bin/sh\nprintf \'{"log":"%s"}\\n\' "$AE_LOG"\n')
            launcher.chmod(0o700)
            for inherited in ({}, {"AE_LOG": "debug"}):
                with self.subTest(inherited=inherited), patch.dict(os.environ, inherited):
                    if not inherited:
                        os.environ.pop("AE_LOG", None)
                    self.assertEqual(engine_environment()["AE_LOG"], "off")
                    self.assertEqual(java_environment()["AE_LOG"], "off")
                    self.assertIn('"log":"off"', subprocess.run(
                        [launcher], env=engine_environment(), capture_output=True, text=True).stdout)
                    self.assertEqual(run(launcher, folder, "version")[0], {"log": "off"})

    def test_only_the_host_command_overrides_the_compiler_heap_and_collector(self):
        with tempfile.TemporaryDirectory() as folder:
            runtime = Path(folder).resolve()
            binaries = runtime / "jdk/bin"
            binaries.mkdir(parents=True)
            (runtime / "lib").mkdir()
            launcher = runtime / "ae"
            launcher.write_text("#!/bin/sh\n" + CLEAR
                                + 'root=$(dirname "$0")\n'
                                + 'if [ "$1" = plan ]; then\n'
                                + '    set -- "-Xmx${AE_PLAN_MAX_HEAP:-6g}" "$@"\n'
                                + 'fi\n'
                                + f'exec "$root/jdk/bin/java" {MAIN} "$@"\n')
            launcher.chmod(0o700)
            (binaries / "javac").write_text('#!/bin/sh\ntest -z "${JDK_JAVAC_OPTIONS+x}"\n')
            (binaries / "java").write_text(
                '#!/bin/sh\nprintf "%s\\n" "$JDK_JAVA_OPTIONS" "$@"\n')
            for executable in binaries.iterdir():
                executable.chmod(0o700)

            def arguments(executable, operation):
                return subprocess.check_output([executable, operation], text=True).splitlines()

            original = launcher.read_bytes()
            for heap in (None, "", "384m"):
                env = {"ROAD_JAVA_HOST": "warm", "JDK_JAVAC_OPTIONS": "--release 17"}
                if heap is not None:
                    env["AE_PLAN_MAX_HEAP"] = heap
                with self.subTest(heap=heap), patch.dict(os.environ, env, clear=True):
                    with fixture_runtime(runtime) as private:
                        host = arguments(private / "offline", "plan")
                        direct = arguments(private / "ae", "solve")
                        plan = arguments(private / "ae", "plan")
                    self.assertEqual(dict(os.environ), env)
                    tier = "-XX:TieredStopAtLevel=1"
                    self.assertEqual(host[0], tier)
                    self.assertEqual(host.count("-XX:TieredStopAtLevel=4"), 1)
                    self.assertEqual(host.count("-XX:+UseSerialGC"), 1)
                    self.assertEqual([arg for arg in host if arg.startswith("-Xmx")],
                                     ["-Xmx" + (heap or "256m")])
                    self.assertEqual(direct, [tier, *MAIN.split(), "solve"])
                    separate = [*MAIN.split(), "-Xmx" + (heap or "6g"), "plan"]
                    self.assertEqual(plan, [tier, *separate])
                    with patch.dict(os.environ, ROAD_JAVA_HOST="cold"), fixture_runtime(runtime) as cold:
                        self.assertEqual(arguments(cold / "ae", "plan"), [tier, *separate])
                    with patch.dict(os.environ, GITHUB_REF="refs/heads/main"), fixture_runtime(runtime) as main:
                        self.assertEqual(main, runtime)
                        self.assertEqual(arguments(main / "ae", "plan"), ["", *separate])
                    self.assertEqual(launcher.read_bytes(), original)

    def test_github_ref_wins_over_local_comparison(self):
        for ref, mode, expected in (
                ("refs/heads/main", "warm", False),
                ("refs/heads/feature", "cold", True),
                ("refs/tags/test", "warm", False),
                ("", "warm", False)):
            with self.subTest(ref=ref), patch.dict(os.environ, GITHUB_ACTIONS="true",
                                                   GITHUB_REF=ref, ROAD_JAVA_HOST=mode):
                self.assertEqual(reuse_host(), expected)
        with patch.dict(os.environ, {"GITHUB_REF": "refs/heads/main", "ROAD_JAVA_HOST": "warm"},
                        clear=True):
            self.assertFalse(reuse_host())
        with patch.dict(os.environ, {}, clear=True):
            self.assertFalse(reuse_host())
            os.environ["ROAD_JAVA_HOST"] = "warm"
            self.assertTrue(reuse_host())


# Exercise the real socket and process lifecycle without requiring an installed Engine.
PROBE = """import fcntl, json, os, struct, subprocess, sys, time
from pathlib import Path

read = sys.stdin.buffer.read
while header := read(4):
    size, = struct.unpack(">I", header)
    frame = read(size)
    number, = struct.unpack_from(">I", frame)
    fields = []
    pos = 4
    while pos < len(frame):
        length, = struct.unpack_from(">I", frame, pos)
        pos += 4
        fields.append(frame[pos:pos + length].decode())
        pos += length
    site, *args = fields
    with (Path(site) / "calls").open("a") as log:
        print(args, file=log)
    if "crash" in args or "roads.crash" in args:
        lock = (Path(site) / "solver").open("w")
        fcntl.flock(lock, fcntl.LOCK_EX)
        subprocess.Popen([sys.executable, "-c", "import time; time.sleep(60)"],
                         pass_fds=(lock.fileno(),), stdin=subprocess.DEVNULL,
                         stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        os._exit(7)
    if "timeout" in args:
        time.sleep(60)
    if "wrong" in args:
        number += 1
    if "truncated" in args:
        os.write(1, struct.pack(">IIII", number, 0, 100, 0) + b"short")
        os._exit(0)
    if "diagnostic" in args:
        sys.stderr.buffer.write(b"e" * (1 << 17))
        sys.stderr.buffer.flush()
    status = int("refusal" in args or "roads.refusal" in args)
    output = json.dumps({"pid": os.getpid(), "site": site, "args": args,
                         "data": "x" * (1 << 20) if "large" in args else ""}).encode()
    error = b"refused" if status else b""
    sys.stdout.buffer.write(struct.pack(">IIII", number, status, len(output), len(error)))
    sys.stdout.buffer.write(output + error)
    sys.stdout.buffer.flush()
"""


def prepare_probe(private, launcher):
    host = private / "offline"
    host.write_text(f"#!{sys.executable}\n" + PROBE)
    host.chmod(0o700)


class OfflineWorker(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.runtime = Path(folder.name).resolve()
        self.launcher = self.runtime / "ae"
        self.launcher.write_text("#!/bin/sh\n" + CLEAR + "printf '{\"direct\":true}\\n'\n")
        self.launcher.chmod(0o700)
        self.site = self.runtime / "site with space\tand\na newline"
        self.site.mkdir()
        context = ExitStack()
        self.addCleanup(context.close)
        context.enter_context(patch.dict(os.environ, {"ROAD_JAVA_HOST": "warm"}, clear=True))
        context.enter_context(patch("fixture_java.prepare_host", side_effect=prepare_probe))

    def test_main_and_live_commands_use_the_direct_launcher(self):
        with patch.dict(os.environ, GITHUB_ACTIONS="true", GITHUB_REF="refs/heads/main"):
            with fixture_runtime(self.runtime) as private:
                self.assertEqual(private, self.runtime)
                self.assertEqual(run(private / "ae", self.site, "plan"), [{"direct": True}])
        with fixture_runtime(self.runtime) as private:
            for args in (("apply",), ("rollback",), ("serve",), ("index", "accept"),
                         ("component", "add", "name", "--distribution", "index")):
                self.assertEqual(run(private / "ae", self.site, *args), [{"direct": True}])
            self.assertEqual(run(self.launcher, self.site, "solve"), [{"direct": True}])
            self.assertIsNone(offline_host(private / "ae").process)

    def test_large_output_and_expected_refusal_keep_the_worker(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            args = ["", "a\tb", "line\nbreak", "@file", "é", Path("one two"), "large"]
            result, = run(ae, self.site, "plan", *args)
            self.assertEqual(result["args"], ["--json", "plan", "--assembly", "roads", *map(str, args)])
            self.assertEqual(result["site"], str(self.site))
            self.assertEqual(result["data"], "x" * (1 << 20))
            with self.assertRaisesRegex(AssertionError, "refused"):
                run(ae, self.site, "solve", "roads.refusal")
            refused, = run(ae, self.site, "solve", "roads.refusal", expect=1)
            self.assertEqual(refused["pid"], result["pid"])
            with self.assertRaisesRegex(ValueError, "NUL"):
                run(ae, self.site, "plan", "a\0b")

    def test_runner_reaps_worker_hosts_before_running_separate_cases(self):
        barrier = Barrier(2)
        processes = []
        cleaned = []
        order = []

        class Sample(unittest.TestCase):
            def visit(self):
                ae = self.runtime / "ae"
                run(ae, self.runtime, "solve")
                processes.append(offline_host(ae).process)
                self.addCleanup(cleaned.append, self.id())
                barrier.wait(timeout=5)

            test_first = visit
            test_second = visit

            @separate_processes
            def test_large(self):
                self.assertEqual(len(cleaned), 2)
                self.assertEqual(len(processes), 2)
                self.assertTrue(all(process.returncode == 0 for process in processes))
                self.assertIsNone(offline_host(self.runtime / "ae"))
                self.addCleanup(order.append, self.id())

            @separate_processes
            def test_last(self):
                self.assertEqual(order, [Sample("test_large").id()])
                self.skipTest("no capture")

        output = StringIO()
        with patch("road_runner.fixture_suites", return_value={Sample: None}), \
                patch.dict(os.environ, ROAD_TEST_TIMINGS="1"), redirect_stderr(output), \
                self.assertRaises(SystemExit) as status:
            run_fixtures(["roads.py", str(self.runtime), str(self.site), "--workers", "2",
                          "test_large", "test_first", "test_last", "test_second", "test_large"])
        self.assertEqual(status.exception.code, 0, output.getvalue())
        self.assertIn("Ran 4 tests", output.getvalue())
        self.assertIn("skipped=1", output.getvalue())
        for name in ("test_first", "test_second", "test_large", "test_last"):
            self.assertEqual(output.getvalue().count("ROAD_TEST_TIME " + Sample(name).id()), 1)

    def test_separate_case_restores_the_host_after_an_exception(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            first, = run(ae, self.site, "solve")

            @separate_processes
            def large_case():
                self.assertEqual(run(ae, self.site, "solve", "--stale"), [{"direct": True}])
                self.assertEqual(run(ae, self.site, "plan"), [{"direct": True}])
                self.assertIsNone(offline_host(ae))
                raise RuntimeError("case failed")

            with self.assertRaisesRegex(RuntimeError, "case failed"):
                large_case()
            again, = run(ae, self.site, "plan")
            self.assertEqual(again["pid"], first["pid"])

    def test_separate_case_only_bypasses_its_own_worker(self):
        barrier = Barrier(2)
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"

            @separate_processes
            def large_case():
                barrier.wait(timeout=10)
                self.assertEqual(run(ae, self.site, "plan"), [{"direct": True}])
                barrier.wait(timeout=10)

            with ThreadPoolExecutor(max_workers=2) as pool:
                case = pool.submit(large_case)
                barrier.wait(timeout=10)
                first, = run(ae, self.site, "plan")
                barrier.wait(timeout=10)
                case.result()
                again, = run(ae, self.site, "solve")
                self.assertEqual(again["pid"], first["pid"])

    def test_each_worker_reuses_its_host_across_sites_and_reaps_it(self):
        barrier = Barrier(2)
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"

            def worker(n):
                site = self.runtime / str(n)
                site.mkdir()
                first, = run(ae, site, "solve")
                barrier.wait(timeout=10)
                second, = run(ae, self.site, "plan")
                self.assertEqual(first["site"], str(site))
                self.assertEqual(second["site"], str(self.site))
                self.assertEqual(first["pid"], second["pid"])
                return offline_host(ae).process

            with ThreadPoolExecutor(max_workers=2) as pool:
                processes = list(pool.map(worker, range(2)))
            self.assertNotEqual(processes[0].pid, processes[1].pid)
        self.assertIsNone(offline_host(ae))
        for process in processes:
            self.assertEqual(process.returncode, 0)

    def test_nested_fixtures_keep_independent_workers(self):
        with fixture_runtime(self.runtime) as first:
            initial, = run(first / "ae", self.site, "plan")
            with fixture_runtime(self.runtime) as second:
                other, = run(second / "ae", self.site, "plan")
                self.assertNotEqual(initial["pid"], other["pid"])
            again, = run(first / "ae", self.site, "plan")
            self.assertEqual(initial["pid"], again["pid"])

    def test_failure_is_never_replayed_and_the_next_command_restarts(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            host = offline_host(ae)
            for kind, failure in (("crash", RuntimeError), ("timeout", subprocess.TimeoutExpired),
                                  ("wrong", ValueError), ("truncated", RuntimeError)):
                with self.subTest(kind=kind):
                    run(ae, self.site, "plan")
                    previous = host.process
                    with self.assertRaises(failure):
                        host.run([ae, kind], self.site, ["--json", "plan", kind], timeout=0.5)
                    self.assertIsNotNone(previous.returncode)
                    self.assertIsNone(host.process)
                    result, = run(ae, self.site, "plan")
                    self.assertNotEqual(result["pid"], previous.pid)
                    self.assertEqual((self.site / "calls").read_text().count(kind), 1)

    def test_crashed_host_releases_its_solver(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            run(ae, self.site, "plan")
            process = offline_host(ae).process
            with self.assertRaisesRegex(RuntimeError, "exit 7"):
                run(ae, self.site, "solve", "roads.crash")
            # The child alone holds this lock after the host exits. A zombie holds no lock.
            with (self.site / "solver").open() as lock:
                deadline = monotonic() + 3
                while True:
                    try:
                        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
                        break
                    except BlockingIOError:
                        if monotonic() >= deadline:
                            os.killpg(process.pid, 9)
                            self.fail("Solver survived its host")
                        sleep(0.01)

    def test_diagnostics_are_complete_and_do_not_leak_into_next_command(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            host = offline_host(ae)
            command = [ae, "--json", "plan", "diagnostic"]
            result = host.run(command, self.site, command[1:], timeout=10)
            self.assertEqual(result.stderr, "e" * (1 << 17))
            result = host.run(command[:-1], self.site, command[1:-1], timeout=10)
            self.assertEqual(result.stderr, "")

    def test_index_uses_the_same_worker_and_checks_failure(self):
        with fixture_runtime(self.runtime) as private:
            ae = private / "ae"
            result, = run(ae, self.site, "plan")
            (self.site / ".roadways-fixture").touch()
            with patch("fixture.replay_with_tick", return_value=("later", 1)):
                with self.assertRaises(subprocess.CalledProcessError):
                    build_snapshot(private, self.site, "snapshot", self.site / ".ae-world/plans/refusal")
            self.assertEqual(offline_host(ae).process.pid, result["pid"])
            self.assertIn("['OfflineIndex', 'refusal', '1']", (self.site / "calls").read_text())
