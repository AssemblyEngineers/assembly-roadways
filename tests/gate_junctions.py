"""Check the published junction, transaction and full capture using the same rules offline and live."""

from collections import Counter, defaultdict
from dataclasses import dataclass
import json
from pathlib import Path
import tempfile

from ae import local, fingerprint, solved_payload
from gate_diff import AIR, DIMENSION, compare
from gate_index import live_index
from gate_meetings import connected, plan_cells, prepare_meeting
from gate_roads import ASPHALT, CURB, LINE, WALK


def check_receipt(site, record, before):
    """Match each request cell and its predecessor to the checkpointed plan."""
    folder = site / ".ae-world/history/entries" / record["receipt"]
    receipt = json.loads((folder / "receipt.json").read_bytes())
    data = (folder / "request.json").read_bytes()
    request = json.loads(data)
    result = receipt["result"]
    count = len(record["writes"])
    if (receipt["kind"] != "apply" or receipt["state"] != "done"
            or receipt["receipt_id"] != record["receipt"] or receipt["plan_id"] != record["plan"]
            or receipt["request"] != fingerprint(data) or result["request"] != receipt["request"]
            or result["state"] != "done" or result["cells"] != count or result["written"] != count
            or request["dimension"] != DIMENSION or request["key"] != result["key"]):
        raise ValueError("Unexpected junction receipt")
    expected = {tuple(row["at"]): row["to"] for row in record["writes"]}
    for unit in request["units"]:
        for cell in unit:
            at = tuple(cell["at"])
            if cell["expect"] != before.at(at) or expected.pop(at, None) != cell["write"]:
                raise ValueError(f"Unexpected junction request cell at {at}")
    if expected:
        raise ValueError("Missing junction request cells")
    return {"request": receipt["request"], "cells": count}


def check_index(session, record, after, names):
    """Unchanged cells keep their previous index owner even when the design writer changes."""
    index = session.finished("index", "verify")
    drift = session.finished("index", "diff", "--snapshot", after.id)
    owners = live_index(session.site, index, names)
    if (index["receipt"] != record["receipt"] or drift["verdict"] != "agrees"
            or drift["read"] != len(owners)):
        raise ValueError("Incomplete junction ownership check")
    expected = {tuple(row["at"]): row["owner"] for row in record["decisions"]["owners"]}
    if owners != expected:
        raise ValueError("Unexpected live junction owners")
    record.update(index=index, drift=drift, live_index={"records": len(owners),
                  "owners": dict(Counter(owners.values())), "retired": index["records"] - len(owners)})


def check_crosswalk(site, answer, center=(28, 65, 40), name="lane"):
    """Pin three complete bars to the three walked stations."""
    from marked import paint, station_bands

    cx, y, cz = center
    stripes = {(cx + dx, y, cz + dz) for dx in (-1, 0, 1) for dz in (-2, 0, 2)}
    if answer.center != center or paint(answer) != stripes or answer.fittings:
        raise ValueError("Unexpected mid-block crossing")
    stations, bands = station_bands(site, name)
    middle = stations.index(answer.center)
    indices = {index for index, band in bands.items() if stripes.intersection(band)}
    if indices != {middle - 1, middle, middle + 1}:
        raise ValueError("The stripes missed the crossing")
    if any(answer.columns[at].top != y for at in stripes):
        raise ValueError("Raised stripe at the crossing")
    return {"stations": [stations[index] for index in sorted(indices)], "stripes": sorted(stripes)}


def check_arms(site, answer, kind, center=(48, 65, 48), names=("west", "lane")):
    """Use the marked and roundabout fixture checks on the published solution, without setup."""
    from marked import SHAPES, SIGN, VECTORS, paint
    from roundabouts import Ring, Roundabouts

    checks = Roundabouts()
    checks.site = site
    if answer.center != center or answer.drive_on != 0:
        raise ValueError("Unexpected junction center or traffic side")
    evidence = {}
    if kind == "signals":
        if answer.radius != 10:
            raise ValueError("Unexpected crossing radius")
        arms = checks.check_arms(answer, SHAPES[0], "right", True, names)
        if len(arms) != 4:
            raise ValueError("Expected four arriving sides")
        evidence["stop_lines"] = 4
    else:
        if answer.radius != 18:
            raise ValueError("Unexpected roundabout radius")
        ring = Ring(8, 5, 2, min(names), splitter=1, rim=2)
        lanes = checks.check_bands(answer, ring)
        if checks.check_mouths(answer, names, ring, lanes) != 4:
            raise ValueError("Expected four roundabout mouths")
        stripes, origins = set(), set()
        cx, y, cz = center
        for turn, (dx, dz) in enumerate(VECTORS):
            for distance in range(19, 22):
                for offset in (-3, -1, 1, 3):
                    stripes.add((cx + distance * dx + offset * dz, y, cz + distance * dz - offset * dx))
            origin = (cx + 23 * dx + 4 * dz, y + 1, cz + 23 * dz - 4 * dx)
            checks.check_part(answer, origin, turn, "sign_post", SIGN)
            origins.add(origin)
        if paint(answer) != stripes or {f.origin for f in answer.fittings.values()} != origins:
            raise ValueError("Unexpected roundabout signs or stripes")
        evidence["annulus"] = connected(lanes, 1)
        evidence["bands"] = dict(Counter(column.strip for column in answer.columns.values()))
    models = sorted({(f.origin, f.turn) for f in answer.fittings.values()})
    if len(models) != 4 or {turn for _, turn in models} != set(range(4)):
        raise ValueError("Missing model turn")
    return {**evidence, "arrivals": 4, "stripes": sorted(paint(answer)), "models": models,
            "fittings": sorted(answer.fittings)}


