"""Run the pinned CLI with JSON events in an offline fixture."""

import hashlib
import json
from pathlib import Path
import re
import struct
import subprocess
import tempfile
from urllib.parse import unquote, urlsplit

from fixture_java import engine_environment, offline_host


def offline(args):
    """Only commands used with saved captures and local jars can use the host."""
    if args[:2] == ("component", "add"):
        files = args[2:]
        return bool(files) and len(files) % 2 == 0 and all(name == "--file" for name in files[::2])
    return bool(args) and (args[0] in ("plan", "solve", "check", "fmt")
                           or args[:2] == ("index", "diff"))


def run(ae, site, *args, expect=0, timeout=600):
    if (args[:1] == ("plan",) or args[:2] == ("solve", "--stale")) and "--assembly" not in args:
        args = (args[0], "--assembly", "roads", *args[1:])
    elif args[:1] == ("solve",) and len(args) > 1 and not args[1].startswith("--") and "." not in args[1]:
        args = ("solve", "roads." + args[1], *args[2:])
    elif args[:1] == ("fmt",):
        args = ("fmt", *("roads/" + name if not name.startswith(("-", "roads/")) else name
                         for name in args[1:]))
    command = [ae, "--json", *args]
    host = offline_host(ae) if offline(args) else None
    if host is None:
        result = subprocess.run(command, cwd=site, env=engine_environment(), capture_output=True,
                                text=True, timeout=timeout)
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


def checked_review(ae, site, inputs, offers, *, timeout=600, guard_kind="solveGuard"):
    """Check a complete solve review or a single guarded survey."""
    if not offers:
        return False
    if any(offer["edit"].keys() != {"documentChanges"} for offer in offers):
        raise ValueError("Unexpected solve edit fields")
    guards = [offer["edit"]["documentChanges"][-1] for offer in offers]
    if any(guard["kind"] != guard_kind for guard in guards):
        if guard_kind == "surveyGuard":
            raise ValueError("Missing survey guard for world review")
        raise ValueError("Missing solve guard for world review")

    digest = guards[0].get("fingerprint", "")
    if not re.fullmatch("sha256:[0-9a-f]{64}", digest):
        raise ValueError("Invalid solve guard fingerprint")
    for offer, guard in zip(offers, guards, strict=True):
        if guard != {"kind": guard_kind, "version": 1, "job": offer["job"], "fingerprint": digest}:
            raise ValueError("Incomplete or mismatched solve guard")
    request = json.dumps({"offers": offers, "open": {}})
    result = subprocess.run([ae, "--json", "check-solve", *inputs], cwd=site,
                            env=engine_environment(), input=request,
                            text=True, capture_output=True, timeout=timeout)
    verdict = json.loads(result.stdout)
    if result.returncode == 1 and verdict.get("event") == "refused" and verdict.get("reason"):
        raise ReviewRefused(verdict["reason"])
    if result.returncode != 0 or verdict != {"event": "approved", "fingerprint": digest}:
        raise ValueError(f"Unapproved solve review {verdict}")

    return True


def binding_move(site, offer):
    """Verify a job's copy of the complete binding table against the checked review."""
    job = offer["job"]
    if not re.fullmatch("[0-9a-f]{64}", job):
        raise ValueError("Invalid solver job")
    changes = offer["edit"]["documentChanges"]
    if len(changes) < 3 or changes[-2].get("kind") != "solutionBindings":
        raise ValueError("Missing solution bindings")
    change = changes[-2]
    staged = site / ".ae-world/jobs" / job / "bindings.json"
    target = site / ".ae-world/bindings/roads.json"
    check_path(change["oldUri"], staged)
    check_path(change["newUri"], target)
    previous = fingerprint(target.read_bytes()) if target.exists() else None
    if (change.keys() != {"kind", "oldUri", "newUri", "previousFingerprint", "fingerprint"}
            or change["previousFingerprint"] != previous
            or change["fingerprint"] != fingerprint(staged.read_bytes())):
        raise ValueError("Changed solution bindings")
    return staged, target


def accept_surveys(ae, site, inputs, answers):
    """Validate every marker destination before publishing the whole review in one transaction."""
    checked_review(ae, site, inputs, list(answers.values()))
    moves = []
    for name, offer in answers.items():
        moves.extend(_reviewed_moves(site, offer, name, "survey"))
    publish(site, moves, answers.values())


def local(name):
    """Check the full identity before comparing it with a local design or extension payload."""
    if not re.fullmatch(r"roads\.[a-z][a-z0-9_]*", name):
        raise ValueError(f"Expected an element in roads, got {name}")
    return name.split(".")[1]


def solve_stale(ae, site, inputs, pending=(), *, timeout=600):
    events = run(ae, site, "solve", "--stale", *inputs, timeout=timeout)
    if events[-1]["event"] != "finished" or tuple(map(local, events[-1].get("pending", ()))) != pending:
        raise AssertionError(events[-1])
    names = [local(event["element"]) for event in events if event["event"] == "job"]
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
    publish(site, moves, [result])


