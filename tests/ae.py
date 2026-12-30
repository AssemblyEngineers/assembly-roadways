"""Run the pinned CLI with JSON events in an offline fixture."""

import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile
from urllib.parse import unquote, urlsplit

from fixture_java import offline_host


def offline(args):
    """Only commands used with saved captures and local jars can use the host."""
    if args[:2] == ("component", "add"):
        files = args[2:]
        return bool(files) and len(files) % 2 == 0 and all(name == "--file" for name in files[::2])
    return bool(args) and (args[0] in ("plan", "solve", "check", "fmt")
                           or args[:2] == ("index", "diff"))


def run(ae, site, *args, expect=0, timeout=600):
    command = [ae, "--json", *args]
    host = offline_host(ae) if offline(args) else None
    if host is None:
        result = subprocess.run(command, cwd=site, capture_output=True, text=True, timeout=timeout)
    else:
        result = host.run(command, site, command[1:], timeout=timeout)
    if result.returncode != expect or not result.stdout.strip():
        raise AssertionError(
            f"{args} returned {result.returncode}, expected {expect}\n"
            f"{result.stdout}\n{result.stderr}"
        )
    return [json.loads(line) for line in result.stdout.splitlines()]


class Review(dict):
    """The entire ordered preview, with its selectors, awaiting acceptance."""

    def __init__(self, ae, site, inputs, names, offers, *, timeout=600):
        super().__init__(zip(names, offers, strict=True))
        self.ae = ae
        self.site = site
        self.inputs = inputs
        self.timeout = timeout

    def check(self):
        checked_review(self.ae, self.site, self.inputs, list(self.values()), timeout=self.timeout)


class ReviewRefused(ValueError):
    """The Engine declined a guarded solve review."""


def checked_review(ae, site, inputs, offers, *, timeout=600):
    """Check a complete review and report whether it has guards."""
    if not offers:
        return False
    if any(offer["edit"].keys() != {"documentChanges"} for offer in offers):
        raise ValueError("Unexpected solve edit fields")
    guards = [offer["edit"]["documentChanges"][-1] for offer in offers]
    if all(guard["kind"] != "solveGuard" for guard in guards):
        for offer in offers:
            require_ordinary(site, offer)
        return False

    digest = guards[0].get("fingerprint", "")
    if not re.fullmatch("sha256:[0-9a-f]{64}", digest):
        raise ValueError("Invalid solve guard fingerprint")
    for offer, guard in zip(offers, guards, strict=True):
        if guard != {"kind": "solveGuard", "version": 1, "job": offer["job"], "fingerprint": digest}:
            raise ValueError("Incomplete or mismatched solve guard")
    request = json.dumps({"offers": offers, "open": {}})
    result = subprocess.run([ae, "--json", "check-solve", *inputs], cwd=site, input=request,
                            text=True, capture_output=True, timeout=timeout)
    verdict = json.loads(result.stdout)
    if result.returncode == 1 and verdict.get("event") == "refused" and verdict.get("reason"):
        raise ReviewRefused(verdict["reason"])
    if result.returncode != 0 or verdict != {"event": "approved", "fingerprint": digest}:
        raise ValueError(f"Unapproved solve review {verdict}")

    return True


def require_ordinary(site, offer):
    """A retained guarded job cannot become ordinary by dropping its final operation."""
    job = offer["job"]
    if not re.fullmatch("[0-9a-f]{64}", job):
        raise ValueError("Invalid solver job")
    evidence = f".ae/jobs/{job}/evidence.json"
    site = Path(site)
    if (evidence in offer.get("files", ()) or (site / evidence).exists() or (site / evidence).is_symlink()
            or any(change["kind"] == "solveGuard" or
                   change["kind"] == "solvedFile" and change["newUri"].endswith(".detail")
                   for change in offer["edit"]["documentChanges"])):
        raise ValueError("Missing solve guard for retained review")


def accept_surveys(ae, site, inputs, answers):
    """Validate every marker destination before publishing the whole review in one transaction."""
    checked_review(ae, site, inputs, list(answers.values()))
    moves = []
    for name, offer in answers.items():
        moves.extend(_reviewed_moves(site, offer, name, "survey"))
    publish(site, moves)


def solve_stale(ae, site, inputs, pending=(), *, timeout=600):
    events = run(ae, site, "solve", "--stale", *inputs, timeout=timeout)
    if events[-1]["event"] != "finished" or tuple(events[-1].get("pending", ())) != pending:
        raise AssertionError(events[-1])
    names = [event["element"] for event in events if event["event"] == "job"]
    if len(names) != len(set(names)):
        raise AssertionError(f"Repeated solve in one run: {names}")
    return Review(ae, site, inputs, names, events[-1]["review"], timeout=timeout)


def plan(ae, site, inputs):
    event = run(ae, site, "plan", *inputs)[-1]
    if event["event"] != "finished" or event["findings"]:
        raise AssertionError(event)
    return site / event["path"]


ROAD_MEMBERS = ("detail", "formation", "solved")
ROAD_STORE = ("roadways", ("ground.aer", "ground.aeground"))


def accept(site, result, element, members, design=None, store=None, *, guard=None):
    """Accept a closed-file offer only after checking all of its paths and fingerprints."""
    moves = validate_offer(site, result, element, members, design, store, guard=guard)
    publish(site, moves)