def check_streets(votes, junction):
    """Independently map the two 13-wide strips, including the shared plain crossing."""
    for name in ("lane", "west"):
        expected = {}
        for distance in range(8, 89):
            for offset in range(-6, 7):
                at = (48 + offset, 65, distance) if name == "lane" else (distance, 65, 48 + offset)
                expected[at] = int(abs(offset) > 3) + int(abs(offset) > 4)
        actual = {at: choices[name][0] for at, choices in votes.items() if name in choices}
        if actual != expected:
            raise ValueError(f"Unexpected strip map for {name}")
    for at, choices in votes.items():
        winner = "meeting" if at in junction else min(choices, key=lambda n: (choices[n][0], n))
        if any(owner != winner for _, owner in choices.values()):
            raise ValueError(f"Unexpected crossing winner at {at}")


def state(pair):
    block, properties = pair
    return {"block": block, "properties": properties}


def check_street_surface(at, name, use, choices, target):
    """The two street lines count three painted and three unpainted stations from their starts."""
    x, _, z = at
    distance, offset = (88 - z, x - 48) if name == "lane" else (x - 8, z - 48)
    if use == 0:
        crossing = sum(value == 0 for value, _ in choices.values()) > 1
        expected = LINE if not crossing and offset == 0 and distance % 6 < 3 else ASPHALT
    else:
        expected = CURB if use == 1 else WALK
    if target != {"block": expected, "properties": {}}:
        raise ValueError(f"Wrong street surface at {at}")


