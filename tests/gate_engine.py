"""Drive the pinned Engine against the gate's server, keeping its real receipts and index."""

import json
from pathlib import Path
import re
import shutil
import time
from urllib.parse import unquote, urlsplit

from ae import (ROAD_MEMBERS, ROAD_STORE, _reviewed_moves, accept_surveys, local, publish, publish_review, run,
                solve_stale, validate_offer)
from gate_diff import Capture, DIMENSION, compare, expected_writes, source_capture
from gate_edges import check_plans
from gate_meetings import prepare_meeting, verify_meeting
from gate_roads import solve_roads
from fixture import require_fresh, write_format
from gate_stop import verify_height_stop
from gate_sandbox import PRIVATE
from runtime import ROOT, sha


def install_case(assembly, site):
    """Use the case's world identity and bounds with the existing locked components."""
    shutil.copyfile(assembly, site / "roads/assembly.ae")
    shutil.copyfile(assembly.with_name("world.ae"), site / "world.ae")
    write_format(site)


def prepare_site(case=None):
    fixture = ROOT / "build/fixture"
    site = PRIVATE / "site"
    require_fresh(fixture)
    shutil.copytree(fixture, site)
    (site / ".roadways-fixture").unlink()
    for folder in ("plans", "registry", "snapshots"):
        shutil.rmtree(site / ".ae-world" / folder)
    if case and case.site:
        for name in ("first.ae", "second.ae"):
            (site / "roads" / name).unlink()
        install_case(case.site, site)
    components = json.loads((site / "world.lock").read_bytes())["components"]
    for digest in components.values():
        jar = site / ".ae-world/components" / (digest[7:] + ".jar")
        if "sha256:" + sha(jar) != digest:
            raise ValueError("The fixture contains a changed component")
    return components


def offer_moves(site, name, offer, validate):
    """Resolve one closed-file offer using the exact members and store of its component."""
    changes = offer["edit"]["documentChanges"]
    design = Path(unquote(urlsplit(changes[0]["designUri"]).path)).name
    changes = changes[:-2]
    if changes[-1]["kind"] == "designFile":
        changes = changes[:-1]
    if changes[-1]["kind"] == "solverStore":
        directory = changes[-1]["directory"]
        if directory == "roads/data/stores/earthworks":
            store = ("earthworks", (name + "/ground.aeground",))
            return validate(site, offer, name, "solved", design, store)
        if directory == "roads/data/stores/urban_infrastructure":
            store = ("urban_infrastructure", (name + "/ground.aeground",))
            return validate(site, offer, name, ("solved", "formation"), design, store)
        primary = Path(unquote(urlsplit(changes[0]["newUri"]).path)).suffix
        if primary == ".solved" and not changes[-1]["files"]:
            return validate(site, offer, name, "solved", design, ("roadways", ()))
        members = ("solved", "formation") if primary == ".solved" else ROAD_MEMBERS
        return validate(site, offer, name, members, design, ROAD_STORE)
    members = [Path(unquote(urlsplit(change["newUri"]).path)).suffix[1:] for change in changes]
    return validate(site, offer, name, members, design)


def accept_offer(site, name, offer, *, guard):
    """A single solve must be approved as a complete singleton review."""
    def validate(*args):
        return validate_offer(*args, guard=guard)

    publish(site, offer_moves(site, name, offer, validate), [offer])


def accept_review(site, review):
    """Keep the complete guarded set together through the last store replacement."""
    publish_review(site, review, lambda root, name, offer: offer_moves(root, name, offer, _reviewed_moves))