def validate_offer(site, result, element, members, design=None, store=None, *, guard=None):
    """Validate a singleton, checking its complete guard before reading staged bytes."""
    if guard is None:
        require_ordinary(site, result)
    else:
        checked_review(guard[0], site, guard[1], [result])
    return _reviewed_moves(site, result, element, members, design, store)


def _reviewed_moves(site, result, element, members, design=None, store=None):
    """Resolve one operation inside a review already checked as a complete set."""
    site = site.resolve(strict=True)
    if result["outcome"] != "done" or result["refused"] is not None:
        raise ValueError(f"Unsuccessful solve for {element}")
    if not re.fullmatch("[0-9a-f]{64}", result["job"]):
        raise ValueError("Invalid solver job")
    if isinstance(members, str):
        members = (members,)
    stage = site / ".ae/jobs" / result["job"]
    source = site / (design or element + ".ae")
    if source.parent != site or source.suffix != ".ae":
        raise ValueError(f"Unexpected design {source}")
    moves = []
    changes = result["edit"]["documentChanges"]
    guarded = changes[-1]["kind"] == "solveGuard"
    if guarded:
        changes = changes[:-1]
    if changes[-1]["kind"] == "designFile":
        if not guarded:
            raise ValueError("A design edit needs a guarded review")
        change = changes[-1]
        check_path(change["uri"], source)
        if change["version"] is not None or change["fingerprint"] != fingerprint(source.read_bytes()):
            raise ValueError("Changed design for member edit")
        # The guarded check matches this complete text against the exact offered splices.
        evidence = json.loads((stage / "evidence.json").read_bytes())
        if set(evidence["after"]) != {source.name}:
            raise ValueError("Unexpected design in guarded review")
        moves.append((evidence["after"][source.name].encode(), source))
        changes = changes[:-1]
    if len(changes) != len(members) + int(store is not None):
        raise ValueError("Unexpected solved file or store offer")
    for index, (member, change) in enumerate(zip(members, changes[:len(members)], strict=True)):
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
    if store is not None:
        moves.extend(store_moves(site, stage, changes[0], changes[-1], *store))
    return moves


def publish(site, moves):
    """Keep the offer staged and restore earlier targets if an offline replacement fails."""
    publish_groups(site, (moves,))


def publish_review(site, review, prepare):
    """Check once at acceptance. Later jobs see earlier writes, with one rollback for the set."""
    if site.resolve() != review.site.resolve():
        raise ValueError("Review belongs to a different site")
    review.check()
    publish_groups(site, (prepare(site, name, offer) for name, offer in review.items()))


def publish_groups(site, groups):
    """Validate each group against earlier writes and restore only successful replacements."""
    backups = {}
    with tempfile.TemporaryDirectory(dir=site.resolve(strict=True) / ".ae") as folder:
        copies = Path(folder)
        try:
            for moves in groups:
                for i, (staged, target) in enumerate(moves):
                    data = staged if isinstance(staged, bytes) else staged.read_bytes()
                    (copies / f"new{i}").write_bytes(data)
                for i, (_, target) in enumerate(moves):
                    backup = backups.get(target)
                    if backup is None:
                        backup = copies / f"old{len(backups)}"
                        if target.exists():
                            backup.write_bytes(target.read_bytes())
                    target.parent.mkdir(parents=True, exist_ok=True)
                    (copies / f"new{i}").replace(target)
                    backups[target] = backup
        except BaseException:
            for target, backup in reversed(list(backups.items())):
                if backup.exists():
                    backup.replace(target)
                else:
                    target.unlink(missing_ok=True)
            raise


def store_moves(site, stage, primary, offer, component, expected):
    """Pin the complete store and both the design and the primary solved file."""
    directory = "data/stores/" + component
    if (offer["kind"] != "solverStore" or offer["directory"] != directory
            or not re.fullmatch("[a-z][a-z0-9_]*", component)
            or any(offer[key] != primary[key] for key in ("designFingerprint", "solutionFingerprint"))):
        raise ValueError("Unexpected solver store offer")
    root = site / directory
    if root != root.resolve() or store_digest(root) != offer["fingerprint"]:
        raise ValueError(f"Changed solver store {root}")

    moves = []
    for change in offer["files"]:
        name = change["path"]
        if name not in expected or not re.fullmatch(r"(?:[a-z][a-z0-9_]*/)?[a-z][a-z0-9_]*(?:\.[a-z0-9_]+)?", name):
            raise ValueError(f"Unexpected store file {name}")
        staged = stage / "store" / name
        target = root / name
        check_path(change["oldUri"], staged)
        check_path(change["newUri"], target)
        if fingerprint(staged.read_bytes()) != change["fingerprint"]:
            raise ValueError(f"Changed staged file {staged}")
        moves.append((staged, target))
    if sorted(target.relative_to(root).as_posix() for _, target in moves) != sorted(expected):
        raise ValueError("Incomplete or repeated solver store offer")
    return moves


def store_digest(root):
    """The Engine hashes all directory markers and file fingerprints by their relative paths."""
    entries = []
    for child in sorted(root.glob("*")):
        if child.is_symlink():
            raise ValueError(f"Unexpected link in {root}")
        if child.is_dir():
            entries.append([child.name + "/", None])
            files = sorted(child.iterdir())
        else:
            files = [child]
        for file in files:
            if file.is_symlink() or not file.is_file():
                raise ValueError(f"Unexpected store path {file}")
            entries.append([file.relative_to(root).as_posix(), fingerprint(file.read_bytes())])
    return fingerprint(json.dumps(sorted(entries), separators=(",", ":"), ensure_ascii=False).encode())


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
