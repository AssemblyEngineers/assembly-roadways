"""Drive the pinned Engine against the gate's server, keeping its real receipts and index."""

import json
from pathlib import Path
import re
import shutil
import time
from urllib.parse import unquote, urlsplit

from ae import accept, run, solve_stale
from gate_diff import Capture, DIMENSION, compare, expected_writes
from gate_sandbox import PRIVATE
from runtime import ROOT, sha


def prepare_site():
    fixture = ROOT / "build/fixture"
    site = PRIVATE / "site"
    if not (fixture / ".roadways-fixture").is_file():
        raise ValueError("Run ./gradlew --max-workers=4 fixtureSite first")
    shutil.copytree(fixture, site)
    (site / ".roadways-fixture").unlink()
    if (site / "receipts").exists() or (site / ".ae/index").exists():
        raise ValueError("Expected a fresh fixture without receipts or ownership")
    for folder in ("plans", "registry", "snapshots"):
        shutil.rmtree(site / ".ae" / folder)
    components = json.loads((site / "ae.lock").read_bytes())["components"]
    for digest in components.values():
        jar = site / ".ae/components" / (digest[7:] + ".jar")
        if "sha256:" + sha(jar) != digest:
            raise ValueError("The fixture contains a changed component")
    return components


def accept_offer(site, name, offer):
    """Use the same closed-file and fingerprint checks as the offline tests."""
    changes = offer["edit"]["documentChanges"]
    design = Path(unquote(urlsplit(changes[0]["designUri"]).path)).name
    members = [Path(unquote(urlsplit(change["newUri"]).path)).suffix[1:] for change in changes]
    accept(site, offer, name, members, design)


class Session:
    def __init__(self, runtime, sandbox, case, result):
        self.ae = runtime / "ae"
        self.site = PRIVATE / "site"
        self.server = sandbox
        self.case = case
        self.result = result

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
        path = self.site / ".ae/snapshots" / (identifier + ".json")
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

    def build(self, step, before, wrong):
        record = {"step": step.name, "before": before.id}
        self.result["steps"].append(record)
        for name, source in step.designs.items():
            shutil.copyfile(source, self.site / name)
        inputs = self.inputs(before)
        answers = solve_stale(self.ae, self.site, inputs)
        for name, offer in answers.items():
            accept_offer(self.site, name, offer)
        record["solved"] = list(answers)

        plan = self.finished("plan", *inputs)
        directory = self.site / plan["path"]
        manifest = json.loads((directory / "manifest.json").read_bytes())
        if manifest["blocking"] or any(f["code"] != "AE5007" for f in plan["findings"]):
            raise ValueError("The plan has unexpected findings")
        writes = expected_writes(before, directory)
        record["plan"] = plan["plan_id"]
        record["writes"] = [{"at": at, "to": state} for at, state in writes.items()]
        applied = self.finished("apply", plan["plan_id"], *self.server.target())
        record["receipt"] = applied["receipt_id"]

        after = self.settled()
        record["after"] = after.id
        check = self.finished("check", applied["receipt_id"], "--snapshot", after.id)
        record["check"] = check["verdict"]
        if wrong:
            # The negative fixture changes only the expectation.
            writes.update(self.case.wrong)
        record["comparison"] = compare(before, after, writes)
        if check["verdict"] != "landed" or record["comparison"]["differences"]:
            raise ValueError(f"World differs after {step.name}")
        if step.verify:
            record["verified"] = step.verify(self, after)
        return after

    def exercise(self):
        registry = self.finished("fetch", "registry", *self.server.target())
        self.result["registry"] = Path(registry["path"]).stem
        before = self.capture()
        self.result["start"] = before.id
        for index, step in enumerate(self.case.steps):
            print("Running", step.name, flush=True)
            wrong = self.result["wrong"] and index == len(self.case.steps) - 1
            before = self.build(step, before, wrong)

    def restore(self):
        """Use the receipt store even if an apply failed before its last event reached us."""
        rollbacks = self.result.setdefault("rollbacks", [])
        steps = {step["receipt"]: step for step in self.result["steps"] if "receipt" in step}
        for path in sorted((self.site / "receipts").glob("*/receipt.json"), reverse=True):
            receipt = json.loads(path.read_bytes())
            if receipt["kind"] != "apply" or receipt["state"] not in ("done", "prepared"):
                continue
            identity = receipt["receipt_id"]
            record = {"apply": identity}
            rollbacks.append(record)
            try:
                event = self.finished("rollback", identity, *self.server.target())
                record["receipt"] = event["receipt_id"]
                if event["rolls_back"] != identity or event.get("left"):
                    raise ValueError("Rollback left cells behind")
                restored = self.settled()
                record["snapshot"] = restored.id
                if identity in steps:
                    step = steps[identity]
                    prior = self.snapshot(step["before"])
                    post_apply = self.snapshot(step["after"])
                    record["comparison"] = compare(post_apply, restored, {}, target=prior)
            except Exception as error:
                record["error"] = type(error).__name__

        if "start" not in self.result:
            return
        initial = self.snapshot(self.result["start"])
        final = self.capture()
        self.result["restored"] = {"snapshot": final.id, **compare(initial, final, {})}
        expected = [step.get("receipt") for step in reversed(self.result["steps"])]
        if (self.result["restored"]["differences"] or [item["apply"] for item in rollbacks] != expected
                or any("comparison" not in item or item["comparison"]["differences"]
                       for item in rollbacks)):
            raise ValueError("Rollback verification failed")
