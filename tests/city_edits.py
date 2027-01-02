"""Check isolated edits on a built copy of the shared city. See city_edits.md."""

from argparse import ArgumentParser
import json
from pathlib import Path
import shutil
import tempfile
import traceback

from ae import local, Review, run, solved_payload
import city_check as city
from capture import planned_cells, replay, save, save_capture
from fixture import build_snapshot
from fixture_java import fixture_runtime
from gate_diff import AIR, Capture, expected_writes
from gate_engine import accept_review
from gate_stop import outputs
from proof import terrain
from roads import handover, put, read


# Each edit changes one declaration or one kit. Keep the two road lines independent.
MARKET = "line = [[76, 65, 96], [132, 65, 96]]"
ARTERY = "line = [[12, 65, 40], [187, 65, 40]]"
ORCHARD = "line = [[158, 67, 96], [158, 67, 114]]"
EDITS = {
    "market": ("streets.ae", MARKET, MARKET.replace("96", "88")),
    "market-post": ("streets.ae", MARKET, MARKET.replace("96", "100")),
    "market-width": ("streets.ae", MARKET + "\n  width = 15", MARKET + "\n  width = 19"),
    "artery": ("river.ae", ARTERY, ARTERY.replace("40", "44")),
    "raise": ("river.ae", ARTERY, ARTERY.replace("65", "66")),
    "lower": ("river.ae", ARTERY, ARTERY.replace("65", "64")),
    "width": ("river.ae", "width = 7", "width = 9"),
    "type": ("river.ae", "type = std_lane", "type = std_freeway"),
    "road-kit": ("river.ae", "type = std_lane", 'type = std_lane\n  kit = "kits/blue.aekit"'),
    "kit": ("data/kits/bents.aekit", 'leg = "minecraft:stone_bricks"', 'leg = "minecraft:oak_planks"'),
    "orchard-up": ("streets.ae", ORCHARD, ORCHARD.replace("67", "68")),
    "orchard-down": ("streets.ae", ORCHARD, ORCHARD.replace("67", "66")),
    "orchard-type": ("streets.ae", "type = std_lane", "type = std_freeway"),
}
PLACED = {
    "deck": ("artery", (45, 66, 40)),
    "lane": ("market", (80, 66, 96)),
    "rail": ("artery", (45, 66, 38)),
}
# Each entry names the structure in the original plan, its exact write and the road guard.
CONTACTS = {
    "artery": ("ridge_bore", (123, 66, 44), "stone", "stone_bricks", "line"),
    "lower": ("span", (36, 64, 37), "air", "smooth_stone", "detail"),
    "width": ("ridge_bore", (123, 65, 36), "stone", "stone_bricks", "detail"),
}
STOPS = {
    "market-post": (
        "market", "line", (76, 66, 101),
        "The new lane needs clear space at (76, 66, 101). A built fixture still stands there. "
        "Move the road and fixtures clear of the destination first, build that move, then solve the final line."
    ),
    "raise": (
        "ridge_bore", "carries", (123, 75, 29),
        "The ground at 123, 75, 29 was cut or filled for the last build of this tunnel, "
        "so the hill that it now has to go by can't be read. Move the line clear of that ground, "
        "solve and build, then move it to where it should be, solve and build."
    ),
}


def edit(site, name):
    file, before, after = EDITS[name]
    if name == "road-kit":
        plain = city.DESIGN.parents[1] / "library/data/kits/plain.aekit"
        kit = plain.read_text().replace("kit plain", "kit blue")
        for old, new in (("light_gray_concrete", "yellow_concrete"), ("gray_concrete", "red_concrete"),
                         ("stone_brick_wall", "iron_bars")):
            kit = kit.replace(old, new)
        (site / "roads" / "data/kits/blue.aekit").write_text(kit)
    path = site / "roads" / file
    original = path.read_text()
    if original.count(before) != 1 or after == before:
        raise AssertionError(f"Expected one edit in {file}: {before}")
    path.write_text(original.replace(before, after))


def snapshot(site, identifier):
    return json.loads((site / ".ae-world/snapshots" / (identifier + ".json")).read_bytes())


