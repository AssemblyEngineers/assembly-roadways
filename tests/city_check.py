"""Build the shared city on two fresh offline sites and check that it settles."""

from collections import Counter
import json
from pathlib import Path
import shutil
import sys
import tempfile
from time import monotonic

from ae import run, solve_stale, solved_payload
from bridge_underside import check_underside
from capture import planned_cells, save_capture
from fixture import build_snapshot
from fixture_java import fixture_runtime
from gate_diff import AIR, Capture
from gate_engine import accept_review
from gate_roads import ASPHALT, LANES
from proof import terrain
from roads import handover


DESIGN = Path(__file__).with_name("city")
ROADS = {"market", "cross", "orchard", "artery"}
CARRIERS = {"span", "ridge_bore", "streetlights"}
PHASES = (ROADS, CARRIERS, {"works"})


def solve(ae, site, inputs, fresh):
    offers = solve_stale(ae, site, inputs)
    order = list(offers)
    print("Solved", order, flush=True)
    expected = [name for phase in PHASES for name in order if name in phase]
    if order != expected or (fresh and set(order) != set().union(*PHASES)):
        raise AssertionError(f"Wrong solve order: {order}")
    if offers:
        accept_review(site, offers)


def plan(ae, site, inputs, removed=()):
    event = run(ae, site, "plan", *inputs)[-1]
    path = site / event["path"]
    if event["event"] != "finished" or json.loads((path / "manifest.json").read_bytes())["blocking"]:
        raise AssertionError(event)
    findings = [(f["name"], f["code"], f["cause"]) for f in event["findings"]]
    print("Findings", findings, flush=True)
    if any(code != "AE5007" or cause != ("sets_no_cells" if name in removed else "nothing_written")
           for name, code, cause in findings):
        raise AssertionError(event)
    return path


def verify_cells(site, path):
    """Check each road's held originals and match its placements to the plan."""
    cells = {}
    counts = Counter()
    for cell in planned_cells(path):
        at = tuple(cell["at"])
        if at in cells:
            raise AssertionError(f"Duplicate plan cell at {at}")
        cells[at] = cell
        if cell["kind"] == "write":
            counts[cell["owner"]["element"]] += 1
    print("Writes", counts, flush=True)
    if set(counts) != set().union(*PHASES):
        raise AssertionError(counts)

    for name in sorted(ROADS):
        placements, claims = handover(solved_payload(site, name, "detail"))
        for at, (action, before, after) in placements.items():
            if action != 0:
                continue
            cell = cells[at]
            # The Engine resolves wall connections after the road saves its detail.
            if (claims.get(at) != (0, before) or cell["kind"] != "write"
                    or cell["owner"]["element"] != name or cell.get("co_owners")
                    or cell["from"] != {"block": before[0], "properties": before[1]}
                    or cell["to"]["block"] != after[0]):
                raise AssertionError(f"Wrong placement or claim for {name} at {at}: "
                                     f"saved {before} -> {after}, claim {claims.get(at)}, plan {cell}")


def verify_crossing(snapshot):
    """Check every lane through the crossing and one row beyond each mouth."""
    # Both streets are 13 blocks wide, with seven drive columns down the middle.
    # The two uninterrupted bands share their center, so every approach connects.
    for x in range(97, 112):
        for z in range(89, 104):
            dx, dz = abs(x - 104), abs(z - 96)
            lane = dx <= 3 or dz <= 3
            if lane:
                surface = snapshot.at((x, 65, z))
                # Center lines pause only where the two drive strips overlap.
                allowed = {ASPHALT} if dx <= 3 and dz <= 3 else LANES
                if surface["block"] not in allowed or surface["properties"]:
                    raise AssertionError(f"Broken crossing lane at {x, 65, z}: {surface}")
            for y in range(66, 96):
                state = snapshot.at((x, y, z))
                if state["block"] in ("minecraft:lantern", "minecraft:dark_oak_fence"):
                    raise AssertionError(f"Extra lamp or post at {x, y, z}")
                if lane and y <= 69 and state != AIR:
                    raise AssertionError(f"Blocked crossing at {x, y, z}: {state}")


