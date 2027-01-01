"""Run a manual Roadways gate, or finish a retained sandbox with the down command."""

import argparse
import fcntl
import json
import os
from pathlib import Path
import signal
import subprocess
from uuid import uuid4

from gate_cases import CASES
from gate_engine import Session, prepare_site
from gate_mod import build_mod
from gate_sandbox import GAME, HOST, IMAGE, PRIVATE, Sandbox, reopen
from runtime import PIN, ROOT, sha, validate_runtime

RUNS = ROOT / "build/gate/runs"


def runtime():
    path = Path(os.environ.get("AE_RUNTIME") or Path.home() / PIN["path"]).resolve()
    validate_runtime(path)
    return path


def save(path, result):
    """Evidence contains only selected public fields, never CLI logs, credentials or server files."""
    temporary = path.with_suffix(".tmp")
    with temporary.open("w") as output:
        json.dump(result, output, indent=2)
        output.write("\n")
        output.flush()
        os.fsync(output.fileno())
    temporary.replace(path)


def finish(session, path, result, completed):
    """Keep the private world and server if rollback cannot be verified."""
    result["status"] = "failed"
    save(path, result)
    try:
        session.restore()
        # Record verified restoration before Docker can remove the server.
        result["cleanup_pending"] = True
        save(path, result)
        session.server.stop()
        result.pop("cleanup_pending")
        result["status"] = "passed" if completed else "failed"
    except BaseException as error:
        result["cleanup"] = type(error).__name__
        raise
    finally:
        save(path, result)


def run_gate(args):
    run_id = uuid4().hex
    path = RUNS / run_id / "result.json"
    path.parent.mkdir(parents=True, mode=0o700)
    case = CASES[args.case]
    result = {"status": "failed", "case": args.case, "wrong": args.wrong, "pin": PIN,
              "image": IMAGE, "world": json.loads(case.world.read_bytes()), "box": case.box,
              "settle_ticks": case.settle_ticks, "steps": []}
    save(path, result)
    print("Result", path, flush=True)
    server = None
    session = None
    completed = False
    try:
        installed = runtime()
        mod = build_mod(args.engine, path.parent / "assembly-sync.jar")
        result["sync_sha256"] = sha(mod)
        subprocess.run([ROOT / "gradlew", "--max-workers=4", "fixtureSite"], cwd=ROOT,
                       check=True, timeout=3600)
        server = Sandbox()
        server.create(installed, mod, result["world"], run_id, walk=args.walk)
        mod.unlink()
        result["components"] = prepare_site(case)
        result["settings"] = server.start(case.box)
        result["visitor_mode"] = server.visitor_mode()
        session = Session(installed, server, case, result, lambda: save(path, result))
        session.exercise()
        if args.wrong:
            raise ValueError("The deliberately wrong expectation went undetected")
        completed = True
        if args.leave_up:
            result.update(status="rollback_pending", address=f"{HOST}:{GAME}", cameras=case.cameras)
            save(path, result)
            print("Rollback pending. Visit in " + result["visitor_mode"] + " mode",
                  result["address"], *case.cameras, sep="\n")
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
    if "start" not in result:
        if any((PRIVATE / "site/.ae-world/history/entries").glob("*/receipt.json")):
            raise ValueError("Cannot verify receipts without the initial capture")
        server.stop()
        result.pop("cleanup_pending", None)
        save(path, result)
        print("Removed the interrupted sandbox")
        return
    if result.get("cleanup_pending"):
        if result["restored"]["differences"]:
            raise ValueError("Cannot clean up an unverified rollback")
        server.stop()
        result.pop("cleanup_pending")
        save(path, result)
        print("Finished sandbox cleanup")
        return
    if result["pin"] != PIN or result["case"] not in CASES:
        raise ValueError("Use the same checkout and runtime to finish the gate")
    case = CASES[result["case"]]
    completed = result["status"] == "rollback_pending"
    if completed and (case.stop_designs or result["wrong"] or [step["step"] for step in result["steps"]] != [
            s.name for s in case.steps] or any(step["check"] != "landed"
            or step["comparison"]["differences"] for step in result["steps"])):
        raise ValueError("The retained gate has incomplete results")
    if completed and any(step.meeting and record["verified"]["settled"]["writes"] != 0
                         for step, record in zip(case.steps, result["steps"], strict=True)):
        raise ValueError("The retained meeting did not settle")
    if completed:
        for step, record in zip(case.steps, result["steps"], strict=True):
            if step.junction:
                verified = record.get("verified", {})
                checks = ("settled", "deleted") if step.junction.kind == "withdraw" else ("settled",)
                if any(verified.get(key, {}).get("writes") != 0 for key in checks):
                    raise ValueError("The retained junction did not settle")
            if step.solvers or step.meeting or step.junction:
                edges = record.get("edges", {})
                if not edges.get("paving") or edges.get("open") != []:
                    raise ValueError("The retained gate lacks a passing road edge check")
    session = Session(runtime(), server, case, result, lambda: save(path, result))
    finish(session, path, result, completed)
    print("Restored", result["restored"]["cells"], "cells. Gate", result["status"])


def terminate(signum, frame):
    raise InterruptedError("Gate interrupted by SIGTERM")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    start = commands.add_parser("run")
    start.add_argument("--engine", type=Path, required=True, help="Clean source checkout of the pinned Engine")
    start.add_argument("--case", choices=CASES, default="markers")
    start.add_argument("--leave-up", action="store_true")
    start.add_argument("--walk", action="store_true",
                       help="Join a retained gate on foot in adventure mode")
    start.add_argument("--wrong", action="store_true", help="Expect water in a dry cell and fail")
    commands.add_parser("down")
    args = parser.parse_args()
    if args.command == "run" and args.walk and (not args.leave_up or args.wrong):
        parser.error("--walk requires --leave-up and a passing case without --wrong")
    if args.command == "run" and args.leave_up and CASES[args.case].stop_designs:
        parser.error("The stopped solve has no build to visit")
    RUNS.mkdir(parents=True, exist_ok=True)
    with (RUNS.parent / "active.lock").open("a") as lock:
        try:
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError:
            raise ValueError("A gate is already active") from None
        signal.signal(signal.SIGTERM, terminate)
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
