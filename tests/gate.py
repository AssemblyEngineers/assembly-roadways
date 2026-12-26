"""Run a manual Roadways gate, or finish a retained sandbox with the down command."""

import argparse
import json
import os
from pathlib import Path
import subprocess
from uuid import uuid4

from gate_cases import CASES
from gate_engine import Session, prepare_site
from gate_sandbox import GAME, HOST, IMAGE, Sandbox, reopen
from runtime import PIN, ROOT, sha, validate_runtime

RUNS = ROOT / "build/gate/runs"


def runtime():
    path = Path(os.environ.get("AE_RUNTIME") or Path.home() / PIN["path"]).resolve()
    validate_runtime(path)
    return path


def sync_mod(engine):
    """Take the built mod only from a clean checkout of the runtime's Engine revision."""
    def git(*args):
        return subprocess.check_output(["git", "-C", engine, *args], text=True, timeout=60).strip()

    if git("rev-parse", "HEAD") != PIN["revision"] or git("status", "--porcelain"):
        raise ValueError("Expected a clean checkout of the pinned Engine revision")
    folder = engine / "engine/sync-mod-1.20.1/build/libs"
    mod, = [p for p in folder.glob("assembly-sync-mc1.20.1-*.jar")
            if not p.stem.endswith(("-sources", "-dev"))]
    return mod


def save(path, result):
    """Evidence contains only selected public fields, never CLI logs, credentials or server files."""
    temporary = path.with_suffix(".tmp")
    temporary.write_text(json.dumps(result, indent=2) + "\n")
    temporary.replace(path)


def finish(session, path, result, completed):
    """A failed apply or assertion still gets a rollback attempt before disposal."""
    try:
        session.restore()
        result["status"] = "passed" if completed else "failed"
    finally:
        try:
            session.server.stop()
        except BaseException:
            result["status"] = "failed"
            result["cleanup"] = "failed"
            raise
        finally:
            save(path, result)


def run_gate(args):
    run_id = uuid4().hex
    path = RUNS / run_id / "result.json"
    path.parent.mkdir(parents=True, mode=0o700)
    print("Result", path, flush=True)
    case = CASES[args.case]
    result = {"status": "failed", "case": args.case, "wrong": args.wrong, "pin": PIN,
              "image": IMAGE, "seed": case.seed, "box": case.box, "settle_ticks": case.settle_ticks,
              "steps": []}
    save(path, result)
    server = None
    session = None
    completed = False
    try:
        installed = runtime()
        mod = sync_mod(args.engine)
        result["sync_sha256"] = sha(mod)
        subprocess.run([ROOT / "gradlew", "--max-workers=4", "fixtureSite"], cwd=ROOT,
                       check=True, timeout=3600)
        server = Sandbox()
        server.create(installed, mod, case.seed, run_id)
        result["components"] = prepare_site()
        result["settings"] = server.start(case.box)
        session = Session(installed, server, case, result)
        session.exercise()
        if args.wrong:
            raise ValueError("The deliberately wrong expectation went undetected")
        completed = True
        if args.leave_up:
            result.update(status="rollback_pending", address=f"{HOST}:{GAME}", cameras=case.cameras)
            save(path, result)
            print("Rollback pending. Visit", result["address"], *case.cameras, sep="\n")
            print("Finish with python3 -B tests/gate.py down")
            return
    except BaseException as error:
        result["failure"] = type(error).__name__
        raise
    finally:
        if result["status"] != "rollback_pending":
            if session:
                finish(session, path, result, completed)
            else:
                try:
                    if server:
                        server.stop()
                finally:
                    save(path, result)
    print("Passed. Restored", result["restored"]["cells"], "cells")


def down():
    server, run_id = reopen()
    path = RUNS / run_id / "result.json"
    result = json.loads(path.read_bytes())
    print("Result", path, flush=True)
    if result["status"] != "rollback_pending":
        server.stop()
        print("Removed the interrupted sandbox")
        return
    if result["pin"] != PIN or result["case"] not in CASES:
        raise ValueError("Use the same checkout and runtime to finish the gate")
    case = CASES[result["case"]]
    if (result["wrong"] or [step["step"] for step in result["steps"]] != [s.name for s in case.steps]
            or any(step["check"] != "landed" or step["comparison"]["differences"]
                   for step in result["steps"])):
        raise ValueError("The retained gate has incomplete results")
    session = Session(runtime(), server, case, result)
    result["status"] = "failed"
    finish(session, path, result, True)
    print("Passed. Restored", result["restored"]["cells"], "cells")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    start = commands.add_parser("run")
    start.add_argument("--engine", type=Path, required=True, help="Pinned Engine source with built mod")
    start.add_argument("--case", choices=CASES, default="markers")
    start.add_argument("--leave-up", action="store_true")
    start.add_argument("--wrong", action="store_true", help="Expect water in a dry cell and fail")
    commands.add_parser("down")
    args = parser.parse_args()
    if args.command == "down":
        down()
    else:
        if args.wrong and not CASES[args.case].wrong:
            parser.error("This case has no deliberately wrong expectation")
        run_gate(args)


if __name__ == "__main__":
    try:
        main()
    except (OSError, RuntimeError, ValueError, subprocess.SubprocessError) as error:
        raise SystemExit(str(error)) from None
