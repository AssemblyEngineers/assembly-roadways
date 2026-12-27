"""Exercise meetings in one stale run per offer, including the shared store and fitted grade."""

from collections import Counter, defaultdict
from dataclasses import dataclass
from pathlib import Path
import tempfile

from ae import ROAD_MEMBERS, ROAD_STORE, fingerprint, publish, solve_stale, solved_payload, validate_offer
from capture import planned_cells
from gate_detail import REVISION, Reader
from gate_diff import AIR, HEIGHT, MIN_Y
from gate_index import check_index
from gate_layouts import strips
from gate_roads import ASPHALT, CURB, GROUND, LANES, LINE, WALK

EDGE = "minecraft:light_gray_concrete"


def stale(session, capture, names):
    """Require one complete ordered run, including the earthwork after the roads."""
    answers = solve_stale(session.ae, session.site, session.inputs(capture))
    if tuple(answers) != names:
        raise ValueError(f"Unexpected stale run {list(answers)}")
    return answers


def stage(site, name, answer):
    report = answer["report"]
    if report["stops"] != [] or not report["summary"]:
        raise ValueError(f"Missing or failed checks for {name}")
    if name == "grade":
        members = ("solved",)
        store = ("earthworks", ("grade/ground.aeground",))
    elif name == "meeting":
        members, store = ("solved", "formation"), ROAD_STORE
    else:
        members, store = ROAD_MEMBERS, ROAD_STORE
    moves = validate_offer(site, answer, name, members, name + ".ae", store)
    data = {target.relative_to(site).as_posix(): source.read_bytes() for source, target in moves}
    evidence = {"job": answer["job"], "check": "passed", "summary": report["summary"],
                "design": answer["edit"]["documentChanges"][0]["designFingerprint"],
                "files": {path: fingerprint(value) for path, value in data.items()}}
    return evidence, data, moves


def prepare_meeting(session, capture, meeting):
    """Repeat the entire stale run while its inputs still match, then publish its final store."""
    names = meeting.names
    first = stale(session, capture, names)
    second = stale(session, capture, names)
    jobs = {item["job"] for offers in (first, second) for item in offers.values()}
    if len(jobs) != 2 * len(names):
        raise ValueError("Expected fresh meeting jobs")
    # A later road's store guard covers the preceding offer, not the original store.
    evidence, backups = {}, {}
    with tempfile.TemporaryDirectory(dir=session.site / ".ae") as folder:
        try:
            for name in names:
                one, original, _ = stage(session.site, name, first[name])
                two, repeated, moves = stage(session.site, name, second[name])
                if (not original or original != repeated or one["design"] != two["design"]
                        or one["summary"] != two["summary"]):
                    raise ValueError(f"Changed meeting bytes for {name}")
                for _, target in moves:
                    if target not in backups:
                        backup = Path(folder) / str(len(backups))
                        if target.exists():
                            backup.write_bytes(target.read_bytes())
                        backups[target] = backup
                publish(session.site, moves)
                evidence[name] = [one, two]
        except BaseException:
            for target, backup in backups.items():
                if backup.exists():
                    backup.replace(target)
                else:
                    target.unlink(missing_ok=True)
            raise
    return evidence


def plan_cells(before, directory):
    """Include confirmations and unowned clears when checking uniqueness and predecessors."""
    cells = {}
    for cell in planned_cells(directory):
        at = tuple(cell["at"])
        if at in cells or before.at(at) != cell["from"] or cell["kind"] not in ("confirm", "clear", "write"):
            raise ValueError(f"Invalid meeting plan cell at {at}")
        cells[at] = cell
    return cells


def check_owner(at, cell, name, target):
    owner = cell.get("owner") or {}
    if (owner.get("element") != name or cell.get("co_owners") or cell["kind"] != "write"
            or cell["to"] != target):
        raise ValueError(f"Wrong or missing owner for {name} at {at}")


