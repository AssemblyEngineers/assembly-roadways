"""Run the pinned CLI with JSON events in an offline fixture."""

import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
from urllib.parse import unquote, urlsplit


def run(ae, site, *args, expect=0):
    result = subprocess.run(
        [ae, "--json", *args], cwd=site, capture_output=True, text=True, timeout=600
    )
    if result.returncode != expect or not result.stdout.strip():
        raise AssertionError(
            f"{args} returned {result.returncode}, expected {expect}\n"
            f"{result.stdout}\n{result.stderr}"
        )
    return [json.loads(line) for line in result.stdout.splitlines()]


def solve_stale(ae, site, inputs):
    events = run(ae, site, "solve", "--stale", *inputs)
    if events[-1]["event"] != "finished" or events[-1].get("pending"):
        raise AssertionError(events[-1])
    names = [event["element"] for event in events if event["event"] == "job"]
    if len(names) != len(set(names)):
        raise AssertionError(f"Repeated solve in one run: {names}")
    return dict(zip(names, events[-1]["review"], strict=True))


def plan(ae, site, inputs):
    event = run(ae, site, "plan", *inputs)[-1]
    if event["event"] != "finished" or event["findings"]:
        raise AssertionError(event)
    return site / event["path"]


def accept(site, result, element, members, design=None):
    """Accept a closed-file offer only after checking all of its paths and fingerprints."""
    site = site.resolve(strict=True)
    if result["outcome"] != "done" or result["refused"] is not None:
        raise ValueError(f"Unsuccessful solve for {element}")
    if not re.fullmatch("[0-9a-f]{64}", result["job"]):
        raise ValueError("Invalid solver job")
    if isinstance(members, str):
        members = (members,)
    stage = site / ".ae/jobs" / result["job"]
    source = site / (design or element + ".ae")
    moves = []
    changes = result["edit"]["documentChanges"]
    for index, (member, change) in enumerate(zip(members, changes, strict=True)):
        if change["kind"] != "solvedFile" or change["version"] is not None:
            raise ValueError("Expected a closed solved file")
        if not all(re.fullmatch("[a-z][a-z0-9_]*", name) for name in (element, member)):
            raise ValueError("Invalid solved member name")
        staged = stage / ("solution." + member if index else "solution")
        target = site / "data/solved" / (element + "." + member)
        check_path(change["designUri"], source)
        check_path(change["oldUri"], staged)
        check_path(change["newUri"], target)
        payload = staged.read_bytes()
        previous = fingerprint(target.read_bytes()) if target.exists() else None
        if (fingerprint(source.read_bytes()) != change["designFingerprint"]
                or fingerprint(payload) != change["solutionFingerprint"]
                or previous != change["previousFingerprint"]):
            raise ValueError(f"Changed solve inputs or offer for {target}")
        moves.append((staged, target))
    for staged, target in moves:
        target.parent.mkdir(parents=True, exist_ok=True)
        staged.replace(target)


def check_path(uri, expected):
    parts = urlsplit(uri)
    if (parts.scheme != "file" or parts.netloc or parts.query or parts.fragment
            or Path(unquote(parts.path)) != expected or expected.resolve() != expected):
        raise ValueError(f"Expected local offer for {expected}")


def fingerprint(data):
    return "sha256:" + hashlib.sha256(data).hexdigest()


def solved_payload(site, element, member):
    data = (site / "data/solved" / (element + "." + member)).read_bytes()
    if not data.startswith(b"AEJOBDAT\1") or len(data) < 13:
        raise ValueError("Invalid solved header")
    start = 13 + struct.unpack_from(">I", data, 9)[0]
    if start > len(data):
        raise ValueError("Truncated solved header")
    return data[start:]
