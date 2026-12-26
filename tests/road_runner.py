"""Run independent road cases with one result per case and one unittest summary."""

from argparse import ArgumentParser
from concurrent.futures import FIRST_COMPLETED, ThreadPoolExecutor, wait
from io import StringIO
import unittest


def cases(suite):
    for test in suite:
        if isinstance(test, unittest.TestSuite):
            yield from cases(test)
        else:
            yield test


class RoadRunner(unittest.TextTestRunner):
    workers = 1

    def run(self, suite):
        selected = unittest.TestSuite(dict.fromkeys(cases(suite)))
        if (self.workers == 1 or self.failfast or self.buffer or self.tb_locals
                or getattr(self, "durations", None) is not None):
            return super().run(selected)

        def run_case(test):
            output = StringIO()
            runner = unittest.TextTestRunner(stream=output, verbosity=self.verbosity)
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
    options, remaining = parser.parse_known_args(argv[1:])
    if options.workers < 1:
        parser.error("--workers must be positive")

    class Runner(RoadRunner):
        workers = options.workers

    unittest.main(module=module, argv=[argv[0], *remaining], testRunner=Runner,
                  testLoader=unittest.TestLoader())