def validate_offer(site, result, element, members, design=None, store=None, *, guard=None):
    """Validate a singleton, checking its complete guard before reading staged bytes."""
    if guard is None:
        raise ValueError("Missing solve guard for world review")
    checked_review(guard[0], site, guard[1], [result])
    binding_move(site.resolve(strict=True), result)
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
    stage = site / ".ae-world/jobs" / result["job"]
    source = site / "roads" / (design or element + ".ae")
    if source.parent != site / "roads" or source.suffix != ".ae" or source.name == "assembly.ae":
        raise ValueError(f"Unexpected design {source}")
    moves = []
    changes = result["edit"]["documentChanges"]
    if [change["kind"] for change in changes[-2:]] != ["solutionBindings", "solveGuard"]:
        raise ValueError("Missing guarded solution bindings")
    changes = changes[:-2]
    if changes[-1]["kind"] == "designFile":
        change = changes[-1]
        check_path(change["uri"], source)
        if change["version"] is not None or change["fingerprint"] != fingerprint(source.read_bytes()):
            raise ValueError("Changed design for member edit")
        # The guarded check matches this complete text against the exact offered splices.
        evidence = json.loads((stage / "evidence.json").read_bytes())
        path = source.relative_to(site).as_posix()
        if set(evidence["after"]) != {path}:
            raise ValueError("Unexpected design in guarded review")
        moves.append((evidence["after"][path].encode(), source))
        changes = changes[:-1]
    if len(changes) != len(members) + int(store is not None):
        raise ValueError("Unexpected solved file or store offer")
    for index, (member, change) in enumerate(zip(members, changes[:len(members)], strict=True)):
        if change["kind"] != "solvedFile" or change["version"] is not None:
            raise ValueError("Expected a closed solved file")
        if not all(re.fullmatch("[a-z][a-z0-9_]*", name) for name in (element, member)):
            raise ValueError("Invalid solved member name")
        staged = stage / ("solution." + member if index else "solution")
        target = site / "roads/data/solved" / (element + "." + member)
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


def publish(site, moves, offers):
    """Keep the offer staged and restore earlier targets if an offline replacement fails."""
    publish_groups(site, (moves,), offers)


def publish_review(site, review, prepare):
    """Check once at acceptance. Later jobs see earlier writes, with one rollback for the set."""
    if site.resolve() != review.site.resolve():
        raise ValueError("Review belongs to a different world")
    review.check()
    groups = (prepare(site, name, offer) for name, offer in review.items())
    publish_groups(site, groups, review.values())


def publish_groups(site, groups, offers):
    """Validate each group against earlier writes and restore only successful replacements."""
    site = site.resolve(strict=True)
    offers = list(offers)
    if not offers:
        return
    bindings = [binding_move(site, offer) for offer in offers]
    table = bindings[0][0].read_bytes()
    if any(staged.read_bytes() != table for staged, _ in bindings):
        raise ValueError("Inconsistent solution bindings")

    def with_bindings():
        yield from groups
        # Check the prior table again immediately before replacing it.
        staged, target = binding_move(site, offers[0])
        if staged.read_bytes() != table:
            raise ValueError("Changed solution bindings")
        yield [(table, target)]

    backups = {}
    created = []
    with tempfile.TemporaryDirectory(dir=site / ".ae-world") as folder:
        copies = Path(folder)
        try:
            for moves in with_bindings():
                for i, (staged, target) in enumerate(moves):
                    data = staged if isinstance(staged, bytes) else staged.read_bytes()
                    (copies / f"new{i}").write_bytes(data)
                for i, (_, target) in enumerate(moves):
                    backup = backups.get(target)
                    if backup is None:
                        backup = copies / f"old{len(backups)}"
                        if target.exists():
                            backup.write_bytes(target.read_bytes())
                    missing = []
                    parent = target.parent
                    while not parent.exists():
                        missing.append(parent)
                        parent = parent.parent
                    for directory in reversed(missing):
                        directory.mkdir()
                        created.append(directory)
                    (copies / f"new{i}").replace(target)
                    backups[target] = backup
        except BaseException:
            for target, backup in reversed(list(backups.items())):
                if backup.exists():
                    backup.replace(target)
                else:
                    target.unlink(missing_ok=True)
            for directory in reversed(created):
                directory.rmdir()
            raise


def store_moves(site, stage, primary, offer, component, expected):
    """Pin the complete store and both the design and the primary solved file."""
    directory = "roads/data/stores/" + component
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
    data = (site / "roads/data/solved" / (element + "." + member)).read_bytes()
    if not data.startswith(b"AEJOBDAT\1") or len(data) < 13:
        raise ValueError("Invalid solved header")
    start = 13 + struct.unpack_from(">I", data, 9)[0]
    if start > len(data):
        raise ValueError("Truncated solved header")
    return data[start:]
