"""Split, join and rename a built lane in private offline fixtures.

Run from the repository root with a fresh fixtureSite and its pinned Engine.

    ROAD_JAVA_HOST=warm python3 -B tests/road_ownership_edits.py "$AE_RUNTIME" build/fixture
"""

from argparse import ArgumentParser
from dataclasses import replace
import json
from pathlib import Path
import tempfile

from ae import ROAD_MEMBERS, local, run, solved_payload
from capture import replay, save_capture
from fixture import build_snapshot
from fixture_java import fixture_runtime
from gate_index import live_index
from gate_meetings import check_owner, plan_cells
from gate_stop import outputs
from histories import Road, Site, check_design, check_diff, compare, surface
from proof import terrain
from roads import handover, put


WEST = Road("west", (2, 64, 8), (13, 64, 8), 5)
LEFT = replace(WEST, end=(6, 64, 8))
RIGHT = replace(WEST, name="east", start=(8, 64, 8), kit="brick")
ORCHARD = replace(WEST, name="orchard")


def check_direct_rename(site):
    """A filename change alone strands all three solved files. Follow the offered remedy."""
    old = site.site / "roads" / "west.ae"
    new = site.site / "roads" / "orchard.ae"
    saved = old.read_bytes()
    published = outputs(site.site)
    old.unlink()
    new.write_text(ORCHARD.design())
    event = run(site.ae, site.site, "plan", *site.inputs, expect=1)[-1]
    expected = {f"roads/data/solved/west.{member}" for member in ROAD_MEMBERS}
    findings = event["findings"]
    remedy = "If its element may already be built, put the declaration back before you delete anything."
    if (event["event"] != "refused" or len(findings) != len(expected)
            or {f["name"] for f in findings} != expected
            or any((f["code"], f["cause"]) != ("AE2342", "not_accepted")
                   or f["message"] != f'Nothing declares the solved file {f["name"]}. {remedy}'
                   for f in findings)):
        raise AssertionError(event)
    new.unlink()
    old.write_bytes(saved)
    if old.read_bytes() != saved or new.exists() or outputs(site.site) != published:
        raise AssertionError("Direct rename changed the restored design or saved data")
    check_repeat(site)
    print("Direct rename refused with AE2342. Restored west before handover.", flush=True)


def state(block):
    return block["block"], block["properties"]


def decisions(site, keeper, settled):
    """Read each original and guarded target independently of the plan and index."""
    writers = {}
    claims = {}
    for name in sorted(site.active.keys() | site.removed):
        cells, held = handover(solved_payload(site.site, name, "detail"), allow_removed=True)
        for at, (action, before, target) in cells.items():
            if at in writers or before != state(site.world.at(at)):
                raise AssertionError(f"Duplicate writer or wrong guard for {name} at {at}")
            writers[at] = (name, action, target)
        for at, (holding, original) in held.items():
            if at in claims or original != state(site.original.at(at)):
                raise AssertionError(f"Duplicate or changed original for {name} at {at}")
            claims[at] = (name, holding)

    expected = {}
    for name, road in site.active.items():
        for at, allowed in surface([road]).items():
            block, = allowed
            expected[at] = (name, 0, (block, {}))
    expected_claims = {at: (keeper, 0) for at in expected}
    if not settled:
        for at in site.prior.keys() - expected.keys():
            expected[at] = (keeper, 2, state(site.original.at(at)))
            expected_claims[at] = (keeper, 1)
    for at in sorted(expected.keys() | writers.keys() | claims.keys()):
        if writers.get(at) != expected.get(at) or claims.get(at) != expected_claims.get(at):
            raise AssertionError(f"At {at}, expected {expected.get(at)} and {expected_claims.get(at)}, "
                                 f"got {writers.get(at)} and {claims.get(at)}")
    return writers


def check_repeat(site):
    for at, cell in plan_cells(site.world, site.plan()).items():
        if cell["kind"] != "confirm":
            raise AssertionError(f"Repeat would change {at}: {cell}")


def verify_index(site, receipt, owners):
    """A handover for unchanged paint must preserve the earlier builder's evidence."""
    verified = run(site.ae, site.site, "index", "verify")[-1]
    drift = run(site.ae, site.site, "index", "diff", "--snapshot", site.world.id)[-1]
    if (verified["receipt"] != receipt or drift["verdict"] != "agrees"
            or drift["read"] != len(owners)):
        raise AssertionError((verified, drift))
    # The manifest keeps names from past writes, including retired entries for east.
    manifest = json.loads((site.site / ".ae-world/ownership/manifest.json").read_bytes())
    names = {local(name) for name in manifest["elements"]}
    if not names <= site.active.keys() | site.removed:
        raise AssertionError(f"Unexpected indexed names {sorted(names)}")
    indexed = live_index(site.site, verified, names)
    if indexed != owners:
        raise AssertionError(f"Expected builders {owners}, got {indexed}")