def verify_built(site, built):
    """Inspect the actual replay at the meeting, the river, the bore and the raised lane."""
    data = json.loads((site / ".ae/snapshots" / (built + ".json")).read_bytes())
    snapshot = Capture.read(built, data, data["box"])
    verify_crossing(snapshot)
    deck = ((x, 65, z) for x in range(36, 68) for z in range(37, 44))
    count = check_underside(snapshot, deck, cover={"minecraft:smooth_stone"},
                            surface=LANES | {"minecraft:light_gray_concrete"})
    print(f"Checked {count} covered deck columns", flush=True)
    for x in range(36, 68):
        for z in (37, 43):
            rail = snapshot.at((x, 66, z))
            if (rail["block"] != "minecraft:stone_brick_wall"
                    or rail["properties"]["east"] != ("low" if x < 67 else "none")
                    or rail["properties"]["west"] != ("low" if x > 36 else "none")):
                raise AssertionError(f"Broken rail at {x, 66, z}: {rail}")
    for x in range(123, 165):
        for z in range(38, 43):
            for y in range(66, 73):
                if snapshot.at((x, y, z))["block"] != "minecraft:air":
                    raise AssertionError(f"Blocked bore at {x, y, z}")
    for x in (76, 84, 92, 116, 124, 132):
        if snapshot.at((x, 71, 100))["block"] != "minecraft:lantern":
            raise AssertionError(f"Missing lamp at {x, 71, 100}")
    for z in range(96, 115):
        if snapshot.at((158, 66, z))["block"] == "minecraft:air":
            raise AssertionError(f"Missing fill at {158, 66, z}")


def start(runtime, fixture, site, capture):
    shutil.copytree(fixture, site)
    for name in ("first.ae", "second.ae"):
        (site / name).unlink()
    shutil.copytree(DESIGN, site, dirs_exist_ok=True, ignore=shutil.ignore_patterns("*.md"))
    registry_id, snapshot = save_capture(site, terrain.registry(), capture)
    inputs = ("--registry", registry_id, "--snapshot", snapshot)
    solve(runtime / "ae", site, inputs, fresh=True)
    path = plan(runtime / "ae", site, inputs)
    verify_cells(site, path)
    return inputs, path


def files(site):
    solved = site / "data/solved"
    return {file.relative_to(solved): file.read_bytes() for file in sorted(solved.rglob("*")) if file.is_file()}


def settle(ae, site, inputs, removed=()):
    solve(ae, site, inputs, fresh=False)
    settled = plan(ae, site, inputs, removed)
    writes = [cell for cell in planned_cells(settled) if cell["kind"] != "confirm"]
    if writes:
        raise AssertionError(f"{len(writes)} remaining writes, first {writes[0]}")


def replay(runtime, site, inputs, path):
    ae = runtime / "ae"
    built, receipt = build_snapshot(runtime, site, inputs[-1], path)
    verify_built(site, built)
    check = run(ae, site, "check", receipt, "--snapshot", built)[-1]
    if check["verdict"] != "landed":
        raise AssertionError(check)
    drift = run(ae, site, "index", "diff", "--snapshot", built)[-1]
    if drift["verdict"] != "agrees":
        raise AssertionError(drift)
    settle(ae, site, (*inputs[:-1], built))
    return built


def take_out(runtime, site, inputs, built):
    """Remove the artery and both carriers, keeping the earthwork's fit through removal."""
    design = site / "river.ae"
    design.write_text(design.read_text().replace("{\n  carries", "{\n  remove = yes\n  carries")
                      .replace("road artery {", "road artery {\n  remove = yes"))
    ae = runtime / "ae"
    current = (*inputs[:-1], built)
    solve(ae, site, current, fresh=False)
    removed, receipt = build_snapshot(runtime, site, built, plan(ae, site, current))
    check = run(ae, site, "check", receipt, "--snapshot", removed)[-1]
    if check["verdict"] != "landed":
        raise AssertionError(check)
    settle(ae, site, (*inputs[:-1], removed), {"artery", "span", "ridge_bore"})

    before, after = [json.loads((site / ".ae/snapshots" / (name + ".json")).read_bytes())
                     for name in (inputs[-1], removed)]
    original = Capture.read(inputs[-1], before, before["box"])
    restored = Capture.read(removed, after, before["box"])
    # Include the approaches and the footings below the bed and outside the deck.
    for x in range(12, 89):
        for z in range(36, 45):
            for y in range(50, 67):
                at = (x, y, z)
                if restored.at(at) != original.at(at):
                    raise AssertionError(f"River crossing changed at {at}: {restored.at(at)}")
    print("Restored the river crossing", flush=True)


def main(runtime, fixture):
    begin = monotonic()
    capture = terrain.capture("city", (192, 128))
    with tempfile.TemporaryDirectory(prefix="roadways-city-") as folder:
        root = Path(folder).resolve()
        first, second = root / "first", root / "second"
        inputs, path = start(runtime, fixture, first, capture)
        start(runtime, fixture, second, capture)
        a, b = files(first), files(second)
        changed = sorted(name for name in a.keys() | b.keys() if a.get(name) != b.get(name))
        if changed:
            raise AssertionError(f"Different solved files: {changed}")
        print(f"Matched {len(a)} solved files", flush=True)
        built = replay(runtime, first, inputs, path)
        take_out(runtime, first, inputs, built)
    print(f"City settled with no writes in {monotonic() - begin:.1f}s", flush=True)


if __name__ == "__main__":
    runtime, fixture = (Path(arg).resolve() for arg in sys.argv[1:])
    with fixture_runtime(runtime) as private:
        main(private, fixture)