@dataclass(frozen=True)
class Meeting:
    kind: str
    height: int = 65
    center: int = 40
    end: int = 40

    @property
    def names(self):
        return ("lane", "west", "grade") if self.kind == "handover" else ("lane", "west")

    def footprint(self):
        """The intended flat-ended strips, independent of the saved votes."""
        return strips(self.kind, self.center, self.end)

    def decisions(self, site, before, directory, initial, previous=None):
        """Match the design, the votes and the actual writer of each occupied layer."""
        details = {name: Reader(solved_payload(site, name, "detail")).detail(name)
                   for name in self.names if name != "grade"}
        return self.check_decisions(details, before, plan_cells(before, directory), initial, previous)

    def check_decisions(self, details, before, plan, initial, previous=None):
        votes = defaultdict(dict)
        expected = self.footprint()
        placed = {}
        claims = {}
        prior = {tuple(row["at"]): row for row in previous["keepers"]} if previous else {}
        if details.keys() != expected.keys():
            raise ValueError("Missing road decisions")
        for name, detail in details.items():
            if expected[name] != {p: use for p, (_, use, _) in detail.columns.items()}:
                raise ValueError(f"Unexpected {name} footprint or strips")
            for place, (height, use, winner) in detail.columns.items():
                if height != self.height:
                    raise ValueError(f"Unexpected {name} height at {place}")
                votes[place][name] = (use, winner)
            for at, (action, _, predecessor, target) in detail.cells.items():
                if before.at(at) != predecessor:
                    raise ValueError(f"Changed predecessor for {name} at {at}")
                if action == 0:
                    if at in placed:
                        raise ValueError(f"Duplicate road writer at {at}")
                    placed[at] = (name, target)
            for at, (holding, original) in detail.claims.items():
                # A road can first cover a slope left by the preceding earthwork.
                # The road holds that captured state while the earthwork keeps the site baseline.
                if at in prior:
                    ground = prior[at]["original"]
                    if name != prior[at]["keeper"]:
                        raise ValueError(f"Expected first keeper {prior[at]['keeper']} at {at}, found {name}")
                else:
                    ground = before.at(at) if previous else initial.at(at)
                if at in claims or original != ground:
                    raise ValueError(f"Duplicate or changed original at {at}")
                claims[at] = name, holding, original
        owners = Counter()
        shared = []
        handovers = []
        keepers = []
        for (x, z), choices in sorted(votes.items()):
            winner = min(choices, key=lambda name: (choices[name][0], name != "west"))
            if any(owner != winner for _, owner in choices.values()):
                raise ValueError(f"Roads disagree on the owner at {(x, z)}")
            owners[winner] += 1
            use = choices[winner][0]
            for y in range(self.height, self.height + 1 + int(use == 2)):
                at = x, y, z
                if at not in placed or placed[at][0] != winner:
                    raise ValueError(f"Missing deck writer for {winner} at {at}")
                if at not in claims or claims[at][1] != 0:
                    raise ValueError(f"Missing held original at {at}")
                keeper, _, original = claims[at]
                if at not in prior and keeper != winner:
                    raise ValueError(f"Expected first keeper {winner} at {at}, found {keeper}")
                keepers.append({"at": at, "keeper": keeper, "original": original})
                if keeper != winner:
                    handovers.append({"at": at, "keeper": keeper, "writer": winner})
                _, target = placed.pop(at)
                if at in plan:
                    check_owner(at, plan[at], winner, target)
                elif target != before.at(at):
                    raise ValueError(f"Missing plan owner for {winner} at {at}")
            if len(choices) > 1:
                cell = plan.get((x, self.height, z))
                shared.append({"at": (x, z), "uses": {n: u for n, (u, _) in choices.items()},
                               "owner": winner, "plan_writer": cell["owner"]["element"] if cell else None})
        if placed:
            raise ValueError(f"Extra placed layer at {next(iter(placed))}")
        for at, cell in plan.items():
            name = (cell.get("owner") or {}).get("element")
            if name in details and at not in details[name].cells:
                raise ValueError(f"Undeclared road writer at {at}")
        return {"revision": REVISION, "height": self.height, "columns": len(votes), "winners": dict(owners),
                "shared": shared, "handovers": handovers, "keepers": keepers,
                "continuous": sum(row["at"] in prior for row in keepers)}

    def surface(self, after):
        """Verify all expected blocks, including both sidewalk layers and the full lane mouth."""
        votes = defaultdict(dict)
        for name, columns in self.footprint().items():
            for place, use in columns.items():
                votes[place][name] = use
        lanes = set()
        markings = 0
        for (x, z), choices in votes.items():
            winner = min(choices, key=lambda name: (choices[name], name != "west"))
            use = choices[winner]
            if use == 0:
                lanes.add((x, z))
                blocks = LANES if winner == "west" and choices.get("lane") != 0 else {ASPHALT}
            elif use == 1:
                blocks = {CURB if winner == "west" and self.kind != "ramp" else EDGE}
            else:
                blocks = {WALK}
            base = (x, self.height, z)
            state = after.at(base)
            if state["block"] not in blocks or state["properties"]:
                raise ValueError(f"Wrong surface at {base}")
            if self.kind == "taper" and use == 0:
                expected = LINE if z == 40 and x < 40 and (x - 16) % 6 < 3 else ASPHALT
                if state["block"] != expected:
                    raise ValueError(f"Wrong taper marking at {base}")
            markings += state["block"] == LINE
            top = self.height + int(use == 2)
            if after.at((x, top, z)) != state:
                raise ValueError(f"Wrong raised sidewalk at {(x, top, z)}")
            if after.at((x, MIN_Y, z))["block"] != "minecraft:bedrock":
                raise ValueError(f"Missing bedrock at {(x, MIN_Y, z)}")
            for y in range(MIN_Y + 1, self.height):
                if after.at((x, y, z))["block"] not in GROUND:
                    raise ValueError(f"Missing ground support at {(x, y, z)}")
            for y in range(top + 1, top + 5):
                if after.at((x, y, z)) != AIR:
                    raise ValueError(f"Blocked clearance at {(x, y, z)}")
        if not 0 < markings < len(lanes):
            raise ValueError("Missing or continuous center line")
        return {**connected(lanes, 2 if self.end == 22 else 1), "markings": markings}