def replay_checked(runtime, site, inputs, plan):
    built, receipt = build_snapshot(runtime, site, inputs[-1], plan)
    print("Replay", built, "receipt", receipt, flush=True)
    check = run(runtime / "ae", site, "check", receipt, "--snapshot", built)[-1]
    index = run(runtime / "ae", site, "index", "diff", "--snapshot", built)[-1]
    if check["verdict"] != "landed" or index["verdict"] != "agrees":
        raise AssertionError((check, index))
    return (*inputs[:-1], built)


def settle(ae, site, inputs):
    city.solve(ae, site, inputs, fresh=False)
    path = city.plan(ae, site, inputs)
    writes = [cell for cell in planned_cells(path) if cell["kind"] != "confirm"]
    if writes:
        raise AssertionError(f"{len(writes)} remaining writes, first {writes[0]}")


def changed_element(name):
    if name in PLACED:
        return PLACED[name][0]
    if name == "kit":
        return "span"
    if name.startswith(("market", "orchard")):
        return name.split("-")[0]
    return "artery"


def stale_plan(ae, site, inputs, name):
    """Ask for a plan before accepting anything on the edited copy."""
    before = outputs(site)
    event = run(ae, site, "plan", *inputs, expect=1)[-1]
    findings = {(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]}
    element = changed_element(name)
    required = {element, "span"} if name == "rail" else {element}
    allowed = {("AE3005", "stale"), ("AE3003", "dependency"), ("AE5007", "nothing_written")}
    elements = set().union(*city.PHASES)
    if (event["event"] != "refused" or event["reason"] != "needs_solve"
            or any((job, "AE3005", "stale") not in findings for job in required)
            or any(job not in elements or (code, cause) not in allowed for job, code, cause in findings)
            or "path" in event or "plan_id" in event or before != outputs(site)):
        raise AssertionError(event)
    print("Unsolved", name, "refused as stale for", sorted(required), sorted(findings), flush=True)
    return {job for job, code, _ in findings if code != "AE5007"}


def check_stop(event, road, member, at, reason):
    """Require a single addressed stop with the expected remedy and no offer."""
    result = event["result"]
    findings = [(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]]
    expected = {"box": {"min": list(at), "max": list(at)},
                "subject": {"element": "roads." + road, "member": member}, "reason": reason}
    if (event["event"] != "refused" or findings != [(road, "AE8026", "stopped")]
            or result["outcome"] != "stopped" or result["edit"] is not None
            or result["refused"] is not None or result["files"] != []
            or result["report"]["stops"] != [expected] or result["report"]["summary"] != reason):
        raise AssertionError(event)
    print("Stopped", reason, flush=True)


def stopped_solve(ae, site, inputs, stop):
    before = outputs(site)
    event = run(ae, site, "solve", "--stale", *inputs, expect=1)[-1]
    check_stop(event, *stop)
    if outputs(site) != before:
        raise AssertionError("The refused solve changed published files")


def contact(ae, site, inputs, name, original):
    """Require the original write, its live state and the exact carrier in the refusal."""
    owner, at, ground, material, member = CONTACTS[name]
    cell = original[at]
    before = {"block": "minecraft:" + ground, "properties": {}}
    built = {"block": "minecraft:" + material, "properties": {}}
    world = snapshot(site, inputs[-1])
    placements, claims = handover(solved_payload(site, "artery", "detail"))
    if (local(cell["owner"]["element"]) != owner or cell["from"] != before or cell["to"] != built
            or read(world, at) != built or at in placements or at in claims):
        raise AssertionError((cell, read(world, at)))
    advice = (
        f"The indexed builder {owner} carries artery. Check its declaration. If {owner} is a bridge, "
        "restore the last built road design. Before removing the bridge, verify on a separate copy "
        "that its supports fit the proposed road. If they do, set "
        f"remove = yes on {owner} alone. Solve and check the plan. Only if the bridge removal "
        "accounts for every uncovered span, temporarily downgrade AE4173 on artery. Solve and "
        "recheck every uncovered span before each downgraded build, including the removal and "
        "each road edit. Check for an empty repeat plan after each build. "
        f"Set remove = no on {owner}, solve and build again. Remove the downgrade after AE5470 "
        "and check the final plan. For a tunnel, restore the last built road design and check "
        "the plan before retrying."
    )
    if member == "line":
        advice = (f"Move {owner} or the road. " + advice +
                  f" If {owner} is a fixtures element, try a keep box over the fixtures. "
                  "Solve and build, then remove the box and move the road in the same edit.")
    reason = f"Road artery needs clear space at {at}."
    if member == "detail":
        reason = f"The planned change cannot replace {built['block']} with minecraft:light_gray_concrete."
    stopped_solve(ae, site, inputs, ("artery", member, at, reason + " " + advice))

    # The carrier is still the live builder, but the road has no permission at this cell.
    guard = site / "roads" / "protection.ae"
    guard.write_text(f"protection obstruction {{ box = {{ min = {list(at)} max = {list(at)} }} "
                     f"allows = [{owner}] }}\n")
    protected = "Site protection prevents the change here."
    if member == "line":
        protected = reason + f" Move {owner} or the road."
    stopped_solve(ae, site, inputs, ("artery", member, at, protected))
    guard.unlink()

    # A replacement at exactly the same coordinate loses that builder's live evidence.
    put(world, at, "bricks")
    identifier = save(site / ".ae-world/snapshots", world)
    player = reason.replace(built["block"], "minecraft:bricks")
    if member == "line":
        player += " Move the minecraft:bricks or the road."
    stopped_solve(ae, site, (*inputs[:-1], identifier), ("artery", member, at, player))