@dataclass(frozen=True)
class Junction:
    kind: str

    @property
    def names(self):
        if self.kind == "crosswalk":
            return ("lane", "meeting")
        return ("lane", "west") if self.kind == "plain" else ("lane", "west", "meeting")

    def decisions(self, session, before, directory, settled=False):
        """Reconcile the standing pins and declared writes with the original ground and plan."""
        from junctions import read_junction, rows
        from roads import columns, handover

        site = session.site
        initial = session.snapshot(session.result["start"])
        plan = plan_cells(before, directory)
        if json.loads((directory / "manifest.json").read_bytes()).get("releases"):
            raise ValueError("Unexpected release of a built element")
        if settled and any(cell["kind"] != "confirm" for cell in plan.values()):
            raise ValueError("The built junction would write again")
        votes, declared, claims, deck = defaultdict(dict), {}, {}, {}
        junction = {}
        evidence = {}
        for name in self.names:
            formation = solved_payload(site, name, "formation")
            if name == "meeting":
                answer = read_junction(solved_payload(site, name, "solved"), formation)
                junction = answer.columns
                cells, held = answer.cells, answer.claims
                if self.kind == "withdraw":
                    if answer.center or junction or answer.fittings:
                        raise ValueError("The withdrawn junction is still standing")
                else:
                    evidence = check_crosswalk(site, answer) if self.kind == "crosswalk" else check_arms(
                        site, answer, self.kind)
                for at, column in junction.items():
                    deck[at] = (name, column.use, column.top)
            else:
                detail = solved_payload(site, name, "detail")
                cells, held = handover(detail)
                pins = set()
                for (x, z), (_, y, use, winner) in columns(detail):
                    at = x, y, z
                    votes[at][name] = (use, winner)
                    if winner == name:
                        if at in deck or y != 65:
                            raise ValueError(f"Unexpected road deck at {at}")
                        deck[at] = (name, use, y + int(use == 2))
                        pins.add(at)
                if pins != {(x, y + 1, z) for x, z, y, _, _ in rows(formation)}:
                    raise ValueError(f"Unexpected standing pins for {name}")
            for at, (action, prior, target) in cells.items():
                if at in declared or state(prior) != before.at(at) or action not in (0, 2):
                    raise ValueError(f"Unexpected declaration at {at}")
                declared[at] = (name, action, state(target))
            for at, (holding, original) in held.items():
                if at in claims or state(original) != initial.at(at):
                    raise ValueError(f"Changed original ground at {at}")
                claims[at] = (name, holding)

        if self.kind != "crosswalk":
            check_streets(votes, junction)
        if any(owner != "meeting" for at in junction for _, owner in votes.get(at, {}).values()):
            raise ValueError("Roads disagree on the junction footprint")
        if not votes.keys() <= deck.keys():
            raise ValueError("Missing road deck")
        lanes = set()
        standing = set()
        for (x, y, z), (name, use, top) in deck.items():
            if use == 0:
                lanes.add((x, z))
            for height in range(y, top + 1):
                at = x, height, z
                if declared.get(at, ())[:2] != (name, 0):
                    raise ValueError(f"Missing deck writer at {at}")
                if name != "meeting" and self.kind != "crosswalk":
                    check_street_surface(at, name, use, votes[x, y, z], declared[at][2])
                standing.add(at)
        if junction:
            standing.update(answer.fittings)
        if standing != {at for at, (_, action, _) in declared.items() if action == 0}:
            raise ValueError("Unexpected standing cells")
        if claims.keys() != declared.keys():
            raise ValueError("Missing or extra ground claims")

        steps = session.result["steps"]
        previous = steps[-1 if settled else -2]["decisions"] if settled or len(steps) > 1 else {}
        owners = {tuple(row["at"]): row["owner"] for row in previous.get("owners", ())}
        keepers = {tuple(row["at"]): row["keeper"] for row in previous.get("owners", ())}
        changes = set()
        for at, (name, action, target) in declared.items():
            if claims[at][1] != int(action == 2):
                raise ValueError(f"Wrong ground claim at {at}")
            if claims[at][0] != keepers.get(at, name):
                raise ValueError(f"Changed ground keeper at {at}")
            if action == 2 and target != AIR:
                raise ValueError(f"Unexpected clear target at {at}")
            if target == before.at(at):
                continue
            changes.add(at)
            cell = plan.get(at, {})
            if action == 2:
                if cell.get("kind") != "clear" or cell.get("owner") is not None:
                    raise ValueError(f"Missing clear at {at}")
                del owners[at]
            else:
                if (cell.get("kind") != "write" or cell["to"] != target
                        or local(cell["owner"]["element"]) != name or cell.get("co_owners")):
                    raise ValueError(f"Wrong plan writer at {at}")
                owners[at] = name
        if changes != {at for at, cell in plan.items() if cell["kind"] != "confirm"} or owners.keys() != standing:
            raise ValueError("Unexpected plan changes or standing owners")
        return {**evidence, **connected(lanes, 1), "columns": len(deck), "claims": len(claims),
                "owners": [{"at": at, "owner": name, "keeper": claims[at][0]}
                           for at, name in sorted(owners.items())]}

    def settle(self, session, after):
        solves = prepare_meeting(session, after, self)
        empty = ("meeting",) if self.kind == "withdraw" else ()
        unchanged = tuple(name for name in self.names if name not in empty)
        plan, directory = session.plan(after, unchanged, empty)
        decisions = self.decisions(session, after, directory, settled=True)
        return {"solves": solves, "plan": plan["plan_id"], "writes": 0, "releases": [],
                "unchanged": list(unchanged), "empty": list(empty), "decisions": decisions}

    def verify(self, session, before, after):
        record = session.result["steps"][-1]
        result = {"receipt": check_receipt(session.site, record, before)}
        check_index(session, record, after, self.names)
        decisions = record["decisions"]
        for at in decisions.get("stripes", ()):
            if after.at(at) != {"block": LINE, "properties": {}}:
                raise ValueError(f"Missing stripe at {at}")
        if self.kind == "signals":
            for (x, y, z), turn in decisions["models"]:
                dx, dz = ((1, 0), (0, 1), (-1, 0), (0, -1))[turn]
                for height in range(y, y + 5):
                    if after.at((x - dz, height, z + dx)) != AIR:
                        raise ValueError(f"Blocked space under the signal at {(x, y, z)}")
        if self.kind == "withdraw":
            plain = session.snapshot(session.result["steps"][0]["after"])
            result["restored_plain"] = compare(plain, after, {})
            if result["restored_plain"]["differences"]:
                raise ValueError("The plain meeting did not return")
        result["settled"] = self.settle(session, after)
        if self.kind == "withdraw":
            with tempfile.TemporaryDirectory(dir=session.site / ".ae-world") as folder:
                for path in ("meeting.ae", "data/solved/meeting.solved", "data/solved/meeting.formation"):
                    (session.site / "roads" / path).rename(Path(folder) / Path(path).name)
                result["deleted"] = Junction("plain").settle(session, after)
        return result