def connected(lanes, expected):
    """Count face-connected components, including the intentionally separate withdrawn lane."""
    remaining = set(lanes)
    sizes = []
    while remaining:
        pending = [remaining.pop()]
        count = 0
        while pending:
            x, z = pending.pop()
            count += 1
            for neighbor in ((x - 1, z), (x + 1, z), (x, z - 1), (x, z + 1)):
                if neighbor in remaining:
                    remaining.remove(neighbor)
                    pending.append(neighbor)
        sizes.append(count)
    if len(sizes) != expected:
        raise ValueError(f"Disconnected or unexpectedly joined lanes {sizes}")
    return {"lane_columns": len(lanes), "components": sorted(sizes)}


def restored(session, after, meeting):
    """The pin differs from the level ground by two. Only face neighbors need a one-block slope."""
    initial = session.snapshot(session.result["start"])
    previous = session.snapshot(session.result["steps"][-2]["after"])
    current = set().union(*(p.keys() for p in meeting.footprint().values()))
    neighbors = {(x + dx, z + dz) for x, z in current
                 for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1))}
    shift = (meeting.height - 1 - 64) // 2
    old = set()
    for step in session.result["steps"][:-1]:
        for write in step["writes"]:
            x, _, z = write["at"]
            old.add((x, z))
    vacated = old - current
    slope = vacated & neighbors
    if not vacated or meeting.end == 22 and (46, 26) not in vacated - slope:
        raise ValueError("Missing departed ground")
    changed_back = 0
    slope_changes = 0
    for x, z in sorted(vacated):
        for y in range(MIN_Y, MIN_Y + HEIGHT):
            at = x, y, z
            # The fixture's stone backing stays fixed. Move the donor soil and grass
            # together, including the air above the surface and all block properties.
            original = initial.at(at)
            expected = initial.at((x, y - shift, z)) if (x, z) in slope and 61 <= y <= 65 else original
            if after.at(at) != expected:
                raise ValueError(f"Old ground differs at {at}")
            if previous.at(at) != expected:
                if expected == original:
                    changed_back += 1
                else:
                    slope_changes += 1
    if not changed_back:
        raise ValueError("No old ground returned")
    return {"columns": len(vacated), "slope_columns": len(slope), "slope_top": 64 + shift,
            "cells_checked": len(vacated) * HEIGHT, "changed_back": changed_back,
            "slope_changes": slope_changes}


def verify_meeting(session, after, meeting):
    record = session.result["steps"][-1]
    index = session.finished("index", "verify")
    record["index"] = index
    session.checkpoint()
    drift = session.finished("index", "diff", "--snapshot", after.id)
    record["drift"] = drift
    session.checkpoint()
    try:
        check_index(session.site, record, meeting.names)
    finally:
        session.checkpoint()
    result = {"surface": meeting.surface(after)}
    if record["step"] != "build":
        result["restored_ground"] = restored(session, after, meeting)
    if meeting.kind == "handover":
        probes = [(x, y, 34) for x in (40, 46) for y in (meeting.height, meeting.height + 1)]
        result["mouths"] = [{"at": at, "state": after.at(at)} for at in probes]
    solves = prepare_meeting(session, after, meeting)
    plan, directory = session.plan(after, meeting.names)
    cells = plan_cells(after, directory)
    if any(cell["kind"] != "confirm" for cell in cells.values()):
        raise ValueError("The built meeting would write again")
    decisions = meeting.decisions(session.site, after, directory, session.snapshot(session.result["start"]),
                                  record["decisions"])
    result["settled"] = {"solves": solves, "plan": plan["plan_id"], "writes": 0,
                         "confirms": len(cells), "unchanged": list(meeting.names),
                         "decisions": decisions}
    return result