def person(ae, site, inputs, name):
    road, at = PLACED[name]
    x, y, z = at
    world = snapshot(site, inputs[-1])
    if read(world, at) != AIR or read(world, (x, y - 1, z))["block"] not in city.LANES:
        raise AssertionError(f"Expected empty space over a lane at {at}")
    if name == "rail" and read(world, (x, y, z - 1))["block"] != "minecraft:stone_brick_wall":
        raise AssertionError(f"Missing rail beside {at}")
    controls = (
        ("bricks", "line", f"Road {road} needs clear space at {at}. Move the minecraft:bricks or the road."),
        ("stone", "type", "minecraft:stone blocks the lane within clear_over_road. "
                         f"Add an earthwork whose areas cover this ground, with fits = [{road}], "
                         "or adjust the line and strips to leave room."),
    )
    for block, member, reason in controls:
        world = snapshot(site, inputs[-1])
        put(world, at, block)
        identifier = save(site / ".ae-world/snapshots", world)
        changed = (*inputs[:-1], identifier)
        stale_plan(ae, site, changed, name)
        stopped_solve(ae, site, changed, (road, member, at, reason))
        if snapshot(site, identifier) != world:
            raise AssertionError("The refused solve changed the city")


def solve_edit(ae, site, inputs, name, stale):
    """Keep the complete guarded review together and finish its pending jobs in batch two."""
    pending = set()
    for batch in (1, 2):
        events = run(ae, site, "solve", "--stale", *inputs)
        result = events[-1]
        names = [local(event["element"]) for event in events if event["event"] == "job"]
        remaining = list(map(local, result.get("pending", [])))
        if (result["event"] != "finished" or len(names) != len(set(names))
                or len(remaining) != len(set(remaining)) or not pending <= set(names)
                or not set(remaining) <= stale or batch == 2 and remaining
                or batch == 1 and (not names or changed_element(name) not in set(names) | set(remaining))):
            raise AssertionError(result)
        review = Review(ae, site, inputs, names, result["review"])
        print("Batch", batch, names, "pending", remaining, flush=True)
        if review:
            accept_review(site, review)
        pending = set(remaining)
    return city.plan(ae, site, inputs)


def fresh_inputs(fixture, site, name, ground):
    """Copy the edited design to a fresh site with the untouched capture."""
    shutil.copytree(fixture, site)
    for file in ("first.ae", "second.ae"):
        (site / "roads" / file).unlink()
    optional = shutil.ignore_patterns("*.md", "junctions.ae", "east.ae")
    shutil.copytree(city.DESIGN, site, dirs_exist_ok=True, ignore=optional)
    city.write_format(site)
    edit(site, name)
    registry, identifier = save_capture(site, terrain.registry(), ground)
    return ("--registry", registry, "--snapshot", identifier)


def reference(ae, fixture, site, name, ground):
    """Solve the edited design independently on the untouched ground."""
    inputs = fresh_inputs(fixture, site, name, ground)
    city.solve(ae, site, inputs, fresh=True)
    plan = city.plan(ae, site, inputs)
    city.verify_cells(site, plan)
    fresh = {tuple(cell["at"]): cell for cell in planned_cells(plan) if cell["kind"] == "write"}
    return snapshot(site, replay(site, inputs[-1], plan)), fresh


