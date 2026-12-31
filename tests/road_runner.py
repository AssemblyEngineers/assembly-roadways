"""Run independent road cases with one result per case and one unittest summary."""

from argparse import ArgumentParser
from collections import Counter
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from io import StringIO
import json
import os
from pathlib import Path
from statistics import median
from time import monotonic
import unittest

from fixture_java import close_hosts, fixture_runtime


PARTS = ("1/2", "2/2")


def fixture_suites():
    """Only the named classes own cases. Imported bases supply helpers."""
    from grid import Grid
    from junctions import Junctions
    from marked import Marked
    from roads import Roads
    from roundabouts import Roundabouts
    from routes import Routes
    from tapers import Tapers

    return {Roads: None, Tapers: None, Junctions: None, Marked: "junctions",
            Roundabouts: "roundabouts", Grid: None, Routes: None}


def cases(suite):
    for test in suite:
        if isinstance(test, unittest.TestSuite):
            yield from cases(test)
        else:
            yield test


class TimedResult(unittest.TextTestResult):
    def startTest(self, test):
        super().startTest(test)
        self.started = monotonic()

    def stopTest(self, test):
        elapsed = monotonic() - self.started
        super().stopTest(test)
        self.stream.writeln(f"ROAD_TEST_TIME {test.id()} {elapsed:.3f}")


def split(suite, times):
    """Assign the longest cases first, using the median for new cases."""
    tests = list(cases(suite))
    names = Counter(test.id().rsplit(".", 1)[-1] for test in tests)
    default = median(times.values()) if times else 1

    def weight(test):
        name = test.id().rsplit(".", 1)[-1]
        if names[name] == 1 or test.id().startswith("roads.Roads."):
            return times.get(test.id(), times.get(name, default))
        return times.get(test.id(), default)

    groups = [[], []]
    totals = [0, 0]
    for test in sorted(tests, key=lambda test: (-weight(test), test.id())):
        part = 0 if totals[0] <= totals[1] else 1
        groups[part].append(test)
        totals[part] += weight(test)
    return groups


class RoadLoader(unittest.TestLoader):
    def __init__(self, part=None, suites=None):
        super().__init__()
        self.part = PARTS.index(part) if part is not None else None
        self.suites = suites

    def getTestCaseNames(self, testCaseClass):
        names = super().getTestCaseNames(testCaseClass)
        if self.suites is None:
            return names
        return [name for name in names if name in vars(testCaseClass)]

    def loadTestsFromModule(self, module, *, pattern=None):
        if self.suites is None:
            suite = super().loadTestsFromModule(module, pattern=pattern)
        else:
            suite = self.suiteClass(self.loadTestsFromTestCase(cls) for cls in self.suites)
            ids = [test.id() for test in cases(suite)]
            if len(ids) != len(set(ids)):
                raise ValueError("Duplicate road case IDs")
        if self.part is None:
            return suite
        if self.testNamePatterns:
            raise ValueError("Cannot combine --part with -k")
        times = json.loads(Path(__file__).with_name("road_times.json").read_text())
        groups = split(suite, times)
        return self.suiteClass(groups[self.part])

    def loadTestsFromName(self, name, module=None):
        if self.part is not None:
            raise ValueError("Cannot combine --part with named tests")
        if self.suites is not None:
            return self.named_cases(name)
        # Resolve every spelling against the class with the installed fixture.
        if hasattr(module, "Roads"):
            name = name.removeprefix("roads.").removeprefix("__main__.")
            if name.startswith("test_"):
                name = "Roads." + name
        return super().loadTestsFromName(name, module)

    def named_cases(self, name):
        selector = name.removeprefix("__main__.")
        matches = []
        for cls in self.suites:
            short = cls.__name__
            qualified = f"{cls.__module__}.{cls.__qualname__}"
            if selector in (short, qualified):
                matches.append(self.loadTestsFromTestCase(cls))
                continue
            owner, _, method = selector.rpartition(".")
            if owner in ("", cls.__module__, short, qualified) and method in self.getTestCaseNames(cls):
                matches.append(self.suiteClass([cls(method)]))
        if not matches:
            raise ValueError(f"Unknown road test {name}")
        if len(matches) > 1:
            raise ValueError(f"Ambiguous road test {name}. Use module.Class.method")
        return matches[0]


class RoadRunner(unittest.TextTestRunner):
    workers = 1
    launcher = None

    def run(self, suite):
        selected = unittest.TestSuite(dict.fromkeys(cases(suite)))
        if (self.workers == 1 or self.failfast or self.buffer or self.tb_locals
                or getattr(self, "durations", None) is not None):
            return super().run(selected)

        def run_case(test):
            output = StringIO()
            runner = unittest.TextTestRunner(stream=output, verbosity=self.verbosity,
                                             resultclass=self.resultclass)
            result = runner._makeResult()
            test.run(result)
            return result, output.getvalue()

        def run_selected(result):
            remaining = iter(selected)
            deferred = []
            active = set()
            with ThreadPoolExecutor(max_workers=self.workers) as pool:
                while True:
                    while len(active) < self.workers and not result.shouldStop:
                        test = next(remaining, None)
                        if test is None:
                            break
                        method = getattr(test, test._testMethodName)
                        if getattr(method, "separate_processes", False):
                            deferred.append(test)
                            continue
                        active.add(pool.submit(run_case, test))
                    if not active:
                        break
                    done, active = wait(active, return_when=FIRST_COMPLETED)
                    for job in done:
                        case, progress = job.result()
                        result.testsRun += case.testsRun
                        for field in ("failures", "errors", "skipped", "expectedFailures", "unexpectedSuccesses"):
                            getattr(result, field).extend(getattr(case, field))
                        self.stream.write(progress)
                        self.stream.flush()

            # Joining the pool alone leaves its JVMs alive until fixture exit.
            if deferred and not result.shouldStop:
                close_hosts(self.launcher)
                unittest.TestSuite(deferred).run(result)

        return super().run(run_selected)


def run(argv, module="__main__", *, suites=None, launcher=None):
    parser = ArgumentParser(add_help=False, allow_abbrev=False)
    parser.add_argument("--workers", type=int, default=1)
    parser.add_argument("--part", choices=PARTS, action="append", default=[])
    options, remaining = parser.parse_known_args(argv[1:])
    if options.workers < 1:
        parser.error("--workers must be positive")
    if len(options.part) > 1:
        parser.error("Choose only one --part")

    part = options.part[0] if options.part else None

    class Runner(RoadRunner):
        workers = options.workers
        if part or os.environ.get("ROAD_TEST_TIMINGS") == "1":
            resultclass = TimedResult

    Runner.launcher = launcher
    unittest.main(module=module, argv=[argv[0], *remaining], testRunner=Runner,
                  testLoader=RoadLoader(part, suites))


def run_fixtures(argv, module=None):
    """Install one launcher for the entire run, including all of its workers."""
    runtime, fixture = (Path(arg).resolve() for arg in argv[1:3])
    suites = fixture_suites()
    if module is not None:
        suites = {cls: directory for cls, directory in suites.items() if cls.__module__ == module}
        if not suites:
            raise ValueError(f"Unknown road suite {module}")
    start = 3
    with fixture_runtime(runtime) as private:
        for cls, directory in suites.items():
            cls.runtime = private
            cls.fixture = fixture
            if directory is not None:
                if module is None:
                    cls.output = fixture.parent / directory
                else:
                    cls.output = Path(argv[start]).resolve()
                    start += 1
        run([argv[0], *argv[start:]], suites=suites, launcher=private / "ae")
