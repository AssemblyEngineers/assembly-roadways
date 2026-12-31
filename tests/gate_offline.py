"""Rehearse the gate on private fixtures with the Engine's offline receipt merge."""

import argparse
import json
import shutil
import tempfile
from pathlib import Path

from capture import save_capture
from fixture import build_snapshot
from fixture_java import fixture_runtime
from gate import runtime
from gate_cases import CASES
from gate_diff import compare, source_capture
from gate_engine import Session
from proof import terrain
from runtime import ROOT

CASES_TO_RUN = ("signals", "roundabout", "crosswalk", "roads", "handover", "handover-cut")


def registry():
    """Include the access blocks referenced by the default kit even on standing roads."""
    blocks = terrain.registry()
    for name, key, values in (("ladder", "facing", ["north", "south", "east", "west"]),
                              ("spruce_trapdoor", "half", ["bottom", "top"])):
        blocks["blocks"]["minecraft:" + name] = {
            "mod": "minecraft", "traits": {"block_entity": False},
            "states": {"default": {key: values[0]}, "properties": {key: values}}}
    return blocks


def level_ground(box):
    """Use the exact gate extent, including the wider strip of level examples."""
    width, depth = box["count_x"], box["count_z"]
    data = terrain.capture("level", size=(16 * width, 16 * depth))
    data["box"] = box
    data["chunks"] = [chunk for chunk in data["chunks"]
                      if 0 <= chunk["chunk"][0] < width and 0 <= chunk["chunk"][1] < depth]
    return data


class OfflineSession(Session):
    """Use the same plans and evidence checks, with no calls to a live server."""

    def apply(self, plan_id):
        self.current, receipt = build_snapshot(self.runtime, self.site, self.current,
                                               self.site / ".ae/plans" / plan_id)
        return receipt

    def settled(self):
        return self.snapshot(self.current)

    def exercise(self):
        box = self.case.box
        registry_id, self.current = save_capture(self.site, registry(), level_ground(box))
        self.result.update(registry=registry_id, start=self.current)
        before = self.snapshot(self.current)
        world = json.loads(self.case.world.read_bytes())
        if compare(source_capture(world, box), before, {})["differences"]:
            raise ValueError("Offline ground differs from the gate source")
        for step in self.case.steps:
            before = self.build(step, before, False)


def rehearse(installed, name):
    case = CASES[name]
    result = {"case": name, "steps": []}
    with tempfile.TemporaryDirectory(prefix="roadways-gate-") as folder:
        session = OfflineSession(installed, None, case, result, lambda: None)
        session.runtime = installed
        session.site = Path(folder).resolve() / "site"
        shutil.copytree(ROOT / "build/fixture", session.site)
        for filename in ("first.ae", "second.ae"):
            (session.site / filename).unlink()
        shutil.copyfile(case.site, session.site / "site.ae")
        session.exercise()
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--case", choices=CASES_TO_RUN)
    args = parser.parse_args()
    with fixture_runtime(runtime()) as installed:
        for name in (args.case,) if args.case else CASES_TO_RUN:
            result = rehearse(installed, name)
            for step in result["steps"]:
                print(name, step["step"], len(step["writes"]), "writes,",
                      len(step["edges"]["open"]), "open edges,",
                      step["verified"]["settled"]["writes"], "on repeat")
            if "deleted" in result["steps"][-1]["verified"]:
                print(name, "after deletion", result["steps"][-1]["verified"]["deleted"]["writes"], "writes")


if __name__ == "__main__":
    main()
