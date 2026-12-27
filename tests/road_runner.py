"""Run independent road cases with one result per case and one unittest summary."""

from argparse import ArgumentParser
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from io import StringIO
import json
import os
from pathlib import Path
from statistics import median
from time import monotonic
import unittest


PARTS = ("1/2", "2/2")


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
    default = median(times.values()) if times else 1

    def weight(test):
        return times.get(test.id().rsplit(".", 1)[-1], default)

    groups = [[], []]
    totals = [0, 0]
    for test in sorted(cases(suite), key=lambda test: (-weight(test), test.id())):
        part = 0 if totals[0] <= totals[1] else 1
        groups[part].append(test)
        totals[part] += weight(test)
    return groups


class RoadLoader(unittest.TestLoader):
    def __init__(self, part=None):
        super().__init__()
        self.part = PARTS.index(part) if part is not None else None

    def loadTestsFromModule(self, module, *, pattern=None):
        suite = super().loadTestsFromModule(module, pattern=pattern)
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
        # Resolve every spelling against the class with the installed fixture.
        if hasattr(module, "Roads"):
            name = name.removeprefix("roads.").removeprefix("__main__.")
            if name.startswith("test_"):
                name = "Roads." + name
        return super().loadTestsFromName(name, module)


class RoadRunner(unittest.TextTestRunner):
    workers = 1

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

        def parallel(result):
            remaining = iter(selected)
            active = set()
            with ThreadPoolExecutor(max_workers=self.workers) as pool:
                while True:
                    while len(active) < self.workers and not result.shouldStop:
                        test = next(remaining, None)
                        if test is None:
                            break
                        active.add(pool.submit(run_case, test))
                    if not active:
                        return
                    done, active = wait(active, return_when=FIRST_COMPLETED)
                    for job in done:
                        case, progress = job.result()
                        result.testsRun += case.testsRun
                        for field in ("failures", "errors", "skipped", "expectedFailures", "unexpectedSuccesses"):
                            getattr(result, field).extend(getattr(case, field))
                        self.stream.write(progress)
                        self.stream.flush()

        return super().run(parallel)


def run(argv, module="__main__"):
    parser = ArgumentParser(add_help=False, allow_abbrev=False)
    parser.add_argument("--workers", type=int, default=1)
    parser.add_argument("--part", choices=PARTS, action="append", default=[])
    options, remaining = parser.parse_known_args(argv[1:])
    if options.workers < 1:
        parser.error("--workers must be positive")
    if len(options.part) > 1:
        parser.error("Choose only one --part")

    class Runner(RoadRunner):
        workers = options.workers
        if os.environ.get("ROAD_TEST_TIMINGS") == "1":
            resultclass = TimedResult

    part = options.part[0] if options.part else None
    unittest.main(module=module, argv=[argv[0], *remaining], testRunner=Runner,
                  testLoader=RoadLoader(part))