def apply(site, writers, receipt, owners):
    plan = site.plan()
    cells = plan_cells(site.world, plan)
    writes = {at: cell for at, cell in cells.items() if cell["kind"] != "confirm"}
    changed = {at for at, (_, _, target) in writers.items() if target != state(site.world.at(at))}
    if writes.keys() != changed:
        raise AssertionError(f"Wrong write footprint at {sorted(writes.keys() ^ changed)}")
    for at, cell in writes.items():
        name, _, (block, properties) = writers[at]
        check_owner(at, cell, name, {"block": block, "properties": properties})
        owners[at] = name
    if writes:
        snapshot, receipt = build_snapshot(site.runtime, site.site, site.world.id, plan)
        check = run(site.ae, site.site, "check", receipt, "--snapshot", snapshot)[-1]
        if check["verdict"] != "landed":
            raise AssertionError(check)
    else:
        # An unchanged handover has no transaction. Verify the original index below.
        snapshot = replay(site.site, site.world.id, plan)
    later = site.read(snapshot)
    check_diff(site.world, later, {at: cell["to"] for at, cell in writes.items()})
    current = surface(site.active.values())
    check_design(site.original, later, writes, site.prior, current)
    site.world = later
    site.prior = current
    verify_index(site, receipt, owners)
    return receipt, len(writes)


def build(site, label, edits, keeper, receipt, owners):
    print(label, flush=True)
    for road, remove in edits:
        # Site.edit checks that planning stops on this road's stale or absent answer.
        site.edit(road, remove)
    jobs = site.solve()
    if not jobs:
        raise AssertionError(f"No stale jobs for {label}")
    jobs.extend(site.solve())
    writers = decisions(site, keeper, settled=False)
    receipt, count = apply(site, writers, receipt, owners)
    settled = site.solve()
    if site.solve():
        raise AssertionError(f"Still stale after settling {settled}")
    decisions(site, keeper, settled=True)
    check_repeat(site)
    print(f"{label}: {jobs}, {count} writes, {len(site.prior)} held, index through {receipt}, "
          f"settled {settled}", flush=True)
    return receipt


def soil_site(runtime, fixture, path):
    """Distinguish the original under the repainted drive from its grassy neighbors."""
    site = Site(runtime, fixture, path, 16)
    ground = terrain.capture("level", (16, 16))
    put(ground, (10, 64, 8), "dirt")
    site.registry, snapshot = save_capture(site.site, terrain.registry(), ground)
    site.world = site.original = site.read(snapshot)
    return site


def exercise(runtime, fixture, directory):
    site = soil_site(runtime, fixture, directory / "built")
    owners = {}
    receipt = build(site, "initial", [(WEST, False)], "west", None, owners)
    # Open a one-block gap and repaint the eastern drive under a different writer.
    receipt = build(site, "split", [(LEFT, False), (RIGHT, False)], "west", receipt, owners)
    receipt = build(site, "join", [(WEST, False), (RIGHT, True)], "west", receipt, owners)
    check_direct_rename(site)
    # Keep west and its solved files until orchard takes every original. The stale
    # batch solves the new name first. Check the handover before any deletion.
    receipt = build(site, "rename", [(ORCHARD, False), (WEST, True)], "orchard", receipt, owners)

    fresh = soil_site(runtime, fixture, directory / "fresh")
    if fresh.original.id != site.original.id or fresh.registry != site.registry:
        raise AssertionError("Different starting ground")
    build(fresh, "fresh", [(ORCHARD, False)], "orchard", None, {})
    compare(fresh.world, site.world)
    build(site, "withdraw", [(ORCHARD, True)], "orchard", receipt, owners)
    compare(site.original, site.world)
    print("Fresh and withdrawn captures match every cell, including the margin.", flush=True)


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    args = parser.parse_args()
    with fixture_runtime(args.runtime) as runtime, tempfile.TemporaryDirectory() as folder:
        exercise(runtime, args.fixture, Path(folder).resolve())


if __name__ == "__main__":
    main()