def check_fresh_contact(ae, fixture, site, name, ground, original, before):
    """The tunnel contacts disappear on untouched ground. The low bridge still fails there."""
    if name == "lower":
        inputs = fresh_inputs(fixture, site, name, ground)
        prior = outputs(site)
        event = run(ae, site, "solve", "--stale", *inputs, expect=1)[-1]
        result = event["result"]
        expected = []
        for station, left, right in ((35, 45, 48), (44, 55, 58)):
            reason = (f"The bridge span has no layout: at station {station}, a cap would be too low "
                      "over water. Raise the line, or give a type or path that needs no support there.")
            expected.append({"box": {"min": [left, 52, 36], "max": [right, 62, 44]},
                             "subject": {"element": "roads.span", "member": "carries"}, "reason": reason})
        findings = [(local(f["name"]), f["code"], f["cause"]) for f in event["findings"]]
        if (event["event"] != "refused" or findings != [("span", "AE8026", "stopped")]
                or result["outcome"] != "stopped" or result["edit"] is not None or result["refused"] is not None
                or result["files"] != [] or result["report"]["stops"] != expected
                or result["report"]["summary"] != expected[0]["reason"] or outputs(site) != prior):
            raise AssertionError(event)
        print("Fresh lower stopped at both low bridge caps", flush=True)
        return

    target, fresh = reference(ae, fixture, site, name, ground)
    check_landmarks(name, before, Capture.read("fresh", target, ground["box"]), original)
    at = CONTACTS[name][1]
    if name == "artery" and (at in fresh or read(target, at) != AIR):
        raise AssertionError(f"The fresh tunnel blocks the new lane at {at}")
    if name == "width" and local(fresh[at]["owner"]["element"]) != "artery":
        raise AssertionError(f"The fresh road does not own its widened edge at {at}")


def changed_cells(before, target):
    """Compare full states, including properties, in every chunk of the original capture."""
    if before.chunks.keys() != target.chunks.keys():
        raise AssertionError("Changed capture extent")
    changed = {}
    for (cx, cz), old in before.chunks.items():
        new = target.chunks[cx, cz]
        if old == new:
            continue
        for index, (prior, state) in enumerate(zip(old, new, strict=True)):
            if prior != state:
                layer, offset = divmod(index, 256)
                z, x = divmod(offset, 16)
                changed[cx * 16 + x, layer + terrain.MIN_Y, cz * 16 + z] = state
    return changed


def check_writes(before, target, writes, transfers=()):
    expected = changed_cells(before, target)
    actual = {at: state for at, state in writes.items() if at not in transfers}
    if any(at not in writes or before.at(at) != writes[at] or target.at(at) != writes[at]
           for at in transfers):
        raise AssertionError("Invalid ownership transfer")
    if not expected or expected != actual:
        wrong = sorted(at for at in expected.keys() | actual.keys() if expected.get(at) != actual.get(at))
        sample = [(at, before.at(at), target.at(at), actual.get(at)) for at in wrong[:3]]
        raise AssertionError(f"Expected {len(expected)} changes, got {len(actual)}. "
                             f"{len(wrong)} differences (position, before, intended, planned): {sample}")
    print("Exact changed cells", len(expected), "ownership transfers", len(transfers), flush=True)


def ownership_transfers(site, plan, before, original, fresh):
    """Require the original keeper, the fresh writer and the saved handover to agree."""
    transfers = set()
    history = {}
    for cell in planned_cells(plan):
        at = tuple(cell["at"])
        if cell["kind"] != "write" or before.at(at) != cell["to"]:
            continue
        if at not in original or at not in fresh:
            continue
        first, intended = original[at], fresh[at]
        old = local(first["owner"]["element"])
        new = local(cell["owner"]["element"])
        if ({old, new} != {"market", "cross"} or local(intended["owner"]["element"]) != new
                or any(item.get("co_owners") for item in (first, cell, intended))
                or first["to"] != cell["to"] or intended["to"] != cell["to"]
                or first["from"] != intended["from"]):
            continue
        if not history:
            history = {road: handover(solved_payload(site, road, "detail")) for road in sorted(city.ROADS)}
        writers = {road for road, (placements, _) in history.items() if at in placements}
        keepers = {road for road, (_, claims) in history.items() if at in claims}
        state = cell["to"]["block"], cell["to"]["properties"]
        ground = first["from"]["block"], first["from"]["properties"]
        if (writers == {new} and keepers == {old} and history[new][0][at] == (0, state, state)
                and history[old][1][at] == (0, ground)):
            transfers.add(at)
    return transfers