class Session:
    def __init__(self, runtime, sandbox, case, result, checkpoint):
        self.ae = runtime / "ae"
        self.site = PRIVATE / "site"
        self.server = sandbox
        self.case = case
        self.result = result
        self.checkpoint = checkpoint

    def finished(self, *args):
        event = run(self.ae, self.site, *args)[-1]
        if event["event"] != "finished":
            raise ValueError(f"ae {args[0]} did not finish")
        return event

    def inputs(self, capture):
        return ("--registry", self.result["registry"], "--snapshot", capture.id)

    def snapshot(self, identifier):
        if not re.fullmatch("[0-9a-f]{64}", identifier):
            raise ValueError("Invalid snapshot ID")
        path = self.site / ".ae-world/snapshots" / (identifier + ".json")
        if sha(path) != identifier:
            raise ValueError("Snapshot digest mismatch")
        return Capture.read(identifier, json.loads(path.read_bytes()), self.case.box)

    def capture(self):
        box = self.case.box
        args = ("--dimension", DIMENSION, "--cx", str(box["cx"]), "--cz", str(box["cz"]),
                "--count-x", str(box["count_x"]), "--count-z", str(box["count_z"]))
        deadline = time.monotonic() + 120
        while True:
            event = self.finished("fetch", "snapshot", *self.server.target(), *args)
            path = self.site / event["path"]
            data = json.loads(path.read_bytes())
            if all(chunk["status"] == "ok" for chunk in data["chunks"]):
                return self.snapshot(path.stem)
            if time.monotonic() > deadline:
                raise TimeoutError("The capture is still incomplete")
            time.sleep(2)

    def settled(self):
        """Allow fluid ticks to run before measuring the whole area."""
        target = self.server.info()["tick"] + self.case.settle_ticks
        deadline = time.monotonic() + 120
        while self.server.info()["tick"] < target:
            if time.monotonic() > deadline:
                raise TimeoutError("The sandbox clock stalled")
            time.sleep(0.5)
        return self.capture()

    def plan(self, capture, unchanged, empty=()):
        """Allow only the exact no-op findings for elements expected to stand unchanged."""
        plan = self.finished("plan", *self.inputs(capture))
        directory = self.site / plan["path"]
        manifest = json.loads((directory / "manifest.json").read_bytes())
        findings = sorted((local(f["name"]), f["code"], f["cause"]) for f in plan["findings"])
        expected = [(name, "AE5007", "nothing_written") for name in sorted(unchanged)]
        expected.extend((name, "AE5007", "sets_no_cells") for name in empty)
        if manifest["blocking"] or findings != sorted(expected):
            raise ValueError(f"Unexpected plan findings {findings}")
        return plan, directory

    def apply(self, plan_id):
        return self.finished("apply", plan_id, *self.server.target())["receipt_id"]

    def build(self, step, before, wrong):
        record = {"step": step.name, "before": before.id}
        self.result["steps"].append(record)
        for name, source in step.designs.items():
            shutil.copyfile(source, self.site / "roads" / name)
        if step.meeting or step.junction:
            record["solves"] = prepare_meeting(self, before, step.meeting or step.junction)
            record["solved"] = list(record["solves"])
        elif step.solvers:
            record["solves"] = solve_roads(self, before, step.solvers)
            record["solved"] = list(step.solvers)
        else:
            inputs = self.inputs(before)
            answers = solve_stale(self.ae, self.site, inputs)
            accept_surveys(self.ae, self.site, inputs, answers)
            record["solved"] = list(answers)

        plan, directory = self.plan(before, step.unchanged)
        writes = expected_writes(before, directory)
        record["plan"] = plan["plan_id"]
        record["unchanged"] = list(step.unchanged)
        record["writes"] = [{"at": at, "to": state} for at, state in writes.items()]
        if step.meeting:
            initial = self.snapshot(self.result["start"])
            previous = self.result["steps"][-2]["verified"]["settled"]["decisions"] \
                if len(self.result["steps"]) > 1 else None
            record["decisions"] = step.meeting.decisions(self.site, before, directory, initial, previous)
        elif step.junction:
            record["decisions"] = step.junction.decisions(self, before, directory)
        self.checkpoint()
        record["receipt"] = self.apply(plan["plan_id"])
        self.checkpoint()

        after = self.settled()
        record["after"] = after.id
        check = self.finished("check", record["receipt"], "--snapshot", after.id)
        record["check"] = check["verdict"]
        if wrong:
            # The negative fixture changes only the expectation.
            writes.update(self.case.wrong)
        record["comparison"] = compare(before, after, writes)
        if check["verdict"] != "landed" or record["comparison"]["differences"]:
            raise ValueError(f"World differs after {step.name}")
        if step.solvers or step.meeting or step.junction:
            plans = (self.site / ".ae-world/plans" / prior["plan"] for prior in self.result["steps"])
            check_plans(after, plans, record, self.site)
        if step.meeting:
            record["verified"] = verify_meeting(self, after, step.meeting)
        elif step.junction:
            record["verified"] = step.junction.verify(self, before, after)
        elif step.verify:
            record["verified"] = step.verify(self, after)
        self.checkpoint()
        return after

    def exercise(self):
        registry = self.finished("fetch", "registry", *self.server.target())
        self.result["registry"] = Path(registry["path"]).stem
        before = self.capture()
        self.result["start"] = before.id
        expected = source_capture(self.result["world"], self.case.box)
        initial = compare(expected, before, {})
        self.result["initial"] = initial
        self.checkpoint()
        if initial["differences"]:
            raise ValueError("The generated world differs from the case source")
        if self.case.stop_designs:
            self.result["stops"] = verify_height_stop(self, before)
            self.checkpoint()
            return
        for index, step in enumerate(self.case.steps):
            print("Running", step.name, flush=True)
            wrong = self.result["wrong"] and index == len(self.case.steps) - 1
            before = self.build(step, before, wrong)

    def restore(self):
        """Match durable apply receipts to the plans recorded before sending them."""
        receipts = [json.loads(path.read_bytes()) for path in sorted(
            (self.site / ".ae-world/history/entries").glob("*/receipt.json"), reverse=True)]
        if "start" not in self.result:
            if receipts:
                raise ValueError("Cannot verify receipts without the initial capture")
            return
        failed = {r["receipt_id"] for r in receipts if r["kind"] == "apply" and r["state"] == "failed"}
        applied = [r for r in receipts if r["kind"] == "apply" and r["receipt_id"] not in failed]
        undone = {r["rolls_back"]: r for r in receipts
                  if r["kind"] == "rollback" and r["state"] == "done"}
        steps = self.result["steps"]
        rollbacks = self.result.setdefault("rollbacks", [])
        # A prepared apply can settle as failed when the Engine first tries to undo it.
        # Discard only its provisional entry. A completed rollback keeps its comparison.
        rollbacks[:] = [record for record in rollbacks
                        if record["apply"] not in failed or record.keys() != {"apply"}]
        for index, receipt in enumerate(applied):
            identity = receipt["receipt_id"]
            step, = [s for s in steps if s.get("plan") == receipt["plan_id"]]
            if step.setdefault("receipt", identity) != identity:
                raise ValueError("Apply receipt differs from its checkpoint")
            if index < len(rollbacks):
                record = rollbacks[index]
                if record["apply"] != identity:
                    raise ValueError("Rollback order changed")
                if "comparison" in record:
                    if record["comparison"]["differences"] or identity not in undone:
                        raise ValueError("Previous rollback did not restore its cells")
                    continue
            else:
                record = {"apply": identity}
                rollbacks.append(record)
            if "after" not in step:
                step["after"] = self.capture().id
            self.checkpoint()
            event = undone.get(identity)
            if event is None:
                event = self.finished("rollback", identity, *self.server.target())
            if event["rolls_back"] != identity or event.get("left"):
                raise ValueError("Rollback left cells behind")
            record["receipt"] = event["receipt_id"]
            self.checkpoint()
            restored = self.settled()
            record["snapshot"] = restored.id
            prior = self.snapshot(step["before"])
            post_apply = self.snapshot(step["after"])
            record["comparison"] = compare(post_apply, restored, {}, target=prior)
            self.checkpoint()
            if record["comparison"]["differences"]:
                raise ValueError("Rollback differs from its starting capture")

        initial = self.snapshot(self.result["start"])
        final = self.capture()
        self.result["restored"] = {"snapshot": final.id, **compare(initial, final, {})}
        expected = [step["receipt"] for step in reversed(steps)
                    if "receipt" in step and step["receipt"] not in failed]
        if (self.result["restored"]["differences"]
                or [item["apply"] for item in rollbacks] != expected):
            raise ValueError("Rollback verification failed")