def check_legs(before, target, original):
    """The original span's stone bricks are its legs. The bore also uses stone bricks."""
    legs = {at for at, cell in original.items()
            if local(cell["owner"]["element"]) == "span" and before.at(at)["block"] == "minecraft:stone_bricks"}
    if not legs:
        raise AssertionError("No original bridge legs")
    expected = {at: {"block": "minecraft:oak_planks", "properties": {}} for at in legs}
    if changed_cells(before, target) != expected:
        raise AssertionError("Expected precisely the original bridge legs to change to oak planks")


def check_footprint(name, changes):
    """Use the surveyed limits to catch an unrelated change even in a fresh solve."""
    if name.startswith("market"):
        bounds = (76, 132, 78, 114)
    elif name.startswith("orchard"):
        bounds = (146, 170, 90, 120)
    elif name == "kit":
        bounds = (36, 67, 37, 43)
    else:
        bounds = (12, 187, 20, 60)
    left, right, north, south = bounds
    outside = [at for at in changes if not (left <= at[0] <= right and north <= at[2] <= south)]
    if outside:
        raise AssertionError(f"{len(outside)} cells outside {name} at {outside[:3]}")


def street_paint(center, half):
    """Derive the two streets independently, including the market's level fixture strips."""
    columns = {}
    for east, start, end, axis, radius in ((False, 78, 114, 104, 6), (True, 76, 132, center, half)):
        for station in range(start, end + 1):
            for offset in range(-radius, radius + 1):
                x, z = (station, axis + offset) if east else (axis + offset, station)
                distance = abs(offset)
                use = 0 if distance < 4 else 1 if distance == 4 or east and distance == 5 else 2
                block = ("gray_concrete", "polished_andesite", "smooth_stone")[use]
                if east and distance == 5:
                    block = "light_gray_concrete"
                if offset == 0 and (station - start) % 6 < 3:
                    block = "white_concrete"
                prior = columns.get((x, z))
                if prior is None or use < prior[0]:
                    columns[x, z] = use, block
                elif use == prior[0] == 0:
                    columns[x, z] = 0, "gray_concrete"
    for (x, z), (use, block) in columns.items():
        yield (x, 65, z), block
        if use == 2:
            yield (x, 66, z), "smooth_stone_slab"
        elif not (x in (76, 84, 92, 116, 124, 132) and z == center + 5):
            yield (x, 66, z), "air"


def lane_paint(name):
    """Check every strip, preserving the station phase through the bridge and tunnel."""
    orchard = name.startswith("orchard")
    start, end = (96, 114) if orchard else (12, 187)
    height = {"orchard-up": 68, "orchard-down": 66, "lower": 64}.get(name, 67 if orchard else 65)
    center = 158 if orchard else 44 if name == "artery" else 40
    half = 4 if name == "width" else 3
    for station in range(start, end + 1):
        for offset in range(-half, half + 1):
            x, z = (center + offset, station) if orchard else (station, center + offset)
            edge = abs(offset) == half
            block = "light_gray_concrete" if edge else "gray_concrete"
            if name == "road-kit":
                block = "yellow_concrete" if edge else "red_concrete"
            if name.endswith("type") and offset == 0 and (station - start) % 10 < 4:
                block = "white_concrete"
            yield (x, height, z), block
            if edge and not orchard and 36 <= station <= 67:
                yield (x, height + 1, z), "iron_bars" if name == "road-kit" else "stone_brick_wall"


def check_landmarks(name, before, target, original):
    """Pin the visible edit independently of the reference plan."""
    def require(at, block):
        if target.at(at)["block"] != "minecraft:" + block:
            raise AssertionError(f"Expected {block} at {at}, got {target.at(at)}")

    if name == "kit":
        check_legs(before, target, original)
        return
    if name.startswith("market"):
        center = 88 if name == "market" else 96
        paint = dict(street_paint(center, 7))
        for at, _ in street_paint(96, 7):
            paint.setdefault(at, "air")
        for x in (76, 84, 92, 116, 124, 132):
            require((x, 70, center + 4), "lantern")
            require((x, 66, center + 5), "dark_oak_fence")
            require((x, 70, 100), "air")
            require((x, 66, 101), "air")
    else:
        paint = dict(lane_paint(name))
        for at, block in lane_paint("orchard" if name.startswith("orchard") else "original"):
            if at not in paint and target.at(at)["block"] == "minecraft:" + block:
                raise AssertionError(f"Old {block} remains at {at}")
    for at, block in paint.items():
        require(at, block)


def check_edit(runtime, fixture, site, inputs, ground, name, original):
    ae = runtime / "ae"
    edit(site, name)
    stale = stale_plan(ae, site, inputs, name)
    if name in ("market-post", "market-width"):
        stop = STOPS["market-post"]
        at = stop[2]
        post = original[at]
        if (local(post["owner"]["element"]) != "streetlights" or post["from"] != AIR
                or post["to"]["block"] != "minecraft:dark_oak_fence"
                or read(snapshot(site, inputs[-1]), at) != post["to"]):
            raise AssertionError(f"Missing built streetlight at {at}: {post}")
        stopped_solve(ae, site, inputs, stop)
        return
    if name in STOPS:
        stopped_solve(ae, site, inputs, STOPS[name])
        return
    if name in CONTACTS:
        contact(ae, site, inputs, name, original)
        before = Capture.read(inputs[-1], snapshot(site, inputs[-1]), ground["box"])
        check_fresh_contact(ae, fixture, site.with_name(name + "-fresh"), name, ground, original, before)
        return
    plan = solve_edit(ae, site, inputs, name, stale)
    before = Capture.read(inputs[-1], snapshot(site, inputs[-1]), ground["box"])
    writes = expected_writes(before, plan)
    check_footprint(name, writes)
    data, fresh = reference(ae, fixture, site.with_name(name + "-fresh"), name, ground)
    target = Capture.read("fresh", data, ground["box"])
    check_landmarks(name, before, target, original)
    transfers = ownership_transfers(site, plan, before, original, fresh)
    check_writes(before, target, writes, transfers)
    verify_replay(runtime, site, inputs, plan, ground["box"], target)


def verify_replay(runtime, site, inputs, plan, box, target):
    later = replay_checked(runtime, site, inputs, plan)
    after = Capture.read(later[-1], snapshot(site, later[-1]), box)
    differences = changed_cells(target, after)
    if differences:
        raise AssertionError(f"Replay differs at {len(differences)} cells: {list(differences.items())[:3]}")
    settle(runtime / "ae", site, later)


def main(runtime, fixture, cases):
    ground = terrain.capture("city", (192, 128))
    with tempfile.TemporaryDirectory(prefix="roadways-city-edits-") as folder:
        root = Path(folder).resolve()
        built = root / "city"
        inputs, plan = city.start(runtime, fixture, built, ground)
        original = {tuple(cell["at"]): cell for cell in planned_cells(plan) if cell["kind"] == "write"}
        inputs = replay_checked(runtime, built, inputs, plan)
        city.verify_built(built, inputs[-1])
        failures = []
        # Refresh the initial receipt's dependents before copying the accepted built state.
        # A nonempty control plan fails the run. Never apply its unexplained writes.
        print("Case baseline", flush=True)
        try:
            settle(runtime / "ae", built, inputs)
        except (AssertionError, ValueError):
            traceback.print_exc()
            failures.append("baseline")
        for name in cases:
            print("Case", name, flush=True)
            site = root / name
            shutil.copytree(built, site)
            try:
                if name in PLACED:
                    person(runtime / "ae", site, inputs, name)
                else:
                    check_edit(runtime, fixture, site, inputs, ground, name, original)
            except (AssertionError, ValueError):
                traceback.print_exc()
                failures.append(name)
        if failures:
            raise SystemExit(f"Failed cases: {', '.join(failures)}")
    print("All selected city checks passed")


if __name__ == "__main__":
    parser = ArgumentParser(description=__doc__)
    parser.add_argument("runtime", type=Path)
    parser.add_argument("fixture", type=Path)
    parser.add_argument("--case", action="append", choices=[*EDITS, *PLACED])
    args = parser.parse_args()
    with fixture_runtime(args.runtime.resolve()) as private:
        main(private, args.fixture.resolve(), list(dict.fromkeys(args.case or [*EDITS, *PLACED])))
